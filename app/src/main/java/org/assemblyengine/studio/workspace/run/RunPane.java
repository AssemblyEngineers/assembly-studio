package org.assemblyengine.studio.workspace.run;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.HeadlessException;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.AbstractListModel;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.RowMenuPlacement;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandRunFeedback;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.dock.DrawerFocus;
import org.assemblyengine.studio.workspace.dock.FocusMemory;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// Shows the selected command with its reviewed invocation, live events or retained result.
///
/// Everything here is on the event thread. The log reports each change and the pane redraws once
/// for a burst of them, and a one-second-ish timer repaints the elapsed times while a run is going.
public final class RunPane extends ToolWindow {
  private static final String RUNS_CARD = "runs";
  private static final String EMPTY_CARD = "empty";
  private static final String EVENTS_CARD = "events";
  private static final String LOCAL_RESULT_CARD = "localResult";

  /// How often the elapsed time of a running command is redrawn.
  private static final int TICK_MILLIS = 500;

  /// The run list's width, in multiples of the largest spacing token.
  private static final int LIST_WIDTH_UNITS = 8;

  private static final int COMMAND_ROWS = 3;

  /// Keep room for wrapped output before adding the inline command.
  private static final int MIN_INLINE_OUTPUT_ROWS = 3;

  private final RunLog log;
  private final CardLayout cards = new CardLayout();
  private final JPanel content = new StudioPanel(cards);
  private final DefaultListModel<RunLog.Run> runModel = new DefaultListModel<>();
  private final JList<RunLog.Run> runList = new JList<>(runModel);
  private final JTextArea localOutput = CommandConfirmation.text("runLocalOutput", 3, true);
  private final Progress localProgress = Progress.bar("Selected run progress");
  private final CardLayout resultCards = new CardLayout();
  private final JPanel result = new StudioPanel(resultCards);
  private final RunDetail detail = new RunDetail(result);
  private final EventsModel eventsModel = new EventsModel();
  private final JList<RunLog.Line> eventList =
      new JList<>(eventsModel) {
        @Override
        public boolean getScrollableTracksViewportWidth() {
          return true;
        }
      };
  private final JScrollPane eventScroll = new JScrollPane(eventList);
  private final JButton cancel;
  private final JButton clear;
  private final JButton recover = Buttons.quiet("", Buttons.Height.COMPACT);
  // Says what happened to the selected run, so the answer does not depend on reading its output.
  private final JLabel outcome = new JLabel();
  private @Nullable Consumer<LocalCommandRuns.Entry> localResult;
  private @Nullable Function<JobClient.Stop, Registration> showStop;
  // Takes away the outline of the stop last shown from here.
  private Registration shownStop = () -> {};
  // The places the shown run stopped at, over its report.
  private final JPanel stopRows = new StudioPanel(new BorderLayout());
  // Which place the command shows next, since it has no button of its own to say.
  private int nextStop;
  private final FocusMemory memory = new FocusMemory(body(), this::defaultFocus);
  private final Timer ticker;
  private final Runnable unsubscribe;
  private RunLog.@Nullable Run shown;
  private RunLog.@Nullable State shownLocalState;
  private LocalCommandRuns.@Nullable TaskProgress shownProgress;
  private final AtomicBoolean progressQueued = new AtomicBoolean();
  private final Runnable progressChanged = this::queueProgress;
  private LocalCommandRuns.@Nullable Entry progressSource;
  private boolean shownCancellation;
  private boolean shownWaiting;
  private boolean checkingDesign;
  private long checkStartedAt;
  private @Nullable String checkedFile;
  private RunLog.@Nullable Run designCheckRun;
  private boolean dirty;
  private boolean refreshing;
  private boolean closed;
  private @Nullable ActionContext actions;
  private static final String OPEN_RESULT = "run.open-result";
  private static final String COPY_COMMAND = "run.copy-command";
  private static final String SHOW_STOP = StopRows.ACTION;
  private final JButton next = Buttons.secondary("", Buttons.Height.COMPACT);
  private @Nullable String nextAction;
  private Runnable unsubscribeActions = () -> {};

  public RunPane(RunLog log) {
    super("run", "Run", "command");
    this.log = log;
    DrawerFocus.install(this, this::focusList);
    cancel = Buttons.quiet("Stop", Buttons.Height.COMPACT);
    clear = Buttons.quiet("Clear", Buttons.Height.COMPACT);
    cancel.setName("runCancel");
    clear.setName("runClear");
    cancel.getAccessibleContext().setAccessibleName("Stop selected run");
    clear.getAccessibleContext().setAccessibleName("Clear finished runs");
    cancel.setToolTipText("Stop selected run");
    clear.setToolTipText("Clear finished runs");
    cancel.addActionListener(e -> cancelShownRun());
    clear.addActionListener(e -> log.clearFinished());
    recover.setName("runLocalResultAction");
    recover.addActionListener(event -> {
      var entry = shown == null ? null : shown.localEntry();
      if (localResult != null
          && shown == log.selected()
          && entry != null
          && entry.resultActionLabel() != null) {
        localResult.accept(entry);
      }
    });

    var actions = Ui.row(StudioTheme.px("space-6"), recover, cancel, clear);
    var header = new StudioPanel(new BorderLayout());
    header.setOpaque(false);
    // The desk gives this group a place beside its own controls. Inset only vertically so the
    // actions and the drawer controls share the available width.
    int inset = StudioTheme.px("space-8");
    header.setBorder(Ui.pad(inset, 0, inset, 0));
    header.add(actions, BorderLayout.EAST);
    outcome.setName("runOutcome");
    outcome.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(outcome, "text-secondary");
    outcome.setMinimumSize(new Dimension(0, 0));
    outcome.setBorder(Ui.pad(0, inset, 0, inset));
    header.add(outcome, BorderLayout.CENTER);
    body().add(header, BorderLayout.NORTH);
    body().add(content, BorderLayout.CENTER);
    content.setOpaque(false);
    content.add(PaneContent.bar(buildRuns()), RUNS_CARD);
    content.add(buildEmpty(), EMPTY_CARD);

    memory.track(runList, eventList, localOutput, cancel, clear, recover, next);
    memory.track(detail.commandDetails, detail.command);
    ticker = new Timer(TICK_MILLIS, e -> runList.repaint());
    unsubscribe = log.onChange(this::changed);
    refresh();
  }

  private JPanel buildRuns() {
    runList.setName("runList");
    runList.getAccessibleContext().setAccessibleName("Runs, newest first");
    runList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    runList.setCellRenderer(new RunRow());
    runList.setFixedCellHeight(2 * ListRows.height());
    StudioTheme.bg(runList, "surface-panel");
    installRowMenu();
    runList.addListSelectionListener(e -> {
      if (!e.getValueIsAdjusting() && !refreshing) log.select(runList.getSelectedValue());
    });
    var runScroll = new JScrollPane(runList);
    runScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    runScroll.setBorder(Ui.line(0, 0, 0, StudioTheme.px("stroke-hairline")));
    runScroll.setPreferredSize(new Dimension(LIST_WIDTH_UNITS * StudioTheme.px("space-32"), 0));
    StudioTheme.bg(runScroll.getViewport(), "surface-panel");

    eventList.setName("runEvents");
    eventList.getAccessibleContext().setAccessibleName("Events of the selected run");
    eventList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    eventList.setFont(StudioTheme.font("code-small"));
    eventList.setCellRenderer(new EventRow(eventsModel.layouts));
    eventList.addPropertyChangeListener("UI", event -> eventsModel.layouts.invalidate());
    StudioTheme.bg(eventList, "surface-panel");
    eventScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    eventScroll
        .getViewport()
        .addChangeListener(event -> {
          int width = eventScroll.getViewport().getWidth();
          if (width > 0 && width != eventList.getFixedCellWidth())
            eventList.setFixedCellWidth(width);
        });
    eventScroll.setBorder(BorderFactory.createEmptyBorder());
    StudioTheme.bg(eventScroll.getViewport(), "surface-panel");
    int inset = StudioTheme.px("space-8");
    localOutput.getAccessibleContext().setAccessibleName("Output of the selected run");
    localOutput.setBorder(Ui.pad(inset, inset, inset, inset));
    StudioTheme.bg(localOutput, "surface-panel");
    StudioTheme.fg(localOutput, "text-primary");
    var localScroll = new JScrollPane(localOutput);
    localScroll.setBorder(BorderFactory.createEmptyBorder());
    localScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    StudioTheme.bg(localScroll.getViewport(), "surface-panel");
    result.setOpaque(false);
    var report = new StudioPanel(new BorderLayout());
    report.setOpaque(false);
    stopRows.setOpaque(false);
    stopRows.setBorder(Ui.pad(inset / 2, inset, inset / 2, inset));
    stopRows.setVisible(false);
    report.add(stopRows, BorderLayout.NORTH);
    report.add(eventScroll, BorderLayout.CENTER);
    result.add(report, EVENTS_CARD);
    var local = new StudioPanel(new BorderLayout());
    local.setOpaque(false);
    localProgress.setBorder(Ui.pad(inset, inset, 0, inset));
    local.add(localProgress, BorderLayout.NORTH);
    local.add(localScroll, BorderLayout.CENTER);
    result.add(local, LOCAL_RESULT_CARD);

    var history = new StudioPanel(new BorderLayout());
    history.setOpaque(false);
    history.add(runScroll, BorderLayout.CENTER);
    history.add(detail.commandBar, BorderLayout.SOUTH);

    var runs =
        new StudioPanel(new BorderLayout()) {
          @Override
          public void doLayout() {
            // The history and detail columns have the same allotted height after host chrome.
            detail.fit(getHeight());
            super.doLayout();
          }
        };
    runs.setOpaque(false);
    runs.add(history, BorderLayout.WEST);
    runs.add(detail, BorderLayout.CENTER);
    return runs;
  }

  private JPanel buildEmpty() {
    next.setName("runNext");
    next.setVisible(false);
    next.addActionListener(e -> activateEmptyAction());
    var empty =
        new EmptyState(
            "command",
            Ui.heading("No runs to show"),
            Ui.small(
                "Checks, fetches and other commands Studio runs appear here. An Apply or Roll back"
                    + " is listed under History in the Plan pane.",
                "text-secondary"),
            next);
    // One pane inset leaves room for the action in the short bottom dock.
    empty.setBorder(null);
    return PaneContent.fill(empty);
  }

  public void attachActions(ActionContext actions) {
    this.actions = Objects.requireNonNull(actions);
    unsubscribeActions.run();
    unsubscribeActions = actions.onAvailabilityChanged(this::refreshEmptyAction);
    refreshEmptyAction();
  }

  private void refreshEmptyAction() {
    var id = runModel.isEmpty() ? availableEmptyAction() : null;
    if (Objects.equals(id, nextAction)) return;
    // A mouse or Space release must not activate a different action than the one pressed.
    Buttons.cancelPress(next);
    nextAction = id;
    var label = id == null ? "" : Actions.get(id).name();
    next.setText(label);
    next.setToolTipText(id == null ? null : label);
    next.putClientProperty("studio.actionId", id);
    next.setVisible(id != null);
  }

  private @Nullable String availableEmptyAction() {
    if (actions == null || closed) return null;
    var id = suggestedEmptyAction(actions);
    return id != null && actions.unavailableReason(id) == null ? id : null;
  }

  private static @Nullable String suggestedEmptyAction(ActionContext actions) {
    if (actions.demo()) return "file.open-site";
    var commands = actions.toolbarCommands();
    if (commands.contains(CommandFlow.NEW_DESIGN)) return CommandFlow.NEW_DESIGN;
    if (commands.contains(CommandFlow.FETCH)) return CommandFlow.FETCH;
    if (commands.contains(CommandFlow.PLAN)) return CommandFlow.PLAN;
    // Render and Apply are evidence of a current plan. Opening it also works without a server.
    if (commands.contains(CommandFlow.RENDER) || commands.contains(CommandFlow.APPLY))
      return "go.newest-plan";
    return null;
  }

  private void activateEmptyAction() {
    var id = nextAction;
    if (id != null && actions != null && log.runs().isEmpty() && id.equals(availableEmptyAction()))
      MenuBars.dispatch(actions, id);
  }

  /// Binds the commands the run list's menu and the palette run on the selected run.
  public void bind(CommandBindings commands) {
    commands.bind(
        OPEN_RESULT,
        () -> {
          var entry = resultEntry(log.selected());
          if (entry != null && localResult != null) localResult.accept(entry);
        },
        () ->
            resultEntry(log.selected()) == null ? "The selected run has no result to open." : null);
    commands.bind(
        COPY_COMMAND,
        () -> copyCommand(log.selected()),
        () -> commandOf(log.selected()) == null ? "Select a run with a command first." : null);
    commands.bind(
        SHOW_STOP,
        this::showNextStop,
        () -> stopsOf(log.selected()).isEmpty() ? "The selected run has no stop to show." : null);
  }

  private List<JobClient.Stop> stopsOf(RunLog.@Nullable Run run) {
    return showStop == null || run == null ? List.of() : run.stops();
  }

  // Goes round the places of the selected run, one each time the command runs.
  private void showNextStop() {
    flush();
    var stops = stopsOf(log.selected());
    if (stops.isEmpty()) return;
    int index = nextStop % stops.size();
    nextStop = index + 1;
    showPlace(stops.get(index));
  }

  private void showPlace(JobClient.Stop stop) {
    // There are no stops to show before showStop is set.
    shownStop = Objects.requireNonNull(showStop).apply(stop);
  }

  /// Takes away the outline of a stop shown from here, unless another has replaced it.
  public void clearShownStop() {
    shownStop.close();
    shownStop = () -> {};
  }

  /// The local run behind `run` when it offers a result to open, or null.
  private LocalCommandRuns.@Nullable Entry resultEntry(RunLog.@Nullable Run run) {
    var entry = run == null ? null : run.localEntry();
    return localResult != null && entry != null && entry.resultActionLabel() != null ? entry : null;
  }

  private static @Nullable String commandOf(RunLog.@Nullable Run run) {
    return run == null || run.command() == null || run.command().isBlank() ? null : run.command();
  }

  private void copyCommand(RunLog.@Nullable Run run) {
    var command = commandOf(run);
    if (command == null) return;
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(command), null);
      if (actions != null) actions.status("Command copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      if (actions != null) actions.status("The clipboard is unavailable.");
    }
  }

  /// The menu of `run`, or null when the pane has no window to run commands in.
  @Nullable JPopupMenu menuFor(RunLog.@Nullable Run run) {
    if (actions == null || run == null) return null;
    var entry = resultEntry(run);
    // Only a running command can be stopped, and only a recorded command can be copied.
    var groups =
        List.of(
            entry == null ? List.<String>of() : List.of(OPEN_RESULT),
            run.state() == RunLog.State.RUNNING ? List.of("run.cancel") : List.<String>of(),
            commandOf(run) == null ? List.<String>of() : List.of(COPY_COMMAND),
            stopsOf(run).isEmpty() ? List.<String>of() : List.of(SHOW_STOP),
            List.of("run.clear-finished"));
    return ContextMenus.build(
        "Actions for " + run.title(), new RunCommands(actions, entry), runList, groups);
  }

  /// The menu of the selected row, as a right click or Shift+F10 opens it, or null when no row is
  /// selected.
  public @Nullable JPopupMenu menuForSelected() {
    return menuFor(log.selected());
  }

  /// Opens the run's menu under the pointer's `x`, below the run's row so its status stays
  /// readable.
  private void showMenu(int index, int x) {
    if (index < 0 || index >= runModel.size()) return;
    runList.requestFocusInWindow();
    // The commands act on the selected run, as they do from the palette.
    if (runList.getSelectedIndex() != index) runList.setSelectedIndex(index);
    var menu = menuForSelected();
    var row = runList.getCellBounds(index, index);
    if (menu != null && row != null) RowMenuPlacement.show(menu, runList, row, x);
  }

  private void installRowMenu() {
    runList.addMouseListener(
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
            int index = runList.locationToIndex(event.getPoint());
            var bounds = index < 0 ? null : runList.getCellBounds(index, index);
            if (bounds != null && bounds.contains(event.getPoint())) showMenu(index, event.getX());
          }
        });
    ContextMenus.installKeys(
        runList,
        () -> {
          int index = runList.getSelectedIndex();
          return index < 0 ? null : runList.getCellBounds(index, index);
        },
        (x, y) -> showMenu(runList.getSelectedIndex(), x));
  }

  /// The window's commands, with Open run result named as the run's own result button is.
  private final class RunCommands implements ActionContext {
    private final ActionContext actions;
    private final LocalCommandRuns.@Nullable Entry entry;

    RunCommands(ActionContext actions, LocalCommandRuns.@Nullable Entry entry) {
      this.actions = actions;
      this.entry = entry;
    }

    @Override
    public void run(String id) {
      actions.run(id);
    }

    @Override
    public @Nullable String unavailableReason(String id) {
      return actions.unavailableReason(id);
    }

    @Override
    public @Nullable String commandLine(String id) {
      return actions.commandLine(id);
    }

    @Override
    public void status(String text) {
      actions.status(text);
    }

    @Override
    public String actionName(StudioAction action) {
      var result =
          action.id().equals(OPEN_RESULT) && entry != null ? entry.resultActionLabel() : null;
      return result != null ? result : actions.actionName(action);
    }

    @Override
    public SiteActions siteActions() {
      return actions.siteActions();
    }

    @Override
    public boolean demo() {
      return actions.demo();
    }
  }

  public void onLocalResult(Consumer<LocalCommandRuns.Entry> action) {
    localResult = action;
    changed();
  }

  /// @param action shows a stop, and returns what takes that outline away again
  public void onShowStop(Function<JobClient.Stop, Registration> action) {
    showStop = action;
    changed();
  }

  public void refreshLocalRuns(List<LocalCommandRuns.Entry> entries) {
    log.refreshLocalRuns(entries);
  }

  public void showLocalRun(LocalCommandRuns.Entry entry) {
    log.selectLocal(entry);
  }

  public void refreshDesignCheck(boolean checking, @Nullable String file, LanguageServer server) {
    if (checking) {
      if (!checkingDesign) {
        checkStartedAt = log.now();
        designCheckRun = null;
      }
      checkedFile = file == null || file.isBlank() ? null : file;
    } else if (checkingDesign && designCheckRun != null) {
      finishDesignCheck(designCheckRun, server);
    }
    checkingDesign = checking;
  }

  private static void finishDesignCheck(RunLog.Run run, LanguageServer server) {
    var state = server.state();
    boolean stopped =
        state == LanguageServer.State.STOPPED
            || state == LanguageServer.State.UNAVAILABLE
            || state == LanguageServer.State.RELOADING;
    var notice = server.notice();
    boolean completed = !stopped && notice.isEmpty();
    if (completed) {
      appendDesignFindings(run, server.diagnostics());
    } else {
      run.checkLine(
          notice.orElse(
              state == LanguageServer.State.RELOADING
                  ? "The engine restarted before it finished checking the design."
                  : "The engine stopped before it finished checking the design."));
    }
    run.finishDesignCheck(completed);
  }

  private static void appendDesignFindings(
      RunLog.Run run, List<LanguageServer.Diagnostic> diagnostics) {
    // A pending solve is a separate step. Keep the engine's order within each group.
    var findings = new ArrayList<LanguageServer.Diagnostic>();
    var solves = new ArrayList<LanguageServer.Diagnostic>();
    for (var diagnostic : diagnostics) {
      if (SolveStanding.of(diagnostic).needed()) solves.add(diagnostic);
      else findings.add(diagnostic);
    }
    run.checkLine(findings.isEmpty() ? "No findings." : "Design findings:");
    for (var finding : findings) run.checkLine(checkLine(finding));
    if (!solves.isEmpty()) {
      run.checkLine("Needs solve:");
      for (var finding : solves) run.checkLine(checkLine(finding));
    }
  }

  private static String checkLine(LanguageServer.Diagnostic finding) {
    return finding.file()
        + ":"
        + (finding.line() + 1)
        + "  "
        + finding.code()
        + ": "
        + finding.message();
  }

  public void showDesignCheck() {
    if (checkingDesign && designCheckRun == null)
      designCheckRun = log.designCheck(checkStartedAt, checkedFile);
    else if (designCheckRun != null) log.select(designCheckRun);
  }

  /// Moves keyboard focus back to where the person last was in this pane, or else to the runs or
  /// the action that takes their place.
  public void focusList() {
    flush();
    if (runModel.isEmpty() && !next.isVisible()) return;
    FocusReturn.request(memory.target());
  }

  private JComponent defaultFocus() {
    return next.isVisible() ? next : runList;
  }

  /// Redraws now if a change is waiting, for tests that cannot wait for the queued redraw.
  void flush() {
    if (dirty) refresh();
  }

  /// Stops the timer and listening to the log.
  public void close() {
    closed = true;
    ticker.stop();
    followProgress(null);
    unsubscribe.run();
    unsubscribeActions.run();
  }

  private void changed() {
    if (closed || dirty) return;
    dirty = true;
    SwingUtilities.invokeLater(this::flush);
  }

  private void refresh() {
    dirty = false;
    if (closed) return;
    refreshing = true;
    try {
      var runs = log.runs();
      if (!sameRuns(runs)) {
        runModel.clear();
        runs.forEach(runModel::addElement);
      }
      var selected = log.selected();
      if (selected != runList.getSelectedValue()) {
        if (selected == null) runList.clearSelection();
        else runList.setSelectedValue(selected, true);
      }
      cards.show(content, runs.isEmpty() ? EMPTY_CARD : RUNS_CARD);
      refreshEmptyAction();
      showDetail(selected);
      var entry = selected == null ? null : selected.localEntry();
      String action = entry == null ? null : entry.resultActionLabel();
      recover.setVisible(localResult != null && action != null);
      if (action != null) recover.setText(action);
      cancel.setEnabled(log.cancellable());
      clear.setEnabled(log.hasFinished());
      if (log.anyRunning()) ticker.start();
      else ticker.stop();
      runList.repaint();
    } finally {
      refreshing = false;
    }
  }

  private boolean sameRuns(List<RunLog.Run> runs) {
    if (runs.size() != runModel.size()) return false;
    for (int i = 0; i < runs.size(); i++) if (runs.get(i) != runModel.get(i)) return false;
    return true;
  }

  private void cancelShownRun() {
    // The log selection can advance before the queued redraw updates the button's target.
    if (!closed && shown == log.selected() && log.cancellable()) log.cancelSelected();
  }

  private void showDetail(RunLog.@Nullable Run run) {
    showOutcome(run);
    boolean switched = run != shown;
    if (switched) {
      // A held button belongs to the run that was displayed when it was pressed.
      Buttons.cancelPress(cancel);
      Buttons.cancelPress(recover);
      shown = run;
      // The pane shows the command shortened; the run keeps the exact text, which Copy command
      // copies, and the shown text copies a selection back as exact text.
      detail.setCommand(run == null ? "" : run.command());
      showStops(run);
    }
    var local = run == null ? null : run.localEntry();
    followProgress(run != null && run.state() == RunLog.State.RUNNING ? local : null);
    if (run == null) {
      if (switched) localOutput.setText("");
      resultCards.show(result, EVENTS_CARD);
      eventsModel.set(List.of());
      return;
    }
    if (local != null) {
      showLocalOutput(run, switched);
      resultCards.show(result, LOCAL_RESULT_CARD);
      return;
    }
    showEvents(run, switched);
  }

  private void showStops(RunLog.@Nullable Run run) {
    // An outline belongs to the run it was shown from.
    clearShownStop();
    nextStop = 0;
    stopRows.removeAll();
    var stops = stopsOf(run);
    stopRows.setVisible(!stops.isEmpty());
    if (stops.isEmpty()) return;
    var reasons = stops.stream().map(JobReport::placeName).toList();
    stopRows.add(new StopRows(reasons, index -> showPlace(stops.get(index))));
    stopRows.revalidate();
  }

  private void showOutcome(RunLog.@Nullable Run run) {
    var words = run == null ? "" : RunSentence.of(run);
    if (words.equals(outcome.getText())) return;
    outcome.setText(words);
    outcome.setToolTipText(words.isEmpty() ? null : words);
    outcome.getAccessibleContext().setAccessibleName(words.isEmpty() ? null : "Outcome: " + words);
  }

  private void showEvents(RunLog.Run run, boolean switched) {
    if (switched) localOutput.setText("");
    resultCards.show(result, EVENTS_CARD);
    boolean follow = switched ? run.state() == RunLog.State.RUNNING : followingEvents();
    var lines = new ArrayList<RunLog.Line>();
    if (run.dropped() > 0) {
      lines.add(new RunLog.Line(null, run.dropped() + " earlier events are not shown."));
    }
    lines.addAll(run.lines());
    eventsModel.set(lines);
    if (!lines.isEmpty() && (follow || switched)) {
      SwingUtilities.invokeLater(
          () -> eventList.ensureIndexIsVisible(follow ? eventsModel.getSize() - 1 : 0));
    }
  }

  private boolean followingEvents() {
    var bar = eventScroll.getVerticalScrollBar();
    // A reader who scrolled up to read stays where they are; one at the end follows the output.
    return !bar.isVisible()
        || bar.getValue() + bar.getModel().getExtent()
            >= bar.getMaximum() - StudioTheme.px("row-height-compact");
  }

  private void showLocalOutput(RunLog.Run run, boolean switched) {
    // showDetail asks for this output only for a run that follows a local command.
    var entry = Objects.requireNonNull(run.localEntry());
    var state = run.state();
    var progress = state == RunLog.State.RUNNING ? entry.progress() : null;
    boolean cancellation = run.cancelRequested();
    boolean waiting = run.waitingToStart();
    if (!switched
        && shownLocalState == state
        && shownCancellation == cancellation
        && shownWaiting == waiting
        && shownProgress == progress) return;
    shownLocalState = state;
    shownCancellation = cancellation;
    shownWaiting = waiting;
    shownProgress = progress;
    localProgress.setVisible(progress != null);
    localOutput.setText(
        progress == null
            ? localResultText(entry)
            : showLocalProgress(progress, waiting, cancellation));
    localOutput.setCaretPosition(0);
  }

  private String showLocalProgress(
      LocalCommandRuns.TaskProgress progress, boolean waiting, boolean cancellation) {
    localProgress.setCount(
        progress.completed(),
        progress.total() == 0 ? OptionalLong.empty() : OptionalLong.of(progress.total()),
        progress.unit());
    if (cancellation) return "Cancellation requested. Waiting for the command to finish…";
    if (waiting) return "Waiting to start…";
    return progress.title() + (progress.detail().isEmpty() ? "…" : "\n" + progress.detail());
  }

  private static String localResultText(LocalCommandRuns.Entry entry) {
    if (!entry.processTerminationUnconfirmed())
      return entry.terminationWasUnconfirmed()
          ? CommandRunFeedback.LATE_TERMINATION + "\n\n" + entry.resultText()
          : entry.resultText();
    return "The command may still be running. Check and stop it and its child processes before trying again. Its output does not prove what changed in the world.\n\n"
        + entry.resultText();
  }

  private void queueProgress() {
    if (!progressQueued.compareAndSet(false, true)) return;
    SwingUtilities.invokeLater(() -> {
      progressQueued.set(false);
      changed();
    });
  }

  private void followProgress(LocalCommandRuns.@Nullable Entry entry) {
    if (entry == progressSource) return;
    if (progressSource != null) progressSource.unsubscribeProgress(progressChanged);
    progressSource = entry;
    if (entry != null) entry.subscribeProgress(progressChanged);
  }

  /// A short drawer gives its detail area to output or the exact command. Keeping both scroll panes
  /// mounted preserves their positions as the reader switches between them.
  private static final class RunDetail extends StudioPanel {
    private final JToggleButton commandDetails =
        Buttons.quietToggle("Command details", Buttons.Height.COMPACT);
    private final JPanel commandBar = Ui.row(0, commandDetails, Box.createHorizontalGlue());
    private final JTextArea command = new JTextArea();
    private RunCommandText.Shown shownCommand = RunCommandText.shown("");
    private final JScrollPane commandScroll = new JScrollPane(command);
    private final JComponent output;

    RunDetail(JComponent output) {
      super(new BorderLayout());
      this.output = output;
      setOpaque(false);
      int inset = StudioTheme.px("space-8");
      int stroke = StudioTheme.px("stroke-hairline");
      command.setName("runCommand");
      command.getAccessibleContext().setAccessibleName("Command of the selected run");
      command.setEditable(false);
      command.setTransferHandler(new ExactCopy(command, () -> shownCommand));
      command.setLineWrap(true);
      command.setFont(StudioTheme.font("code-small"));
      command.setBorder(Ui.pad(inset / 2, inset, inset / 2, inset));
      StudioTheme.fg(command, "text-secondary");
      StudioTheme.bg(command, "surface-panel");
      commandScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
      commandScroll.setBorder(Ui.line(0, 0, stroke, 0));
      commandScroll.setPreferredSize(
          new Dimension(0, COMMAND_ROWS * StudioTheme.px("row-height-compact")));
      add(commandScroll, BorderLayout.NORTH);
      add(output, BorderLayout.CENTER);

      commandDetails.setName("runCommandDetails");
      commandDetails.setToolTipText("Switch between the exact command and its output");
      commandDetails
          .getAccessibleContext()
          .setAccessibleDescription("Switch between the exact command and its output.");
      commandBar.setBorder(Ui.line(stroke, 0, 0, stroke));
      commandDetails.addActionListener(event -> fit(getHeight()));
      fit(0);
    }

    /// Shows `exact`, the command the run keeps, with its paths shortened for display.
    void setCommand(String exact) {
      resetDetails();
      shownCommand = RunCommandText.shown(exact);
      command.setText(shownCommand.text());
      command.setCaretPosition(0);
      fit(getHeight());
    }

    void fit(int availableHeight) {
      boolean hasCommand = hasCommand();
      int inlineHeight = commandScroll.getPreferredSize().height;
      int outputHeight = MIN_INLINE_OUTPUT_ROWS * StudioTheme.px("row-height-compact");
      boolean inline = hasCommand && availableHeight >= inlineHeight + outputHeight;
      boolean onDemand = hasCommand && !inline;
      if (onDemand && !commandBar.isVisible() && command.isFocusOwner()) {
        commandDetails.setSelected(true);
      }
      boolean commandOnly = onDemand && commandDetails.isSelected();
      commandScroll.setVisible(inline || commandOnly);
      output.setVisible(!commandOnly);
      if (inline && commandDetails.isFocusOwner()) command.requestFocusInWindow();
      if (!onDemand && commandBar.isVisible()) resetDetails();
      commandBar.setVisible(onDemand);
    }

    private boolean hasCommand() {
      return command.getDocument().getLength() > 0;
    }

    private void resetDetails() {
      // A pending keyboard or mouse release belongs to the command that was on screen.
      Buttons.cancelPress(commandDetails);
      commandDetails.setSelected(false);
    }

    @Override
    public Dimension getPreferredSize() {
      // A host that packs to preferred size can make room for the inline presentation.
      var size = output.getPreferredSize();
      int commandHeight = hasCommand() ? commandScroll.getPreferredSize().height : 0;
      return new Dimension(size.width, size.height + commandHeight);
    }

    @Override
    public void doLayout() {
      if (output.isVisible()) super.doLayout();
      else commandScroll.setBounds(0, 0, getWidth(), getHeight());
    }
  }

  /// Copies a selection of the shown command as the exact text it stands for. Without it the system
  /// copy shortcut copied a path as `~/...`, which is not what ran and does not work in another
  /// account or a shell that does not expand `~` inside quotes. The text is read only, so this
  /// handler only exports.
  private static final class ExactCopy extends TransferHandler {
    private final JTextArea text;
    private final Supplier<RunCommandText.Shown> shown;

    ExactCopy(JTextArea text, Supplier<RunCommandText.Shown> shown) {
      this.text = text;
      this.shown = shown;
    }

    @Override
    public int getSourceActions(JComponent component) {
      return COPY;
    }

    @Override
    protected @Nullable Transferable createTransferable(JComponent component) {
      int start = text.getSelectionStart();
      int end = text.getSelectionEnd();
      if (start == end) return null;
      return new StringSelection(shown.get().exact(start, end));
    }
  }

  /// The events of the shown run, replaced as a whole when they change.
  private static final class EventsModel extends AbstractListModel<RunLog.Line> {
    private final RunEventLayout layouts = new RunEventLayout();
    private List<RunLog.Line> lines = List.of();

    void set(List<RunLog.Line> next) {
      if (next.equals(lines)) return;
      var previous = lines;
      lines = List.copyOf(next);
      layouts.updateHistory(previous, lines);
      int before = previous.size();
      int after = lines.size();
      if (before > 0) fireContentsChanged(this, 0, Math.min(before, after) - 1);
      if (after > before) fireIntervalAdded(this, before, after - 1);
      if (after < before) fireIntervalRemoved(this, after, before - 1);
    }

    @Override
    public int getSize() {
      return lines.size();
    }

    @Override
    public RunLog.Line getElementAt(int index) {
      return lines.get(index);
    }
  }

  /// A row of the run list: a state icon, the command's title and the state with its time.
  ///
  /// Painted directly rather than assembled from labels in a panel, so it needs no layout pass:
  /// headless screenshots never validate a renderer's children.
  private static final class RunRow extends JComponent
      implements ListCellRenderer<RunLog.Run>, Accessible {
    private RunLog.@Nullable Run run;
    private boolean selected;
    private boolean focused;

    // A list reports its rows through the renderer's accessible context, and a plain JComponent has
    // none, so the platform's accessibility bridge failed on a row with no role.
    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null) {
        accessibleContext =
            new AccessibleJComponent() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return AccessibleRole.LABEL;
              }

              @Override
              public @Nullable String getAccessibleName() {
                return run == null ? null : run.title() + ", " + RunLog.summary(run);
              }
            };
      }
      return accessibleContext;
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends RunLog.Run> list,
        RunLog.Run value,
        int index,
        boolean isSelected,
        boolean cellHasFocus) {
      run = value;
      selected = isSelected;
      focused = list.hasFocus();
      return this;
    }

    @Override
    protected void paintComponent(Graphics g) {
      // A list configures a row before it paints it.
      var run = Objects.requireNonNull(this.run);
      var g2 = (Graphics2D) g.create();
      try {
        g2.setRenderingHint(
            RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        if (selected) ListRows.paintSelection(g2, getWidth(), getHeight(), focused);
        int inset = StudioTheme.px("space-8");
        boolean reportOnly = run.reportOnly();
        String token = reportOnly ? "text-secondary" : stateColor(run.state());
        String glyph = reportOnly ? "info" : stateIcon(run.state());
        var icon = Icons.get(glyph, StudioTheme.px("icon-md"), token);
        icon.paintIcon(this, g2, inset, (getHeight() - icon.getIconHeight()) / 2);
        int x = inset + icon.getIconWidth() + inset;
        var titleFont = StudioTheme.font("ui-body");
        var statusFont = StudioTheme.font("ui-small");
        int titleHeight = g2.getFontMetrics(titleFont).getHeight();
        int statusHeight = g2.getFontMetrics(statusFont).getHeight();
        int top = (getHeight() - titleHeight - statusHeight) / 2;
        g2.setFont(titleFont);
        g2.setColor(StudioTheme.color("text-primary"));
        g2.drawString(run.title(), x, top + g2.getFontMetrics().getAscent());
        g2.setFont(statusFont);
        g2.setColor(StudioTheme.color(token));
        String status = RunLog.summary(run) + (run.cancelRequested() ? " · stopping" : "");
        g2.drawString(status, x, top + titleHeight + g2.getFontMetrics().getAscent());
      } finally {
        g2.dispose();
      }
    }
  }

  /// Events keep their full text without taking horizontal space away from the narrow workspace.
  private static final class EventRow extends JComponent
      implements ListCellRenderer<RunLog.Line>, Accessible {
    private final RunEventLayout layouts;
    private @Nullable JList<? extends RunLog.Line> list;
    private RunLog.@Nullable Line line;
    private boolean selected;
    private boolean focused;

    EventRow(RunEventLayout layouts) {
      this.layouts = layouts;
    }

    // See RunRow: the role is what the accessibility bridge cannot do without.
    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null) {
        accessibleContext =
            new AccessibleJComponent() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return AccessibleRole.LABEL;
              }

              @Override
              public @Nullable String getAccessibleName() {
                if (line == null) return null;
                return line.name() == null ? line.text() : line.name() + " " + line.text();
              }
            };
      }
      return accessibleContext;
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends RunLog.Line> list,
        RunLog.Line value,
        int index,
        boolean isSelected,
        boolean cellHasFocus) {
      this.list = list;
      line = value;
      selected = isSelected;
      focused = list.hasFocus();
      return this;
    }

    private int width() {
      // A list configures a row before it asks for its size.
      return Math.max(0, Objects.requireNonNull(list).getFixedCellWidth());
    }

    private RunEventLayout.Row rowLayout() {
      // The list supplies the metrics for both sizing and painting, including its screen scale.
      var list = Objects.requireNonNull(this.list);
      var line = Objects.requireNonNull(this.line);
      return layouts.row(line, width(), list.getFontMetrics(list.getFont()));
    }

    @Override
    public Dimension getPreferredSize() {
      return new Dimension(width(), rowLayout().height());
    }

    @Override
    protected void paintComponent(Graphics g) {
      var g2 = (Graphics2D) g.create();
      try {
        g2.setRenderingHint(
            RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        if (selected) ListRows.paintSelection(g2, getWidth(), getHeight(), focused);
        var layout = rowLayout();
        // The row has a layout only once a list has configured it.
        var list = Objects.requireNonNull(this.list);
        var line = Objects.requireNonNull(this.line);
        g2.setFont(list.getFont());
        if (line.name() != null) {
          g2.setColor(StudioTheme.color("accent-text"));
          g2.drawString(line.name(), layout.nameX(), layout.baseline(0));
        }
        // A line that is not an event is shown as the Engine wrote it, in a quieter color.
        g2.setColor(StudioTheme.color(line.name() != null ? "text-primary" : "text-muted"));
        String text = line.text();
        int start = 0;
        for (int index = 0; index < layout.lineCount(); index++) {
          int end = layout.lineEnd(index);
          g2.drawString(text.substring(start, end), layout.textX(), layout.baseline(index));
          start = end;
        }
      } finally {
        g2.dispose();
      }
    }
  }

  private static String stateColor(RunLog.State state) {
    return switch (state) {
      case RUNNING -> "accent-text";
      case FINISHED -> "success-text";
      case NEEDS_SOLVE -> "text-secondary";
      case FAILED -> "danger-text";
      case CANCELLED -> "warning-text";
    };
  }

  private static String stateIcon(RunLog.State state) {
    return switch (state) {
      case RUNNING -> "reload";
      case FINISHED -> "success";
      case NEEDS_SOLVE -> "info";
      case FAILED -> "error";
      case CANCELLED -> "stopped";
    };
  }
}
