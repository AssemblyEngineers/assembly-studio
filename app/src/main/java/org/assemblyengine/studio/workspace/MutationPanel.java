package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvents;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.MutationAdmission.Activity;
import org.assemblyengine.studio.workspace.MutationAdmission.Refusal;
import org.assemblyengine.studio.workspace.MutationAdmission.ReviewInputs;
import org.assemblyengine.studio.workspace.MutationReviewLifetime.Check;
import org.assemblyengine.studio.workspace.MutationReviewLifetime.Preparation;
import org.assemblyengine.studio.workspace.MutationReviewLifetime.Reviewed;

/// A review window; submitted operations belong to the application, not this panel.
///
/// The command runs with the workspace's engine. The review captures it with the other inputs, so a
/// change to the engine's file before the run is caught like a change to the site.
///
/// A frozen review starts on Cancel, and Return never sends the command.
final class MutationPanel extends DialogScaffold {
  interface Capture {
    MutationReview capture(
        MutationReview.Mode mode, Engine engine, Path site, Path config, String server, String id)
        throws Exception;
  }

  // What MutationReview.unread leaves out, in the words the review's details use.
  private static final String LEFT_OUT_FILES =
      "caches and annotations, engine job files, stores named by their contents such as snapshots, unfinished fetches, the plan's renders, a top-level .git folder, and any plan this command does not apply";

  static final String LEFT_OUT =
      "Studio checked the engine, the servers file and the site's saved files, and checks them again just before the command runs. It leaves out "
          + LEFT_OUT_FILES
          + ".";

  // A review that reached a limit did not finish, so it cannot say that Studio checked the files.
  // The limit's own message, shown first, names the folder or file where the review stopped.
  static final String LIMIT_LEFT_OUT =
      "Studio stopped before it had checked all of the site's saved files, so this review cannot run the command. A review already leaves out "
          + LEFT_OUT_FILES
          + ", so the limit was reached in files it has to check. Move the folder named above out of the site, or the files in it that do not belong to the site, then review the command again.";

  private final Path site;
  private final MutationRuns runs;
  private final Capture capture;
  private final java.util.function.Consumer<JButton> focusReviewCancel;
  private final WorkspaceEngine engines;
  private final Runnable unsubscribeEngine;
  private final Prose engineLine = Prose.small("", "text-secondary");
  private final JButton chooseEngine = Buttons.secondary("Choose engine…");
  private final JTextField config = new JTextField(),
      server = new JTextField(),
      artifact = new JTextField();
  private final MutationReview.Mode mode;
  private final JCheckBox stagedRollback =
      new JCheckBox("Roll back all completed stages of the plan, last stage first");
  private LocalCommandRuns localRuns;
  private LocalCommandRuns.Entry rehearsal;
  private final Prose dryResult = Prose.small("", "text-secondary");
  private final JPanel dryDetails = new StudioPanel(new java.awt.BorderLayout());
  private final FrozenReviewFacts facts = new FrozenReviewFacts();
  private final JPanel outcomeBanner = new StudioPanel(new java.awt.BorderLayout());
  private final JButton output = Buttons.secondary("Show output");
  private final JButton fetchFirst = Buttons.secondary("Fetch world first…");
  private final JButton dry = Buttons.secondary("Apply dry run"),
      fetch = Buttons.secondary("Fetch world first…"),
      receiptButton = Buttons.secondary("Show receipt");
  private final org.assemblyengine.studio.ui.Progress dryProgress =
      org.assemblyengine.studio.ui.Progress.strip("Apply dry run");
  private final org.assemblyengine.studio.ui.Progress progress =
      org.assemblyengine.studio.ui.Progress.bar("Sending cells to the server");
  private final JLabel stageProgress = new JLabel();
  private final javax.swing.Timer progressTimer = new javax.swing.Timer(250, e -> updateStage());
  private Consumer<String> openReceipt;
  private Function<CommandTarget, String> planConfirmation = plan -> "";
  private Function<CommandTarget, String> planNotice = plan -> "";
  private Supplier<CommandFlow.Inputs> siteUses = () -> CommandFlow.Inputs.UNKNOWN;
  private final MutationReviewLifetime lifetime = new MutationReviewLifetime();
  private String reportedReceipt;
  // The heading of a finished run the engine reported as done, or null.
  private String recorded;

  /// This plan's earlier Apply on the server, which a roll back undid, or null.
  ///
  /// @param rollback the receipt of the finished roll back, or null when none is on record
  /// @param modified that receipt file's date, or null
  private record RolledBack(String apply, String rollback, Instant modified) {}

  private record PriorApply(String activeReceipt, RolledBack reversed) {
    private static final PriorApply NONE = new PriorApply("", null);
  }

  /// File-derived facts travel with the frozen command so a discarded worker cannot update the UI.
  private record PreparedReview(
      MutationReview command,
      String serverNotice,
      String snapshotAge,
      String recordDate,
      PriorApply priorApply) {}

  private java.util.function.BiFunction<String, java.time.Instant, String> receiptDate =
      (receipt, modified) -> ArtifactDate.fileTime(modified);
  private final CommandBlock commandBlock = new CommandBlock("mutation");
  private final CommandBlock dryCommand = new CommandBlock("mutationDryRunCommand");
  // The reads that follow a finished command. They are shown with the review, so the one
  // confirmation covers them, and they are frozen with it: a later change of region or server does
  // not change what runs after this command.
  private final CommandBlock followCommand = new CommandBlock("mutationFollowCommand");

  private final JCheckBox followUp =
      new JCheckBox("Read the world again and check the result when it finishes", true);
  private final Prose followNote = Prose.small("", "text-secondary");
  private Completed completed = (operation, refresh, settlement) -> {};
  private Predicate<MutationRuns.Run> ownsVerification = run -> false;
  // Unrelated availability changes can skip parsing engine output when this suffix stays the same.
  private Optional<String> displayedVerification = Optional.empty();
  private Runnable unsubscribeAvailability = () -> {};
  private final Prose buttonReason = Prose.small("", "text-secondary");
  private final Prose artifactHint;
  private final Prose selectedPlanNotice = Prose.small("", "warning-text");
  private final Prose summary = Prose.of("", "text-primary");
  private final FormLayout.Form inputFields;
  private final Disclosure earlierRuns;
  private final JComboBox<MutationRuns.Run> history = new JComboBox<>();
  private final ServerInputs serverInputs;
  private final java.util.Set<MutationRuns.Run> observed =
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
  private final JCheckBox acknowledge = new JCheckBox();
  private final JButton review = Buttons.primary("Review command"),
      edit = Buttons.secondary("Edit inputs"),
      submit = Buttons.primary("Run Apply"),
      cancel = Buttons.secondary("Cancel"),
      refreshHistory = Buttons.secondary("Refresh history");
  private final JButton keepRunning = Buttons.secondary("Keep running");
  private MutationRuns.Run stopping;
  private ActionContext actions;
  private final JButton next = Buttons.secondary("Plan");
  private String nextAction = "plan.again";
  private boolean earlierOpen;
  private boolean inspectionNeeded;
  private SwingWorker<PreparedReview, Void> preparationWorker;
  private MutationRuns.Run shown;
  private boolean followingRun;
  private boolean closed;
  private boolean rebuildingHistory;
  private boolean historyEvicted;
  private long historyGeneration;
  private SwingWorker<java.util.List<MutationRuns.Run>, Void> historyWorker;
  private CommandDefaults defaults;
  private CommandDefaults waitingDefaults;
  // The fields the user has changed since the site's choices were last put in them. Choices that
  // had to wait are not put over these: what a person typed while a review was being prepared is
  // newer than what the site offered before they typed it.
  private final java.util.Set<JTextField> edited = new java.util.HashSet<>();
  private boolean choosing;
  private final java.util.List<JComponent> pickers = new java.util.ArrayList<>();

  /// The current snapshot and block list, which describe an Apply review when it is shown.
  void siteUses(Supplier<CommandFlow.Inputs> uses) {
    siteUses = Objects.requireNonNull(uses);
  }

  /// A review ends if the saved region changes or Apply would describe a different snapshot or
  /// block list. Refreshed plan details can still be shown on the same Apply review.
  void siteInputsMayHaveChanged() {
    if (closed) return;
    if (inputFields.isVisible() && updateSelectedPlanNotice()) fit();
    var reviewed = lifetime.current();
    if (reviewed == null || endChangedReview()) return;
    var command = reviewed.command();
    if (command.mode() == MutationReview.Mode.APPLY
        && facts.planFreshness(reviewedPlan(command).map(planNotice).orElse(""))) fit();
  }

  private static java.time.Instant modified(Path file) {
    try {
      return java.nio.file.Files.getLastModifiedTime(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
          .toInstant();
    } catch (java.io.IOException unavailable) {
      return null;
    }
  }

  /// How the site names a receipt's date: when Studio saw it recorded, or its file date.
  void receiptDate(java.util.function.BiFunction<String, java.time.Instant, String> date) {
    receiptDate = java.util.Objects.requireNonNull(date);
  }

  /// Names the earlier Apply a roll back undid, and which receipt did and when, as the Plan pane's
  /// own history does.
  private String rolledBack(RolledBack earlier) {
    String apply = "Apply " + CommandDefaults.shortId(earlier.apply()) + " was rolled back";
    if (earlier.rollback() == null) return apply + ".";
    var when = receiptDate.apply(earlier.rollback(), earlier.modified());
    return apply
        + " by receipt "
        + CommandDefaults.shortId(earlier.rollback())
        + ", "
        + Character.toLowerCase(when.charAt(0))
        + when.substring(1)
        + ".";
  }

  /// Supplies the earlier run's provenance for the plan version frozen in an Apply review.
  void planConfirmation(Function<CommandTarget, String> confirmation) {
    planConfirmation = java.util.Objects.requireNonNull(confirmation);
  }

  /// Supplies local plan evidence for both steps of Apply, independently of server setup.
  void planNotice(Function<CommandTarget, String> notice) {
    planNotice = Objects.requireNonNull(notice);
  }

  MutationPanel(
      Path site,
      StudioPreferences prefs,
      MutationRuns runs,
      MutationReview.Mode initialMode,
      WorkspaceEngine engines,
      Capture capture) {
    this(site, prefs, runs, initialMode, engines, capture, JButton::requestFocusInWindow);
  }

  MutationPanel(
      Path site,
      StudioPreferences prefs,
      MutationRuns runs,
      MutationReview.Mode initialMode,
      WorkspaceEngine engines,
      Capture capture,
      java.util.function.Consumer<JButton> focusReviewCancel) {
    super(Width.COMPACT, Risk.WORLD_OR_SERVER);
    this.site = site.toAbsolutePath().normalize();
    this.runs = runs;
    this.capture = java.util.Objects.requireNonNull(capture);
    this.focusReviewCancel = focusReviewCancel;
    this.engines = java.util.Objects.requireNonNull(engines);
    mode = initialMode;
    localRuns = new LocalCommandRuns(runs.ownership());
    configureFields();
    inputFields = FormLayout.form();
    serverInputs =
        new ServerInputs(
            inputFields,
            this.site,
            config,
            server,
            picker -> {
              if (!pickers.contains(picker)) pickers.add(picker);
            },
            this::canChooseDefaults,
            this::serverInputsChanged);
    inputFields.field(
        mode == MutationReview.Mode.APPLY ? "Plan" : "Receipt", FormLayout.slot(artifact), "");
    artifactHint = inputFields.hintAt(ServerInputs.ROWS, 0);
    artifactHint.setName("mutationArtifactHint");
    if (mode == MutationReview.Mode.APPLY) {
      selectedPlanNotice.setName("mutationSelectedPlanNotice");
      selectedPlanNotice.setVisible(false);
      inputFields.full(selectedPlanNotice);
    } else {
      stagedRollback.setSelected(mode == MutationReview.Mode.ROLLBACK_STAGED);
      stagedRollback.addItemListener(e -> invalidateReview());
      inputFields.full(stagedRollback);
    }
    inputFields.setName("mutationInputFields");
    earlierRuns = historyDisclosure();
    configureCommands();
    layoutReview();
    configureDryRun();
    bindRelatedCommands();
    configureButtons();
    observeInputs();
    bindReviewActions();
    bindHistory();
    unsubscribeEngine = engines.onChange(() -> SwingUtilities.invokeLater(this::engineChanged));
    showEngine();
    previewInputs();
    updateButtons();
    refreshHistory(null);
  }

  private void engineChanged() {
    if (closed) return;
    showEngine();
    // The notice is queued. A preparation may already be using the engine that sent it.
    var executable = engines.current().map(Engine::executable).orElse(null);
    if (lifetime.preparationUsesAnotherEngine(executable)) {
      invalidateReview();
      return;
    }
    if (endChangedReview()) return;
    if (inputFields.isVisible()) previewInputs();
    updateButtons();
  }

  private void configureFields() {
    // The pickers find a field by its name and its place in the form, so both come first.
    config.setName("mutationConfiguration");
    server.setName("mutationServer");
    artifact.setName("mutationArtifact");
    engineLine.setName("mutationEngine");
    summary.setName("mutationSummary");
    chooseEngine.setName("mutationChooseEngine");
    chooseEngine.addActionListener(e -> engines.choose());
  }

  private Disclosure historyDisclosure() {
    history.setName("mutationHistory");
    history.setRenderer(
        new DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> list, Object value, int index, boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, focus);
            if (value instanceof MutationRuns.Run run) {
              int number = -1;
              for (int i = 0; i < history.getItemCount(); i++)
                if (history.getItemAt(i) == run) number = i + 1;
              setText(
                  (run.running()
                          ? "Running command "
                          : run.ownershipUnresolved()
                              ? "May still be running: command "
                              : "Earlier command ")
                      + number);
            }
            return this;
          }
        });
    var disclosure =
        new Disclosure(
            "Earlier runs",
            "mutationEarlierRuns",
            history,
            expanded -> {
              earlierOpen = expanded;
              if (closed) return;
              invalidateReview();
              followingRun = expanded;
              if (shown != null && (expanded || shown.running())) showRun(shown);
            });
    disclosure.setVisible(false);
    return disclosure;
  }

  private void configureCommands() {
    summary.setVisible(false);
    acknowledge.setVisible(false);
    buttonReason.setName("mutationRunReason");
    commandBlock.withDetails("Full arguments, environment and result", engineLine);
    dryCommand.withDetails("Full arguments and environment");
    followCommand.withDetails("Full arguments and environment");
    followCommand.setVisible(false);
    followUp.setName("mutationFollowUp");
    if (mode != MutationReview.Mode.APPLY) followUp.setText("Read the world again after rollback");
    // What follows the command is part of what was confirmed, so changing it asks again.
    followUp.addItemListener(e -> {
      var reviewed = lifetime.current();
      if (reviewed == null) return;
      reviewed.acknowledge(false);
      updateButtons();
    });
    followUp.setVisible(false);
    followNote.setName("mutationFollowNote");
    followNote.setVisible(false);
  }

  private void layoutReview() {
    body(
        FormLayout.form()
            .full(inputFields)
            .full(outcomeBanner)
            .full(summary)
            .full(fetch)
            .full(facts)
            .full(stageProgress)
            .full(output)
            .full(progress)
            .full(receiptButton)
            .full(dryCommand)
            .full(dryResult)
            .full(dryDetails)
            .full(dryProgress)
            .full(commandBlock)
            .full(followCommand)
            .full(followUp)
            .full(followNote)
            .full(earlierRuns));
    acknowledgement(
        Ui.column(
            org.assemblyengine.studio.theme.StudioTheme.px("space-4"), acknowledge, buttonReason));
  }

  private void configureDryRun() {
    output.addActionListener(e -> commandBlock.showDetails());
    stageProgress.setName("mutationStageProgress");
    dry.setName("mutationDryRun");
    dry.putClientProperty("studio.actionId", "server.apply-dry-run");
    dryResult.setName("mutationDryResult");
    dryDetails.setOpaque(false);
    dryDetails.setVisible(false);
    dry.addActionListener(e -> dryRun());
  }

  private void bindRelatedCommands() {
    var fetchWorld =
        (java.awt.event.ActionListener)
            e -> {
              if (actions != null && !busyDialog()) {
                dismiss();
                org.assemblyengine.studio.actions.MenuBars.dispatch(actions, "server.fetch-world");
              }
            };
    fetchFirst.setName("mutationFetchFirst");
    fetchFirst.addActionListener(fetchWorld);
    fetch.addActionListener(fetchWorld);
    receiptButton.addActionListener(e -> {
      if (openReceipt != null && reportedReceipt != null) {
        dismiss();
        openReceipt.accept(reportedReceipt);
      }
    });
    next.setName("mutationNext");
    next.setVisible(false);
    next.addActionListener(
        e -> org.assemblyengine.studio.actions.MenuBars.dispatch(actions, nextAction));
  }

  private void configureButtons() {
    keepRunning.addActionListener(e -> {
      stopping = null;
      updateButtons();
    });
    secondary(chooseEngine, next, edit, dry, refreshHistory, keepRunning, cancel);
    closeLabel("Cancel");
    onDismiss(this::close);
    review.setName("mutationReview");
    edit.setName("mutationEdit");
    submit.setName("mutationSubmit");
    cancel.setName("mutationCancel");
    refreshHistory.setName("mutationRefreshHistory");
    acknowledge.setName("mutationAcknowledgement");
  }

  private void observeInputs() {
    var changes =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            changed(e);
          }

          public void removeUpdate(DocumentEvent e) {
            changed(e);
          }

          public void changedUpdate(DocumentEvent e) {
            changed(e);
          }

          private void changed(DocumentEvent e) {
            if (!choosing)
              for (var field : new JTextField[] {config, server, artifact})
                if (field.getDocument() == e.getDocument()) edited.add(field);
            invalidateReview();
          }
        };
    for (var field : new JTextField[] {config, server, artifact})
      field.getDocument().addDocumentListener(changes);
    CommandPickers.onTargetVersionChanged(
        artifact,
        () -> {
          if (!choosing) edited.add(artifact);
          invalidateReview();
        });
  }

  private void bindReviewActions() {
    review.addActionListener(e -> prepare());
    edit.addActionListener(e -> {
      if (!canEdit(currentStep(), siteBusy(), rehearsal != null)) return;
      invalidateReview();
      lockInputs(false);
    });
    acknowledge.addActionListener(e -> acknowledgeReview());
    submit.addActionListener(e -> submit());
    cancel.addActionListener(e -> {
      if (shown == null || !shown.running()) return;
      if (stopping != shown) {
        stopping = shown;
        updateButtons();
      } else {
        stopping = null;
        shown.cancel();
        showRun(shown);
      }
    });
  }

  private void bindHistory() {
    history.addActionListener(e -> {
      if (rebuildingHistory || closed) return;
      invalidateReview();
      followingRun = true;
      historyEvicted = false;
      shown = (MutationRuns.Run) history.getSelectedItem();
      if (shown != null) showRun(shown);
    });
    refreshHistory.addActionListener(e -> refreshHistory(null));
  }

  void onServerRecovery(java.util.function.Consumer<ServerInputs.Recovery> recover) {
    serverInputs.onRecovery(request -> {
      dismiss();
      recover.accept(request);
    });
  }

  /// What the reviewed servers file said of the server, which is what the person confirmed.
  private static org.assemblyengine.studio.settings.SiteState.ServerFacts facts(
      MutationReview review) {
    return new org.assemblyengine.studio.settings.SiteState.ServerFacts(
        review.server().sandbox(), review.server().port());
  }

  void openSelection(CommandForm.Selection selection) {
    if (selection.target() != null) CommandPickers.attachTarget(artifact, selection.target());
    open(selection.choices());
  }

  /// Fills the form as it opens, and goes straight to the review when nothing needs reading first.
  /// A notice is something to read before a server is trusted, so the review waits for it.
  void open(CommandDefaults defaults) {
    refreshDefaults(defaults);
    if (defaults.serverChoices().notice() == null
        && review.isEnabled()
        && !artifact.getText().isBlank()) prepare();
  }

  /// The form's servers file and server inputs.
  ServerInputs serverInputs() {
    return serverInputs;
  }

  void useCommandRuns(LocalCommandRuns commands) {
    localRuns = Objects.requireNonNull(commands);
  }

  void onOpenReceipt(Consumer<String> open) {
    openReceipt = Objects.requireNonNull(open);
  }

  LocalCommandRuns commandRunsForTest() {
    return localRuns;
  }

  void attachActions(ActionContext actions) {
    attachActions(actions, run -> false);
  }

  void attachActions(ActionContext actions, Predicate<MutationRuns.Run> ownsVerification) {
    if (closed) return;
    unsubscribeAvailability.run();
    this.actions = Objects.requireNonNull(actions);
    this.ownsVerification = Objects.requireNonNull(ownsVerification);
    unsubscribeAvailability = actions.onAvailabilityChanged(this::verificationAvailabilityChanged);
    verificationAvailabilityChanged();
    updateButtons();
  }

  /// Takes the choices the site offers now. While a command is running or its result is on show
  /// they wait for Edit inputs: a roll back makes its own receipt one that can no longer be rolled
  /// back, and taking that receipt out of the field at once would end the result as an edit does.
  /// They wait as well while a review is being prepared or is frozen, and while the site is busy.
  /// The newest that came is taken as soon as the form can choose again, so a form that comes back
  /// never offers what the site had before.
  void refreshDefaults(CommandDefaults defaults) {
    if (closed) return;
    if (showingRun() || !canChooseDefaults()) {
      waitingDefaults = defaults;
      endChangedReview();
      return;
    }
    waitingDefaults = null;
    edited.clear();
    choose(defaults, true, true);
  }

  /// Puts the site's choices in the form.
  ///
  /// @param servers whether the servers file and server take them
  /// @param artifacts whether the plan or receipt takes them
  private void choose(CommandDefaults defaults, boolean servers, boolean artifacts) {
    this.defaults = defaults;
    choosing = true;
    try {
      if (servers) serverInputs.show(defaults.serverChoices());
      if (artifacts) updateArtifactChoices();
    } finally {
      choosing = false;
    }
    updateButtons();
  }

  /// Whether the form is away and a submitted command, running or finished, is in its place.
  private boolean showingRun() {
    return lifetime.idle() && shown != null && followingRun && !inputFields.isVisible();
  }

  /// Takes the choices that came while the form could not, once it can.
  private void takeWaitingDefaults() {
    var waited = waitingDefaults;
    if (waited == null || showingRun() || !canChooseDefaults()) return;
    waitingDefaults = null;
    boolean servers = !edited.contains(config) && !edited.contains(server);
    boolean artifacts = !edited.contains(artifact);
    if (servers) {
      edited.remove(config);
      edited.remove(server);
    }
    if (artifacts) edited.remove(artifact);
    choose(waited, servers, artifacts);
  }

  private boolean canChooseDefaults() {
    return !closed && lifetime.idle() && !siteBusy();
  }

  private void updateArtifactChoices() {
    if (defaults == null || !canChooseDefaults()) return;
    boolean apply = mode == MutationReview.Mode.APPLY;
    var options = apply ? defaults.plans() : defaults.receipts().forRollback(artifact.getText());
    var picker = CommandPickers.identities(artifact, options, defaults);
    if (!pickers.contains(picker)) pickers.add(picker);
  }

  /// Names the engine, or says there is none and offers the chooser.
  private void showEngine() {
    var text = engines.describe();
    say(engineLine, text);
    engineLine.setToolTipText(text);
    chooseEngine.setVisible(engines.current().isEmpty());
  }

  private void setDetails(String text) {
    commandBlock.setDetails(text);
    say(summary, text.lines().findFirst().orElse(""));
    summary.setVisible(!text.isBlank());
    fit();
  }

  /// Sets a paragraph and the name a screen reader reads for it.
  private static void say(Prose paragraph, String text) {
    paragraph.setText(text);
    paragraph.getAccessibleContext().setAccessibleName(text);
  }

  /// The button of this panel with a name, whether or not it is in the button row now. The review
  /// and the run button take turns as the primary, so only one of them is in the row at a time.
  JButton button(String name) {
    for (var button :
        java.util.List.of(chooseEngine, next, edit, refreshHistory, cancel, review, submit))
      if (name.equals(button.getName())) return button;
    return null;
  }

  private void lockInputs(boolean locked) {
    for (var f : new JTextField[] {config, server, artifact}) {
      f.setEnabled(!locked);
      if (f.getClientProperty("commandPicker") == null
          && f.getClientProperty("commandFilePicker") == null) f.setEditable(!locked);
    }
    chooseEngine.setEnabled(!locked);
    stagedRollback.setEnabled(!locked);
    pickers.forEach(picker -> picker.setEnabled(!locked));
  }

  /// A change to the site's files refreshes the server choices, often with the same ones. That must
  /// not wipe a review problem the builder is still reading: a change of a field's text ends it
  /// through the fields' own listeners.
  private void serverInputsChanged() {
    if (lifetime.idle() && summary.isVisible()) updateButtons();
    else invalidateReview();
  }

  // Said beside a review that is still on show, where Edit inputs is the way back to the inputs.
  static final String INPUTS_CHANGED = "Inputs changed. Edit inputs and review the command again.";
  // Said once a review has been ended. The form is back on its inputs, and Review is the button.
  static final String SITE_CHANGED =
      "A file in this site changed after the review. Review the command again.";
  // Said once a review has been ended by a fetch or a block list choice. No file changed, and
  // SITE_CHANGED would send the builder looking for an edit nobody made.
  static final String INPUTS_MOVED = Refusal.SITE_INPUTS_CHANGED.reason();
  static final String OUTSIDE_CHANGED = Refusal.ENGINE_CHANGED.reason();

  static final String ENGINE_UNREADABLE =
      "Studio can no longer read the engine this review used. Review the command again.";
  static final String SERVERS_UNREADABLE =
      "Studio can no longer read the servers file this review used. Review the command again.";
  static final String SITE_UNREADABLE =
      "Studio can no longer read the site folder this review used. Review the command again.";
  static final String REVIEWED_UNREADABLE =
      "Studio can no longer read everything this review used. Review the command again.";

  /// What to say when the check of a frozen review could not read what the review read. Nothing is
  /// known to have changed, so it does not say a file changed: it names what is gone when that is
  /// plain to see, and otherwise says only that the review can no longer be checked. Reads the
  /// disk, so not for the event thread.
  static String unreadable(MutationReview frozen) {
    try {
      var links = java.nio.file.LinkOption.NOFOLLOW_LINKS;
      if (!Files.isExecutable(frozen.executable())) return ENGINE_UNREADABLE;
      if (!Files.isReadable(frozen.config()) || !Files.isRegularFile(frozen.config(), links))
        return SERVERS_UNREADABLE;
      if (!Files.isDirectory(frozen.site(), links)) return SITE_UNREADABLE;
    } catch (RuntimeException ignored) {
      // The paths cannot be looked at either, which leaves the general sentence.
    }
    return REVIEWED_UNREADABLE;
  }

  /// How a frozen review is compared with the disk, which a test replaces to count the checks.
  interface InputCheck {
    MutationReview.Part changed(MutationReview frozen) throws MutationReview.ReviewException;
  }

  private InputCheck inputCheck = MutationReview::changed;

  void inputCheckForTest(InputCheck check) {
    inputCheck = check;
  }

  /// A writer has changed these paths on disk. A new path can change the frozen inventory even when
  /// the review had no file to read there before.
  void siteFilesWritten(List<Path> paths) {
    if (!closed && lifetime.knownWrite(paths)) endReview(SITE_CHANGED);
  }

  /// The site's files may have changed. A frozen review is checked against them, off this thread
  /// since it reads every file it froze, and ended only when one differs: a finished command and
  /// files the review leaves out are announced the same way and change nothing it shows.
  ///
  /// Announcements that arrive while a check is reading are answered by one more check after it,
  /// however many they are: the check that is reading may already have passed the file.
  ///
  /// @param paths what changed, or null or empty when that is not known, as after a command
  ///   finishes
  void siteFilesMayHaveChanged(List<Path> paths) {
    if (closed || endChangedReview()) return;
    var check = lifetime.possibleChange(paths);
    if (check == null) return;
    runCheck(check);
    updateButtons();
  }

  private void runCheck(Check check) {
    var reader = inputCheck;
    Thread.ofVirtual()
        .name("studio-review-inputs")
        .start(() -> {
          String reason = checkInputs(reader, check.command());
          SwingUtilities.invokeLater(() -> finishCheck(check, reason));
        });
  }

  private static String checkInputs(InputCheck check, MutationReview frozen) {
    try {
      var part = check.changed(frozen);
      if (part == null) return null;
      return part == MutationReview.Part.SITE ? siteChangeReason(frozen) : OUTSIDE_CHANGED;
    } catch (MutationReview.ReviewException ex) {
      return ex.reason() == MutationReview.Failure.LINK
              || ex.reason() == MutationReview.Failure.LIMIT
          ? ex.getMessage()
          : unreadable(frozen);
    } catch (RuntimeException ex) {
      return unreadable(frozen);
    }
  }

  private static String siteChangeReason(MutationReview frozen) {
    if (frozen.mode() == MutationReview.Mode.APPLY) return SITE_CHANGED;
    var selected = ReceiptInspection.inspect(frozen.site(), frozen.artifact());
    if (selected.receipt() == null) return ReceiptEligibility.readReason(selected);
    var problem = ReceiptStoreInspection.inspect(frozen.site()).rollbackStoreProblem();
    return problem == null ? SITE_CHANGED : problem;
  }

  private void finishCheck(Check check, String reason) {
    if (!lifetime.checking(check)) return;
    if (reason != null) {
      endReview(reason);
      return;
    }
    if (endChangedReview()) return;
    var retry = lifetime.checkPassed(check);
    if (retry != null) runCheck(retry);
    else updateButtons();
  }

  /// Picker reads can be behind the region already remembered by another form on this EDT. The
  /// latest picker region still supplies the site's declared bounds when none is remembered.
  private SiteState.Region currentRegion() {
    var state = serverInputs.remembered();
    if (state != null && state.region() != null) return state.region();
    var choices = waitingDefaults == null ? defaults : waitingDefaults;
    return choices == null ? null : choices.regions().current();
  }

  private ReviewInputs currentReviewInputs() {
    return new ReviewInputs(
        engines.current().map(Engine::executable).orElse(null),
        currentRegion(),
        mode == MutationReview.Mode.APPLY ? siteUses.get() : CommandFlow.Inputs.UNKNOWN);
  }

  private boolean endChangedReview() {
    var reviewed = lifetime.current();
    if (reviewed == null) return false;
    var changed = reviewed.inputs().changedTo(currentReviewInputs());
    if (changed == null) return false;
    endReview(changed.reason());
    return true;
  }

  private MutationAdmission admission(Reviewed reviewed, Activity activity) {
    if (closed || reviewed == null) return MutationAdmission.unavailable();
    return reviewed.admission(currentReviewInputs(), activity);
  }

  /// A queued event can outlive the enabled state painted by the previous EDT update.
  private Reviewed admit(Function<MutationAdmission, Refusal> command) {
    var reviewed = lifetime.current();
    var decision = admission(reviewed, currentActivity());
    var refusal = command.apply(decision);
    if (refusal == null) return reviewed;
    if (decision.expired()) endReview(refusal.reason());
    else updateButtons();
    return null;
  }

  private void acknowledgeReview() {
    // Swing can change the checkbox model before delivering the action. Admission decides
    // whether the current review can keep that choice.
    var reviewed = admit(MutationAdmission::review);
    if (reviewed == null) return;
    reviewed.acknowledge(acknowledge.isSelected());
    updateButtons();
  }

  private void endReview(String reason) {
    invalidateReview();
    setDetails(reason);
    updateButtons();
  }

  private void invalidateReview() {
    followingRun = false;
    stopping = null;
    inspectionNeeded = false;
    boolean wasReviewing = lifetime.current() != null;
    lifetime.discard();
    if (wasReviewing) lockInputs(false);
    dryResult.setText("");
    dry.setText("Apply dry run");
    dryDetails.removeAll();
    inputFields.setVisible(true);
    summary.setVisible(false);
    // The form is back, so it offers what the site has now and not what it had before the run.
    takeWaitingDefaults();
    previewInputs();
    updateButtons();
  }

  /// Exactly one primary action belongs to each step. A saved run has no primary action.
  private enum Step {
    INPUTS,
    CONFIRM,
    HISTORY
  }

  private Step currentStep() {
    if (lifetime.current() != null) return Step.CONFIRM;
    return shown == null || inputFields.isVisible() ? Step.INPUTS : Step.HISTORY;
  }

  private void updateButtons() {
    takeWaitingDefaults();
    Step step = currentStep();
    // Read job state once. A command can finish while the event thread updates the form.
    boolean busy = siteBusy();
    boolean drying = rehearsal != null;
    boolean active = shown != null && shown.running();
    var activity = Activity.current(busy || active, drying);
    var admission = admission(lifetime.current(), activity);
    boolean result = shown != null && followingRun && !active && !inputFields.isVisible();

    heading(reviewHeading(step));
    updatePrimary(step, activity, admission);
    updateCommands(step, busy, drying);
    updateDryRun(admission.dryRun(), drying);
    updateNextStep(busy, active);
    updateStop(active);
    updateProgress(active && followingRun);
    updateResult(result);
    boolean dryOutcome = lifetime.current() != null && !dryResult.getText().isEmpty() && !drying;
    closeLabel(result || dryOutcome ? "Close" : "Cancel");
    if (getRootPane() != null) getRootPane().setDefaultButton(defaultButton());
    fit();
  }

  private String reviewHeading(Step step) {
    return switch (step) {
      case CONFIRM -> FrozenReviewFacts.heading(lifetime.current().command());
      case INPUTS ->
          mode == MutationReview.Mode.APPLY
              ? "Choose the plan and the server, then review the command."
              : "Choose the receipt and the server, then review the command.";
      case HISTORY ->
          recorded != null ? recorded : "These are the saved details for the selected command.";
    };
  }

  private String reviewReason(Engine engine, Activity activity) {
    if (lifetime.preparing()) return "Preparing the review…";
    var storeProblem = rollbackStoreProblem();
    if (storeProblem != null) return storeProblem;
    if (engine == null) return WorkspaceEngine.NO_ENGINE;
    if (serverInputs.blocked()) return "Resolve the server setup shown above.";
    if (activity != Activity.IDLE)
      return "Check the earlier command before preparing another review.";
    return inputProblem();
  }

  private void updatePrimary(Step step, Activity activity, MutationAdmission admission) {
    String blocker =
        switch (step) {
          case INPUTS -> reviewReason(engines.current().orElse(null), activity);
          case CONFIRM -> reason(admission.write());
          case HISTORY -> null;
        };
    boolean inputs = step == Step.INPUTS;
    boolean confirming = step == Step.CONFIRM;
    review.setVisible(inputs);
    review.setEnabled(inputs && !closed && blocker == null);
    review.setToolTipText(inputs ? blocker : null);
    submit.setVisible(confirming);
    submit.setEnabled(admission.write() == null);
    submit.setToolTipText(confirming ? blocker : null);
    submit.setText(submitLabel());
    var reviewed = lifetime.current();
    acknowledge.setVisible(confirming);
    acknowledge.setSelected(reviewed != null && reviewed.acknowledged());
    acknowledge.setEnabled(admission.review() == null);
    say(buttonReason, blocker == null ? "" : blocker);
    buttonReason.setVisible(blocker != null);
    buttonReason.getParent().setVisible(blocker != null || confirming);
    var button = confirming ? submit : inputs ? review : null;
    if (primaryButton() != button) primary(button);
  }

  private String submitLabel() {
    boolean readAfter = hasFollowReads() && followUp.isSelected();
    if (mode == MutationReview.Mode.APPLY) return readAfter ? "Apply and verify" : "Apply";
    return readAfter ? "Roll back and read world" : "Roll back";
  }

  private void updateCommands(Step step, boolean busy, boolean drying) {
    boolean confirming = step == Step.CONFIRM;
    edit.setVisible(confirming || (step == Step.HISTORY && !busy));
    edit.setEnabled(canEdit(step, busy, drying));
    if (inputFields.isVisible()) {
      updateArtifactHint();
      updateSelectedPlanNotice();
    }
    refreshHistory.setVisible(earlierOpen && earlierRuns.isVisible());
    commandBlock.setVisible(
        !inputFields.isVisible() || (!serverInputs.blocked() && inputProblem() == null));
    facts.setVisible(confirming);
    boolean hasFollowUp = hasFollowReads();
    followCommand.setVisible(hasFollowUp);
    followUp.setVisible(hasFollowUp);
    followNote.setVisible(confirming && !followNote.getText().isEmpty());
    fetchFirst.setVisible(confirming && mode == MutationReview.Mode.APPLY && actions != null);
    fetchFirst.setEnabled(!drying);
  }

  private boolean canEdit(Step step, boolean busy, boolean drying) {
    return !closed && !drying && (step == Step.CONFIRM || (step == Step.HISTORY && !busy));
  }

  private boolean hasFollowReads() {
    var reviewed = lifetime.current();
    return reviewed != null && !reviewed.followReads().isEmpty();
  }

  private void updateDryRun(Refusal refusal, boolean drying) {
    boolean visible = lifetime.current() != null && mode == MutationReview.Mode.APPLY;
    dryCommand.setVisible(visible);
    dry.setVisible(visible);
    dry.setEnabled(refusal == null);
    dry.setToolTipText(reason(refusal));
    dryResult.setVisible(visible && !dryResult.getText().isEmpty());
    dryDetails.setVisible(dryResult.isVisible() && dryDetails.getComponentCount() > 0);
    dryProgress.setVisible(drying);
  }

  private void updateStop(boolean active) {
    cancel.setEnabled(!closed && active);
    cancel.setVisible(active);
    boolean confirmStop = active && shown == stopping;
    keepRunning.setVisible(confirmStop);
    String stop = mode == MutationReview.Mode.APPLY ? "Stop apply" : "Stop roll back";
    cancel.setText(stop + (confirmStop ? "" : "…"));
  }

  /// An unresolved command takes priority over creating a missing plan or receipt.
  private void updateNextStep(boolean busy, boolean active) {
    boolean inspect =
        inspectionNeeded || (needsRecovery(shown) && !inputFields.isVisible()) || (busy && !active);
    boolean missingPlans = defaults != null && defaults.plans().ids().isEmpty();
    if (inspect) {
      nextAction = "server.recovery";
      next.setText("Inspect records");
    } else if (missingPlans) {
      nextAction = "plan.again";
      next.setText("Create plan…");
    } else {
      nextAction = "server.apply";
      next.setText(APPLY_A_PLAN);
    }
    boolean missingInput =
        inputFields.isVisible()
            && !serverInputs.blocked()
            && rollbackStoreProblem() == null
            && (missingPlans || noReceipts());
    next.setVisible(canSuggestNextStep() && (inspect || missingInput));
  }

  private boolean canSuggestNextStep() {
    return actions != null && !closed && lifetime.idle();
  }

  private void updateResult(boolean result) {
    outcomeBanner.setVisible(result && outcomeBanner.getComponentCount() > 0);
    fetch.setVisible(
        result
            && actions != null
            && !needsRecovery(shown)
            && shown.readChoice() != ReadChoice.LATER);
    fetch.setText("Fetch world…");
    output.setVisible(result && shown.terminationWasUnconfirmed());
    receiptButton.setVisible(result && reportedReceipt != null && openReceipt != null);
  }

  private void updateProgress(boolean running) {
    progress.setVisible(running);
    if (running && !closed) {
      updateStage();
      progressTimer.start();
    } else {
      progressTimer.stop();
      stageProgress.setVisible(false);
    }
    closeButton().setVisible(!running);
  }

  private static String reason(Refusal refusal) {
    return refusal == null ? null : refusal.reason();
  }

  private String inputProblem() {
    try {
      if (!Path.of(config.getText()).isAbsolute())
        return "Choose an absolute path to a servers file.";
    } catch (java.nio.file.InvalidPathException invalid) {
      return "Choose a valid servers file.";
    }
    if (!ServerConfiguration.validName(server.getText())) return "Choose a server.";
    return artifactProblem();
  }

  private String artifactProblem() {
    boolean apply = mode == MutationReview.Mode.APPLY;
    var text = artifact.getText();
    if (text.isBlank()) {
      return !apply
          ? noReceipts() ? NO_RECEIPT : "Choose a saved receipt."
          : noPlans() ? CommandDefaults.NO_PLAN : "Choose a saved plan.";
    }
    if (text.matches(apply ? "p-[0-9a-f]{16}" : "r-[0-9]{12}")) return null;
    return apply ? "Enter a full plan ID." : "Enter a full receipt ID.";
  }

  // An empty receipt list with only "Choose a saved receipt." gave no reason, and an Apply… button
  // beside it no sense. Roll back undoes a finished Apply, once, so with none left Apply is next.
  static final String NO_RECEIPT =
      "Nothing is left to roll back. Only a completed Apply can be rolled back, and only once."
          + " To change the world again, apply a plan.";

  static final String APPLY_A_PLAN = "Apply a plan…";

  private boolean noReceipts() {
    return mode != MutationReview.Mode.APPLY
        && defaults != null
        && rollbackStoreProblem() == null
        && defaults.receipts().rollbackIds().isEmpty();
  }

  private String rollbackStoreProblem() {
    return mode == MutationReview.Mode.APPLY || defaults == null
        ? null
        : defaults.receipts().rollbackStoreProblem();
  }

  private boolean noPlans() {
    return mode == MutationReview.Mode.APPLY
        && defaults != null
        && defaults.plans().ids().isEmpty();
  }

  private void updateArtifactHint() {
    // With no plan or receipt to choose, the line beside the buttons says so, next to the button
    // for the step before. Saying it under the empty field as well would be the same sentence
    // twice.
    var reason =
        noPlans() || noReceipts() || rollbackStoreProblem() != null ? null : artifactProblem();
    LocalCommandPanel.inputHint(
        artifactHint, artifact, reason, reason != null && !artifact.getText().isBlank());
  }

  private boolean updateSelectedPlanNotice() {
    if (mode != MutationReview.Mode.APPLY) return false;
    String text =
        artifactProblem() == null
            ? planNotice.apply(CommandPickers.currentTarget(site, artifact))
            : "";
    if (text.equals(selectedPlanNotice.getText())) return false;
    say(selectedPlanNotice, text);
    selectedPlanNotice.setVisible(!text.isEmpty());
    return true;
  }

  private static Optional<CommandTarget> reviewedPlan(MutationReview review) {
    return review
        .planManifestFingerprint()
        .map(version -> new CommandTarget(review.site(), review.artifact(), version));
  }

  private boolean siteBusy() {
    if (runs.active(site)) return true;
    for (int i = 0; i < history.getItemCount(); i++) {
      var run = history.getItemAt(i);
      if (run.running() || run.ownershipUnresolved()) return true;
    }
    return false;
  }

  private Activity currentActivity() {
    return Activity.current(siteBusy() || (shown != null && shown.running()), rehearsal != null);
  }

  /// The chosen servers file is in the site, where no review reads one.
  private static final class SiteRefusal extends Exception {
    private static final long serialVersionUID = 1L;

    SiteRefusal(String message) {
      super(message);
    }
  }

  private void prepare() {
    if (closed || currentStep() != Step.INPUTS) return;
    var engine = engines.current().orElse(null);
    if (reviewReason(engine, currentActivity()) != null) {
      updateButtons();
      return;
    }
    followUp.setSelected(true);
    var configuration = Path.of(config.getText());
    var name = server.getText();
    var target = CommandPickers.currentTarget(site, artifact);
    final MutationReview.Mode selected =
        mode == MutationReview.Mode.APPLY
            ? mode
            : stagedRollback.isSelected()
                ? MutationReview.Mode.ROLLBACK_STAGED
                : MutationReview.Mode.ROLLBACK;
    var remembered = serverInputs.remembered();
    var request = lifetime.begin(engine.executable(), currentRegion());
    var job =
        new SwingWorker<PreparedReview, Void>() {
          @Override
          protected PreparedReview doInBackground() throws Exception {
            return captureReview(selected, engine, configuration, name, target, remembered);
          }

          @Override
          protected void done() {
            completePreparation(request, this);
          }
        };
    preparationWorker = job;
    updateButtons();
    job.execute();
  }

  private PreparedReview captureReview(
      MutationReview.Mode selected,
      Engine engine,
      Path configuration,
      String name,
      CommandTarget target,
      SiteState remembered)
      throws Exception {
    // A review reads server keys, so the server file must be outside the site.
    var refusal = ServerFileLocation.refusal(site, configuration, false);
    if (refusal != null) throw new SiteRefusal(refusal);
    var id = target.id();
    var frozen = capture.capture(selected, engine, site, configuration, name, id);
    verifySelectedArtifact(target, frozen);
    var serverNotice =
        ServerChoices.changedSince(
            remembered, frozen.config(), frozen.server().name(), facts(frozen));
    var snapshotAge =
        frozen.planMetadata().map(plan -> SnapshotAge.describe(site, plan.snapshot())).orElse("");
    boolean applying = selected == MutationReview.Mode.APPLY;
    var record =
        applying
            ? site.resolve(".ae/plans").resolve(id).resolve("manifest.json")
            : site.resolve("receipts").resolve(id).resolve("receipt.json");
    return new PreparedReview(
        frozen,
        serverNotice,
        snapshotAge,
        CommandDefaults.modified(record),
        applying ? priorApply(frozen, name, id) : PriorApply.NONE);
  }

  private static void verifySelectedArtifact(CommandTarget target, MutationReview frozen)
      throws SiteRefusal, MutationReview.ReviewException {
    if (target.version() == null) return;
    if (frozen.mode() == MutationReview.Mode.APPLY) {
      var current = PlanInspection.inspect(target.site(), target.id());
      if (target.changed(current.version()))
        throw new SiteRefusal(CommandForm.APPLY.selectionChangedReason());
      // Match the read to the capture before publishing it. The run revalidates the capture
      // again at launch, including the manifest and every file it recorded for this plan.
      frozen.checkInputs();
    } else {
      var record = Path.of("receipts", target.id(), "receipt.json").toString();
      var fingerprint = frozen.receiptFileFingerprints().get(record);
      if (fingerprint == null || target.changed("sha256:" + fingerprint))
        throw new SiteRefusal(CommandForm.ROLLBACK.selectionChangedReason());
    }
  }

  private PriorApply priorApply(MutationReview frozen, String name, String id) {
    var receipts = frozen.receiptStore().receipts();
    var earlier =
        receipts.stream()
            .filter(receipt ->
                id.equals(receipt.planId())
                    && name.equals(receipt.server())
                    && receipt.kind().equals("apply")
                    && (receipt.state().equals("done") || receipt.state().equals("rolled_back")))
            .max(Comparator.comparing(receipt -> receipt.id()));
    if (earlier.isEmpty()) return PriorApply.NONE;

    var apply = earlier.get().id();
    // A finished rollback counts even if the engine stopped before updating the Apply receipt.
    var rollback =
        receipts.stream()
            .filter(receipt ->
                apply.equals(receipt.rollsBack())
                    && receipt.kind().equals("rollback")
                    && receipt.state().equals("done"))
            .max(Comparator.comparing(receipt -> receipt.id()));
    if (rollback.isPresent()) {
      var receipt = rollback.get().id();
      var date = modified(site.resolve("receipts").resolve(receipt).resolve("receipt.json"));
      return new PriorApply("", new RolledBack(apply, receipt, date));
    }
    return earlier.get().state().equals("done")
        ? new PriorApply(apply, null)
        : new PriorApply("", new RolledBack(apply, null, null));
  }

  private void completePreparation(
      Preparation request, SwingWorker<PreparedReview, Void> completed) {
    preparationWorker = null;
    Reviewed reviewed = null;
    try {
      if (lifetime.accepts(request)) reviewed = showPreparedReview(request, completed.get());
    } catch (ExecutionException ex) {
      showPreparationFailure(ex.getCause());
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      setDetails("Review was interrupted.");
    } catch (CancellationException ex) {
      setDetails("Review was cancelled.");
    } finally {
      lifetime.finishPreparation(request);
    }
    if (closed) return;
    updateButtons();
    if (reviewed != null) focusReviewCancel(reviewed);
  }

  private Reviewed showPreparedReview(Preparation request, PreparedReview review) {
    var current = currentReviewInputs();
    var command = review.command();
    var inputs = request.inputs(command, current);
    var changed = inputs.changedTo(current);
    if (changed != null) {
      lifetime.finishPreparation(request);
      endReview(changed.reason());
      return null;
    }
    var reads = followReads(command, inputs.region());
    var reviewed = lifetime.publish(request, command, inputs, reads.invocations());
    if (reviewed == null) return null;
    // The review includes the edits already made. Waiting choices may replace later inputs.
    edited.clear();
    if (reviewed.check() != null) runCheck(reviewed.check());
    lockInputs(true);
    inputFields.setVisible(false);
    setDetails(reviewDetails(command));
    presentReview(review);
    showFollowReads(reads);
    return reviewed;
  }

  private String reviewDetails(MutationReview frozen) {
    var server = frozen.server();
    return frozen.invocation().preview()
        + "\n\nServer: "
        + server.name()
        + "\nLoopback port: "
        + server.port()
        + "\nSandbox: "
        + server.sandbox()
        + "\nSites: "
        + server.sites()
        + "\nPlan or receipt: "
        + frozen.artifact()
        + metadata(frozen)
        + "\n\n"
        + LEFT_OUT
        + " File hashes can reveal changes, but cannot prove who created a file or which world it"
        + " belongs to. The server may change before this runs. The engine checks again. Refusal,"
        + " failure or cancellation can happen after some changes; a staged command may change only"
        + " part of the world.";
  }

  private void showPreparationFailure(Throwable problem) {
    if (problem instanceof SiteRefusal refused) {
      setDetails(refused.getMessage());
      return;
    }
    String general = "Review could not be prepared. Check the inputs and local files.";
    if (!(problem instanceof MutationReview.ReviewException failure)) {
      setDetails(general);
      return;
    }
    inspectionNeeded = failure.reason() == MutationReview.Failure.RECONCILIATION_REQUIRED;
    setDetails(
        switch (failure.reason()) {
          case LINK -> failure.getMessage();
          case LIMIT -> failure.getMessage() + "\n\n" + LIMIT_LEFT_OUT;
          case CHANGED ->
              "A file changed while Studio was preparing the review. Review the command again.";
          case INVALID_CONFIGURATION ->
              "Server configuration is invalid or unavailable for this operation.";
          case INVALID_ARTIFACT ->
              mode == MutationReview.Mode.APPLY
                  ? "The selected plan or receipt could not be read. Choose another file and review the"
                      + " command again."
                  : failure.getMessage();
          case LATER_STAGE ->
              "A later stage is still applied. Choose its receipt or roll back all completed"
                  + " stages.";
          case RECONCILIATION_REQUIRED ->
              "Earlier receipts or the ownership index need repair. Inspect the site's records"
                  + " before reviewing another world command. Studio has not repaired them.";
          case INVALID_INPUT -> "Check the paths, server name, and full plan or receipt ID.";
          default -> general;
        });
  }

  private void focusReviewCancel(Reviewed reviewed) {
    if (lifetime.current() != reviewed) return;
    var window = dialog();
    if (window == null || window.isFocused()) {
      focusReviewCancel.accept(closeButton());
      return;
    }
    window.addWindowFocusListener(
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent event) {
            window.removeWindowFocusListener(this);
            if (lifetime.current() == reviewed) focusReviewCancel.accept(closeButton());
          }
        });
  }

  @Override
  public void dismiss() {
    if (!busyDialog()) super.dismiss();
  }

  boolean busyDialog() {
    if (shown != null && shown.running() || rehearsal != null) return true;
    for (int i = 0; i < history.getItemCount(); i++)
      if (history.getItemAt(i).running()) return true;
    return false;
  }

  @FunctionalInterface
  interface Completed {
    void accept(OperationFollowThrough.Operation operation, boolean refresh, long settlement);
  }

  /// Takes a finished command the engine reported as done to whoever carries it through.
  void onCompleted(Completed completed) {
    this.completed = java.util.Objects.requireNonNull(completed);
  }

  /// The follow-through of a finished run, or null when the engine did not report it done or Studio
  /// lost track of it: then what changed is for recovery, not for a check.
  private static OperationFollowThrough.Operation followThrough(
      MutationRuns.Run run, List<Invocation> reads) {
    var evidence = run.evidence().orElse(null);
    if (run.ownershipUnresolved()
        || evidence == null
        || evidence.status() != MutationEvidence.Status.CONSISTENT) return null;
    var review = run.review();
    var result =
        MutationOutcome.interpret(
            run.observation().orElseThrow(),
            review.mode(),
            review.artifact(),
            review.server().name());
    if (result.status() != MutationOutcome.Status.REPORTED_SUCCESS) return null;
    var receipts = new java.util.LinkedHashSet<String>();
    var events = result.reportedEvents();
    if (events != null) {
      for (var stage : events.reportedStages())
        if (stage.receiptId() != null) receipts.add(stage.receiptId());
      var terminal = events.reportedTerminal();
      if (terminal != null && terminal.receiptId() != null) receipts.add(terminal.receiptId());
    }
    boolean apply = review.mode() == MutationReview.Mode.APPLY;
    String plan = apply ? review.artifact() : review.receiptMetadata().orElseThrow().planId();
    return new OperationFollowThrough.Operation(
        apply,
        review.server().name(),
        reads,
        java.util.List.copyOf(receipts),
        review.executable(),
        review.site(),
        plan,
        review.planMetadata().map(p -> p.snapshot()).orElse(null),
        reads.isEmpty() ? null : review.readTarget(),
        evidence.reversals());
  }

  private static boolean savedResultMatches(MutationRuns.Run run) {
    return run.evidence().map(e -> e.status() == MutationEvidence.Status.CONSISTENT).orElse(false);
  }

  private static boolean needsRecovery(MutationRuns.Run run) {
    if (run == null || run.running()) return false;
    if (run.terminationWasUnconfirmed()) return true;
    var review = run.review();
    var outcome =
        MutationOutcome.interpret(
            run.observation().orElseThrow(),
            review.mode(),
            review.artifact(),
            review.server().name());
    var events = outcome.reportedEvents();
    return outcome.status() == MutationOutcome.Status.REPORTED_SUCCESS && !savedResultMatches(run)
        || events != null
            && !events.reportedStages().isEmpty()
            && outcome.status() != MutationOutcome.Status.REPORTED_SUCCESS;
  }

  private record FollowReads(List<Invocation> invocations, String note) {}

  /// Builds the reads that follow the reviewed command: the site's region on the same server,
  /// through the same servers file and engine. Without a saved region or with another engine chosen
  /// since, none are offered and the result says the world was not read.
  private FollowReads followReads(MutationReview frozen, SiteState.Region region) {
    var engine = engines.current().filter(e -> e.executable().equals(frozen.executable()));
    if (engine.isEmpty())
      return new FollowReads(
          List.of(),
          "The engine changed since this review, so Studio cannot read the world afterwards.");
    if (region == null)
      return new FollowReads(
          List.of(),
          "No world region is saved for this site, so fetch the world afterwards to see the"
              + " result.");
    if (!sameDimension(region.dimension(), dimension(frozen)))
      return new FollowReads(
          List.of(),
          "The saved region is in "
              + region.dimension()
              + ", not the dimension of this command, so fetch the world afterwards.");
    try {
      var reads =
          FetchWorld.invocations(
              engine.orElseThrow(),
              frozen.site(),
              frozen.config(),
              frozen.server().name(),
              region.dimension(),
              org.assemblyengine.studio.contracts.TileGrid.argument(
                  region.chunkX(), region.chunkZ(), region.countX(), region.countZ()));
      String note =
          frozen.mode() == MutationReview.Mode.APPLY
              ? ""
              : "With a supported engine, Studio then compares saved block samples with the original"
                  + " block states at rollback positions. The comparison uses local files.";
      return new FollowReads(reads, note);
    } catch (IllegalArgumentException unusable) {
      return new FollowReads(
          List.of(), "The saved region cannot be read again, so fetch the world afterwards.");
    }
  }

  private void showFollowReads(FollowReads reads) {
    if (!reads.invocations().isEmpty()) {
      followCommand.review("Then read the world (no changes)", 1, 1);
      followCommand.show(CommandConfirmation.commands(reads.invocations()));
      followCommand.setDetails(
          reads.invocations().stream()
              .map(Invocation::preview)
              .collect(java.util.stream.Collectors.joining("\n\n")));
    }
    say(followNote, reads.note());
  }

  /// The dimension the reviewed plan or receipt names, or null when neither says.
  private static String dimension(MutationReview frozen) {
    return frozen
        .planMetadata()
        .map(org.assemblyengine.studio.artifacts.MutationArtifactInspection.Plan::dimension)
        .or(() ->
            frozen
                .receiptMetadata()
                .map(
                    org.assemblyengine.studio.artifacts.MutationArtifactInspection.Receipt
                        ::dimension))
        .orElse(null);
  }

  private static boolean sameDimension(String region, String command) {
    if (command == null) return true;
    return region.replaceFirst("^minecraft:", "").equals(command.replaceFirst("^minecraft:", ""));
  }

  private void presentReview(PreparedReview review) {
    var frozen = review.command();
    boolean apply = frozen.mode() == MutationReview.Mode.APPLY;
    var target = reviewedPlan(frozen);
    var prior = review.priorApply();
    facts.showReview(
        frozen,
        review.snapshotAge(),
        target.map(planConfirmation).orElse(""),
        target.map(planNotice).orElse(""),
        review.recordDate(),
        prior.activeReceipt(),
        prior.reversed() == null ? "" : rolledBack(prior.reversed()),
        fetchFirst,
        review.serverNotice());
    summary.setVisible(false);
    commandBlock.review(apply ? "Apply" : "Roll back", apply ? 2 : 1, apply ? 2 : 1);
    commandBlock.show(CommandConfirmation.commands(java.util.List.of(frozen.invocation())));
    if (apply) {
      var rehearsal = frozen.dryRunInvocation();
      dryCommand.review("Dry run (optional)", 1, 2);
      dryCommand.show(CommandConfirmation.commands(java.util.List.of(rehearsal)));
      dryCommand.setDetails(rehearsal.preview());
    }
    acknowledge.setText(
        "<html>I have reviewed the command and understand it changes the world."
            + (!frozen.server().sandbox() ? "<br>Studio cannot roll it back." : "")
            + "</html>");
  }

  private void updateStage() {
    var run = shown;
    int last = run == null ? 0 : run.lastReportedStage();
    stageProgress.setVisible(last > 0);
    if (last == 0) {
      progress.setCount(0, java.util.OptionalLong.empty(), "stages", false);
      return;
    }
    int total = run.review().planMetadata().orElseThrow().stageUnits().size();
    progress.setCount(last, java.util.OptionalLong.of(total), "stages", false);
    stageProgress.setText("Stage " + last + " of " + total + " finished");
  }

  private void dryRun() {
    var reviewed = admit(MutationAdmission::dryRun);
    if (reviewed == null) return;
    var frozen = reviewed.command();
    var rememberServer =
        serverInputs.reserveChoice(frozen.config(), frozen.server().name(), facts(frozen), true);
    var command = new org.assemblyengine.studio.cli.ApplyDryRun();
    try {
      var entry =
          localRuns.submit(
              "applyDryRun",
              frozen.dryRunInvocation(),
              new LocalCommandPanel.Run() {
                public org.assemblyengine.studio.cli.CommandReport run(Invocation invocation) {
                  try {
                    frozen.checkInputs();
                  } catch (MutationReview.ReviewException ex) {
                    return new org.assemblyengine.studio.cli.CommandReport(
                        ex.reason() == MutationReview.Failure.LINK
                                || ex.reason() == MutationReview.Failure.LIMIT
                            ? ex.getMessage()
                            : INPUTS_CHANGED,
                        "",
                        "");
                  }
                  SwingUtilities.invokeLater(rememberServer);
                  return command.run(invocation);
                }

                public void cancel() {
                  command.cancel();
                }
              },
              120_000);
      rehearsal = entry;
      dryDetails.removeAll();
      dry.setText("Apply dry run");
      say(dryResult, "Dry run: asking the server…");
      observeDryRun(entry, reviewed);
    } catch (IllegalStateException ex) {
      say(dryResult, "The dry run could not start.");
      dryDetails.removeAll();
      dryDetails.add(ProblemDetails.disclosure("mutationDryDetails", ex.toString()));
    }
    updateButtons();
  }

  private void observeDryRun(LocalCommandRuns.Entry entry, Reviewed reviewed) {
    Runnable listener =
        new Runnable() {
          public void run() {
            SwingUtilities.invokeLater(() -> {
              if (entry.running()) return;
              entry.unsubscribe(this);
              if (entry != rehearsal) return;
              // Keep the activity pending until the EDT receives its result. A fast command can
              // finish before a second activation, or before its completion listener is installed.
              rehearsal = null;
              if (closed) return;
              if (lifetime.current() == reviewed) showDryResult(entry);
              updateButtons();
            });
          }
        };
    entry.subscribe(listener);
    listener.run();
  }

  private void showDryResult(LocalCommandRuns.Entry entry) {
    var report = entry.report();
    String result =
        entry.releaseBlocked()
            ? "The dry run may still be running. Check and stop it and its child processes before trying again."
            : report == null ? "No result was reported." : report.headline();
    if (report != null) {
      if (entry.dryRunCanRetry()) dry.setText("Retry");
      boolean succeeded =
          !entry.releaseBlocked()
              && report.observation() instanceof org.assemblyengine.studio.cli.CommandReport.DryRun;
      dryDetails.add(
          succeeded
              ? ProblemDetails.outcome("mutationDryDetails", entry.resultText())
              : ProblemDetails.disclosure("mutationDryDetails", entry.resultText()));
    }
    say(dryResult, "Dry run: " + Dates.format(Instant.now()) + ". " + result);
  }

  private void submit() {
    var confirmed = admit(MutationAdmission::write);
    if (confirmed == null) return;
    try {
      var reviewed = confirmed.command();
      var reads = confirmed.followReads();
      var choice =
          reads.isEmpty()
              ? ReadChoice.NONE
              : followUp.isSelected() ? ReadChoice.AFTER_COMMAND : ReadChoice.LATER;
      var rememberServer =
          serverInputs.reserveChoice(
              reviewed.config(), reviewed.server().name(), facts(reviewed), false);
      var recipient = completed;
      var run =
          runs.submit(
              reviewed,
              choice,
              SwingUtilities::invokeLater,
              settled -> publishCompleted(settled, reads, recipient));
      run.validated().thenRunAsync(rememberServer, SwingUtilities::invokeLater);
      shown = run;
      followingRun = true;
      lifetime.discard();
      showRun(run);
      lockInputs(true);
      refreshHistory(run);
    } catch (IllegalStateException ex) {
      setDetails(
          "An Apply or Roll back command is already running for this site. Wait for it to finish.");
    }
    updateButtons();
  }

  private static void publishCompleted(
      MutationRuns.Run run, List<Invocation> reads, Completed recipient) {
    var operation = followThrough(run, reads);
    if (operation != null)
      recipient.accept(
          operation, run.readChoice() == ReadChoice.AFTER_COMMAND, run.settlementOrder());
  }

  private void refreshHistory(MutationRuns.Run preferred) {
    if (closed) return;
    long ticket = ++historyGeneration;
    if (historyWorker != null) historyWorker.cancel(true);
    historyWorker =
        new SwingWorker<>() {
          protected java.util.List<MutationRuns.Run> doInBackground() throws Exception {
            var canonical = runs.ownership().resolve(site);
            var all = new java.util.ArrayList<>(runs.historyForCanonical(canonical));
            for (var run : runs.history(site)) if (!all.contains(run)) all.add(run);
            return all;
          }

          protected void done() {
            if (closed || ticket != historyGeneration || isCancelled()) return;
            try {
              showHistory(get(), preferred);
            } catch (Exception e) {
              if (lifetime.idle())
                setDetails(
                    "Cannot resolve the site for session history. Check the site and refresh.");
            }
          }
        };
    historyWorker.execute();
  }

  private void showHistory(java.util.List<MutationRuns.Run> all, MutationRuns.Run preferred) {
    if (shown != null && !all.contains(shown)) historyEvicted = true;
    rebuildingHistory = true;
    try {
      history.removeAllItems();
      for (var run : all) {
        history.addItem(run);
        observeCompletion(run);
      }
      if (preferred != null && all.contains(preferred)) {
        history.setSelectedItem(preferred);
        historyEvicted = false;
      } else if (shown != null && all.contains(shown)) history.setSelectedItem(shown);
      else if (!all.isEmpty()) history.setSelectedIndex(all.size() - 1);
    } finally {
      rebuildingHistory = false;
    }
    earlierRuns.setVisible(!all.isEmpty());
    shown = (MutationRuns.Run) history.getSelectedItem();
    if (lifetime.idle()) showHistorySelection(preferred);
    updateButtons();
  }

  private void observeCompletion(MutationRuns.Run run) {
    if (!run.running() || !observed.add(run)) return;
    run.completion()
        .thenRun(() ->
            SwingUtilities.invokeLater(() -> {
              observed.remove(run);
              if (!closed) refreshHistory(null);
            }));
  }

  private void showHistorySelection(MutationRuns.Run preferred) {
    if (shown == null) {
      if (historyEvicted)
        setDetails("The selected result is no longer listed. Review a command to start again.");
      else lockInputs(false);
      return;
    }
    followingRun =
        followingRun || preferred != null || shown.running() || shown.ownershipUnresolved();
    if (followingRun) {
      showRun(shown);
      return;
    }
    inputFields.setVisible(true);
    lockInputs(false);
    summary.setVisible(false);
    previewInputs();
  }

  private void showRun(MutationRuns.Run run) {
    shown = run;
    inputFields.setVisible(false);
    lockInputs(siteBusy());
    var status =
        run.running()
            ? (run.collectingEvidence()
                ? "Reading saved receipts and the ownership index. Wait for this to finish."
                : "Running, then reading saved receipts. Cancel asks the command to stop, but cannot undo changes already made.")
            : outcome(run);
    var review = run.review();
    commandBlock.review(review.mode() == MutationReview.Mode.APPLY ? "Apply" : "Roll back", 1, 1);
    commandBlock.show(CommandConfirmation.commands(java.util.List.of(review.invocation())));
    setDetails(
        (historyEvicted
                ? "The previous result is no longer listed. Showing another saved result.\n\n"
                : "")
            + "Saved command result. This does not prove the world's current state.\n"
            + status
            + "\n\nCommand:\n"
            + review.invocation().preview()
            + "\n\nServer: "
            + review.server().name()
            + "\nLoopback port: "
            + review.server().port()
            + "\nSandbox: "
            + review.server().sandbox()
            + "\nSites: "
            + review.server().sites()
            + "\nPlan or receipt: "
            + review.artifact()
            + metadata(review));
    boolean applying = review.mode() == MutationReview.Mode.APPLY;
    String name = applying ? "Apply" : "Roll back";
    reportedReceipt = null;
    recorded = null;
    outcomeBanner.removeAll();
    if (run.running())
      say(
          summary,
          (applying
                  ? "Applying " + FrozenReviewFacts.changes(review) + " to "
                  : "Rolling back cells on ")
              + review.server().name()
              + review
                  .planMetadata()
                  .filter(p -> p.staged())
                  .map(p -> "\nStages: " + p.stageUnits().size())
                  .orElse("")
              + "\nSending cells to the server\nStopping does not undo cells the server has already changed.");
    else showCompletedRun(run, name);
    summary.setVisible(true);
    updateButtons();
  }

  private void showCompletedRun(MutationRuns.Run run, String name) {
    var result = reportedOutcome(run);
    boolean lost = run.ownershipUnresolved(),
        success = result.status() == MutationOutcome.Status.REPORTED_SUCCESS;
    boolean recover = needsRecovery(run);
    outcomeBanner.add(
        Banner.inline(
            recover ? Banner.Kind.WARN : success ? Banner.Kind.INFO : Banner.Kind.ERROR,
            lost
                ? "Studio lost track of this command"
                : run.terminationWasUnconfirmed()
                    ? "The command stopped. Its outcome is unknown."
                    : success
                        ? "The engine reported completion"
                        : name + " stopped before it finished",
            null,
            null));
    if (success && recover) recorded = "Review the saved command results.";
    else if (success)
      recorded =
          name
              + " recorded"
              + run.evidence().map(seen -> " on " + Dates.format(seen.observedAt())).orElse("")
              + ".";
    showCompletedGuidance(run, name, result, liveVerificationGuidance(run));
  }

  private static MutationOutcome.Result reportedOutcome(MutationRuns.Run run) {
    var review = run.review();
    return MutationOutcome.interpret(
        run.observation().orElseThrow(), review.mode(), review.artifact(), review.server().name());
  }

  private void showCompletedGuidance(
      MutationRuns.Run run, String name, MutationOutcome.Result result, Optional<String> live) {
    var report = ReportedResult.from(result, run.review());
    reportedReceipt = report.receipt();
    displayedVerification = live;
    say(summary, guidance(run, name, result.status(), live) + report.text());
  }

  private Optional<String> liveVerificationGuidance(MutationRuns.Run run) {
    if (!hasReviewedReads(run) || !ownsVerification.test(run)) return Optional.empty();
    var reason = actions.unavailableReason("operation.verify");
    return Optional.of(reason == null ? "Use Check completed operation." : reason);
  }

  private void verificationAvailabilityChanged() {
    if (closed || !showingRun() || shown.running()) return;
    var live = liveVerificationGuidance(shown);
    if (live.equals(displayedVerification)) return;
    var name = shown.review().mode() == MutationReview.Mode.APPLY ? "Apply" : "Roll back";
    showCompletedGuidance(shown, name, reportedOutcome(shown), live);
    fit();
  }

  private static boolean hasReviewedReads(MutationRuns.Run run) {
    return run.readChoice() == ReadChoice.AFTER_COMMAND || run.readChoice() == ReadChoice.LATER;
  }

  /// Process output can identify a receipt even when its local evidence still needs recovery.
  private record ReportedResult(String receipt, String text) {
    static ReportedResult from(MutationOutcome.Result result, MutationReview review) {
      var events = result.reportedEvents();
      if (events == null) return new ReportedResult(null, "");
      var terminal = events.reportedTerminal();
      String receipt = terminal == null ? null : terminal.receiptId();
      var text = new StringBuilder(terminalText(terminal, result.status(), review.server().name()));
      if (review.mode() != MutationReview.Mode.APPLY)
        RollbackReport.appendProcess(text, result, false);
      var stages = events.reportedStages();
      if (!stages.isEmpty()) {
        if (receipt == null) receipt = stages.getLast().receiptId();
        text.append("\nFinished stages: ")
            .append(
                stages.stream()
                    .map(s -> Long.toString(s.stage() + 1))
                    .collect(java.util.stream.Collectors.joining(", ")));
      }
      return new ReportedResult(receipt, text.toString());
    }

    private static String terminalText(
        MutationEvents.Terminal terminal, MutationOutcome.Status status, String server) {
      if (terminal == null) return "";
      if (!terminal.findings().isEmpty())
        return "\nEngine output: " + terminal.findings().getFirst().message();
      if (terminal.faultMessage() != null) return "\nEngine output: " + terminal.faultMessage();
      if (status != MutationOutcome.Status.REPORTED_SUCCESS) return "";
      String text = "\nServer: " + server;
      if (terminal.receiptId() != null)
        text += "\nReceipt: " + CommandDefaults.shortId(terminal.receiptId());
      if (terminal.rollsBack() == null && terminal.cells() != null)
        text +=
            "\nThe engine reported "
                + RollbackReport.cells(terminal.cells())
                + " in the Apply request.";
      return text;
    }
  }

  /// Lost ownership and incomplete evidence take precedence over a reported success.
  private static String guidance(
      MutationRuns.Run run, String name, MutationOutcome.Status status, Optional<String> live) {
    var review = run.review();
    if (run.ownershipUnresolved())
      return name
          + " may still be running on "
          + review.server().name()
          + ". Check and stop the command and its child processes before trying again. Its output does not prove what changed in the world.";
    if (needsRecovery(run))
      return "Inspect the saved command results before trying again. Studio could not"
          + " confirm the complete report against the saved receipts.";
    if (status != MutationOutcome.Status.REPORTED_SUCCESS)
      return "Some cells may already have changed on "
          + review.server().name()
          + ". Nothing here proves what the world holds now.";
    if (hasReviewedReads(run))
      return MutationEventDisplay.readChoice(run.readChoice())
          + live.map(text -> " " + text).orElse("");
    boolean applying = review.mode() == MutationReview.Mode.APPLY;
    return applying
        ? "This report does not prove the world's current state. Fetch a world snapshot and check the Apply receipt."
        : "This result has no block comparison. Fetch a world snapshot to inspect the affected region.";
  }

  private void previewInputs() {
    if (engines.current().isEmpty()
        || config.getText().isBlank()
        || server.getText().isBlank()
        || artifact.getText().isBlank()) {
      commandBlock.show("Choose the server and plan or receipt to see the command.", "");
      commandBlock.setDetails("");
      return;
    }
    try {
      var args = new java.util.ArrayList<String>();
      args.add("--json");
      args.add(mode == MutationReview.Mode.APPLY ? "apply" : "rollback");
      if (mode != MutationReview.Mode.APPLY && stagedRollback.isSelected()) args.add("--stage");
      args.add(artifact.getText());
      args.add("--servers");
      args.add(Path.of(config.getText()).toString());
      args.add("--server");
      args.add(server.getText());
      var engine = engines.current().orElseThrow();
      var invocation =
          new org.assemblyengine.studio.cli.Invocation(engine.executable(), site, args, engine);
      commandBlock.review(mode == MutationReview.Mode.APPLY ? "Apply" : "Roll back", 1, 1);
      commandBlock.show(CommandConfirmation.commands(java.util.List.of(invocation)));
      commandBlock.setDetails(invocation.preview());
    } catch (RuntimeException invalid) {
      commandBlock.show("Choose a valid servers file.", "");
      commandBlock.setDetails("");
    }
  }

  private String metadata(MutationReview review) {
    if (review.planMetadata().isPresent()) {
      var p = review.planMetadata().orElseThrow();
      return "\nRecorded dimension: "
          + p.dimension()
          + "\nRecorded cells: "
          + p.cells()
          + (p.staged()
              ? "\nRecorded stages: "
                  + p.stageUnits().size()
                  + "\nUnit counts by stage: "
                  + p.stageUnits()
              : "")
          + "\nBlocking findings recorded: "
          + p.blocking()
          + (p.staged()
              ? "\nStage counts describe the stored plan, not the scope that will execute."
              : "");
    }
    if (review.receiptMetadata().isPresent()) {
      var r = review.receiptMetadata().orElseThrow();
      return "\nRecorded receipt kind/state: "
          + r.kind()
          + " / "
          + r.state()
          + "\nOriginal server: "
          + r.originalServer()
          + "\nSelected server: "
          + review.server().name()
          + "\nRecorded plan: "
          + r.planId()
          + "\nRecorded dimension: "
          + r.dimension()
          + "\nOriginal Apply request: "
          + (r.cells().isPresent()
              ? RollbackReport.cells(r.cells().getAsLong())
              : "Cell count unknown")
          + "\nRecorded stage: "
          + (r.stage().isPresent() ? Long.toString(r.stage().getAsLong() + 1) : "Not recorded")
          + "\nLive review present: "
          + r.liveReviewPresent()
          + (review.mode() == MutationReview.Mode.ROLLBACK_STAGED ? reviewedStages(review) : "");
    }
    return "";
  }

  private static String reviewedStages(MutationReview review) {
    var text = new StringBuilder("\nOriginal Apply receipts in rollback order");
    for (var stage : review.rollbackScope().orElseThrow().stages())
      text.append('\n')
          .append(stage.label())
          .append(" · ")
          .append(stage.receipt())
          .append(" · ")
          .append(
              stage.cells().isPresent()
                  ? RollbackReport.cells(stage.cells().getAsLong())
                  : "cell count unknown");
    return text.toString();
  }

  private String outcome(MutationRuns.Run run) {
    var result =
        MutationOutcome.interpret(
            run.observation().orElseThrow(),
            run.review().mode(),
            run.review().artifact(),
            run.review().server().name());
    var text = new StringBuilder(result.summary());
    var observation = run.observation().orElseThrow();
    if (observation.cancellationRequested()) text.append("\nCancellation was requested.");
    if (observation.deadlineReached()) text.append("\nThe local time limit was reached.");
    MutationEventDisplay.appendReport(text, result, run.review().mode());
    run.evidence()
        .ifPresent(evidence -> {
          text.append("\n\nLocal records read at ").append(evidence.observedAt());
          text.append("\n").append(evidence.reason());
          if (evidence.store() != null)
            text.append("\nReceipt store: ").append(evidence.store().status());
          if (evidence.index() != null)
            text.append("\nOwnership index: ").append(evidence.index().status());
          for (var event : evidence.events())
            text.append("\n")
                .append(event.receiptId())
                .append(": ")
                .append(event.status())
                .append("; ")
                .append(event.reason());
          text.append("\nNew receipt IDs (origin unknown): ")
              .append(evidence.newReceipts().stream().limit(32).toList());
          text.append("\nChanged receipt files (origin unknown): ")
              .append(evidence.changedReceipts().stream().limit(32).toList());
          if (evidence.newReceipts().size() > 32 || evidence.changedReceipts().size() > 32)
            text.append("\nOnly the first 32 IDs in each list are shown.");
          text.append(
              "\nThese saved results may be out of date. Files and the world may have changed since this command ran.");
        });
    return text.append(
            "\nThese process reports do not prove the current world or receipt state. Inspect the site's receipts and fetch a world snapshot to check them. If the command may still be running, check and stop it and its child processes before trying again.")
        .toString();
  }

  void close() {
    if (closed) return;
    closed = true;
    progressTimer.stop();
    lifetime.discard();
    if (preparationWorker != null) preparationWorker.cancel(true);
    if (historyWorker != null) historyWorker.cancel(true);
    unsubscribeAvailability.run();
    unsubscribeEngine.run();
    updateButtons();
  }
}
