package org.assemblyengine.studio.kits;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// A kit Studio reads itself: its grid, or why there is none and what to do about it. The kit is
/// read from the text of its document, again on each engine connection, until it has a grid. The
/// grid then stays, with whatever is painted on it, through every engine restart.
public final class KitView extends StudioPanel {
  /// The next steps a view offers, in the order it tries them.
  private static final List<String> STARTS =
      List.of("language.start", "language.trust", "language.choose-engine");

  private static final List<String> RESTARTS = List.of("language.restart");

  /// What a kit view asks of its window.
  public interface Host {
    /// Why the action cannot run now, or null when it can.
    String unavailableReason(String actionId);

    void run(String actionId);

    /// The builder asked for the plain text, at a 1-based line and column.
    void openAsText(int line, int column);

    /// The grid is ready, for the host to wire its saving and focus.
    void opened(KitEditor editor);
  }

  private StudioDocument document;
  private final String shownPath;
  private final String readOnly;
  private final LanguageServer engine;
  private final EngineKits kits;
  private final Host host;
  private Runnable unsubscribe = () -> {};
  private KitEditor editor;
  // Where the builder was in the grid being read again, for the next grid, or null.
  private KitEditor.Place place;
  // The connection whose answer is shown or awaited, or -1 when the next one is to be asked.
  private long asked = -1;
  // Counts the reads asked, so only the latest one's answer is shown.
  private int reads;
  private boolean closed;

  /// @param readOnly why this kit takes no painting, or null when it does
  public KitView(
      StudioDocument document,
      String shownPath,
      String readOnly,
      LanguageServer engine,
      Host host) {
    super(new BorderLayout());
    this.document = Objects.requireNonNull(document);
    this.shownPath = Objects.requireNonNull(shownPath);
    this.readOnly = readOnly;
    this.engine = Objects.requireNonNull(engine);
    this.kits = new EngineKits(engine);
    this.host = Objects.requireNonNull(host);
    setName("kitView");
    setOpaque(false);
    getAccessibleContext().setAccessibleName("Kit " + shownPath);
  }

  /// Shows the kit's state now and follows the engine's.
  public void start() {
    unsubscribe =
        engine.onChange(() -> {
          if (SwingUtilities.isEventDispatchThread()) refresh();
          else SwingUtilities.invokeLater(this::refresh);
        });
    refresh();
  }

  /// The grid, or null while the kit has none.
  public KitEditor editor() {
    return editor;
  }

  public void close() {
    closed = true;
    unsubscribe.run();
  }

  public String shownPath() {
    return shownPath;
  }

  /// The file's text as this view last read or wrote it.
  public String text() {
    return editor == null ? document.text() : editor.text();
  }

  /// Reads the kit again from `fresh`, the file as it now is. The caller makes sure any grid holds
  /// nothing unsaved. The next grid starts where this one was left, though the file may read as
  /// something else in between.
  public void reread(StudioDocument fresh) {
    if (editor != null) {
      place = editor.place();
      editor.releaseFormat();
    }
    editor = null;
    document = Objects.requireNonNull(fresh);
    asked = -1;
    refresh();
  }

  private void refresh() {
    if (closed) return;
    if (editor != null) {
      editor.engineChanged();
      return;
    }
    var state = engine.state();
    var unready = EngineKits.unready(state);
    if (unready != null) {
      asked = -1;
      reads++;
      showUnready(state, unready);
      return;
    }
    long generation = engine.connectionGeneration();
    if (asked == generation) return;
    asked = generation;
    int read = ++reads;
    showState("Reading the kit…", null, null);
    kits.read(document.text()).whenComplete((reading, failure) -> answered(read, reading, failure));
  }

  private void answered(int read, EngineKits.Reading reading, Throwable failure) {
    if (closed || editor != null || read != reads) return;
    if (failure != null) {
      var again = Buttons.secondary("Try again");
      again.setName("kitRetry");
      again.addActionListener(event -> {
        asked = -1;
        refresh();
      });
      var title =
          EngineKits.cause(failure) instanceof UnreadReply
              ? "Studio couldn’t read this kit"
              : "The engine couldn’t read this kit";
      showState(title, EngineKits.reason(failure), again);
    } else {
      switch (reading) {
        case EngineKits.Findings findings -> showFindings(findings.findings());
        case EngineKits.Grids grids -> showGrid(grids);
        case EngineKits.TooLarge large -> showState("Too large to show", large.reason(), null);
      }
    }
  }

  private void showUnready(LanguageServer.State state, String unready) {
    var ids = state == LanguageServer.State.UNAVAILABLE ? STARTS : RESTARTS;
    var id =
        Stream.concat(ids.stream(), RESTARTS.stream())
            .filter(each -> host.unavailableReason(each) == null)
            .findFirst()
            .orElse(null);
    // A starting engine needs nothing from the builder.
    var message =
        id != null || state == LanguageServer.State.RELOADING
            ? "The kit opens here when the engine is ready."
            : host.unavailableReason(ids.getFirst());
    showState(unready.substring(0, unready.length() - 1), message, id == null ? null : action(id));
  }

  private JButton action(String id) {
    var button = Buttons.secondary(Actions.get(id).name());
    button.setName("kitEngine");
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> host.run(id));
    return button;
  }

  private void showGrid(EngineKits.Grids grids) {
    if (grids.kit().sections().isEmpty()) {
      showState(
          "No sections to paint", "This kit reads, but it has no section to show as a grid.", null);
      return;
    }
    editor =
        readOnly == null
            ? new KitEditor(document, shownPath, grids, kits)
            : KitEditor.readOnly(document, shownPath, grids, readOnly);
    // A locked library's text tab would take edits, so a kit of one is not offered as text.
    if (readOnly == null) editor.addHeaderAction(textButton(1, 1));
    replace(editor);
    if (place != null) {
      // Laid out first, so that the cursor's cell and the chosen paint can be scrolled to.
      validate();
      editor.goTo(place);
      place = null;
    }
    host.opened(editor);
  }

  private void showState(String title, String message, JButton action) {
    var explanation = message == null ? null : Ui.small(message, "text-secondary");
    var empty = new EmptyState("inspect", Ui.heading(title), explanation, action);
    empty.setName("kitState");
    // The dock's bottom region is short, and the usual margin would cut the action off.
    empty.setBorder(null);
    show(empty, 1, 1);
  }

  private void showFindings(List<EngineKits.Finding> findings) {
    var rows = Ui.stack(StudioTheme.px("space-12"));
    var count = findings.size() == 1 ? "1 finding" : findings.size() + " findings";
    var summary =
        Ui.small("This kit has " + count + ", so it has no grid to paint.", "text-secondary");
    summary.setName("kitFindingsSummary");
    rows.add(summary);
    for (var finding : findings) {
      // A finding keeps the kit from being read, so each one is an error.
      var place = Ui.small("Line " + finding.line() + ", " + finding.code(), "danger-text");
      place.setIcon(Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
      var message = Prose.small(finding.message(), "text-primary");
      message.setName("kitFinding");
      rows.add(Ui.stack(StudioTheme.px("space-2"), place, message));
    }
    var scroll = new JScrollPane(rows);
    scroll.setName("kitFindings");
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.getVerticalScrollBar().setUnitIncrement(StudioTheme.px("row-height-compact"));
    var first = findings.getFirst();
    show(scroll, first.line(), first.column());
  }

  /// A state under the same header the grid has: the file, and its text one step away.
  private void show(JComponent content, int line, int column) {
    int pad = StudioTheme.px("space-12");
    var header = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
    header.setOpaque(false);
    header.add(Ui.title(shownPath), BorderLayout.WEST);
    if (readOnly == null) {
      var commands = new StudioPanel(new FlowLayout(FlowLayout.TRAILING, 0, 0));
      commands.setOpaque(false);
      commands.add(textButton(line, column));
      header.add(commands, BorderLayout.EAST);
    }
    var page = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-8")));
    page.setOpaque(false);
    page.setBorder(Ui.pad(pad, pad, pad, pad));
    page.add(header, BorderLayout.NORTH);
    page.add(content, BorderLayout.CENTER);
    replace(page);
  }

  private JButton textButton(int line, int column) {
    var button = Buttons.secondary("Open as text");
    button.setName("kitOpenAsText");
    button.addActionListener(event -> host.openAsText(line, column));
    return button;
  }

  private void replace(JComponent content) {
    removeAll();
    add(content, BorderLayout.CENTER);
    revalidate();
    repaint();
  }
}
