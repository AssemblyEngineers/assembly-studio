package org.assemblyengine.studio.workspace.command;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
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
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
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
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// Owns previewed local commands without taking ownership of editor buffers.
///
/// Every command runs with the workspace's engine (see [WorkspaceEngine]). The form names it in one
/// line, and while there is none it says so, keeps its run button off and offers the chooser.
public abstract class LocalCommandPanel extends DialogScaffold {
  public interface Run {
    CommandReport run(Invocation invocation);

    void cancel();
  }

  public record PreparationProblem(String message, @Nullable String detail) {}

  private final Path site;
  private final Supplier<? extends Run> runs;
  private final Runnable closeDialog;
  private final List<JComponent> inputs = new ArrayList<>();
  private final int deadlineMillis;
  private final FormLayout.Form commands = FormLayout.form();
  private final Prose effectLine = Prose.of("", "text-primary");
  private final List<CommandBlock> commandBlocks = new ArrayList<>();
  private final Prose startReason = Prose.small("", "text-secondary");
  private final JPanel inputDetails = DetailSlot.create();
  private final Prose summary;
  private final JButton resultAction = Buttons.secondary("");
  private final JPanel resultActions = new StudioPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
  private @Nullable Consumer<LocalCommandRuns.Entry> resultCallback;
  private final Disclosure historyDisclosure;
  private final Disclosure rawResult;
  private boolean resultShown;
  private final FormLayout.Form confirmation;
  private final JButton background = Buttons.quiet("Run in background");
  private final Progress progress = Progress.bar("Command progress");
  private final AtomicBoolean progressQueued = new AtomicBoolean();
  private LocalCommandRuns.@Nullable Entry failureShown;
  private WorkspaceEngine engines = WorkspaceEngine.none();
  private final JButton chooseEngine = Buttons.secondary("Choose engine…");
  private Runnable unsubscribeEngine = () -> {};
  // A runnable command must come from the current preview. Input changes revoke it first.
  private @Nullable List<Invocation> displayed;
  private boolean defaultsAttached;
  private @Nullable CommandDefaults choices;
  private @Nullable JTextField target;
  private long targetRevision;
  private @Nullable ServerInputs serverInputs;
  private @Nullable SiteMemory memory;
  private @Nullable StudioPreferences preferences;
  private final JTextArea result;
  private final JButton start;
  private final String runLabel;
  private final JButton cancel;
  private final String operation;
  private @Nullable ActionContext actions;
  private final JButton remedy = Buttons.secondary("");
  private @Nullable CommandRemedy offeredRemedy;
  private LocalCommandRuns owner = new LocalCommandRuns();
  private LocalCommandRuns.@Nullable Entry active;
  private LocalCommandRuns.@Nullable Entry selected;
  private LocalCommandRuns.@Nullable Entry submitted;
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

  public static <T extends LocalCommandPanel> T withOwner(T panel, LocalCommandRuns owner) {
    panel.attachOwner(owner);
    return panel;
  }

  public static <T extends LocalCommandPanel> T withEngine(T panel, WorkspaceEngine engines) {
    panel.attachEngine(engines);
    return panel;
  }

  public static <T extends LocalCommandPanel> T withDefaults(
      T panel, @Nullable CommandDefaults defaults) {
    if (defaults == null) return panel;
    panel.refreshDefaults(defaults);
    return panel;
  }

  protected static <T extends LocalCommandPanel> T withSelection(
      T panel, CommandForm.Selection selection) {
    panel.applySelection(selection);
    return panel;
  }

  public final void bindResultAction(Consumer<LocalCommandRuns.Entry> callback) {
    resultCallback = Objects.requireNonNull(callback);
    updateResultAction();
  }

  /// Connects a shown form to the window's commands and, for a form that asks for a server, to
  /// where the site remembers its server and where a server it cannot use is put right.
  ///
  /// @param memory the site's remembered state, or null for a site that keeps none
  public static void attachActions(
      JDialog dialog,
      ActionContext actions,
      @Nullable SiteMemory memory,
      Consumer<ServerInputs.Recovery> recover) {
    var panel = (LocalCommandPanel) dialog.getContentPane();
    panel.attachActions(actions);
    if (panel.serverInputs != null) {
      panel.remember(memory);
      panel.serverInputs.onRecovery(request -> {
        panel.dismiss();
        recover.accept(request);
      });
    }
  }

  public final void attachActions(ActionContext actions) {
    this.actions = Objects.requireNonNull(actions);
    updateRemedy();
  }

  private void updateRemedy() {
    boolean available =
        actions != null
            && !closed
            && failureShown == null
            && active == null
            && !preparing
            && engines.current().isPresent()
            && !Buttons.acts(start)
            && (serverInputs == null || !serverInputs.blocked());
    offeredRemedy =
        available ? CommandRemedy.forBlockedCommand(operation, choices, owner.blocked(site)) : null;
    remedy.setVisible(offeredRemedy != null);
    if (offeredRemedy == null || actions == null) return;
    if (actions.unavailableReason(offeredRemedy.actionId()) != null)
      offeredRemedy = CommandRemedy.ENGINE_SETTINGS;
    remedy.setText(offeredRemedy.label());
  }

  protected final void defaultsPreferences(@Nullable StudioPreferences preferences) {
    this.preferences = preferences;
  }

  protected void applyDefaults(CommandDefaults defaults) {}

  public final void refreshDefaults(CommandDefaults defaults) {
    if (closed || active != null || preparing) return;
    defaultsAttached = true;
    choices = defaults;
    applyDefaults(defaults);
    selectionChanged();
  }

  protected final void registerControl(JComponent input) {
    if (!inputs.contains(input)) inputs.add(input);
  }

  /// The plan or receipt another surface can explicitly request in this window.
  protected final void targetPicker(JTextField field, CommandDefaults.Choices options) {
    bindTarget(field);
    pick(field, options);
  }

  private void bindTarget(JTextField field) {
    if (target == field) return;
    target = field;
    CommandPickers.onTargetVersionChanged(field, () -> targetRevision++);
  }

  final void applySelection(CommandForm.Selection selection) {
    if (selection.target() != null)
      // A form that is read for a plan or change has made its picker.
      CommandPickers.attachTarget(Objects.requireNonNull(target), selection.target());
    refreshDefaults(selection.choices());
  }

  protected final CommandTarget selectedArtifact() {
    // Only forms that made a target picker ask for the artifact.
    return CommandPickers.currentTarget(site, Objects.requireNonNull(target));
  }

  final @Nullable String selectedTarget() {
    return target == null ? null : target.getText();
  }

  public final long targetRevision() {
    return targetRevision;
  }

  /// A choice made in the form while the site was being read wins over the earlier request.
  public final boolean chooseTarget(
      long previousRevision, CommandTarget selected, CommandDefaults defaults) {
    if (closed
        || preparing
        || active != null
        || target == null
        || previousRevision != targetRevision
        || !(target.getClientProperty("commandPicker") instanceof JComboBox<?> picker)
        || !picker.isEnabled()) return false;
    CommandPickers.attachTarget(target, selected);
    refreshDefaults(defaults);
    return selected.id().equals(selectedTarget());
  }

  protected final void pick(JTextField field, CommandDefaults.Choices options) {
    registerControl(
        choices == null
            ? CommandPickers.choices(field, options.ids(), options.preferred())
            : CommandPickers.identities(field, options, choices));
  }

  protected final void showInputProblem(String message) {
    setResult(message);
  }

  protected final void showInputProblem(String message, @Nullable String detail) {
    setResult(message, detail);
  }

  /// Starts from what the site remembers, and remembers the servers file and server a command is
  /// confirmed with.
  protected final void remember(@Nullable SiteMemory remembered) {
    memory = remembered;
    if (serverInputs != null) serverInputs.rememberIn(remembered);
  }

  protected final @Nullable SiteMemory siteMemory() {
    return memory;
  }

  /// The form's servers file and server, for a test to drive.
  final @Nullable ServerInputs serverInputs() {
    return serverInputs;
  }

  private @Nullable SiteState rememberedState() {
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
    // A form that asks for a server has called serverFields before it shows choices for one.
    Objects.requireNonNull(serverInputs)
        .show(defaults.serverChoices(), defaults.scope().world() != null);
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
          } catch (IOException unavailable) {
            SwingUtilities.invokeLater(() -> {
              if (!closed)
                setResult(
                    "Studio couldn’t read your saved choices. Choose the command inputs before"
                        + " running.");
            });
          }
        });
  }

  public static JDialog showDialog(Component parent, String title, LocalCommandPanel panel) {
    panel.loadDefaults();
    return panel.show(parent, title);
  }

  // A subclass builds its form in addFields while this constructor runs, so the fields it
  // assigns there must have no initializer of their own, which would run later and replace them.
  @SuppressWarnings("this-escape")
  protected LocalCommandPanel(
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
    // intro() has just made the paragraph.
    Objects.requireNonNull(introText()).setName(prefix + "Boundary");

    historyDisclosure = createHistoryDisclosure(prefix);
    rawResult = createRawResult(prefix);
    configureResultAction(prefix);

    confirmation = FormLayout.form();
    addFields(confirmation);
    effectLine.setName(prefix + "Effect");
    effectLine.setVisible(false);
    commands.full(effectLine);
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
    configureFooter(prefix);
    owner.subscribeHistory(historyChanged);
    selectionChanged();
  }

  private Disclosure createHistoryDisclosure(String prefix) {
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
    return new Disclosure(
        "Earlier runs",
        prefix + "EarlierRuns",
        history,
        expanded -> {
          browsingHistory = expanded;
          showObservation();
        });
  }

  private Disclosure createRawResult(String prefix) {
    var copyResult = Buttons.secondary("Copy", Buttons.Height.COMPACT);
    copyResult.setName(prefix + "RawResultCopy");
    copyResult.setActionCommand("edit.copy");
    copyResult.getAccessibleContext().setAccessibleName("Copy command details");
    copyResult.addActionListener(event -> {
      result.selectAll();
      result.copy();
    });
    return new Disclosure(
        "Details",
        prefix + "RawResult",
        Ui.column(
            StudioTheme.px("space-4"),
            new JScrollPane(result),
            Ui.row(StudioTheme.px("space-4"), copyResult)));
  }

  private void configureResultAction(String prefix) {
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
  }

  private void configureFooter(String prefix) {
    startReason.setName(prefix + "RunReason");
    buttonNote(startReason);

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
      if (actions != null && offeredRemedy != null)
        MenuBars.dispatch(actions, offeredRemedy.actionId());
    });
    secondary(chooseEngine, remedy, background, cancel);
    onDismiss(() -> {
      close();
      this.closeDialog.run();
    });
    start.addActionListener(event -> start());
    cancel.addActionListener(event -> cancel());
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
    return submit(frozen, null);
  }

  /// The check runs under the command's site lease on the same worker as the reviewed invocation.
  protected final LocalCommandRuns.Entry submit(
      List<Invocation> frozen, @Nullable Supplier<@Nullable String> check) {
    return submit(frozen, check, runs);
  }

  protected final LocalCommandRuns.Entry submit(
      List<Invocation> frozen,
      @Nullable Supplier<@Nullable String> check,
      Supplier<? extends Run> runs) {
    if (frozen.size() != 1) throw new IllegalArgumentException("Expected one command.");
    var invocation = frozen.getFirst();
    if (choices != null && choices.scope().world() != null && operation.equals("planGeneration"))
      return owner.submitPlan(choices.scope(), invocation, runs, deadlineMillis, check);
    return check == null
        ? owner.submit(operation, invocation, runs.get(), deadlineMillis)
        : owner.submitChecked(operation, invocation, runs, deadlineMillis, check);
  }

  protected void prepareSubmission(
      List<Invocation> frozen,
      BiConsumer<LocalCommandRuns.@Nullable Entry, @Nullable PreparationProblem> done) {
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
      BiConsumer<LocalCommandRuns.@Nullable Entry, @Nullable PreparationProblem> done,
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
      List<Invocation> frozen,
      LocalCommandRuns.BatchRun batch,
      Supplier<@Nullable String> preflight) {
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

  protected final JTextField targetField(FormLayout.Form form, String label, String name) {
    var field = choiceField(form, label, name);
    bindTarget(field);
    return field;
  }

  protected final JTextField choiceField(
      FormLayout.Form form, String label, String name, @Nullable String hint) {
    var field = newField(name);
    form.field(label, FormLayout.slot(field), hint);
    return field;
  }

  public static void inputHint(Prose note, JTextField field, @Nullable String text, boolean error) {
    note.setText(text == null ? "" : text);
    note.setVisible(text != null);
    StudioTheme.fg(note, error ? "danger-text" : "text-secondary");
    field.putClientProperty(FlatClientProperties.OUTLINE, error ? "error" : null);
    field.getAccessibleContext().setAccessibleDescription(text);
    var control = field.getClientProperty("commandPicker");
    if (control == null) control = field.getClientProperty("commandFileDisplay");
    if (control instanceof JComponent picker) {
      picker.putClientProperty(FlatClientProperties.OUTLINE, error ? "error" : null);
      var plan = CommandPickers.selectedPlanLabel(field);
      var description = plan == null ? field.getText() : plan.description();
      picker.getAccessibleContext().setAccessibleDescription(text == null ? description : text);
    }
  }

  /// A text field that the command reads and the panel disables while a command runs.
  protected final JTextField newField(String name) {
    var field = new JTextField();
    field.setName(name);
    registerInput(field);
    return field;
  }

  protected final SiteScope scope() {
    return choices == null ? SiteScope.legacy(site) : choices.scope();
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
                changed();
              }

              public void removeUpdate(DocumentEvent e) {
                changed();
              }

              public void changedUpdate(DocumentEvent e) {
                changed();
              }

              private void changed() {
                if (field == target) targetRevision++;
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
  protected @Nullable String inputProblem() {
    return null;
  }

  protected void describeCommands(List<Invocation> frozen) {}

  /// What the commands will do and to what, in one short paragraph above them: the site, server,
  /// world area or files they act on and whether the world changes. The commands themselves stay
  /// one click away. Read from the form's own fields, since a person decides from those.
  ///
  /// @param frozen the commands about to run, never empty
  /// @return the paragraph, or null to say nothing
  protected @Nullable String effect(List<Invocation> frozen) {
    return null;
  }

  /// The name of the site folder, for effect text.
  protected final String siteName() {
    var name = site.getFileName();
    return name == null ? site.toString() : name.toString();
  }

  /// `count` and `noun`, with the noun made plural when the count is not one.
  protected static String counted(int count, String noun) {
    return count + " " + noun + (count == 1 ? "" : "s");
  }

  /// A digest for effect text: the form shows picker labels, and a bare hash is cut to the length a
  /// person can still tell apart.
  protected static String shortSelector(String value) {
    var bare = value.startsWith("sha256:") ? value.substring("sha256:".length()) : value;
    return bare.length() > 12 ? bare.substring(0, 12) : bare;
  }

  protected final void selectionChanged() {
    if (closed || active != null || preparing || engines == null || failureShown != null) return;
    displayed = null;
    showEngine();
    DetailSlot.show(inputDetails, operation + "InputProblemDetails", null);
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
        setStartReason("Studio couldn’t use the selected command inputs.");
        DetailSlot.show(inputDetails, operation + "InputProblemDetails", e.toString());
      }
    }
    updateRunLabel();
    updateRemedy();
    fit();
  }

  private void setStartReason(@Nullable String reason) {
    Buttons.block(start, reason);
    startReason.setText(reason == null ? "" : reason);
    startReason.setVisible(reason != null && failureShown == null);
  }

  private void showCommands(List<Invocation> frozen) {
    describeCommands(frozen);
    var effect = frozen.isEmpty() ? null : effect(frozen);
    effectLine.setText(effect == null ? "" : effect);
    effectLine.getAccessibleContext().setAccessibleName(effect);
    effectLine.setVisible(effect != null);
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
    Objects.requireNonNull(shared);
    unsubscribeEngine.run();
    engines = shared;
    unsubscribeEngine = engines.onChange(() -> SwingUtilities.invokeLater(this::selectionChanged));
    selectionChanged();
  }

  void attachOwner(LocalCommandRuns shared) {
    if (active != null || closed) throw new IllegalStateException("Cannot attach owner now");
    Objects.requireNonNull(shared);
    owner.unsubscribeHistory(historyChanged);
    owner = shared;
    owner.subscribeHistory(historyChanged);
    refreshHistory(null);
  }

  private void refreshHistory(LocalCommandRuns.@Nullable Entry preferred) {
    var retained = owner.history(site, operation);
    boolean preferredRetained = preferred != null && retained.contains(preferred);
    boolean selectedRetained = selected != null && retained.contains(selected);
    if (preferredRetained) historyEvicted = false;
    else if (preferred != null || (selected != null && !selectedRetained)) historyEvicted = true;
    rebuildHistory(retained, preferredRetained ? preferred : selectedRetained ? selected : null);
    historyDisclosure.setVisible(!retained.isEmpty());
    selectHistory();
    selectionChanged();
    followRunningSelection();
  }

  private void rebuildHistory(
      List<LocalCommandRuns.Entry> retained, LocalCommandRuns.@Nullable Entry keep) {
    rebuildingHistory = true;
    try {
      history.removeAllItems();
      for (var entry : retained) history.addItem(entry);
      if (keep != null) history.setSelectedItem(keep);
      else if (!retained.isEmpty()) history.setSelectedIndex(retained.size() - 1);
    } finally {
      rebuildingHistory = false;
    }
  }

  private void followRunningSelection() {
    if (active != null || selected == null || !selected.running()) return;
    active = selected;
    submitted = selected;
    inputs.forEach(input -> input.setEnabled(false));
    setStartReason("Wait for the running command to finish.");
    cancel.setVisible(true);
    cancel.setEnabled(!active.cancellationRequested());
    history.setEnabled(false);
    updateRunControls();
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
    finishActiveRun();
    if (selected == submitted
        && selected != null
        && resultCallback != null
        && CommandRunFeedback.opensResult(operation, selected)) {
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
    showSelectedRun();
  }

  private void finishActiveRun() {
    if (active == null || active.running()) return;
    active = null;
    inputs.forEach(input -> input.setEnabled(true));
    cancel.setEnabled(false);
    cancel.setVisible(false);
    history.setEnabled(true);
    selectionChanged();
  }

  private void showSelectedRun() {
    // showObservation() returns early while no run is selected.
    var run = Objects.requireNonNull(selected);
    result.setText(CommandRunFeedback.details(run, historyEvicted));
    result.setCaretPosition(0);
    showFailureFrame(run == submitted && run.renderFailure() ? run : null);
    summary.setText(friendlyResult(operation, run, snapshotInUse));
    summarized = run;
    showResultRows(run == submitted || run.running() || run.releaseBlocked() || browsingHistory);
    updateRunLabel();
    closeLabel(resultShown && !run.running() ? "Close" : "Cancel");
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
    // Only a selected run is ever running.
    var task = Objects.requireNonNull(selected).progress();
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

  protected JComponent failureBody(LocalCommandRuns.Entry entry) {
    throw new IllegalStateException("Expected a Render failure frame.");
  }

  private void showFailureFrame(LocalCommandRuns.@Nullable Entry entry) {
    if (failureShown == entry) return;
    failureShown = entry;
    closeLabel(entry == null ? "Cancel" : "Close");
    if (entry == null) {
      resultAction.putClientProperty(FlatClientProperties.STYLE_CLASS, null);
      Objects.requireNonNull(introText()).setVisible(true);
      commands.setVisible(true);
      body(confirmation);
      primary(start);
      resultActions.add(resultAction);
      selectionChanged();
    } else {
      Objects.requireNonNull(introText()).setVisible(false);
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
            null, new PreparationProblem("Studio couldn’t prepare the command.", e.toString()));
      else throw e;
    }
  }

  protected String preparationMessage() {
    return "Preparing command…";
  }

  private void submissionFinished(
      LocalCommandRuns.@Nullable Entry entry, @Nullable PreparationProblem error) {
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
      if (error == null) setResult("Studio couldn’t prepare the command.");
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

  private void setResult(String message, @Nullable String detail) {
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
  private Predicate<String> snapshotInUse = digest -> false;
  // The run whose status line the summary shows, or null while it shows something else.
  private LocalCommandRuns.@Nullable Entry summarized;

  /// Lets the status line say whether the site uses a snapshot a fetch saved.
  public final void snapshotInUse(Predicate<String> inUse) {
    snapshotInUse = Objects.requireNonNull(inUse);
    refreshSummary();
  }

  /// Says the status line again, after the snapshot the site uses may have changed.
  public final void refreshSummary() {
    if (closed || summarized == null) return;
    summary.setText(friendlyResult(operation, summarized, snapshotInUse));
  }

  static String friendlyResult(
      String operation, LocalCommandRuns.Entry entry, Predicate<String> snapshotInUse) {
    return CommandRunFeedback.summary(operation, entry, snapshotInUse);
  }

  static String fetchFailure(RenderBatch.Result batch, Predicate<String> snapshotInUse) {
    return FetchCommandFeedback.failure(batch, snapshotInUse);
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

  public void close() {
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
