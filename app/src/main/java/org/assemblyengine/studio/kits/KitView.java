package org.assemblyengine.studio.kits;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.KeyboardFocusManager;
import java.awt.event.HierarchyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The grid of a `.aekit` file's tab, or why there is none and what to do about it. It draws what
/// the tab's text reads as, again after each change. While the text can't be read as a kit the
/// findings stand in the grid's place, and the grid comes back with the section and the paint it
/// had.
public final class KitView extends StudioPanel {
  /// The next steps a view offers, in the order it tries them.
  private static final List<String> STARTS =
      List.of("language.start", "language.trust", "language.choose-engine");

  private static final List<String> RESTARTS = List.of("language.restart");

  /// What a kit view asks of its window.
  public interface Host {
    /// Why the action cannot run now, or null when it can.
    @Nullable String unavailableReason(String actionId);

    void run(String actionId);

    /// The builder asked for the text, at a 1-based line and column.
    void openAsText(int line, int column);

    /// The builder asked for the text where the grid's cursor is, on `cell` of `text`.
    void openAsText(KitDocument.InText text, EngineKits.Cell cell);

    /// The grid is ready, for the host to wire its saving and focus.
    void opened(KitEditor editor);

    /// Saves the kit's text, for a kit with no section and so no grid to save from.
    void save();

    /// Whether this kit has a text the builder can be taken to.
    default boolean hasText() {
      return true;
    }

    /// Whether a new kit can start as a copy of this one, which a kit that is read-only offers.
    default boolean offersCopy() {
      return false;
    }

    /// Opens New kit with this kit chosen to copy.
    default void copy() {}
  }

  private final KitDocument text;
  private final Path file;
  private final String shownPath;
  private final @Nullable String readOnly;
  private final LanguageServer engine;
  private final Host host;
  private Runnable unsubscribe = () -> {};
  // Kept while the findings stand in its place, with where the builder was in it.
  private @Nullable KitEditor editor;
  // What the view now shows, so that a change that leaves it as it is leaves the focus alone.
  private @Nullable Object shown;
  private boolean closed;
  // Where to put the grid's cursor once there is a grid.
  private EngineKits.@Nullable Cell wanted;
  // The buttons of the grid's headings, each with its command.
  private final List<JButton> gridActions = new ArrayList<>();
  // The buttons of the page of a kit with no section, each with its command.
  private final List<JButton> emptyActions = new ArrayList<>();

  /// @param readOnly why this kit takes no painting, or null when it does
  public KitView(
      KitDocument text,
      Path file,
      String shownPath,
      @Nullable String readOnly,
      LanguageServer engine,
      Host host) {
    super(new BorderLayout());
    this.text = Objects.requireNonNull(text);
    this.file = Objects.requireNonNull(file);
    this.shownPath = Objects.requireNonNull(shownPath);
    this.readOnly = readOnly;
    this.engine = Objects.requireNonNull(engine);
    this.host = Objects.requireNonNull(host);
    setName("kitView");
    setOpaque(false);
    getAccessibleContext().setAccessibleName("Kit " + shownPath);
    addHierarchyListener(event -> {
      // Asked again each time it comes back, later, since what is shown may be rebuilt.
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing())
        SwingUtilities.invokeLater(this::refresh);
    });
  }

  /// Shows the kit now and follows its text and the engine.
  public void start() {
    unsubscribe = text.onChange(this::refresh);
    refresh();
  }

  /// The grid, or null while there is none to paint.
  public @Nullable KitEditor editor() {
    return editor != null && editor.getParent() == this ? editor : null;
  }

  public void close() {
    closed = true;
    unsubscribe.run();
    if (editor != null) editor.release();
  }

  public String shownPath() {
    return shownPath;
  }

  /// The name of the section on the grid, or empty while there is none.
  public Optional<String> selectedSection() {
    var grid = editor();
    return grid == null ? Optional.empty() : Optional.of(grid.selectedSection());
  }

  /// Chooses a role or a brace to paint with, while there is a grid.
  public void choosePaint(String name) {
    var grid = editor();
    if (grid != null) grid.chooseFill(name);
  }

  /// Whether the pane shows a kit with no section, which has no grid to take Save from.
  public boolean showsNoSections() {
    return text.reading() instanceof EngineKits.Grids grids && grids.kit().sections().isEmpty();
  }

  /// Whether the builder can be taken to this kit's text.
  public boolean hasText() {
    return host.hasText();
  }

  /// Asks for the text where the grid's cursor is, or at the first finding while there is no grid.
  public void showText() {
    var painted = text.inText();
    var editor = editor();
    if (editor != null && painted.isPresent()) {
      var place = editor.place();
      var cell = new EngineKits.Cell(place.section(), place.column(), place.row());
      host.openAsText(painted.get(), cell);
    } else if (text.reading() instanceof EngineKits.Findings findings && text.current()) {
      var first = findings.findings().getFirst();
      host.openAsText(first.line(), first.column());
    } else host.openAsText(1, 1);
  }

  /// Puts the keyboard on the grid, or on the page that stands in its place.
  public void takeKeys() {
    var editor = editor();
    if (editor != null) FocusReturn.request(editor.grid());
    else if (getComponentCount() > 0) FocusReturn.request(getComponent(0));
  }

  /// Whether the pane shows the findings of a text that can't be read, in place of a grid.
  public boolean showsFindings() {
    return text.reading() instanceof EngineKits.Findings;
  }

  /// Moves the grid's cursor to `cell`, now or once there is a grid. A grid without that section
  /// stays where it is.
  public void goTo(EngineKits.Cell cell) {
    wanted = cell;
    if (editor() != null) goToWanted();
  }

  private void goToWanted() {
    if (wanted == null) return;
    // Both callers have the grid up.
    var editor = Objects.requireNonNull(this.editor);
    editor.goTo(wanted.section(), wanted.column(), wanted.row());
    wanted = null;
  }

  private void refresh() {
    if (closed) return;
    var reading = text.reading();
    var state = engine.state();
    var unready = EngineKits.unready(state);
    if (editor != null) editor.engineChanged();
    if (unready != null && !text.current()) {
      showUnready(state, unready);
    } else if (text.failure() != null) {
      showFailure(text.failure());
    } else if (reading == null) {
      showState("reading", "Reading the kit…", null, null);
    } else {
      switch (reading) {
        case EngineKits.Findings findings -> showFindings(findings.findings());
        case EngineKits.Grids grids -> showGrid(grids);
        case EngineKits.TooLarge large ->
            showState(large, "Too large to show", large.reason(), null);
      }
    }
  }

  private void showFailure(String failure) {
    var again = Buttons.secondary("Try again");
    again.setName("kitRetry");
    again.addActionListener(event -> text.retry());
    var title =
        text.unreadReply() ? "Studio couldn’t read this kit" : "The engine couldn’t read this kit";
    showState(failure, title, failure, again);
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
    showState(
        unready + message + id,
        unready.substring(0, unready.length() - 1),
        message,
        id == null ? null : action(id));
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
      showEmpty(grids);
      return;
    }
    boolean first = editor == null;
    if (editor == null) {
      editor =
          new KitEditor(
              text,
              grids,
              file,
              shownPath,
              readOnly,
              readOnly == null ? new EngineKits(engine) : null);
      if (host.hasText()) editor.addHeaderAction(textButton(this::showText));
      if (offersCopy()) {
        var copy = copyButton(Buttons.link("Copy kit…", Buttons.Height.COMPACT));
        gridActions.add(copy);
        editor.addReadOnlyAction(copy);
      }
      editor.addSectionsAction(gridAction("kit.new-section", "New section…"));
      editor.addPaintsAction(gridAction("kit.add-role", "Add role…"));
    } else {
      editor.show(grids);
    }
    if (editor.getParent() != this) {
      replace(editor);
      shown = editor;
      // Laid out first, so that the cursor's cell and the chosen paint can be scrolled to.
      validate();
      var place = editor.place();
      editor.goTo(place.section(), place.column(), place.row());
      if (first) host.opened(editor);
    }
    goToWanted();
    followActions();
  }

  private boolean offersCopy() {
    return readOnly != null && host.offersCopy();
  }

  /// The way from a kit Studio won't change to one it will. It is New kit, so it says why when New
  /// kit can't run.
  private JButton copyButton(JButton button) {
    button.setName("kitCopy");
    button.putClientProperty("studio.actionId", "kit.new");
    button.addActionListener(event -> host.copy());
    Buttons.block(button, host.unavailableReason("kit.new"));
    return button;
  }

  /// Asks the window again why each button is blocked. A reason such as an open review passes
  /// without the kit's text or the engine changing.
  public void availabilityChanged() {
    if (closed) return;
    if (editor() != null) followActions();
    else if (shown instanceof NoSections) follow(emptyActions);
  }

  private void followActions() {
    follow(gridActions);
  }

  /// Blocks and unblocks the buttons in place, so that the one with the keys keeps them.
  private void follow(List<JButton> buttons) {
    for (var button : buttons)
      Buttons.block(
          button, host.unavailableReason((String) button.getClientProperty("studio.actionId")));
  }

  private JButton gridAction(String id, String name) {
    var button = Buttons.quiet(Icons.get("plus"), name, Buttons.Height.COMPACT);
    button.setName(id);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> host.run(id));
    gridActions.add(button);
    return button;
  }

  /// What the page of a kit with no section was built from.
  private record NoSections(String held, boolean savable, List<KitDetails.Paint> paints) {}

  /// A kit with no section, and the way to give it one.
  private void showEmpty(EngineKits.Grids grids) {
    int paints = grids.kit().fills().size();
    var held =
        switch (paints) {
          case 0 -> "This kit has no roles yet either.";
          case 1 -> "It has 1 role or brace.";
          default -> "It has " + paints + " roles and braces.";
        };
    boolean savable = readOnly == null && text.unsaved();
    var details = grids.details();
    boolean hasHeights = details.paints().stream().anyMatch(paint -> !paint.variants().isEmpty());
    var state = new NoSections(held, savable, hasHeights ? details.paints() : List.of());
    if (state.equals(shown)) {
      follow(emptyActions);
      return;
    }
    emptyActions.clear();
    var add = emptyAction("kit.new-section", Buttons.secondary("New section…"));
    var actions = new ArrayList<JButton>();
    actions.add(emptyAction("kit.add-role", Buttons.secondary("Add role…")));
    if (savable) {
      var save = Buttons.secondary("Save kit");
      save.setName("kitSave");
      save.addActionListener(event -> host.save());
      actions.add(save);
    }
    if (offersCopy()) {
      var copy = copyButton(Buttons.secondary("Copy kit…"));
      emptyActions.add(copy);
      actions.add(copy);
    }
    // The line wraps nowhere, so a locked kit's reason takes the place of the hint.
    var message =
        readOnly != null ? readOnly : "A section is a grid of cells across the path. " + held;
    var empty = emptyState("No sections yet", message, add);
    var content = new StudioPanel(new BorderLayout());
    content.setOpaque(false);
    content.add(empty, BorderLayout.CENTER);
    if (hasHeights) content.add(heights(grids), BorderLayout.EAST);
    show(state, content, 1, 1, actions);
  }

  /// A kit can declare heights without a grid. Its paints are there to read, without a shortcut or
  /// a row for an empty cell.
  private static JScrollPane heights(EngineKits.Grids grids) {
    var fills = grids.kit().fills();
    var details = grids.details();
    var names = fills.stream().map(Kit.Fill::label).toArray(String[]::new);
    var list = new JList<>(names);
    list.setName("kitHeights");
    list.getAccessibleContext().setAccessibleName("Paints and heights");
    list.setCellRenderer(
        new PaintRows(fills, details.paints(), new KitLetters(null, details, () -> {}), false));
    var scroll = new JScrollPane(list);
    scroll.setBorder(null);
    scroll.setPreferredSize(new Dimension(StudioTheme.px("dock-navigation-width"), 0));
    return scroll;
  }

  private JButton emptyAction(String id, JButton button) {
    button.setName(id);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> host.run(id));
    Buttons.block(button, host.unavailableReason(id));
    emptyActions.add(button);
    return button;
  }

  private void showState(
      Object state, String title, @Nullable String message, @Nullable JButton action) {
    showState(state, title, message, action, List.of());
  }

  private void showState(
      Object state,
      String title,
      @Nullable String message,
      @Nullable JButton action,
      List<JButton> header) {
    if (state.equals(shown)) return;
    show(state, emptyState(title, message, action), 1, 1, header);
  }

  private static EmptyState emptyState(
      String title, @Nullable String message, @Nullable JButton action) {
    var explanation = message == null ? null : Ui.small(message, "text-secondary");
    var empty = new EmptyState("inspect", Ui.heading(title), explanation, action);
    empty.setName("kitState");
    // The dock's bottom region is short, and the usual margin would cut the action off.
    empty.setBorder(null);
    return empty;
  }

  private void showFindings(List<EngineKits.Finding> findings) {
    if (findings.equals(shown)) return;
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
    show(findings, scroll, first.line(), first.column(), List.of());
  }

  /// A state under the same header the grid has: the file, and its text one step away.
  private void show(Object state, JComponent content, int line, int column, List<JButton> actions) {
    int pad = StudioTheme.px("space-12");
    var header = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
    header.setOpaque(false);
    header.add(Ui.title(shownPath), BorderLayout.WEST);
    var commands =
        new StudioPanel(new FlowLayout(FlowLayout.TRAILING, StudioTheme.px("space-8"), 0));
    commands.setOpaque(false);
    actions.forEach(commands::add);
    if (host.hasText()) commands.add(textButton(() -> host.openAsText(line, column)));
    header.add(commands, BorderLayout.EAST);
    var page = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-8")));
    page.setName("kitPage");
    // It takes the keys of the grid it replaces, and does nothing with them.
    page.setFocusable(true);
    page.getAccessibleContext().setAccessibleName("Kit " + shownPath + " without a grid");
    page.setOpaque(false);
    page.setBorder(Ui.pad(pad, pad, pad, pad));
    page.add(header, BorderLayout.NORTH);
    page.add(content, BorderLayout.CENTER);
    replace(page);
    shown = state;
  }

  private JButton textButton(Runnable open) {
    var button = Buttons.secondary("Open as text");
    button.setName("kitOpenAsText");
    button.addActionListener(event -> open.run());
    return button;
  }

  private void replace(JComponent content) {
    // Keys on what is leaving stay in this pane, so that the grid has them again when it returns.
    boolean keys = holdsKeys();
    removeAll();
    add(content, BorderLayout.CENTER);
    revalidate();
    repaint();
    if (keys) FocusReturn.request(content == editor ? editor.grid() : content);
  }

  private boolean holdsKeys() {
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    return owner != null && SwingUtilities.isDescendingFrom(owner, this);
  }
}
