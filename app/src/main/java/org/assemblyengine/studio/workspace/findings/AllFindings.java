package org.assemblyengine.studio.workspace.findings;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.HeadlessException;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.forms.ValueField;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic.SourceRange;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.dock.DrawerFocus;
import org.assemblyengine.studio.workspace.dock.FocusMemory;
import org.assemblyengine.studio.workspace.inspector.DesignMessage;
import org.assemblyengine.studio.workspace.inspector.DesignMessagePanel;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/** The source picker changes the list, never what counts as a current diagnostic. */
public final class AllFindings {
  /// Rows the list shows before it scrolls, so a long list leaves room for the selected detail.
  private static final int MAX_ROWS = 6;

  record Row(Finding finding, String source, LocalCommandRuns.@Nullable Entry run) {
    boolean live() {
      return finding.diagnostic() != null;
    }

    String place() {
      var diagnostic = finding.diagnostic();
      return diagnostic != null ? place(diagnostic.displayRange()) : source;
    }

    /// Where the person goes to fix it, or [Route#NONE] when this finding offers no way to.
    Route route() {
      if (live() || finding.sourceLocation() != null) return Route.SOURCE;
      return run != null ? Route.RUN : Route.NONE;
    }

    /// What says this finding may no longer hold, or null when it is from the current design.
    @Nullable String earlierNote() {
      if (live()) return null;
      String kind = source.startsWith("Earlier ") ? source.substring("Earlier ".length()) : null;
      String from = kind == null ? "From a saved result" : "From an earlier " + kind;
      return route() == Route.NONE
          ? from + ". It names no place to open, and the design may have changed since."
          : from
              + ". The design may have changed since, so open it to see whether it still applies.";
    }

    String place(SourceRange range) {
      // The site-relative path distinguishes design files with the same name.
      return liveDiagnostic(finding).file() + ":" + (range.line() + 1);
    }
  }

  /// Where a finding leads. One with no route stays in the list and the count, since it is still
  /// true of the design, and its details say there is no place to open.
  enum Route {
    /// The design file or the place the engine named.
    SOURCE,
    /// The run that reported it.
    RUN,
    NONE
  }

  record Filter(int sources, String words) {
    boolean narrowsSources() {
      return sources != 0;
    }

    boolean hasText() {
      return !words.isEmpty();
    }
  }

  private final DemoSite site;
  private final LocalCommandRuns runs;
  private final Consumer<Finding> open;
  private final Consumer<LocalCommandRuns.Entry> showRun;
  private @Nullable Function<Finding, DesignMessage> present;
  private final JPanel detail = new StudioPanel(new BorderLayout());
  private @Nullable DetailCard detailCard;
  private @Nullable DetailScroll detailScroll;
  private final FocusAdapter revealDetailAction =
      new FocusAdapter() {
        @Override
        public void focusGained(FocusEvent event) {
          if (detailScroll != null && event.getComponent() instanceof AbstractButton button)
            button.scrollRectToVisible(new Rectangle(button.getSize()));
        }
      };
  private final JPanel counts = Ui.row(StudioTheme.px("space-4"));
  private final JComboBox<String> filter =
      new JComboBox<>(new String[] {"Live and saved", "Live", "Saved"});
  // Narrows the rows by message, code, element, path or source. Next and Previous finding walk
  // what it leaves, so a builder fixing one kind of mistake is not sent to the others.
  private static final String OPEN_SELECTED = "finding.open-selected";
  private static final String COPY = "finding.copy";
  private static final String SELECT_FIRST = "Select a finding first.";
  private @Nullable ActionContext actions;
  private final JTextField query = new ValueField("", 14);
  private final JButton reviewFixes = Buttons.secondary("Review fixes", Buttons.Height.COMPACT);
  private final JButton closeFixes = Buttons.quiet("Close fix review", Buttons.Height.COMPACT);
  private final JPanel fixActions = new StudioPanel(new CardLayout());
  private final JList<Row> list =
      new JList<>() {
        @Override
        public boolean getScrollableTracksViewportWidth() {
          return true;
        }
      };
  private final Popover popover;
  private List<Row> rows = List.of();
  private List<String> libraryFiles = List.of();
  private long libraryRevision;
  private Map<String, String> libraryNames = Map.of();
  private @Nullable Filter shownFilter;
  private List<Finding> live = List.of();
  private @Nullable Finding selected;
  private Consumer<@Nullable Finding> selection = f -> {};
  private Consumer<Finding> showInView = f -> {};
  private @Nullable FindingNavigation navigation;

  public void navigation(FindingNavigation navigation) {
    this.navigation = navigation;
  }

  private Consumer<List<Finding>> shown = f -> {};
  private Runnable reviewChanged = () -> {};
  private BooleanSupplier comparingFixes = () -> false;
  private boolean updating;
  private @Nullable JComponent shownAt;
  // Where focus was when the pane was last left, which showing it again goes back to.
  private final FocusMemory memory;
  // The drawer tab the findings live in once a workspace docks them; null keeps the popover.
  private @Nullable JPanel docked;
  private @Nullable Runnable reveal;
  private final JPanel panel;
  private final JPanel body;
  private final JScrollPane scroll;
  // In the drawer, an empty list says why it is empty instead of showing a blank box.
  private final JLabel emptyTitle = new JLabel();
  private final JLabel emptyMessage = new JLabel();
  private @Nullable JComponent docBody;
  private final JComponent heading = Ui.heading("Findings");
  // A recorded site's findings come from its recording and an edit adds none. Were its sources
  // called Live, a typo that produces no finding would read as a clean design. The menu says it, in
  // the order of the sources above, since a line of its own cost the findings under it a row.
  static final String[] RECORDED_SOURCES = {"Recorded", "Recorded design", "Recorded plan"};
  static final String RECORDED =
      "Findings in the sample are recorded. They do not change as you edit.";

  public AllFindings(
      DemoSite site,
      LocalCommandRuns runs,
      Consumer<Finding> open,
      Consumer<LocalCommandRuns.Entry> showRun) {
    this.site = site;
    this.runs = runs;
    this.open = open;
    this.showRun = showRun;
    int gap = StudioTheme.px("space-8"), pad = StudioTheme.px("space-12");
    panel = new StudioPanel(new BorderLayout(gap, gap));
    panel.setOpaque(false);
    panel.setBorder(Ui.pad(pad, pad, pad, pad));
    panel.add(filterBar(gap), BorderLayout.NORTH);
    scroll = createListScroll();
    // The list sits above the detail at the popover's full width, so a row has room for its title
    // and place, and the explanation wraps across the whole popover instead of a narrow column.
    body = new StudioPanel(new BorderLayout(0, gap));
    body.setOpaque(false);
    body.add(scroll, BorderLayout.CENTER);
    detail.setOpaque(false);
    body.add(detail, BorderLayout.SOUTH);
    panel.add(body, BorderLayout.CENTER);
    popover = new Popover("findings-popover-width", "findings-popover-height", panel);
    installFiltering();
    installRowActions();
    memory = new FocusMemory(panel, this::listFocusTarget);
    memory.track(query, list, filter, reviewFixes, closeFixes);
    refresh();
  }

  private JComponent filterBar(int gap) {
    filter.getAccessibleContext().setAccessibleName("Finding sources");
    // Both commands occupy the same slot, so progress never adds a row to the filter bar.
    fixActions.setOpaque(false);
    fixActions.add(reviewFixes, "review");
    fixActions.add(closeFixes, "close");
    fixActions.setVisible(false);
    if (site.isDemo()) {
      filter.setModel(new DefaultComboBoxModel<>(RECORDED_SOURCES));
      filter.setToolTipText(RECORDED);
      filter.getAccessibleContext().setAccessibleDescription(RECORDED);
    }
    return new WrapRow(gap, heading, query, filter, fixActions, counts);
  }

  void reviewActions(Consumer<String> run, Runnable changed, BooleanSupplier comparing) {
    reviewChanged = changed;
    comparingFixes = comparing;
    configureReviewAction(reviewFixes, FindingFixPresenter.REVIEW, run);
    configureReviewAction(closeFixes, FindingFixPresenter.CLOSE, run);
    fixActions.setVisible(!site.isDemo());
  }

  private static void configureReviewAction(JButton button, String id, Consumer<String> run) {
    button.setActionCommand(id);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(e -> run.accept(id));
  }

  void reviewControls(@Nullable String unavailable, boolean deciding) {
    Buttons.block(reviewFixes, unavailable);
    if (unavailable == null) {
      var description = "Review fixes for the filtered live findings.";
      reviewFixes.setToolTipText(description);
      reviewFixes.getAccessibleContext().setAccessibleDescription(description);
    }
    boolean returnFocus = !deciding && closeFixes.isFocusOwner();
    ((CardLayout) fixActions.getLayout()).show(fixActions, deciding ? "close" : "review");
    if (returnFocus) focusList();
  }

  private JScrollPane createListScroll() {
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setVisibleRowCount(5);
    ListRows.install(
        list,
        row -> {
          var f = row.finding();
          String headline = FindingCopy.headline(f);
          String title =
              FindingCopy.unlistedBlock(f.diagnostic()) ? headline : FindingCopy.title(f);
          String place = place(row);
          return new ListRows.Cell(
              headline,
              place,
              Icons.get(
                  SeverityStyle.iconName(f), StudioTheme.px("icon-sm"), SeverityStyle.textToken(f)),
              false,
              title + " · " + place,
              null,
              true,
              true);
        });
    list.getAccessibleContext().setAccessibleName("All findings");
    var scroll = new JScrollPane(list);
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    return scroll;
  }

  private void installFiltering() {
    filter.addActionListener(e -> filterRows());
    query.setName("findingsQuery");
    query.getAccessibleContext().setAccessibleName("Filter findings");
    query.putClientProperty("JTextField.placeholderText", "Filter");
    query.putClientProperty("JTextField.showClearButton", true);
    query.setMaximumSize(query.getPreferredSize());
    query
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                filterRows();
              }

              public void removeUpdate(DocumentEvent e) {
                filterRows();
              }

              public void changedUpdate(DocumentEvent e) {
                filterRows();
              }
            });
  }

  /// Lets the list's row menu check and run the window's commands.
  public void attachActions(ActionContext window) {
    actions = window;
  }

  /// Binds the commands the row menu and the palette run on the selected finding.
  public void bind(CommandBindings commands) {
    commands.bind(
        OPEN_SELECTED,
        () -> activate(list.getSelectedValue()),
        () -> {
          var row = list.getSelectedValue();
          if (row == null) return SELECT_FIRST;
          return row.route() == Route.NONE ? "This finding has no source or run to open." : null;
        });
    commands.bind(
        COPY,
        () -> copy(list.getSelectedValue()),
        () -> list.getSelectedValue() == null ? SELECT_FIRST : null);
  }

  /// The menu of `row`, or null when the list has no window to run commands in.
  @Nullable JPopupMenu menuFor(@Nullable Row row) {
    if (actions == null || row == null) return null;
    var finding = row.finding();
    var diagnostic = finding.diagnostic();
    boolean fixable = diagnostic != null && !site.isDemo() && !diagnostic.fixTitle().isBlank();
    var groups =
        List.of(
            List.of(OPEN_SELECTED, "scene.show-finding"),
            fixable ? List.of(FindingFixPresenter.REVIEW) : List.<String>of(),
            List.of(COPY),
            List.of("help.findings"));
    return ContextMenus.build(
        "Actions for " + FindingCopy.headline(finding),
        new RowCommands(actions, row),
        list,
        groups);
  }

  /// The menu of the selected row, as a right click or Shift+F10 opens it, or null when no row is
  /// selected.
  public @Nullable JPopupMenu menuForSelected() {
    return menuFor(list.getSelectedValue());
  }

  private void showMenu(int index, int x, int y) {
    if (index < 0) return;
    list.requestFocusInWindow();
    // The menu's commands act on the selected finding, as they do from the palette.
    if (list.getSelectedIndex() != index) list.setSelectedIndex(index);
    var menu = menuForSelected();
    if (menu != null) menu.show(list, x, y);
  }

  private void copy(@Nullable Row row) {
    if (row == null) return;
    var finding = row.finding();
    var text =
        finding.code()
            + ": "
            + FindingCopy.plain(FindingCopy.title(finding))
            + " ("
            + place(row)
            + ")";
    try {
      Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
      if (actions != null) actions.status("Finding copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      if (actions != null) actions.status("The clipboard is unavailable.");
    }
  }

  /// The window's commands, named for the row: Open finding says where it goes.
  private final class RowCommands implements ActionContext {
    private final ActionContext window;
    private final Row row;

    RowCommands(ActionContext window, Row row) {
      this.window = window;
      this.row = row;
    }

    @Override
    public void run(String id) {
      window.run(id);
    }

    @Override
    public @Nullable String unavailableReason(String id) {
      return window.unavailableReason(id);
    }

    @Override
    public @Nullable String commandLine(String id) {
      return window.commandLine(id);
    }

    @Override
    public void status(String text) {
      window.status(text);
    }

    @Override
    public String actionName(StudioAction action) {
      if (!action.id().equals(OPEN_SELECTED)) return window.actionName(action);
      return switch (row.route()) {
        case RUN -> "Open run";
        case SOURCE -> row.live() ? action.name() : "Go to source";
        case NONE -> action.name();
      };
    }

    @Override
    public SiteActions siteActions() {
      return window.siteActions();
    }

    @Override
    public boolean demo() {
      return window.demo();
    }
  }

  private void installRowActions() {
    list.addListSelectionListener(e -> {
      if (!updating && !e.getValueIsAdjusting()) {
        var row = list.getSelectedValue();
        if (row != null) choose(row.finding());
        else if (selected != null) {
          selected = null;
          reportCleared();
        }
        renderDetail(row);
        reviewChanged.run();
      }
    });
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            menuAt(event);
          }

          @Override
          public void mouseReleased(MouseEvent event) {
            menuAt(event);
          }

          private void menuAt(MouseEvent event) {
            if (!event.isPopupTrigger()) return;
            int index = list.locationToIndex(event.getPoint());
            var bounds = index < 0 ? null : list.getCellBounds(index, index);
            if (bounds != null && bounds.contains(event.getPoint()))
              showMenu(index, event.getX(), event.getY());
          }
        });
    ContextMenus.installKeys(
        list,
        () -> {
          int index = list.getSelectedIndex();
          return index < 0 ? null : list.getCellBounds(index, index);
        },
        (x, y) -> showMenu(list.getSelectedIndex(), x, y));
    list.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "open-finding");
    list.getActionMap()
        .put(
            "open-finding",
            new AbstractAction() {
              public void actionPerformed(ActionEvent e) {
                activate(list.getSelectedValue());
              }
            });
  }

  /// Moves the findings out of the popover into a drawer tab, which `reveal` opens and focuses. The
  /// drawer is wide and short, so the selected finding's detail sits beside the list, not under it.
  public JComponent pane(Runnable reveal) {
    if (docked != null) return docked;
    this.reveal = reveal;
    popover.dismiss();
    docked = new StudioPanel(new BorderLayout());
    DrawerFocus.install(docked, () -> FocusReturn.request(memory.target()));
    StudioTheme.bg(docked, "surface-panel");
    // The drawer tab already says Findings, so the heading leaves the pane: a hidden one would
    // still be a second title in the tree a screen reader walks.
    if (heading.getParent() != null) heading.getParent().remove(heading);
    int pad = StudioTheme.px("space-8");
    panel.setBorder(Ui.pad(pad, StudioTheme.px("space-12"), pad, StudioTheme.px("space-12")));
    // Leave room for a second line of detail actions in a short drawer.
    ((BorderLayout) panel.getLayout()).setVgap(StudioTheme.px("space-4"));
    body.removeAll();
    body.setLayout(new GridLayout(1, 2, StudioTheme.px("space-12"), 0));
    body.add(scroll);
    detailScroll = new DetailScroll();
    body.add(detailScroll);
    list.setVisibleRowCount(3);
    // The drawer can be as short as three rows, so the empty note is a compact pair of lines at
    // the top rather than the upper-third empty state a tall pane uses.
    emptyTitle.setFont(StudioTheme.font("ui-title"));
    StudioTheme.fg(emptyTitle, "text-primary");
    emptyMessage.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(emptyMessage, "text-secondary");
    var empty = new StudioPanel();
    empty.setOpaque(false);
    empty.setLayout(new BoxLayout(empty, BoxLayout.Y_AXIS));
    empty.setBorder(Ui.pad(StudioTheme.px("space-4"), 0, 0, 0));
    empty.add(emptyTitle);
    empty.add(Box.createVerticalStrut(StudioTheme.px("space-2")));
    empty.add(emptyMessage);
    empty.setName("findingsEmpty");
    var cards = new StudioPanel(new CardLayout());
    cards.setOpaque(false);
    var parent = body.getParent();
    if (parent != null) {
      var constraints = ((BorderLayout) parent.getLayout()).getConstraints(body);
      parent.remove(body);
      cards.add(body, "rows");
      cards.add(empty, "empty");
      parent.add(cards, constraints);
    }
    docBody = cards;
    docked.add(panel, BorderLayout.CENTER);
    docked.setName("findingsPane");
    return docked;
  }

  boolean docked() {
    return docked != null;
  }

  public void present(Function<Finding, DesignMessage> presenter) {
    this.present = presenter;
  }

  private void activate(@Nullable Row row) {
    if (row == null || row.route() == Route.NONE) return;
    popover.dismiss();
    switch (row.route()) {
      case SOURCE -> open.accept(row.finding());
      // Only a row with a run takes this route.
      case RUN -> showRun.accept(Objects.requireNonNull(row.run()));
      case NONE -> {}
    }
  }

  public void refresh() {
    var all = new ArrayList<Row>();
    live = Findings.of(site, Findings.Source.LIVE);
    refreshLibraryNames();
    for (var f : live) all.add(new Row(f, "Live", null));
    if (site.isDemo()) {
      for (var f : Findings.of(site, Findings.Source.PLAN)) all.add(new Row(f, "Saved plan", null));
      for (var f : Findings.of(site, Findings.Source.CHECK))
        all.add(new Row(f, "Earlier check", null));
    }
    for (var operation :
        List.of("planGeneration", "checkEvidence", "renderAll", "renderGeneration"))
      for (var entry : runs.history(site.root(), operation)) {
        addReport(all, entry, entry.report());
        var batch = entry.batchReport();
        if (batch != null) for (var child : batch.children()) addReport(all, entry, child.report());
      }
    rows = List.copyOf(all);
    filterRows();
    shown.accept(rows.stream().map(Row::finding).toList());
  }

  /// A finding still navigates by the Engine's exact path. Read the lock off the EDT, once for the
  /// current set of library findings, and discard replies from a superseded check.
  private void refreshLibraryNames() {
    if (site.world().isEmpty()) return;
    var files =
        live.stream()
            .map(f -> liveDiagnostic(f).file())
            .filter(file -> DesignFiles.inLibraryStore(Path.of(file)))
            .distinct()
            .toList();
    long revision = site.lsp().designSourceRevision();
    if (files.equals(libraryFiles) && (files.isEmpty() || libraryRevision == revision)) return;
    libraryFiles = files;
    libraryRevision = revision;
    libraryNames = Map.of();
    if (files.isEmpty()) return;
    Thread.startVirtualThread(() -> {
      var names = new HashMap<String, String>();
      for (var file : files) names.put(file, LibraryStore.shownPath(site.root(), Path.of(file)));
      SwingUtilities.invokeLater(() -> {
        if (libraryFiles != files) return;
        libraryNames = names;
        filterRows();
      });
    });
  }

  private void addReport(
      List<Row> target, LocalCommandRuns.Entry run, @Nullable CommandReport report) {
    if (report == null || report.observation() == null) return;
    var source =
        switch (report.observation()) {
          case CommandReport.Plan p -> "Earlier plan";
          case CommandReport.Check c -> "Earlier check";
          case CommandReport.Render r -> "Earlier render";
          default -> "";
        };
    List<EngineFinding> values =
        switch (report.observation()) {
          case CommandReport.Render r -> r.findings();
          case CommandReport.Check c when c.result() instanceof CheckEvents.NotChecked n ->
              n.findings();
          case CommandReport.Plan p when p.result() instanceof PlanEvents.Finished f ->
              f.problems();
          case CommandReport.Plan p when p.result() instanceof PlanEvents.Refused r -> r.findings();
          default -> List.of();
        };
    for (var f : Findings.fromEngine(values)) target.add(new Row(f, source, run));
  }

  /// The findings the list holds, before its filter, as [#onShown] last reported them.
  public List<Finding> listed() {
    return rows.stream().map(Row::finding).toList();
  }

  public void onShown(Consumer<List<Finding>> callback) {
    shown = callback;
    callback.accept(rows.stream().map(Row::finding).toList());
  }

  /// @param callback takes the finding selected, or null when the selection is cleared
  public void onFindingSelected(Consumer<@Nullable Finding> callback) {
    selection = callback;
  }

  public void onShowInView(Consumer<Finding> callback) {
    showInView = callback;
  }

  private void filterRows() {
    var scope = filter();
    var visible =
        rows.stream()
            .filter(r -> !scope.narrowsSources() || r.live() == (scope.sources() == 1))
            .filter(r -> !scope.hasText() || matches(r, scope.words()))
            .toList();
    showRows(scope, visible);
    showCounts(visible);
    renderDetail(list.getSelectedValue());
    showEmptyState(scope);
    reviewChanged.run();
  }

  private void showRows(Filter scope, List<Row> visible) {
    var before = selected;
    // A new filter starts a fresh walk. Loading the first unfiltered results may introduce a
    // detail, but changing the filter must leave the first match for Next finding to select.
    boolean sameFilter = scope.equals(shownFilter);
    boolean firstResults =
        (shownFilter == null || sameFilter)
            && !scope.narrowsSources()
            && !scope.hasText()
            && list.getModel().getSize() == 0;
    int index = sameFilter ? visible.indexOf(list.getSelectedValue()) : -1;
    updating = true;
    try {
      list.setListData(visible.toArray(Row[]::new));
      if (docked == null) list.setVisibleRowCount(Math.clamp(visible.size(), 1, MAX_ROWS));
      if (index >= 0) list.setSelectedIndex(index);
      else if (firstResults && !visible.isEmpty()) list.setSelectedIndex(0);
      var row = list.getSelectedValue();
      selected = row == null ? null : row.finding();
      shownFilter = scope;
    } finally {
      updating = false;
    }
    // A new filter clears the selection. A refresh that loses the row says so through onShown.
    if (!sameFilter && before != null && selected == null) reportCleared();
  }

  private void showCounts(List<Row> visible) {
    var totals = Findings.counts(visible.stream().map(Row::finding).toList());
    counts.removeAll();
    totals.forEach((severity, n) -> {
      if (n > 0) {
        if (counts.getComponentCount() > 0)
          counts.add(Box.createHorizontalStrut(StudioTheme.px("space-4")));
        counts.add(
            new Chip(
                FindingCount.words(n, severity),
                switch (severity) {
                  case Findings.ERROR -> Chip.Kind.ERROR;
                  case Findings.WARNING -> Chip.Kind.WARN;
                  default -> Chip.Kind.PLAIN;
                }));
      }
    });
  }

  private void showEmptyState(Filter scope) {
    if (docBody == null) return;
    var cards = (CardLayout) docBody.getLayout();
    if (list.getModel().getSize() > 0) {
      cards.show(docBody, "rows");
      return;
    }
    if (rows.isEmpty()) {
      var pending = whyNotChecked(site.lsp());
      emptyTitle.setText(pending.isEmpty() ? "No findings" : "No findings to show");
      emptyMessage.setText(pending.orElse("The engine has nothing to report for this site."));
    } else {
      emptyTitle.setText("No findings match");
      emptyMessage.setText(filterHint(scope));
    }
    // Applying the last matching fix can hide the list while it still owns keyboard focus.
    boolean listHadFocus = list.isFocusOwner();
    cards.show(docBody, "empty");
    if (listHadFocus) focusList();
  }

  /// Why the engine has not checked the design as it is now, or empty when it has. An empty list is
  /// a clean result only then.
  private static Optional<String> whyNotChecked(LanguageServer engine) {
    var stop = engine.checkStop();
    if (stop.isPresent()) return stop.map(LanguageServer.CheckStop::sentence);
    return switch (engine.state()) {
      case STOPPED, UNAVAILABLE ->
          Optional.of("The engine is not running, so Studio can’t check the design.");
      case RELOADING ->
          Optional.of(
              "The engine is starting. Findings appear here when it has checked the design.");
      case READY, PAUSED ->
          engine.checkingDesign()
              ? Optional.of(
                  "The engine is still checking the design. Findings appear here when it finishes.")
              : Optional.empty();
    };
  }

  /// The diagnostic of a live finding, for the paths that only live rows and findings reach.
  private static LanguageServer.Diagnostic liveDiagnostic(Finding finding) {
    return Objects.requireNonNull(finding.diagnostic());
  }

  private static String filterHint(Filter scope) {
    // With findings present, at least one filter must be active for the list to be empty.
    if (!scope.narrowsSources()) return "Clear the filter.";
    return scope.hasText()
        ? "Clear the filter or show live and saved findings."
        : "Show live and saved findings.";
  }

  private boolean matches(Row row, String words) {
    var f = row.finding();
    var text =
        String.join(
                "\n",
                FindingCopy.headline(f),
                FindingCopy.title(f),
                place(row),
                row.source(),
                f.code() == null ? "" : f.code(),
                f.name(),
                f.message() == null ? "" : f.message())
            .toLowerCase(Locale.ROOT);
    return text.contains(words);
  }

  private String place(Row row) {
    if (!row.live()) return row.place();
    var file = liveDiagnostic(row.finding()).file();
    var range = sourceRange(row.finding());
    var name = libraryNames.get(file);
    return name == null ? row.place(range) : name + ":" + (range.line() + 1);
  }

  private SourceRange sourceRange(Finding finding) {
    var diagnostic = liveDiagnostic(finding);
    if (diagnostic.repairLocation() == null) return diagnostic.primaryRange();
    return site.lsp()
        .buffer(Path.of(diagnostic.file()))
        .map(diagnostic::displayRange)
        .orElseGet(diagnostic::displayRange);
  }

  /// The live findings the filter leaves, in file and range order, which Next and Previous walk.
  List<Finding> navigable() {
    var model = list.getModel();
    var out = new ArrayList<Finding>();
    for (int i = 0; i < model.getSize(); i++)
      if (model.getElementAt(i).live()) out.add(model.getElementAt(i).finding());
    out.sort(
        Comparator.comparing((Finding f) -> liveDiagnostic(f).file())
            .thenComparing(
                this::sourceRange,
                Comparator.comparingInt(SourceRange::line).thenComparingInt(SourceRange::start)));
    return out;
  }

  @Nullable Finding selectedLiveFinding() {
    var row = list.getSelectedValue();
    return row != null && row.live() ? row.finding() : null;
  }

  /// What the filter is, for the empty-state message, or empty with no filter.
  public String filterText() {
    return query.getText().strip();
  }

  Filter filter() {
    return new Filter(filter.getSelectedIndex(), filterText().toLowerCase(Locale.ROOT));
  }

  void clearFilter() {
    query.setText("");
    filter.setSelectedIndex(0);
  }

  private void renderDetail(@Nullable Row row) {
    if (row != null) {
      var content = detailContent(row);
      if (detailCard == null || !detailCard.update(content)) replaceDetail(new DetailCard(content));
    } else if (detailCard != null) {
      replaceDetail(null);
    }
    refit();
  }

  private void replaceDetail(@Nullable DetailCard next) {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (focus != null && SwingUtilities.isDescendingFrom(focus, detail)) focusList();
    detailCard = next;
    detail.removeAll();
    if (next != null) detail.add(next.column, BorderLayout.NORTH);
    if (detailScroll != null) detailScroll.getViewport().setViewPosition(new Point());
    detail.revalidate();
    detail.repaint();
  }

  private DetailContent detailContent(Row row) {
    var f = row.finding();
    var message = present == null || !row.live() ? defaultMessage(row) : present.apply(f);
    if (message.secondary() != null && (message.action() == null || !f.cells().isEmpty()))
      message =
          new DesignMessage(message.kind(), message.text(), message.details(), message.action());
    return new DetailContent(row, message);
  }

  private record DetailContent(Row row, DesignMessage message) {
    boolean samePresentation(DetailContent next) {
      return row.equals(next.row)
          && message.kind() == next.message.kind()
          && message.text().equals(next.message.text())
          && message.details().equals(next.message.details())
          && sameAction(message.action(), next.message.action())
          && sameAction(message.secondary(), next.message.secondary());
    }

    private static boolean sameAction(
        DesignMessage.@Nullable Action current, DesignMessage.@Nullable Action next) {
      if (current == null || next == null) return current == next;
      return current.id().equals(next.id())
          && current.label().equals(next.label())
          && Objects.equals(current.description(), next.description())
          && Objects.equals(current.unavailable(), next.unavailable());
    }
  }

  private final class DetailCard {
    private final JPanel column;
    private final DesignMessagePanel panel;
    private DetailContent content;

    DetailCard(DetailContent content) {
      this.content = content;
      var message = content.message();
      panel =
          new DesignMessagePanel(
              new DesignMessage(
                  message.kind(),
                  message.text(),
                  message.details(),
                  bind(DesignMessage::action),
                  bind(DesignMessage::secondary)));
      panel.addActionFocusListener(revealDetailAction);
      panel.addActionFocusListener(memory.listener());
      var finding = content.row().finding();
      if (!FindingCopy.unlistedBlock(finding.diagnostic())
          && !message.text().contains(finding.message())) panel.toggleDetails();
      column = Ui.column(StudioTheme.px("space-6"), panel);
      var diagnostic = finding.diagnostic();
      var jumps = navigation;
      if (jumps != null && diagnostic != null) {
        if (!diagnostic.primaryLabel().isBlank())
          column.add(Prose.small(diagnostic.primaryLabel(), "text-secondary"));
        for (var link : diagnostic.related()) {
          if (!link.confirmed()) {
            column.add(Prose.small(link.label(), "text-secondary"));
            continue;
          }
          addAction(
              "finding.go-to-source",
              link.label(),
              () -> {
                popover.dismiss();
                jumps.related(diagnostic, link);
              });
        }
      }
      var earlier = content.row().earlierNote();
      if (earlier != null) {
        var note = Prose.small(earlier, "text-secondary");
        note.setName("findingEarlierNote");
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        column.add(note);
      }
      var unlisted = finding.cells().unlisted();
      if (!unlisted.isEmpty()) {
        var note = Prose.small(unlisted, "text-secondary");
        note.setName("findingUnlistedNote");
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        column.add(note);
      }
      if (!finding.cells().isEmpty())
        addAction("scene.show-finding", "Show in view", this::showCells);
      if (content.row().run() != null && message.action() == null)
        addAction("view.runs", "Open run", this::openRun);
    }

    boolean update(DetailContent next) {
      if (!content.samePresentation(next)) return false;
      // Equivalent controls can stay focused, but a fresh presenter can bind a different target.
      content = next;
      return true;
    }

    private DesignMessage.@Nullable Action bind(
        Function<DesignMessage, DesignMessage.@Nullable Action> action) {
      var shown = action.apply(content.message());
      if (shown == null) return null;
      return new DesignMessage.Action(
          shown.id(),
          shown.label(),
          () -> {
            if (detailCard != this) return;
            // An update keeps an action wherever the card was built with one.
            var current = Objects.requireNonNull(action.apply(content.message()));
            popover.dismiss();
            current.invoke();
          },
          shown.description(),
          shown.unavailable());
    }

    private void addAction(String id, String label, Runnable run) {
      var button = Buttons.quiet(label, Buttons.Height.COMPACT);
      button.setActionCommand(id);
      button.setAlignmentX(Component.LEFT_ALIGNMENT);
      button.addFocusListener(revealDetailAction);
      button.addFocusListener(memory.listener());
      button.addActionListener(e -> {
        if (detailCard == this) run.run();
      });
      column.add(button);
    }

    private void showCells() {
      var finding = content.row().finding();
      selected = finding;
      popover.dismiss();
      showInView.accept(finding);
    }

    private void openRun() {
      // The button is only added for a row with a run.
      var run = Objects.requireNonNull(content.row().run());
      popover.dismiss();
      showRun.accept(run);
    }

    void fitWidth(int width) {
      if (panel.fitScrollWidth(width)) column.invalidate();
    }
  }

  private final class DetailScroll extends JScrollPane {
    private int columnWidth;

    DetailScroll() {
      super(
          detail,
          ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
          ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
      setBorder(null);
      setOpaque(false);
      getViewport().setOpaque(false);
      getAccessibleContext().setAccessibleName("Finding details");
    }

    @Override
    public void doLayout() {
      var insets = getInsets();
      // Reserve room for the scrollbar so toggling Details does not change the wrapping width.
      columnWidth =
          Math.max(
              1,
              getWidth()
                  - insets.left
                  - insets.right
                  - getVerticalScrollBar().getPreferredSize().width);
      if (detailCard != null) detailCard.fitWidth(columnWidth);
      super.doLayout();
    }

    @Override
    protected JViewport createViewport() {
      return new JViewport() {
        @Override
        public void doLayout() {
          var extent = getExtentSize();
          int height = Math.max(extent.height, detail.getPreferredSize().height);
          int y = Math.clamp(getViewPosition().y, 0, height - extent.height);
          setViewSize(new Dimension(Math.max(0, Math.min(extent.width, columnWidth)), height));
          setViewPosition(new Point(0, y));
        }
      };
    }
  }

  /// Wrapped text only knows its height once it has a width, so the first fit measures the detail
  /// too tall. A second fit after layout, and one whenever the detail changes, sizes the popover to
  /// what it shows.
  private void refit() {
    if (shownAt != null && popover.isOpen())
      // Once shown somewhere, the anchor is only ever replaced.
      SwingUtilities.invokeLater(() -> popover.refit(Objects.requireNonNull(shownAt)));
  }

  private DesignMessage defaultMessage(Row row) {
    var finding = row.finding();
    var action =
        row.live()
            ? new DesignMessage.Action(
                "finding.open-line", "Open finding", () -> open.accept(finding))
            : finding.sourceLocation() != null
                ? new DesignMessage.Action(
                    DesignMessages.GO_TO_SOURCE, "Go to source", () -> open.accept(finding))
                : null;
    var kind = finding.isError() ? DesignMessage.Kind.FINDING : DesignMessage.Kind.WARNING;
    return new DesignMessage(
        kind, FindingCopy.title(finding), FindingCopy.details(finding), action);
  }

  public boolean select(Finding finding) {
    for (var r : rows)
      if (r.finding().equals(finding)) {
        boolean alreadySelected = Objects.equals(list.getSelectedValue(), r);
        list.setSelectedValue(r, true);
        if (alreadySelected || list.isSelectionEmpty()) choose(finding);
        return true;
      }
    return false;
  }

  private void reportCleared() {
    if (!comparingFixes.getAsBoolean()) selection.accept(null);
  }

  private void choose(Finding finding) {
    selected = finding;
    // The comparison moves between proposed edits while the working preview keeps its subject.
    if (!comparingFixes.getAsBoolean()) selection.accept(finding);
  }

  public @Nullable Finding selectedFinding() {
    return selected;
  }

  List<Finding> live() {
    return live;
  }

  /// The words on the severity chips above the list, for tests.
  List<String> countChips() {
    return Arrays.stream(counts.getComponents())
        .filter(JLabel.class::isInstance)
        .map(chip -> ((JLabel) chip).getText())
        .toList();
  }

  public boolean canNavigateFinding() {
    return !navigable().isEmpty();
  }

  void navigate(int direction, @Nullable Finding current) {
    var next = step(direction, current);
    if (next != null) open.accept(next);
  }

  @Nullable Finding step(int direction, @Nullable Finding current) {
    var walk = navigable();
    if (walk.isEmpty()) return null;
    int i = walk.indexOf(current);
    var f =
        walk.get(
            i < 0
                ? (direction > 0 ? 0 : walk.size() - 1)
                : Math.floorMod(i + direction, walk.size()));
    select(f);
    return f;
  }

  void focusList() {
    FocusReturn.request(listFocusTarget());
  }

  /// Where focus goes on coming back to the drawer tab: where it was, or else the list.
  JComponent returnTarget() {
    return memory.target();
  }

  JComponent listFocusTarget() {
    return list.getModel().getSize() == 0 ? query : list;
  }

  static boolean dismissIfOpen(boolean open, Runnable dismiss) {
    if (!open) return false;
    dismiss.run();
    return true;
  }

  public void show(JComponent status) {
    if (docked != null) {
      refresh();
      // Set together with the pane.
      Objects.requireNonNull(reveal).run();
      SwingUtilities.invokeLater(() -> memory.target().requestFocusInWindow());
      return;
    }
    if (dismissIfOpen(popover.isOpen(), popover::dismiss)) return;
    refresh();
    if (!status.isShowing()) return;
    var anchor = findAnchor(status);
    shownAt = anchor == null ? status : anchor;
    popover.showAt(shownAt, listFocusTarget());
    refit();
  }

  private static @Nullable JComponent findAnchor(JComponent component) {
    if ("findingCounts".equals(component.getName()) && component.isShowing()) return component;
    for (var child : component.getComponents())
      if (child instanceof JComponent c) {
        var match = findAnchor(c);
        if (match != null) return match;
      }
    return null;
  }

  public void showEarlier(LocalCommandRuns.Entry entry, JComponent anchor) {
    filter.setSelectedIndex(0);
    show(anchor);
    for (var row : rows)
      if (row.run() == entry) {
        list.setSelectedValue(row, true);
        return;
      }
  }

  /// What holds the findings: the drawer tab once docked, otherwise the popover.
  JComponent surface() {
    return docked != null ? docked : popover;
  }

  public void close() {
    libraryFiles = List.of();
    popover.dismiss();
  }
}
