package org.assemblyengine.studio.workspace.worldchange;

import java.awt.Component;
import java.awt.event.ActionListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.ServerInputs;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationAdmission.Activity;
import org.assemblyengine.studio.workspace.worldchange.MutationAdmission.Refusal;
import org.assemblyengine.studio.workspace.worldchange.MutationAdmission.ReviewInputs;
import org.assemblyengine.studio.workspace.worldchange.MutationReviewLifetime.Check;
import org.assemblyengine.studio.workspace.worldchange.MutationReviewLifetime.Preparation;
import org.assemblyengine.studio.workspace.worldchange.MutationReviewLifetime.Reviewed;
import org.jspecify.annotations.Nullable;

/// A review window; submitted operations belong to the application, not this panel.
///
/// The command runs with the workspace's engine. The review captures it with the other inputs, so a
/// change to the engine's file before the run is caught like a change to the site.
///
/// A frozen review starts on Cancel, and Return never sends the command.
///
/// Only [#submit()] starts an Apply or Roll back, behind `admit(MutationAdmission::write)`, and
/// only the Dry run button starts a dry run, behind `admit(MutationAdmission::dryRun)`. Both gates
/// stay in this class beside the buttons they serve. The parts this panel hands work to never
/// submit a command themselves: [ReviewDryRun] runs only the review the gate admitted.
public final class MutationPanel extends DialogScaffold {
  public interface Capture {
    MutationReview capture(
        MutationReview.Mode mode, Engine engine, Path site, Path config, String server, String id)
        throws Exception;
  }

  private final Path site;
  private final MutationRuns runs;
  private final ReviewPreparation preparation;
  private final Consumer<JButton> focusReviewCancel;
  private final WorkspaceEngine engines;
  private final Runnable unsubscribeEngine;
  private final Prose engineLine = Prose.small("", "text-secondary");
  private final JButton chooseEngine = Buttons.secondary("Choose engine…");
  private final MutationReview.Mode mode;
  private final MutationInputs inputs;
  private final ReviewDryRun dryRun;
  private final FrozenReviewFacts facts = new FrozenReviewFacts();
  private final JButton output = Buttons.secondary("Show output");
  private final JButton fetchFirst = Buttons.secondary("Fetch world first…");
  private final JButton fetch = Buttons.primary("Fetch world…"),
      receiptButton = Buttons.secondary("Show applied change");
  private final Progress progress = Progress.bar("Sending cells to the server");
  private final JLabel stageProgress = new JLabel();
  private final Timer progressTimer = new Timer(250, e -> updateStage());
  private @Nullable Consumer<String> openReceipt;
  private Function<CommandTarget, String> planConfirmation = plan -> "";
  private Function<CommandTarget, String> planNotice = plan -> "";
  private Supplier<CommandFlow.Inputs> siteUses = () -> CommandFlow.Inputs.UNKNOWN;
  private final MutationReviewLifetime lifetime = new MutationReviewLifetime();
  private @Nullable String reportedReceipt;
  // One way into the view for each finding of the result on show that has cells.
  private final JPanel cellActions = Ui.column(StudioTheme.px("space-4"));
  private @Nullable Consumer<EngineFinding> showFinding;
  private List<EngineFinding> findingsWithCells = List.of();

  private BiFunction<String, @Nullable Instant, String> receiptDate =
      (receipt, modified) -> ArtifactDate.fileTime(modified);
  private final CommandBlock commandBlock = new CommandBlock("mutation");
  // The reads that follow a finished command. They are shown with the review, so the one
  // confirmation covers them, and they are frozen with it: a later change of region or server does
  // not change what runs after this command.
  private final CommandBlock followCommand = new CommandBlock("mutationFollowCommand");

  private final JCheckBox followUp =
      new JCheckBox("Read the world again and check the result when it finishes", true);
  // Why no read follows. What Studio does with the result of one is a detail.
  private final Prose followNote = Prose.small("", "text-secondary");
  private final Prose comparisonNote = Prose.small("", "text-secondary");
  private Completed completed = (operation, refresh, settlement) -> {};
  // Unrelated availability changes can skip parsing engine output when this suffix stays the same.
  private Optional<String> displayedVerification = Optional.empty();
  private OperationFollowThrough.@Nullable State displayedState;
  private Runnable unsubscribeAvailability = () -> {};
  // Exact IDs, paths and commands stay one click away in every step of the form.
  private final Disclosure details;
  private final Prose buttonReason = Prose.small("", "text-secondary");
  private final Prose summary = Prose.of("", "text-primary");
  private final FormLayout.Form inputFields;
  private final MutationHistory history;
  private final MutationRunCheck runCheck = new MutationRunCheck(this::displayingForVerification);
  private final ReviewInputCheck inputCheck = new ReviewInputCheck(this::finishCheck);
  private final ServerInputs serverInputs;
  private final JCheckBox acknowledge = new JCheckBox();
  private final JButton review = Buttons.primary("Review change"),
      edit = Buttons.secondary("Edit inputs"),
      submit = Buttons.primary("Run Apply"),
      cancel = Buttons.secondary("Cancel");
  private final JButton keepRunning = Buttons.secondary("Keep running");
  private MutationRuns.@Nullable Run stopping;
  private @Nullable ActionContext actions;
  private final JButton next = Buttons.secondary("Plan");
  // The one thing to do after the result on show, or null.
  private RunOutcome.@Nullable Step step;
  // How the result on show ended, which heads the dialog, or null while there is no result.
  private @Nullable RunOutcome outcome;
  private String nextAction = "plan.again";
  private boolean inspectionNeeded;
  private MutationRuns.@Nullable Run shown;
  private boolean followingRun;
  private boolean closed;

  /// The current snapshot and block list, which describe an Apply review when it is shown.
  public void siteUses(Supplier<CommandFlow.Inputs> uses) {
    siteUses = Objects.requireNonNull(uses);
  }

  /// A review ends if the saved region changes or Apply would describe a different snapshot or
  /// block list. Refreshed plan details can still be shown on the same Apply review.
  public void siteInputsMayHaveChanged() {
    if (closed) return;
    if (inputFields.isVisible() && inputs.updatePlanNotice(planNotice)) fit();
    var reviewed = lifetime.current();
    if (reviewed == null || endChangedReview()) return;
    var command = reviewed.command();
    if (command.mode() == MutationReview.Mode.APPLY
        && facts.planFreshness(reviewedPlan(command).map(planNotice).orElse(""))) fit();
  }

  /// How the site names a receipt's date: when Studio saw it recorded, or its file date.
  public void receiptDate(BiFunction<String, @Nullable Instant, String> date) {
    receiptDate = Objects.requireNonNull(date);
  }

  /// Supplies the earlier run's provenance for the plan version frozen in an Apply review.
  public void planConfirmation(Function<CommandTarget, String> confirmation) {
    planConfirmation = Objects.requireNonNull(confirmation);
  }

  /// Supplies local plan evidence for both steps of Apply, independently of server setup.
  public void planNotice(Function<CommandTarget, String> notice) {
    planNotice = Objects.requireNonNull(notice);
  }

  public MutationPanel(
      Path site,
      MutationRuns runs,
      MutationReview.Mode initialMode,
      WorkspaceEngine engines,
      Capture capture) {
    this(site, runs, initialMode, engines, capture, JButton::requestFocusInWindow);
  }

  MutationPanel(
      Path site,
      MutationRuns runs,
      MutationReview.Mode initialMode,
      WorkspaceEngine engines,
      Capture capture,
      Consumer<JButton> focusReviewCancel) {
    super(Width.COMPACT, Risk.WORLD_OR_SERVER);
    this.site = site.toAbsolutePath().normalize();
    this.runs = runs;
    this.preparation = new ReviewPreparation(this.site, capture);
    this.focusReviewCancel = focusReviewCancel;
    this.engines = Objects.requireNonNull(engines);
    mode = initialMode;
    history =
        new MutationHistory(
            runs,
            this.site,
            this::selectHistory,
            this::expandHistory,
            new MutationHistory.Loaded() {
              public void loaded(List<MutationRuns.Run> all, MutationRuns.@Nullable Run preferred) {
                showHistory(all, preferred);
              }

              public void unreadable() {
                if (lifetime.idle())
                  setDetails(
                      "Cannot resolve the site for session history. Check the site and refresh.");
              }
            });
    dryRun =
        new ReviewDryRun(
            new LocalCommandRuns(runs.ownership()),
            this::updateButtons,
            reviewed -> lifetime.current() == reviewed);
    configureFields();
    inputs =
        new MutationInputs(
            this.site,
            mode,
            this::canChooseDefaults,
            this::invalidateReview,
            this::serverInputsChanged,
            this::updateButtons);
    inputFields = inputs.form();
    serverInputs = inputs.serverInputs();
    configureCommands();
    details = new Disclosure("Details", "mutationExact", exactParts());
    layoutReview();
    configureDryRun();
    bindRelatedCommands();
    configureButtons();
    bindReviewActions();
    unsubscribeEngine = engines.onChange(() -> SwingUtilities.invokeLater(this::engineChanged));
    showEngine();
    previewInputs();
    updateButtons();
    history.reload(null);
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
    engineLine.setName("mutationEngine");
    summary.setName("mutationSummary");
    chooseEngine.setName("mutationChooseEngine");
    chooseEngine.addActionListener(e -> engines.choose());
  }

  private void configureCommands() {
    summary.setVisible(false);
    acknowledge.setVisible(false);
    buttonReason.setName("mutationRunReason");
    commandBlock.pinned().withDetails("Full arguments, environment and result", engineLine);
    followCommand.pinned().withDetails("Full arguments and environment");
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
    comparisonNote.setName("mutationComparisonNote");
    comparisonNote.setVisible(false);
  }

  /// What the form keeps behind Details: the exact facts, then each command in the order it runs.
  private JComponent exactParts() {
    return FormLayout.form()
        .full(facts.details())
        .full(receiptButton)
        .full(dryRun.effect())
        .full(dryRun.command())
        .full(commandBlock)
        .full(followCommand)
        .full(comparisonNote);
  }

  private void layoutReview() {
    body(
        FormLayout.form()
            .full(inputFields)
            .full(history.caption())
            .full(stageProgress)
            .full(progress)
            .full(summary)
            .full(cellActions)
            .full(facts)
            .full(output)
            .full(dryRun.result())
            .full(dryRun.details())
            .full(dryRun.progress())
            .full(followUp)
            .full(followNote)
            .full(Ui.column(0, details, history.disclosure())));
    acknowledgement(acknowledge);
    buttonNote(buttonReason);
  }

  private void configureDryRun() {
    output.addActionListener(e -> {
      details.setExpanded(true);
      commandBlock.showDetails();
    });
    stageProgress.setName("mutationStageProgress");
    dryRun.button().addActionListener(e -> startDryRun());
  }

  private void bindRelatedCommands() {
    var fetchWorld =
        (ActionListener)
            e -> {
              if (actions != null && !busyDialog()) {
                dismiss();
                MenuBars.dispatch(actions, "server.fetch-world");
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
    next.addActionListener(e -> {
      // The Run pane is behind this window.
      if (RunOutcome.Step.RUN.action().equals(nextAction)) dismiss();
      // The button is only shown once actions are attached.
      MenuBars.dispatch(Objects.requireNonNull(actions), nextAction);
    });
  }

  private void configureButtons() {
    keepRunning.addActionListener(e -> {
      stopping = null;
      updateButtons();
    });
    secondary(
        chooseEngine, next, edit, dryRun.button(), history.refreshButton(), keepRunning, cancel);
    closeLabel("Cancel");
    onDismiss(this::close);
    review.setName("mutationReview");
    edit.setName("mutationEdit");
    submit.setName("mutationSubmit");
    cancel.setName("mutationCancel");
    acknowledge.setName("mutationAcknowledgement");
  }

  private void bindReviewActions() {
    review.addActionListener(e -> prepare());
    edit.addActionListener(e -> {
      if (!canEdit(currentStep(), siteBusy(), dryRun.running())) return;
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

  private void expandHistory(boolean expanded) {
    if (closed) return;
    invalidateReview();
    followingRun = expanded;
    if (shown != null && (expanded || shown.running())) showRun(shown);
  }

  private void selectHistory(MutationRuns.@Nullable Run run) {
    if (closed || run == null) return;
    invalidateReview();
    followingRun = true;
    showRun(run);
  }

  public void onServerRecovery(Consumer<ServerInputs.Recovery> recover) {
    serverInputs.onRecovery(request -> {
      dismiss();
      recover.accept(request);
    });
  }

  /// What the reviewed servers file said of the server, which is what the person confirmed.
  private static SiteState.ServerFacts facts(MutationReview review) {
    return new SiteState.ServerFacts(review.server().sandbox(), review.server().port());
  }

  public void openSelection(CommandForm.Selection selection) {
    if (selection.target() != null) inputs.attachTarget(selection.target());
    open(selection.choices());
  }

  /// Fills the form as it opens, and goes straight to the review when nothing needs reading first.
  /// A notice is something to read before a server is trusted, so the review waits for it.
  void open(CommandDefaults defaults) {
    refreshDefaults(defaults);
    if (defaults.serverChoices().notice() == null && review.isEnabled() && inputs.hasArtifact())
      prepare();
  }

  /// The form's servers file and server inputs.
  public ServerInputs serverInputs() {
    return serverInputs;
  }

  public void useCommandRuns(LocalCommandRuns commands) {
    dryRun.use(commands);
  }

  public void onOpenReceipt(Consumer<String> open) {
    openReceipt = Objects.requireNonNull(open);
  }

  /// @param show brings a finding's cells into view
  public void onShowFinding(Consumer<EngineFinding> show) {
    showFinding = Objects.requireNonNull(show);
  }

  /// Replaces the buttons only when the findings change, so a button keeps the keyboard focus while
  /// the result's other words are refreshed.
  private void offerCells(List<EngineFinding> findings) {
    var placed = findings.stream().filter(finding -> !finding.cells().isEmpty()).toList();
    if (showFinding == null || placed.equals(findingsWithCells)) return;
    findingsWithCells = placed;
    cellActions.removeAll();
    for (var finding : placed) {
      // A finding that names no record is told apart by its code.
      var subject = finding.name() == null ? finding.code() : finding.name();
      var button =
          Buttons.secondary(
              placed.size() == 1 ? "Show in view" : "Show cells of " + subject + " in view");
      button.setName("mutationShowInView");
      button.setActionCommand("scene.show-finding");
      button.setAlignmentX(Component.LEFT_ALIGNMENT);
      button.addActionListener(event -> {
        if (closed) return;
        dismiss();
        // Set before these buttons were made, and never cleared.
        Objects.requireNonNull(showFinding).accept(finding);
      });
      cellActions.add(button);
    }
  }

  LocalCommandRuns commandRunsForTest() {
    return dryRun.runs();
  }

  long historyReadsStartedForTest() {
    return history.readsStartedForTest();
  }

  void attachActions(ActionContext actions) {
    attachActions(actions, null);
  }

  public void attachActions(
      ActionContext actions, @Nullable OperationVerificationCommand verification) {
    if (closed) return;
    unsubscribeAvailability.run();
    this.actions = Objects.requireNonNull(actions);
    runCheck.use(verification);
    unsubscribeAvailability = actions.onAvailabilityChanged(this::verificationAvailabilityChanged);
    verificationAvailabilityChanged();
    updateButtons();
  }

  private boolean displayingForVerification(MutationRuns.Run run) {
    var window = dialog();
    return !closed && shown == run && showingRun() && (window == null || window.isShowing());
  }

  /// Takes the choices the site offers now. While a command is running or its result is on show
  /// they wait for Edit inputs: a roll back makes its own receipt one that can no longer be rolled
  /// back, and taking that receipt out of the field at once would end the result as an edit does.
  /// They wait as well while a review is being prepared or is frozen, and while the site is busy.
  /// The newest that came is taken as soon as the form can choose again, so a form that comes back
  /// never offers what the site had before.
  public void refreshDefaults(CommandDefaults defaults) {
    if (closed) return;
    if (inputs.offer(defaults, showingRun())) endChangedReview();
  }

  /// Whether the form is away and a submitted command, running or finished, is in its place.
  private boolean showingRun() {
    return lifetime.idle() && shown != null && followingRun && !inputFields.isVisible();
  }

  private boolean canChooseDefaults() {
    return !closed && lifetime.idle() && !siteBusy();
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
  @Nullable JButton button(String name) {
    for (var button :
        List.of(chooseEngine, next, edit, history.refreshButton(), cancel, review, submit))
      if (name.equals(button.getName())) return button;
    return null;
  }

  private void lockInputs(boolean locked) {
    inputs.lock(locked);
    chooseEngine.setEnabled(!locked);
  }

  /// A change to the site's files refreshes the server choices, often with the same ones. That must
  /// not wipe a review problem the builder is still reading: a change of a field's text ends it
  /// through the fields' own listeners.
  private void serverInputsChanged() {
    if (lifetime.idle() && summary.isVisible()) updateButtons();
    else invalidateReview();
  }

  // Said once a review has been ended by a fetch or a block list choice. No file changed, and
  // ReviewInputCheck.SITE_CHANGED would send the builder looking for an edit nobody made.
  static final String INPUTS_MOVED = Objects.requireNonNull(Refusal.SITE_INPUTS_CHANGED.reason());

  void inputCheckForTest(ReviewInputCheck.InputCheck check) {
    inputCheck.use(check);
  }

  /// A writer has changed these paths on disk. A new path can change the frozen inventory even when
  /// the review had no file to read there before.
  public void siteFilesWritten(List<Path> paths) {
    if (!closed && lifetime.knownWrite(paths)) endReview(ReviewInputCheck.SITE_CHANGED);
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
  public void siteFilesMayHaveChanged(@Nullable List<Path> paths) {
    if (closed || endChangedReview()) return;
    var check = lifetime.possibleChange(paths);
    if (check == null) return;
    inputCheck.start(check);
    updateButtons();
  }

  /// Decides what a finished check means for the review on show, which may have changed since.
  private void finishCheck(Check check, @Nullable String reason) {
    if (!lifetime.checking(check)) return;
    if (reason != null) {
      endReview(reason);
      return;
    }
    if (endChangedReview()) return;
    var retry = lifetime.checkPassed(check);
    if (retry != null) inputCheck.start(retry);
    else updateButtons();
  }

  private ReviewInputs currentReviewInputs() {
    return new ReviewInputs(
        engines.current().map(Engine::executable).orElse(null),
        inputs.region(),
        mode == MutationReview.Mode.APPLY ? siteUses.get() : CommandFlow.Inputs.UNKNOWN);
  }

  private boolean endChangedReview() {
    var reviewed = lifetime.current();
    if (reviewed == null) return false;
    var changed = reviewed.inputs().changedTo(currentReviewInputs());
    if (changed == null) return false;
    // Every change the inputs can report has its words.
    endReview(Objects.requireNonNull(changed.reason()));
    return true;
  }

  private MutationAdmission admission(@Nullable Reviewed reviewed, Activity activity) {
    if (closed || reviewed == null) return MutationAdmission.unavailable();
    return reviewed.admission(currentReviewInputs(), activity);
  }

  /// A queued event can outlive the enabled state painted by the previous EDT update.
  private @Nullable Reviewed admit(Function<MutationAdmission, @Nullable Refusal> command) {
    var reviewed = lifetime.current();
    var decision = admission(reviewed, currentActivity());
    var refusal = command.apply(decision);
    if (refusal == null) return reviewed;
    // Only a refusal that names a change, which has words, expires a review.
    if (decision.expired()) endReview(Objects.requireNonNull(refusal.reason()));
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
    dryRun.reset();
    inputFields.setVisible(true);
    summary.setVisible(false);
    // The form is back, so it offers what the site has now and not what it had before the run.
    inputs.takeWaiting(showingRun());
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
    inputs.takeWaiting(showingRun());
    Step step = currentStep();
    // Read job state once. A command can finish while the event thread updates the form.
    boolean busy = siteBusy();
    boolean drying = dryRun.running();
    boolean active = shown != null && shown.running();
    var activity = Activity.current(busy || active, drying);
    var admission = admission(lifetime.current(), activity);
    boolean displayingRun = showingRun();

    heading(reviewHeading(step));
    headingKind(step == Step.HISTORY && outcome != null ? WorldChangeResult.kind(outcome) : null);
    updatePrimary(step, activity, admission);
    updateCommands(step, busy, drying);
    dryRun.update(
        lifetime.current() != null && mode == MutationReview.Mode.APPLY, admission.dryRun());
    updateNextStep(busy, active);
    updateStop(active);
    updateProgress(active && followingRun);
    history.updateControls(displayingRun ? shown : null);
    boolean result = displayingRun && !active;
    updateResult(result);
    placeNextStep();
    boolean dryOutcome = lifetime.current() != null && dryRun.hasResult() && !drying;
    closeLabel(result || dryOutcome ? "Close" : "Cancel");
    if (getRootPane() != null) getRootPane().setDefaultButton(defaultButton());
    fit();
  }

  private String reviewHeading(Step step) {
    return switch (step) {
      // This step is the one with a review frozen.
      case CONFIRM ->
          FrozenReviewFacts.heading(Objects.requireNonNull(lifetime.current()).command());
      case INPUTS ->
          mode == MutationReview.Mode.APPLY
              ? "Choose the plan and the server, then review the change."
              : "Choose the applied change and the server, then review the rollback.";
      case HISTORY -> {
        // And this one has a run on show.
        var run = Objects.requireNonNull(shown);
        yield outcome == null
            ? MutationRunText.runningHeading(run.review())
            : outcome.headline(RunOutcome.Subject.of(run));
      }
    };
  }

  private @Nullable String reviewReason(@Nullable Engine engine, Activity activity) {
    if (lifetime.preparing()) return "Preparing the review…";
    var storeProblem = inputs.storeProblem();
    if (storeProblem != null) return storeProblem;
    if (engine == null) return WorkspaceEngine.NO_ENGINE;
    if (serverInputs.blocked()) return "Resolve the server setup shown above.";
    if (activity != Activity.IDLE)
      return "Check the earlier command before preparing another review.";
    return inputs.problem();
  }

  private void updatePrimary(Step step, Activity activity, MutationAdmission admission) {
    @Nullable String blocker =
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
    updateAcknowledgement(admission);
    // The receipt field says why the receipt store stops Roll back, so the line beside the
    // buttons leaves it out. The Review change tooltip still gives it.
    boolean saidAtField = inputs && blocker != null && blocker.equals(this.inputs.storeProblem());
    say(buttonReason, blocker == null || saidAtField ? "" : blocker);
    buttonReason.setVisible(blocker != null && !saidAtField);
    if (step != Step.HISTORY) usePrimary(confirming ? submit : review);
  }

  private void usePrimary(@Nullable JButton button) {
    if (primaryButton() == button) return;
    if (button == null) removePrimary();
    else primary(button);
  }

  /// Puts the one next step of a result where a dialog's main action goes, at the end of the row.
  private void placeNextStep() {
    boolean result = currentStep() == Step.HISTORY;
    Buttons.main(next, result);
    if (!result) return;
    var check = runCheck.button();
    usePrimary(next.isVisible() ? next : check != null ? check : fetch.isVisible() ? fetch : null);
  }

  private void updateAcknowledgement(MutationAdmission admission) {
    var reviewed = lifetime.current();
    acknowledge.setVisible(
        reviewed != null && MutationAdmission.needsAcknowledgement(reviewed.command()));
    acknowledge.setSelected(reviewed != null && reviewed.acknowledged());
    acknowledge.setEnabled(admission.review() == null);
  }

  private String submitLabel() {
    boolean readAfter = hasFollowReads() && followUp.isSelected();
    if (mode == MutationReview.Mode.APPLY) return readAfter ? "Apply and check" : "Apply";
    return readAfter ? "Roll back and read world" : "Roll back";
  }

  private void updateCommands(Step step, boolean busy, boolean drying) {
    boolean confirming = step == Step.CONFIRM;
    edit.setVisible(confirming || (step == Step.HISTORY && !busy));
    edit.setEnabled(canEdit(step, busy, drying));
    if (inputFields.isVisible()) {
      inputs.updateArtifactHint(buttonReason.isVisible() ? buttonReason.getText() : null);
      inputs.updatePlanNotice(planNotice);
    }
    details.setVisible(
        !inputFields.isVisible() || (!serverInputs.blocked() && inputs.problem() == null));
    facts.setVisible(confirming);
    facts.details().setVisible(confirming);
    boolean hasFollowUp = hasFollowReads();
    followCommand.setVisible(hasFollowUp);
    followUp.setVisible(hasFollowUp);
    followNote.setVisible(confirming && !hasFollowUp && !followNote.getText().isEmpty());
    comparisonNote.setVisible(hasFollowUp && !comparisonNote.getText().isEmpty());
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

  private void updateStop(boolean active) {
    cancel.setEnabled(!closed && active);
    cancel.setVisible(active);
    boolean confirmStop = active && shown == stopping;
    keepRunning.setVisible(confirmStop);
    String stop =
        // A command is only active as the run on show.
        active && Objects.requireNonNull(shown).review().mode() != MutationReview.Mode.APPLY
            ? "Stop roll back"
            : "Stop apply";
    cancel.setText(stop + (confirmStop ? "" : "…"));
  }

  /// An unresolved command takes priority over creating a missing plan or receipt.
  private void updateNextStep(boolean busy, boolean active) {
    boolean inspect =
        inspectionNeeded || (needsRecovery(shown) && !inputFields.isVisible()) || (busy && !active);
    boolean openRun = showingRun() && !active && step == RunOutcome.Step.RUN;
    boolean missingPlans = inputs.missingPlans();
    if (inspect) {
      nextAction = "server.recovery";
      next.setText("Inspect records");
    } else if (openRun) {
      // openRun is only true with that step.
      nextAction = Objects.requireNonNull(step).action();
      next.setText(step.label());
    } else if (missingPlans) {
      nextAction = "plan.again";
      next.setText("Create plan…");
    } else {
      nextAction = "server.apply";
      next.setText(APPLY_A_PLAN);
    }
    next.setVisible(canSuggestNextStep() && (inspect || openRun || missingInput()));
  }

  private boolean missingInput() {
    return inputFields.isVisible()
        && !serverInputs.blocked()
        && inputs.storeProblem() == null
        && (inputs.missingPlans() || inputs.missingReceipts());
  }

  private boolean canSuggestNextStep() {
    return actions != null && !closed && lifetime.idle();
  }

  private void updateResult(boolean result) {
    // A result is a run on show, so there is one.
    var run = result ? Objects.requireNonNull(shown) : null;
    runCheck.present(run != null && !closed && hasReviewedReads(run) ? run : null);
    fetch.setVisible(result && actions != null && step == RunOutcome.Step.FETCH);
    output.setVisible(run != null && run.terminationWasUnconfirmed());
    receiptButton.setVisible(result && reportedReceipt != null && openReceipt != null);
    cellActions.setVisible(result && !findingsWithCells.isEmpty());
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

  private static @Nullable String reason(@Nullable Refusal refusal) {
    return refusal == null ? null : refusal.reason();
  }

  static final String NO_RECEIPT = MutationInputs.NO_RECEIPT;

  static final String APPLY_A_PLAN = "Apply a plan…";

  private static Optional<CommandTarget> reviewedPlan(MutationReview review) {
    return review
        .planManifestFingerprint()
        .map(version ->
            new CommandTarget(
                review.world() == null
                    ? SiteScope.legacy(review.site())
                    : new SiteScope(review.site(), review.world()),
                review.artifact(),
                version));
  }

  private boolean siteBusy() {
    return runs.active(site)
        || history.anyListedRun(run -> run.running() || run.ownershipUnresolved());
  }

  private Activity currentActivity() {
    return Activity.current(siteBusy() || (shown != null && shown.running()), dryRun.running());
  }

  private void prepare() {
    if (closed || currentStep() != Step.INPUTS) return;
    var engine = engines.current().orElse(null);
    if (reviewReason(engine, currentActivity()) != null) {
      updateButtons();
      return;
    }
    Objects.requireNonNull(engine); // Having no engine is one of the reasons above.
    followUp.setSelected(true);
    var inputsNow = inputs.request(engine);
    var request = lifetime.begin(engine.executable(), inputs.region());
    updateButtons();
    preparation.start(inputsNow, outcome -> completePreparation(request, outcome));
  }

  /// Shows what a preparation found, when the review it was for is still the one being prepared.
  private void completePreparation(Preparation request, ReviewPreparation.Outcome outcome) {
    Reviewed reviewed = null;
    try {
      if (lifetime.accepts(request)) {
        switch (outcome) {
          case ReviewPreparation.Prepared prepared ->
              reviewed = showPreparedReview(request, prepared.review());
          case ReviewPreparation.Failed failed -> {
            if (failed.reason() != null)
              inspectionNeeded = failed.reason() == MutationReview.Failure.RECONCILIATION_REQUIRED;
            setDetails(failed.text());
          }
        }
      }
    } finally {
      lifetime.finishPreparation(request);
    }
    if (closed) return;
    updateButtons();
    if (reviewed != null) focusReviewCancel(reviewed);
  }

  private @Nullable Reviewed showPreparedReview(
      Preparation request, ReviewPreparation.PreparedReview review) {
    var current = currentReviewInputs();
    var command = review.command();
    var frozenInputs = request.inputs(command, current);
    var changed = frozenInputs.changedTo(current);
    if (changed != null) {
      lifetime.finishPreparation(request);
      // Every change the inputs can report has its words.
      endReview(Objects.requireNonNull(changed.reason()));
      return null;
    }
    var reads = FollowUpReads.planned(command, engines.current(), frozenInputs.region());
    var reviewed = lifetime.publish(request, command, frozenInputs, reads.invocations());
    if (reviewed == null) return null;
    // The review includes the edits already made. Waiting choices may replace later inputs.
    inputs.reviewed();
    if (reviewed.check() != null) inputCheck.start(reviewed.check());
    lockInputs(true);
    inputFields.setVisible(false);
    setDetails(MutationRunText.reviewDetails(command));
    presentReview(review);
    showFollowReads(reads);
    return reviewed;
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

  public boolean busyDialog() {
    return shown != null && shown.running()
        || dryRun.running()
        || history.anyListedRun(MutationRuns.Run::running);
  }

  @FunctionalInterface
  public interface Completed {
    void accept(OperationFollowThrough.Operation operation, boolean refresh, long settlement);
  }

  /// Takes a finished command the engine reported as done to whoever carries it through.
  public void onCompleted(Completed completed) {
    this.completed = Objects.requireNonNull(completed);
  }

  /// The follow-through of a finished run, or null when the engine did not report it done or Studio
  /// lost track of it: then what changed is for recovery, not for a check.
  private static OperationFollowThrough.@Nullable Operation followThrough(
      MutationRuns.Run run, List<Invocation> reads) {
    var evidence = CompletionEvidence.of(run);
    if (evidence.ownershipUnresolved()
        || !evidence.reportedSuccess()
        || !evidence.savedRecordsAgree()) return null;
    var review = run.review();
    if (review.world() != null) return null;
    boolean apply = review.mode() == MutationReview.Mode.APPLY;
    String plan = apply ? review.artifact() : review.receiptMetadata().orElseThrow().planId();
    return new OperationFollowThrough.Operation(
        apply,
        review.server().name(),
        reads,
        evidence.reportedReceipts(),
        review.executable(),
        review.site(),
        plan,
        review.planMetadata().map(p -> p.snapshot()).orElse(null),
        reads.isEmpty() ? null : review.readTarget(),
        evidence.saved().orElseThrow().reversals());
  }

  private static boolean needsRecovery(MutationRuns.@Nullable Run run) {
    return RecoveryEligibility.of(run).available();
  }

  private void showFollowReads(FollowUpReads reads) {
    if (!reads.invocations().isEmpty()) {
      followCommand
          .review("Then read the world (no changes)", 1, 1)
          .foldNames(
              reads.invocations().size() == 1 ? "the read that follows" : "the reads that follow");
      followCommand.show(CommandConfirmation.commands(reads.invocations()));
      followCommand.setDetails(
          reads.invocations().stream()
              .map(Invocation::preview)
              .collect(Collectors.joining("\n\n")));
    }
    boolean follows = !reads.invocations().isEmpty();
    say(followNote, follows ? "" : reads.note());
    say(comparisonNote, follows ? reads.note() : "");
  }

  private void presentReview(ReviewPreparation.PreparedReview review) {
    var frozen = review.command();
    boolean apply = frozen.mode() == MutationReview.Mode.APPLY;
    var target = reviewedPlan(frozen);
    var prior = review.priorApply();
    facts.showReview(
        frozen,
        new FrozenReviewFacts.Said(
            review.counts(),
            review.snapshotAge(),
            target.map(planConfirmation).orElse(""),
            target.map(planNotice).orElse(""),
            review.recordDate(),
            prior.activeReceipt(),
            prior.reversed() == null ? "" : prior.reversed().describe(receiptDate),
            review.serverNotice()),
        fetchFirst);
    summary.setVisible(false);
    nameCommand(frozen.mode(), apply ? 2 : 1);
    commandBlock.show(CommandConfirmation.commands(List.of(frozen.invocation())));
    if (apply) dryRun.show(frozen);
    details.setExpanded(false);
    acknowledge.setText(
        "<html>I understand this changes the world on "
            + frozen.server().name()
            + ".<br>Studio can’t roll it back.</html>");
  }

  /// Heads the world command's block and names its toggle by the command, so the row reads as Apply
  /// or Roll back beside the dry run and the reads that follow.
  ///
  /// @param count how many commands the review lists before the reads: two for Apply with its dry
  ///   run, otherwise one
  private void nameCommand(MutationReview.Mode mode, int count) {
    boolean apply = mode == MutationReview.Mode.APPLY;
    commandBlock
        .review(apply ? "Apply" : "Roll back", count, count)
        .foldNames(apply ? "the Apply command" : "the Roll back command");
  }

  private void updateStage() {
    var run = shown;
    int last = run == null ? 0 : run.lastReportedStage();
    stageProgress.setVisible(last > 0);
    if (run == null || last == 0) {
      progress.setCount(0, OptionalLong.empty(), "stages", false);
      return;
    }
    int total = run.review().planMetadata().orElseThrow().stageUnits().size();
    progress.setCount(last, OptionalLong.of(total), "stages", false);
    stageProgress.setText("Stage " + last + " of " + total + " finished");
  }

  /// Like Apply, a dry run starts only from a review the admission gate returns.
  private void startDryRun() {
    var admitted = admit(MutationAdmission::dryRun);
    if (admitted == null) return;
    var frozen = admitted.command();
    var rememberServer =
        serverInputs.reserveChoice(frozen.config(), frozen.server().name(), facts(frozen), true);
    dryRun.start(admitted, rememberServer);
    updateButtons();
  }

  private void submit() {
    var confirmed = admit(MutationAdmission::write);
    if (confirmed == null) return;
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
    MutationRuns.Run run;
    try {
      run =
          runs.submit(
              reviewed,
              choice,
              SwingUtilities::invokeLater,
              settled -> publishCompleted(settled, reads, recipient));
    } catch (IllegalStateException ex) {
      setDetails(
          "An Apply or Roll back command is already running for this site. Wait for it to finish.");
      updateButtons();
      return;
    }
    run.validated().thenRunAsync(rememberServer, SwingUtilities::invokeLater);
    shown = run;
    followingRun = true;
    lifetime.discard();
    // The command is changing the world from here on. If presenting it fails, the history read
    // still selects it, so the panel never goes back to a review that no longer exists.
    try {
      showRun(run);
      lockInputs(true);
    } finally {
      history.reload(run);
      updateButtons();
    }
  }

  private static void publishCompleted(
      MutationRuns.Run run, List<Invocation> reads, Completed recipient) {
    var operation = followThrough(run, reads);
    if (operation != null)
      recipient.accept(
          operation, run.readChoice() == ReadChoice.AFTER_COMMAND, run.settlementOrder());
  }

  private void showHistory(List<MutationRuns.Run> all, MutationRuns.@Nullable Run preferred) {
    shown = history.replace(all, shown, preferred);
    if (lifetime.idle()) showHistorySelection(preferred);
    updateButtons();
  }

  private void showHistorySelection(MutationRuns.@Nullable Run preferred) {
    if (shown == null) {
      if (history.selectionEvicted())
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
    var review = run.review();
    nameCommand(review.mode(), 1);
    commandBlock.show(CommandConfirmation.commands(List.of(review.invocation())));
    setDetails(MutationRunText.savedRunDetails(run, history.evictionNotice()));
    reportedReceipt = null;
    offerCells(List.of());
    step = null;
    outcome = null;
    if (run.running()) say(summary, MutationRunText.runningSummary(review));
    else showCompletedRun(run);
    summary.setVisible(true);
    updateButtons();
  }

  private void showCompletedRun(MutationRuns.Run run) {
    var result = run.outcome();
    outcome = RunOutcome.of(run, runCheck.verification(run));
    step = outcome.step(liveVerificationGuidance(run));
    showCompletedGuidance(run, result, outcome, liveVerificationGuidance(run));
  }

  private void showCompletedGuidance(
      MutationRuns.Run run,
      MutationOutcome.Result result,
      RunOutcome outcome,
      Optional<String> live) {
    var report = MutationRunText.reported(result, run.review());
    reportedReceipt = report.receipt();
    offerCells(
        CompletionEvidence.of(run).inWorldOf(run.review().server().name(), report.findings()));
    displayedVerification = live;
    displayedState = runCheck.verification(run);
    say(
        summary,
        outcome.guidance(RunOutcome.Subject.of(run), run.readChoice(), live)
            // The engine's own words are a paragraph apart from what Studio says about them.
            + (report.text().isEmpty() ? "" : "\n" + report.text()));
  }

  private Optional<String> liveVerificationGuidance(MutationRuns.Run run) {
    return hasReviewedReads(run)
        ? Optional.ofNullable(runCheck.unavailableReason(run))
        : Optional.empty();
  }

  private void verificationAvailabilityChanged() {
    var run = shown;
    if (closed || run == null || !showingRun() || run.running()) return;
    var live = liveVerificationGuidance(run);
    var state = runCheck.verification(run);
    boolean changed = runCheck.present(hasReviewedReads(run) ? run : null);
    if (live.equals(displayedVerification) && state == displayedState) {
      if (changed) {
        placeNextStep();
        fit();
      }
      return;
    }
    showCompletedRun(run);
    updateButtons();
  }

  private static boolean hasReviewedReads(MutationRuns.Run run) {
    return run.readChoice() == ReadChoice.AFTER_COMMAND || run.readChoice() == ReadChoice.LATER;
  }

  private void previewInputs() {
    if (engines.current().isEmpty() || !inputs.filled()) {
      commandBlock.show("Choose the server and the plan or applied change.", "");
      commandBlock.setDetails("");
      return;
    }
    try {
      var args = inputs.previewArguments();
      var engine = engines.current().orElseThrow();
      var invocation =
          new org.assemblyengine.studio.cli.Invocation(engine.executable(), site, args, engine);
      nameCommand(mode, 1);
      commandBlock.show(CommandConfirmation.commands(List.of(invocation)));
      commandBlock.setDetails(invocation.preview());
    } catch (RuntimeException invalid) {
      commandBlock.show("Choose a valid servers file.", "");
      commandBlock.setDetails("");
    }
  }

  public void close() {
    if (closed) return;
    closed = true;
    runCheck.present(null);
    progressTimer.stop();
    lifetime.discard();
    inputCheck.close();
    preparation.close();
    dryRun.close();
    history.close();
    unsubscribeAvailability.run();
    unsubscribeEngine.run();
    updateButtons();
  }
}
