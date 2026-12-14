package org.assemblyengine.studio.workspace;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Owns previewed local commands without taking ownership of editor buffers.
///
/// Every command runs with the workspace's engine (see [WorkspaceEngine]). The form names it in one
/// line, and while there is none it says so, keeps its run button off and offers the chooser.
abstract class LocalCommandPanel extends DialogScaffold {
  interface Run {
    CommandReport run(Invocation invocation);

    void cancel();
  }

  record PreparationProblem(String message, String detail) {}

  private final Path site;
  private final Supplier<? extends Run> runs;
  private final Runnable closeDialog;
  private final java.util.List<JComponent> inputs = new java.util.ArrayList<>();
  private final int deadlineMillis;
  private final FormLayout.Form commands = FormLayout.form();
  private final java.util.ArrayList<CommandBlock> commandBlocks = new java.util.ArrayList<>();
  private final Prose startReason = Prose.small("", "text-secondary");
  private final JPanel inputDetails = StartProblems.detailSlot();
  private final Prose summary;
  private final JButton resultAction = Buttons.secondary("");
  private final JPanel resultActions = new StudioPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
  private java.util.function.Consumer<LocalCommandRuns.Entry> resultCallback;
  private final Disclosure historyDisclosure;
  private final Disclosure rawResult;
  private boolean resultShown;
  private final FormLayout.Form confirmation;
  private final JButton background = Buttons.quiet("Run in background");
  private final Progress progress = Progress.bar("Command progress");
  private final AtomicBoolean progressQueued = new AtomicBoolean();
  private LocalCommandRuns.Entry failureShown;
  private WorkspaceEngine engines = WorkspaceEngine.none();
  private final JButton chooseEngine = Buttons.secondary("Choose engine…");
  private Runnable unsubscribeEngine = () -> {};
  private List<Invocation> displayed;
  private boolean defaultsAttached;
  private CommandDefaults choices;
  private ServerInputs serverInputs;
  private SiteMemory memory;
  private org.assemblyengine.studio.settings.StudioPreferences preferences;
  private final JTextArea result;
  private final JButton start;
  private final String runLabel;
  private final JButton cancel;
  private final String operation;
  private org.assemblyengine.studio.actions.ActionContext actions;
  private final JButton remedy = Buttons.secondary("");
  private String remedyId;
  private LocalCommandRuns owner = new LocalCommandRuns();
  private LocalCommandRuns.Entry active;
  private LocalCommandRuns.Entry selected;
  private LocalCommandRuns.Entry submitted;
  private boolean browsingHistory;
  private final JComboBox<LocalCommandRuns.Entry> history = new JComboBox<>();
  private final Runnable observationChanged =
      () -> SwingUtilities.invokeLater(this::showObservation);
  private final Runnable progressChanged = this::queueProgress;
  private boolean closed;
  private boolean preparing;
  private boolean abandoned;
  private boolean rebuildingHistory;
  private boolean historyEvicted;
  private final Runnable historyChanged =
      () ->
          SwingUtilities.invokeLater(() -> {
            if (!closed) refreshHistory(null);
          });

  static <T extends LocalCommandPanel> T withOwner(T panel, LocalCommandRuns owner) {
    panel.attachOwner(owner);
    return panel;
  }

  static <T extends LocalCommandPanel> T withEngine(T panel, WorkspaceEngine engines) {
    panel.attachEngine(engines);
    return panel;
  }

  static <T extends LocalCommandPanel> T withDefaults(T panel, CommandDefaults defaults) {
    if (defaults == null) return panel;
    panel.refreshDefaults(defaults);
    return panel;
  }

  static void bindResultAction(
      JDialog dialog, java.util.function.Consumer<LocalCommandRuns.Entry> callback) {
    ((LocalCommandPanel) dialog.getContentPane()).bindResultAction(callback);
  }

  final void bindResultAction(java.util.function.Consumer<LocalCommandRuns.Entry> callback) {
    resultCallback = java.util.Objects.requireNonNull(callback);
    updateResultAction();
  }

  static void attachActions(JDialog dialog, WorkspaceView workspace) {
    var panel = (LocalCommandPanel) dialog.getContentPane();
    panel.attachActions(workspace);
    if (panel.serverInputs != null) {
      panel.remember(workspace.siteMemory());
      panel.serverInputs.onRecovery(request -> {
        panel.dismiss();
        workspace.recoverServerInputs(request);
      });
    }
  }

  final void attachActions(org.assemblyengine.studio.actions.ActionContext actions) {
    this.actions = java.util.Objects.requireNonNull(actions);
    updateRemedy();
  }

  private void updateRemedy() {
    remedy.setVisible(
        actions != null
            && !closed
            && failureShown == null
            && active == null
            && !preparing
            && engines.current().isPresent()
            && !start.isEnabled()
            && (serverInputs == null || !serverInputs.blocked()));
    if (!remedy.isVisible()) return;
    if (owner.blocked(site)) {
      remedyId = "server.recovery";
      remedy.setText("Inspect records");
    } else if (choices == null) {
      remedyId = "file.refresh-site";
      remedy.setText("Refresh site files");
    } else if ((operation.equals("renderAll")
            || operation.equals("receiptNote")
            || operation.equals("applyDryRun"))
        && choices.plans().isEmpty()) {
      remedyId = "plan.again";
      remedy.setText("Create plan…");
    } else if (operation.equals("receiptNote")) {
      remedyId = "plan.render";
      remedy.setText("Render");
    } else if (operation.equals("checkEvidence") && choices.receipts().isEmpty()) {
      remedyId = choices.plans().isEmpty() ? "plan.again" : "server.apply";
      remedy.setText(choices.plans().isEmpty() ? "Create plan…" : "Apply");
    } else if (operation.equals("planGeneration")
            && (choices.snapshots().isEmpty() || choices.registries().isEmpty())
        || operation.equals("checkEvidence")) {
      remedyId = "server.fetch-world";
      remedy.setText("Fetch world");
    } else if (operation.equals("renderAll") || operation.equals("planGeneration")) {
      remedy.setVisible(false);
      return;
    } else {
      remedyId = "file.refresh-site";
      remedy.setText("Refresh site files");
    }
    if (actions.unavailableReason(remedyId) != null) {
      remedyId = "engine.settings";
      remedy.setText("Engine settings");
    }
  }

  protected final void defaultsPreferences(
      org.assemblyengine.studio.settings.StudioPreferences preferences) {
    this.preferences = preferences;
  }

  protected void applyDefaults(CommandDefaults defaults) {}

  final void refreshDefaults(CommandDefaults defaults) {
    if (closed || active != null || preparing) return;
    defaultsAttached = true;
    choices = defaults;
    applyDefaults(defaults);
    selectionChanged();
  }

  protected final void registerControl(JComponent input) {
    if (!inputs.contains(input)) inputs.add(input);
  }

  protected final void pick(JTextField field, List<String> values) {
    pick(field, values, CommandPickers.first(values));
  }

  protected final void pick(JTextField field, List<String> values, String preferred) {
    registerControl(
        choices == null
            ? CommandPickers.choices(field, values, preferred)
            : CommandPickers.identities(field, values, preferred, choices));
  }

  protected final void showInputProblem(String message) {
    setResult(message);
  }

  protected final void showInputProblem(String message, String detail) {
    setResult(message, detail);
  }

  /// Starts from what the site remembers, and remembers the servers file and server a command is
  /// confirmed with.
  final void remember(SiteMemory remembered) {
    memory = remembered;
    if (serverInputs != null) serverInputs.rememberIn(remembered);
  }

  protected final SiteMemory siteMemory() {
    return memory;
  }

  /// The form's servers file and server, for a test to drive.
  final ServerInputs serverInputs() {
    return serverInputs;
  }

  private org.assemblyengine.studio.settings.SiteState rememberedState() {
    return memory == null ? null : memory.state();
  }

  protected final void serverFields(
      FormLayout.Form form, JTextField configuration, JTextField server) {
    serverInputs =
        new ServerInputs(
            form,
            site,
            configuration,
            server,
            this::registerControl,
            () -> !closed && active == null && !preparing,
            this::selectionChanged);
    serverInputs.rememberIn(memory);
  }

  protected final void serverPickers(CommandDefaults defaults) {
    serverInputs.show(defaults.serverChoices());
  }

  private void loadDefaults() {
    if (defaultsAttached) return;
    defaultsAttached = true;
    var state = rememberedState();
    Thread.ofVirtual()
        .name("studio-command-defaults")
        .start(() -> {
          try {
            var defaults = CommandDefaults.load(site, preferences, null, null, null, state);
            SwingUtilities.invokeLater(() -> {
              if (closed || active != null || preparing) return;
              choices = defaults;
              applyDefaults(defaults);
              selectionChanged();
            });
          } catch (java.io.IOException unavailable) {
            SwingUtilities.invokeLater(() -> {
              if (!closed)
                setResult(
                    "Could not read saved choices. Choose the command inputs before running.");
            });
          }
        });
  }

  static JDialog showDialog(Component parent, String title, LocalCommandPanel panel) {
    panel.loadDefaults();
    return panel.show(parent, title);
  }

  LocalCommandPanel(
      Risk risk,
      Path site,
      Supplier<? extends Run> runs,
      Runnable closeDialog,
      int deadlineMillis,
      String prefix,
      String heading,
      String boundary,
      String runLabel,
      String cancelLabel) {
    super(DialogScaffold.Width.COMPACT, risk);
    if (deadlineMillis < 1) throw new IllegalArgumentException("Deadline must be positive.");
    this.site = site.toAbsolutePath().normalize();
    closeLabel("Cancel");
    this.operation = prefix;
    this.closeDialog = closeDialog;
    this.runs = runs;
    this.deadlineMillis = deadlineMillis;
    result = CommandConfirmation.text(prefix + "Result", 7, true);
    summary = Prose.of("", "text-primary");
    summary.setName(prefix + "Summary");
    summary.getAccessibleContext().setAccessibleName("Result");
    this.runLabel = runLabel;
    start = primary(runLabel);
    if (operation.equals("applyDryRun"))
      start.putClientProperty("studio.actionId", "server.apply-dry-run");
    cancel = Buttons.secondary(cancelLabel);
    heading(heading);
    intro(boundary);
    introText().setName(prefix + "Boundary");

    history.setName(prefix + "History");
    history.setRenderer(
        new DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> list, Object value, int index, boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, focus);
            if (value instanceof LocalCommandRuns.Entry entry)
              setText(
                  (entry.running()
                          ? "Running command "
                          : entry.reconciliationBlocked()
                              ? "Editors need updating for command "
                              : entry.releaseBlocked()
                                  ? "May still be running: command "
                                  : "Finished command ")
                      + entry.id);
            return this;
          }
        });
    history.addActionListener(event -> {
      if (!rebuildingHistory) {
        historyEvicted = false;
        selectHistory();
      }
    });
    historyDisclosure =
        new Disclosure(
            "Earlier runs",
            prefix + "EarlierRuns",
            history,
            expanded -> {
              browsingHistory = expanded;
              showObservation();
            });
    var copyResult = Buttons.secondary("Copy", Buttons.Height.COMPACT);
    copyResult.setName(prefix + "RawResultCopy");
    copyResult.setActionCommand("edit.copy");
    copyResult.getAccessibleContext().setAccessibleName("Copy command details");
    copyResult.addActionListener(event -> {
      result.selectAll();
      result.copy();
    });
    rawResult =
        new Disclosure(
            "Details",
            prefix + "RawResult",
            Ui.column(
                StudioTheme.px("space-4"),
                new JScrollPane(result),
                Ui.row(StudioTheme.px("space-4"), copyResult)));
    resultAction.setName(prefix + "ResultAction");
    resultAction.setVisible(false);
    resultAction.addActionListener(event -> {
      if (resultCallback == null || selected == null) return;
      var entry = selected;
      String action = entry.resultActionLabel();
      if ("Show findings".equals(action) || "Solve".equals(action)) dismiss();
      resultCallback.accept(entry);
    });
    resultActions.setOpaque(false);
    resultActions.add(resultAction);

    confirmation = FormLayout.form();
    addFields(confirmation);
    confirmation.full(commands);
    confirmation.full(inputDetails);
    confirmation.full(summary);
    confirmation.full(progress);
    confirmation.full(resultActions);
    confirmation.full(rawResult);
    confirmation.full(historyDisclosure);
    summary.setVisible(false);
    progress.setVisible(false);
    resultActions.setVisible(false);
    rawResult.setVisible(false);
    historyDisclosure.setVisible(false);
    body(confirmation);
    startReason.setName(prefix + "RunReason");
    acknowledgement(startReason);

    start.setName(prefix + "Run");
    cancel.setName(prefix + "Cancel");
    cancel.setEnabled(false);
    cancel.setVisible(false);
    background.setName(prefix + "Background");
    background.setVisible(false);
    background.addActionListener(event -> {
      if (active != null && active.background()) dismiss();
    });
    chooseEngine.setName(prefix + "ChooseEngine");
    chooseEngine.addActionListener(event -> engines.choose());
    inputs.add(chooseEngine);
    remedy.setName(prefix + "Remedy");
    remedy.setVisible(false);
    remedy.addActionListener(event -> {
      if (actions != null && remedyId != null)
        org.assemblyengine.studio.actions.MenuBars.dispatch(actions, remedyId);
    });
    secondary(chooseEngine, remedy, background, cancel);
    onDismiss(() -> {
      close();
      this.closeDialog.run();
    });
    start.addActionListener(event -> start());
    cancel.addActionListener(event -> cancel());
    owner.subscribeHistory(historyChanged);
    selectionChanged();
  }

  /// The workspace's engine.
  ///
  /// @throws IllegalArgumentException with the reason the form shows, when there is none
  protected final Engine engine() {
    return engines.current().orElseThrow(() -> new IllegalArgumentException(engines.describe()));
  }

  protected final Path executablePath() {
    return engine().executable();
  }

  protected Invocation invocation() {
    throw new IllegalStateException("No single command was prepared.");
  }

  protected List<Invocation> invocations() {
    return List.of(invocation());
  }

  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    if (frozen.size() != 1) throw new IllegalArgumentException("Expected one command.");
    return owner.submit(operation, frozen.getFirst(), runs.get(), deadlineMillis);
  }

  protected void prepareSubmission(
      List<Invocation> frozen,
      java.util.function.BiConsumer<LocalCommandRuns.Entry, PreparationProblem> done) {
    LocalCommandRuns.Entry entry;
    try {
      entry = submit(frozen);
    } catch (RuntimeException e) {
      done.accept(null, new PreparationProblem("The command could not start.", e.toString()));
      return;
    }
    deliverSubmitted(done, entry);
  }

  protected final void deliverSubmitted(
      java.util.function.BiConsumer<LocalCommandRuns.Entry, PreparationProblem> done,
      LocalCommandRuns.Entry entry) {
    try {
      done.accept(entry, null);
    } catch (RuntimeException failure) {
      entry.cancel(false);
    }
  }

  protected final boolean acceptingSubmission() {
    return preparing && !abandoned && !closed;
  }

  protected final LocalCommandRuns.Entry submitReserved(
      Invocation frozen, FormatSession.Reservation reservation) {
    return owner.submitReserved(
        operation,
        frozen,
        runs.get(),
        deadlineMillis,
        reservation.canonicalRoot(),
        reservation.lease(),
        reservation::reconcile);
  }

  protected final LocalCommandRuns.Entry submitBatch(
      List<Invocation> frozen, LocalCommandRuns.BatchRun batch, Supplier<String> preflight) {
    return owner.submitBatch(operation, frozen, batch, deadlineMillis, preflight);
  }

  protected void addFields(FormLayout.Form form) {}

  /// A text field of the form that stays a text field, with its label above it.
  protected final JTextField field(FormLayout.Form form, String label, String name) {
    var field = newField(name);
    form.field(label, field);
    return field;
  }

  /// A text field that becomes a combo box once its choices are known, with its label above it.
  protected final JTextField choiceField(FormLayout.Form form, String label, String name) {
    return choiceField(form, label, name, null);
  }

  protected final JTextField choiceField(
      FormLayout.Form form, String label, String name, String hint) {
    var field = newField(name);
    form.field(label, FormLayout.slot(field), hint);
    return field;
  }

  protected static void inputHint(Prose note, JTextField field, String text, boolean error) {
    note.setText(text == null ? "" : text);
    note.setVisible(text != null);
    StudioTheme.fg(note, error ? "danger-text" : "text-secondary");
    field.putClientProperty(FlatClientProperties.OUTLINE, error ? "error" : null);
    field.getAccessibleContext().setAccessibleDescription(text);
    var control = field.getClientProperty("commandPicker");
    if (control == null) control = field.getClientProperty("commandFileDisplay");
    if (control instanceof JComponent picker) {
      picker.putClientProperty(FlatClientProperties.OUTLINE, error ? "error" : null);
      picker.getAccessibleContext().setAccessibleDescription(text == null ? field.getText() : text);
    }
  }

  /// A text field that the command reads and the panel disables while a command runs.
  protected final JTextField newField(String name) {
    var field = new JTextField();
    field.setName(name);
    registerInput(field);
    return field;
  }

  protected final Path site() {
    return site;
  }

  protected final void registerInput(JTextComponent field) {
    inputs.add(field);
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                selectionChanged();
              }

              public void removeUpdate(DocumentEvent e) {
                selectionChanged();
              }

              public void changedUpdate(DocumentEvent e) {
                selectionChanged();
              }
            });
  }

  protected final void registerInput(JComboBox<?> field) {
    inputs.add(field);
    field.addActionListener(event -> selectionChanged());
  }

  protected final void registerInput(JButton button) {
    inputs.add(button);
  }

  /// Names the work this command does, not its executable or argument spelling.
  protected String commandName(Invocation invocation) {
    return runLabel;
  }

  /// Whether the command only asks the server what would happen, so that confirming it does not
  /// make a changed sandbox mark or port the one the site knows.
  protected boolean asksOnly() {
    return false;
  }

  /// Checks form fields even while no engine is selected.
  protected String inputProblem() {
    return null;
  }

  protected void describeCommands(List<Invocation> frozen) {}

  protected final void selectionChanged() {
    if (closed || active != null || preparing || engines == null || failureShown != null) return;
    displayed = null;
    showEngine();
    StartProblems.showDetails(inputDetails, operation + "InputProblemDetails", null);
    String invalidInput = inputProblem();
    String blocked =
        serverInputs != null && serverInputs.blocked()
            ? "Resolve the server setup shown above."
            : engines.current().isEmpty() ? WorkspaceEngine.NO_ENGINE : invalidInput;
    if (blocked != null) {
      showCommands(List.of());
      setStartReason(blocked);
    } else {
      try {
        var engine = engine();
        var frozen = invocations().stream().map(i -> i.with(engine)).toList();
        showCommands(frozen);
        if (owner.blocked(site)) {
          setStartReason(
              "A command is still using this site. Check its result before trying again.");
        } else {
          displayed = frozen;
          setStartReason(null);
        }
      } catch (IllegalArgumentException e) {
        showCommands(List.of());
        setStartReason("Studio could not use the selected command inputs.");
        StartProblems.showDetails(inputDetails, operation + "InputProblemDetails", e.toString());
      }
    }
    updateRunLabel();
    updateRemedy();
    fit();
  }

  private void setStartReason(String reason) {
    start.setEnabled(reason == null);
    start.setToolTipText(reason);
    startReason.setText(reason == null ? "" : reason);
    startReason.setVisible(reason != null && failureShown == null);
  }

  private void showCommands(List<Invocation> frozen) {
    describeCommands(frozen);
    String engineLine = frozen.isEmpty() ? null : engines.describe();
    for (int index = 0; index < frozen.size(); index++) {
      var invocation = frozen.get(index);
      if (index == commandBlocks.size()) {
        var block =
            new CommandBlock(operation + (index == 0 ? "" : "Command" + (index + 1)))
                .withDetails("Full arguments and environment");
        commandBlocks.add(block);
        commands.full(block);
      }
      var block = commandBlocks.get(index);
      block.review(commandName(invocation), index + 1, frozen.size());
      block.show(CommandConfirmation.commands(List.of(invocation)));
      block.setDetails(engineLine + "\n\n" + invocation.preview());
    }
    for (int index = 0; index < commandBlocks.size(); index++) {
      boolean visible = index < frozen.size();
      commandBlocks.get(index).setVisible(visible);
    }
    commands.setVisible(!frozen.isEmpty());
  }

  /// Offers the chooser while there is no engine.
  private void showEngine() {
    chooseEngine.setVisible(engines.current().isEmpty());
  }

  void attachEngine(WorkspaceEngine shared) {
    if (active != null || closed) throw new IllegalStateException("Cannot attach engine now");
    java.util.Objects.requireNonNull(shared);
    unsubscribeEngine.run();
    engines = shared;
    unsubscribeEngine = engines.onChange(() -> SwingUtilities.invokeLater(this::selectionChanged));
    selectionChanged();
  }

  void attachOwner(LocalCommandRuns shared) {
    if (active != null || closed) throw new IllegalStateException("Cannot attach owner now");
    java.util.Objects.requireNonNull(shared);
    owner.unsubscribeHistory(historyChanged);
    owner = shared;
    owner.subscribeHistory(historyChanged);
    refreshHistory(null);
  }

  private void refreshHistory(LocalCommandRuns.Entry preferred) {
    var retained = owner.history(site, operation);
    boolean selectionEvicted =
        (selected != null && !retained.contains(selected))
            || (preferred != null && !retained.contains(preferred));
    if (preferred != null && retained.contains(preferred)) historyEvicted = false;
    else if (selectionEvicted) historyEvicted = true;
    rebuildingHistory = true;
    try {
      history.removeAllItems();
      for (var entry : retained) history.addItem(entry);
      if (preferred != null && retained.contains(preferred)) history.setSelectedItem(preferred);
      else if (selected != null && retained.contains(selected)) history.setSelectedItem(selected);
      else if (!retained.isEmpty()) history.setSelectedIndex(retained.size() - 1);
    } finally {
      rebuildingHistory = false;
    }
    historyDisclosure.setVisible(!retained.isEmpty());
    selectHistory();
    selectionChanged();
    if (active == null && selected != null && selected.running()) {
      active = selected;
      submitted = selected;
      inputs.forEach(input -> input.setEnabled(false));
      setStartReason("Wait for the running command to finish.");
      cancel.setVisible(true);
      cancel.setEnabled(!active.cancellationRequested());
      history.setEnabled(false);
      updateRunControls();
    }
  }

  private void selectHistory() {
    if (selected != null) {
      selected.unsubscribe(observationChanged);
      selected.unsubscribeProgress(progressChanged);
    }
    selected = (LocalCommandRuns.Entry) history.getSelectedItem();
    if (selected != null) {
      selected.subscribe(observationChanged);
      selected.subscribeProgress(progressChanged);
    }
    showObservation();
  }

  private void showObservation() {
    if (closed) return;
    updateRunControls();
    if (active != null && !active.running()) {
      active = null;
      inputs.forEach(input -> input.setEnabled(true));
      cancel.setEnabled(false);
      cancel.setVisible(false);
      history.setEnabled(true);
      selectionChanged();
    }
    // A created plan closes the form even with findings: those are warnings, since findings that
    // block planning refuse the plan, and a refusal or a failure keeps the form open.
    if (selected != null
        && selected == submitted
        && resultCallback != null
        && selected.succeeded()
        && (operation.equals("renderAll")
            || operation.equals("planGeneration")
                && selected.report().observation() instanceof CommandReport.Plan plan
                && plan.result() instanceof org.assemblyengine.studio.cli.PlanEvents.Finished)) {
      var entry = selected;
      dismiss();
      resultCallback.accept(entry);
      return;
    }
    if (selected == null) {
      if (historyEvicted)
        setResult("The previous result is no longer listed. Run the command to get a new result.");
      return;
    }
    if (active != null) cancel.setEnabled(!active.reconciling() && !active.cancellationRequested());
    String state =
        selected.running()
            ? (selected.reconciling()
                ? "Updating open editors. The result will appear when this finishes."
                : "Running. The result will appear when the command finishes.")
            : selected.reconciliationBlocked()
                ? "The command finished, but Studio could not update open editors. Check the files and reopen the site before running another command."
                : selected.releaseBlocked()
                    ? "The command may still be running. Check and stop it and its child processes before trying again. This site stays blocked in this Studio session."
                    : "Command finished.";
    if (selected.cancellationRequested())
      state +=
          selected.running()
              ? "\nCancellation requested; waiting for the command to finish…"
              : "\nCancellation was requested.";
    if (selected.deadlineReached())
      state += "\nTime limit reached; cancellation has been requested.";
    result.setText(
        (historyEvicted
                ? "The previous result is no longer listed. Showing the latest saved result.\n\n"
                : "")
            + state
            + "\n\nCommand\n"
            + selected.preview()
            + "\n\n"
            + selected.resultText());
    result.setCaretPosition(0);
    showFailureFrame(selected == submitted && selected.renderFailure() ? selected : null);
    summary.setText(friendlyResult(operation, selected, snapshotInUse));
    summarized = selected;
    showResultRows(
        selected == submitted
            || selected.running()
            || selected.releaseBlocked()
            || browsingHistory);
    updateRunLabel();
    closeLabel(resultShown && !selected.running() ? "Close" : "Cancel");
    updateRemedy();
    updateProgress();
    updateResultAction();
  }

  private void updateRunLabel() {
    boolean retry =
        resultShown
            && selected != null
            && selected == submitted
            && displayed != null
            && displayed.size() == 1
            && displayed.getFirst().equals(selected.invocation)
            && selected.dryRunCanRetry();
    start.setText(retry ? "Retry" : runLabel);
  }

  private void updateRunControls() {
    background.setVisible(
        active != null
            && active.running()
            && !active.backgrounded()
            && !active.cancellationRequested()
            && LocalCommandRuns.supportsBackground(operation));
  }

  private void queueProgress() {
    if (!progressQueued.compareAndSet(false, true)) return;
    SwingUtilities.invokeLater(() -> {
      progressQueued.set(false);
      if (!closed) updateProgress();
    });
  }

  private void updateProgress() {
    boolean running =
        selected != null && selected.running() && LocalCommandRuns.supportsBackground(operation);
    progress.setVisible(running);
    if (!running) return;
    var task = selected.progress();
    if (!selected.cancellationRequested()) {
      summary.setText(
          task.detail().isEmpty() ? task.title() + "…" : task.title() + " · " + task.detail());
    } else {
      summary.setText("Cancellation requested. Waiting for the command to finish…");
    }
    progress.setCount(
        task.completed(),
        task.total() > 0 ? OptionalLong.of(task.total()) : OptionalLong.empty(),
        task.unit());
  }

  JComponent failureBody(LocalCommandRuns.Entry entry) {
    throw new IllegalStateException("Expected a Render failure frame.");
  }

  private void showFailureFrame(LocalCommandRuns.Entry entry) {
    if (failureShown == entry) return;
    failureShown = entry;
    closeLabel(entry == null ? "Cancel" : "Close");
    if (entry == null) {
      resultAction.putClientProperty(FlatClientProperties.STYLE_CLASS, null);
      introText().setVisible(true);
      commands.setVisible(true);
      body(confirmation);
      primary(start);
      resultActions.add(resultAction);
      selectionChanged();
    } else {
      introText().setVisible(false);
      startReason.setVisible(false);
      chooseEngine.setVisible(false);
      body(failureBody(entry));
      resultAction.putClientProperty(FlatClientProperties.STYLE_CLASS, "primary");
      primary(resultAction);
    }
  }

  /// Runs the command the form shows, as its start button would, when the inputs make one.
  ///
  /// @return whether the command was started
  protected final boolean startShown() {
    selectionChanged();
    if (closed || active != null || preparing || displayed == null) return false;
    start();
    return true;
  }

  private void start() {
    if (closed || active != null || preparing) return;
    if (displayed == null) {
      setResult("Review the command before running.");
      return;
    }
    var frozen = displayed;
    preparing = true;
    abandoned = false;
    inputs.forEach(input -> input.setEnabled(false));
    setStartReason("Wait for the command to finish.");
    cancel.setEnabled(true);
    cancel.setVisible(true);
    history.setEnabled(false);
    setResult(preparationMessage());
    var callbackInvoked = new boolean[1];
    try {
      prepareSubmission(
          frozen,
          (entry, error) -> {
            callbackInvoked[0] = true;
            submissionFinished(entry, error);
          });
    } catch (RuntimeException e) {
      if (!callbackInvoked[0])
        submissionFinished(
            null, new PreparationProblem("Studio could not prepare the command.", e.toString()));
      else throw e;
    }
  }

  protected String preparationMessage() {
    return "Preparing command…";
  }

  private void submissionFinished(LocalCommandRuns.Entry entry, PreparationProblem error) {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(() -> submissionFinished(entry, error));
      return;
    }
    if (!preparing) {
      if (entry != null) entry.cancel(false);
      return;
    }
    preparing = false;
    if (closed || abandoned) {
      if (entry != null) entry.cancel(false);
      if (!closed) {
        inputs.forEach(input -> input.setEnabled(true));
        cancel.setEnabled(false);
        cancel.setVisible(false);
        history.setEnabled(true);
        setResult(
            entry == null
                ? "Preparation cancelled; no command was started."
                : "Cancellation requested; the command may have started.");
        selectionChanged();
      }
      return;
    }
    if (entry == null) {
      inputs.forEach(input -> input.setEnabled(true));
      cancel.setEnabled(false);
      cancel.setVisible(false);
      history.setEnabled(true);
      if (error == null) setResult("Studio could not prepare the command.");
      else setResult(error.message(), error.detail());
      selectionChanged();
      return;
    }
    active = entry;
    submitted = entry;
    if (serverInputs != null) serverInputs.remember(asksOnly());
    refreshHistory(active);
    history.setEnabled(active == null);
    showObservation();
  }

  private void cancel() {
    if (preparing) {
      abandoned = true;
      cancel.setEnabled(false);
      setResult("Cancelling preparation; waiting for admission to finish…");
      return;
    }
    if (active == null) return;
    active.cancel(false);
    cancel.setEnabled(false);
    showObservation();
  }

  private void setResult(String message) {
    setResult(message, null);
  }

  private void setResult(String message, String detail) {
    result.setText(detail == null ? message : detail);
    result.setCaretPosition(0);
    summary.setText(message);
    summarized = null;
    showResultRows(true);
    resultAction.setVisible(false);
    resultActions.setVisible(false);
    fit();
  }

  private void showResultRows(boolean shown) {
    resultShown = shown;
    summary.setVisible(shown);
    rawResult.setVisible(shown);
  }

  // Whether the site uses the stored world snapshot of a digest now. The panel cannot know, so
  // until the window says, a line claims only that the snapshot was saved.
  private java.util.function.Predicate<String> snapshotInUse = digest -> false;
  // The run whose status line the summary shows, or null while it shows something else.
  private LocalCommandRuns.Entry summarized;

  /// Lets the status line say whether the site uses a snapshot a fetch saved.
  final void snapshotInUse(java.util.function.Predicate<String> inUse) {
    snapshotInUse = java.util.Objects.requireNonNull(inUse);
    refreshSummary();
  }

  /// Says the status line again, after the snapshot the site uses may have changed.
  final void refreshSummary() {
    if (closed || summarized == null) return;
    summary.setText(friendlyResult(operation, summarized, snapshotInUse));
  }

  /// The status line of a finished or running command of `operation`.
  ///
  /// @param snapshotInUse whether the site uses the stored world snapshot of a digest now
  static String friendlyResult(
      String operation,
      LocalCommandRuns.Entry entry,
      java.util.function.Predicate<String> snapshotInUse) {
    if (entry.running()) return entry.reconciling() ? "Updating open editors…" : "Running command…";
    if (entry.reconciliationBlocked())
      return "The command finished, but open editors could not be updated. Check the files and reopen the site before running another command.";
    if (entry.releaseBlocked())
      return "The command may still be running. Check and stop it and its child processes before trying again. Its output cannot prove what changed in the world.";
    var report = entry.report();
    if (report != null && report.observation() instanceof CommandReport.Stopped)
      return report.headline();
    var batch = entry.batchReport();
    var stopped = batch == null ? null : stoppedStep(operation, batch, snapshotInUse);
    if (stopped != null) return stopped;
    if (entry.renderFailure()) return "Render failed.";
    if (report != null
        && report.observation() instanceof CommandReport.Plan plan
        && plan.result() instanceof org.assemblyengine.studio.cli.PlanEvents.Finished finished)
      return "Plan " + finished.planId().substring(0, 10) + " created. " + finished.counted();
    if (report != null && report.observation() instanceof CommandReport.Plan plan) {
      if (plan.result() instanceof org.assemblyengine.studio.cli.PlanEvents.Refused refused)
        return refused.needsSolve()
            ? refused.solveNextStep()
            : "No plan created. " + refused.findings().size() + " findings.";
      return "Planning failed. Open the raw result for details.";
    }
    if (report != null && report.observation() instanceof CommandReport.Check check)
      return switch (check.result()) {
        case org.assemblyengine.studio.cli.CheckEvents.Landed ignored ->
            "The world snapshot matches this receipt. The server may have changed since it was fetched.";
        case org.assemblyengine.studio.cli.CheckEvents.Differs ignored ->
            "The world snapshot differs from this receipt. Open the raw result for details.";
        case org.assemblyengine.studio.cli.CheckEvents.NotChecked ignored ->
            "This receipt could not be checked. Open the raw result for its findings.";
        default -> "The check failed. Open the raw result for details.";
      };
    if (batch != null) {
      long completed =
          batch.children().stream()
              .filter(child ->
                  child.status() == org.assemblyengine.studio.cli.RenderBatch.Status.RENDERED)
              .count();
      if (operation.equals("renderAll"))
        return completed
            + (completed == 1 ? " render created." : " renders created.")
            + (completed < batch.children().size()
                ? " Rendering stopped before all views finished."
                : "");
      if (operation.equals("fetchWorld"))
        return completed == batch.children().size()
            ? "World snapshot and block list fetched."
            : fetchFailure(batch, snapshotInUse);
    }
    if (entry.cancellationRequested()) return "Command cancelled. Open the raw result for details.";
    return report == null ? "Command finished." : report.headline();
  }

  /// The status line of a batch one of whose steps stopped with an error before it started, or null
  /// when none did. The steps before it finished and their results are in use, so the line names
  /// the step that stopped and says what the batch did before it.
  private static String stoppedStep(
      String operation,
      org.assemblyengine.studio.cli.RenderBatch.Result batch,
      java.util.function.Predicate<String> snapshotInUse) {
    var step =
        batch.children().stream()
            .filter(child ->
                child.report() != null
                    && child.report().observation() instanceof CommandReport.Stopped)
            .findFirst()
            .orElse(null);
    if (step == null) return null;
    long completed =
        batch.children().stream()
            .filter(child ->
                child.status() == org.assemblyengine.studio.cli.RenderBatch.Status.RENDERED)
            .count();
    String happened = " stopped with an error before it started. ";
    if (operation.equals("fetchWorld")) {
      // The snapshot is fetched first, so one that was saved is the only step before this one.
      return step.invocation().arguments().get(2).equals("snapshot")
          ? "The world snapshot fetch"
              + happened
              + "Nothing was fetched. "
              + CommandReport.Stopped.DETAILS
          : "The block list fetch"
              + happened
              + savedSnapshot(batch, snapshotInUse)
              + " "
              + CommandReport.Stopped.DETAILS;
    }
    if (operation.equals("renderAll"))
      return (completed == 0
              ? "No renders created. The first render"
              : completed
                  + (completed == 1 ? " render created." : " renders created.")
                  + " The next render")
          + happened
          + CommandReport.Stopped.DETAILS;
    return step.report().headline();
  }

  private static final String RAW_RESULT = " Open the raw result for details.";

  /// What a fetch saved before a later step stopped, or null when it saved no world snapshot. A
  /// fetch stores the snapshot before it asks for the block list, so a line about the block list
  /// step alone would read as a fetch that did nothing. The site uses the snapshot only when an
  /// engine runs for it and the user chose no other, so the line says so only when it does.
  private static String savedSnapshot(
      org.assemblyengine.studio.cli.RenderBatch.Result batch,
      java.util.function.Predicate<String> snapshotInUse) {
    for (var child : batch.children()) {
      if (child.status() != org.assemblyengine.studio.cli.RenderBatch.Status.RENDERED
          || !child.invocation().arguments().get(2).equals("snapshot")
          || child.report() == null
          || !(child.report().observation() instanceof CommandReport.Fetch fetch)
          || !fetch.stored()) continue;
      var digest = org.assemblyengine.studio.cli.FetchTiles.digest(fetch.path());
      return digest != null && snapshotInUse.test(digest)
          ? "The world snapshot was saved and the site uses it."
          : "The world snapshot was saved.";
    }
    return null;
  }

  /// Why a fetch did not finish, and what it saved before it stopped.
  static String fetchFailure(
      org.assemblyengine.studio.cli.RenderBatch.Result batch,
      java.util.function.Predicate<String> snapshotInUse) {
    String failure = fetchStepFailure(batch);
    String saved = savedSnapshot(batch, snapshotInUse);
    if (saved == null) return failure;
    // What was saved comes before the pointer to the raw result, which ends the line.
    return failure.endsWith(RAW_RESULT)
        ? failure.substring(0, failure.length() - RAW_RESULT.length()) + " " + saved + RAW_RESULT
        : failure + " " + saved;
  }

  private static String fetchStepFailure(org.assemblyengine.studio.cli.RenderBatch.Result batch) {
    if (batch.cancelled()) return "Fetch cancelled. Open the raw result for details.";
    var stopped =
        batch.children().stream()
            .filter(
                child -> child.status() == org.assemblyengine.studio.cli.RenderBatch.Status.STOPPED)
            .findFirst()
            .orElse(null);
    if (stopped == null) return "Fetch did not finish. Open the raw result for details.";
    var args = stopped.invocation().arguments();
    boolean snapshot = args.get(2).equals("snapshot");
    String server = args.get(6);
    String step = snapshot ? "The world snapshot fetch" : "The block list fetch";
    var report = stopped.report();
    if (report != null && CommandReport.Fetch.NOT_STORED.equals(report.observation())) {
      String output = report.stdout();
      String path = null;
      boolean unauthorized = false;
      if (snapshot) {
        var failure =
            org.assemblyengine.studio.cli.FetchSnapshotEvents.parse(output, 4, server, true);
        if (failure instanceof org.assemblyengine.studio.cli.FetchSnapshotEvents.Failure f
            && f.kind().equals("io")) path = f.detail();
        var refusal =
            org.assemblyengine.studio.cli.FetchSnapshotEvents.parse(output, 1, server, true);
        if (refusal instanceof org.assemblyengine.studio.cli.FetchSnapshotEvents.Refused r)
          unauthorized =
              r.findings().stream()
                  .anyMatch(f -> f.code().equals("AE6001") && f.cause().equals("unauthorized"));
      } else {
        var failure = org.assemblyengine.studio.cli.FetchRegistryEvents.parse(output, 4, server);
        if (failure instanceof org.assemblyengine.studio.cli.FetchRegistryEvents.Failure f
            && f.kind().equals("io")) path = f.detail();
        var refusal = org.assemblyengine.studio.cli.FetchRegistryEvents.parse(output, 1, server);
        if (refusal instanceof org.assemblyengine.studio.cli.FetchRegistryEvents.Refused r)
          unauthorized =
              r.findings().stream()
                  .anyMatch(f -> f.code().equals("AE6001") && f.cause().equals("unauthorized"));
      }
      if (unauthorized)
        return step
            + " was refused by server "
            + server
            + ". Check the server credentials in your servers file. Open the raw result for details.";
      if (path != null) {
        try {
          var uri = java.net.URI.create(path);
          if (("http".equalsIgnoreCase(uri.getScheme())
                  || "https".equalsIgnoreCase(uri.getScheme()))
              && uri.getHost() != null) {
            String address = uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
            if ("/v1/info".equals(uri.getPath()))
              return "Couldn’t reach or get a response from the server "
                  + server
                  + " at "
                  + address
                  + " while getting server information. Check that the server is running and its address in your servers file, then retry. Open the raw result for details.";
            return step
                + " could not reach or get a response from the server at "
                + address
                + ". Check that the server is running and its address in your servers file, then retry. Open the raw result for details.";
          }
        } catch (IllegalArgumentException ignored) {
          // A file path or malformed URL does not identify a server address.
        }
      }
    }
    return step
        + " stopped for server "
        + server
        + ". Check the server and your servers file, then try again. Open the raw result for details.";
  }

  private void updateResultAction() {
    String label = selected == null ? null : selected.resultActionLabel();
    boolean shown = label != null && resultCallback != null && resultShown;
    if (shown) resultAction.setText(label);
    resultAction.setVisible(shown);
    resultActions.setVisible(shown && failureShown == null);
    var root = getRootPane();
    if (root != null && failureShown != null && defaultButton() != null)
      root.setDefaultButton(shown ? resultAction : closeButton());
    fit();
  }

  void close() {
    if (closed) return;
    closed = true;
    abandoned = true;
    unsubscribeEngine.run();
    displayed = null;
    owner.unsubscribeHistory(historyChanged);
    if (selected != null) {
      selected.unsubscribe(observationChanged);
      selected.unsubscribeProgress(progressChanged);
    }
    if (active != null && !active.backgrounded()) active.cancel(false);
    start.setEnabled(false);
    cancel.setEnabled(false);
  }
}
