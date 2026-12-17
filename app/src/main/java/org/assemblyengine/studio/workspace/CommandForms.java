package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JDialog;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.StatusBar;

/// Owns a site's command dialogs from the first disk read through disposal. Apply and rollback
/// share one review window. Independent local commands may stay open together.
///
/// A form's target is captured when it opens: a later catalog, selection or snapshot refreshes the
/// form's choices, but never changes what an open Apply, Roll back or Render acts on.
final class CommandForms implements AutoCloseable {
  interface ReviewOpener {
    Runnable open(
        Path site,
        StudioPreferences preferences,
        MutationRuns runs,
        MutationReview.Mode mode,
        String target);
  }

  /// What the window answers about its commands, since their targets and availability are its job.
  interface Commands {
    /// The target `id` names for `form` now, or null for no id.
    CommandTarget target(CommandForm form, String id);

    /// Why `form` can't act on the inspected plan `id`, or null.
    String inspectedPlanReason(CommandForm form, String id, PlanInspection.Result result);

    /// Opens what a finished command made, as the run list does.
    void openResult(LocalCommandRuns.Entry run);
  }

  /// Where a submitted Create plan run is reported as it starts. The plan workflow opens its form
  /// through this class, so it is reached through the window rather than held.
  interface PlanStarts {
    void started(LocalCommandRuns.Entry run);
  }

  private final DemoSite site;
  private final StudioPreferences preferences;
  private final MutationRuns mutations;
  private final LocalCommandRuns runs;
  private final WorkspaceEngine engines;
  private final SiteMemory memory;
  private final SiteInputs inputs;
  private final LocalScene scene;
  private final PlanStanding standing;
  private final SavedPlanDisplay display;
  private final ConfirmedPlan confirmed;
  private final FinishedPlans finished;
  private final SavedArtifactCatalog saved;
  private final ServerCommands servers;
  private final SiteOperationVerification verification;
  private final OperationVerificationCommand check;
  private final StatusBar status;
  private final WorkspaceProblems problems;
  private final Component parent;
  private final ActionContext actions;
  private final Commands commands;
  private final PlanStarts planStarts;
  private final CommandFormReads reads;
  private final EnumMap<CommandForm, JDialog> windows = new EnumMap<>(CommandForm.class);
  private ReviewOpener opener;
  private BiConsumer<CommandForm, CommandDefaults> localOpener;
  private Function<Path, PlanGenerationPanel> planPanelForTest;
  private Runnable closeReview = () -> {};
  private MutationPanel mutation;
  private PlanGenerationPanel.Settings lastSettings;
  private LocalCommandRuns.Entry lastPlan;
  private boolean closed;

  /// Seven kinds of form read and report to the parts below, and each part is one of them. They
  /// were reached through the window before, so the list is the honest size of what forms touch.
  ///
  /// @param memory the site's remembered state, or null for a site that keeps none
  /// @param scene the local site's world scene, or null for a demo site
  /// @param saved the published catalog, whose receipt dates a review repeats
  /// @param verification carries a finished Apply or Roll back through to its check
  /// @param check the command that checks a finished world change, offered in its review
  /// @param parent what the forms open over
  /// @param actions runs a command as the menus do, and says why one can't run
  CommandForms(
      DemoSite site,
      StudioPreferences preferences,
      MutationRuns mutations,
      LocalCommandRuns runs,
      WorkspaceEngine engines,
      SiteMemory memory,
      SiteInputs inputs,
      LocalScene scene,
      PlanStanding standing,
      SavedPlanDisplay display,
      ConfirmedPlan confirmed,
      FinishedPlans finished,
      SavedArtifactCatalog saved,
      ServerCommands servers,
      SiteOperationVerification verification,
      OperationVerificationCommand check,
      StatusBar status,
      WorkspaceProblems problems,
      Component parent,
      ActionContext actions,
      Commands commands,
      PlanStarts planStarts) {
    this.site = site;
    this.preferences = preferences;
    this.mutations = mutations;
    this.runs = runs;
    this.engines = engines;
    this.memory = memory;
    this.inputs = inputs;
    this.scene = scene;
    this.standing = standing;
    this.display = display;
    this.confirmed = confirmed;
    this.finished = finished;
    this.saved = saved;
    this.servers = servers;
    this.verification = verification;
    this.check = check;
    this.status = status;
    this.problems = problems;
    this.parent = parent;
    this.actions = actions;
    this.commands = commands;
    this.planStarts = planStarts;
    reads = new CommandFormReads(this::snapshot, this::failed);
  }

  /// Capture the accepted inputs on the event thread before reading the filesystem.
  private Callable<CommandDefaults> snapshot(Set<CommandForm> forms) {
    var accepted = site.lsp().context().orElse(null);
    var state = memory == null ? null : memory.state();
    // A workspace's live archive choice can change while these artifact reads are waiting.
    boolean readArchive = scene == null && forms.contains(CommandForm.RENDER);
    return () ->
        CommandDefaults.load(site.root(), preferences, accepted, state, forms, readArchive);
  }

  private void failed(Throwable failure, Runnable retry) {
    problems.report(
        "stored-files",
        "Read saved site files",
        "Studio couldn’t read saved files for " + site.name() + ".",
        failure,
        retry);
  }

  private void request(
      CommandForm form, CommandTarget target, Consumer<CommandForm.Selection> show) {
    reads.request(
        form,
        target,
        selection -> {
          status.clearProblem("stored-files");
          var refusal = selection.refusal();
          if (refusal == null && selection.plan() != null)
            refusal = commands.inspectedPlanReason(form, selection.target().id(), selection.plan());
          if (refusal == null) {
            show.accept(selection);
          } else if (CommandForm.PLAN_MISSING.equals(refusal)) {
            planUnavailable(selection.choices());
          } else {
            status.message(refusal);
          }
        });
  }

  /// Says the form's plan is gone, and offers the newest plan from the list just read rather than
  /// the older Plan pane list that led here.
  private void planUnavailable(CommandDefaults defaults) {
    status.clearProblem("plan-unavailable");
    String text = CommandForm.PLAN_MISSING;
    if (defaults.plans().ids().isEmpty()) status.message(text);
    else
      status.problem(
          "plan-unavailable",
          text,
          "status.retry",
          "Select most recently modified plan",
          () -> {
            status.clearProblem("plan-unavailable");
            display.open(defaults.plans().ids().getFirst());
          });
  }

  void open(CommandForm form, String id) {
    openTarget(form, commands.target(form, id));
  }

  void openTarget(CommandForm form, CommandTarget target) {
    var existing = window(form);
    if (existing == null) {
      // A disposed peer may still have a windowClosed event queued for this slot.
      windows.remove(form);
      request(
          form,
          target,
          selection -> {
            if (localOpener == null) openLocal(form, selection);
            else localOpener.accept(form, selection.choices());
          });
      return;
    }
    existing.toFront();
    if (target == null) return;
    var panel = (LocalCommandPanel) existing.getContentPane();
    long before = panel.targetRevision();
    request(
        form,
        target,
        selection -> {
          if (window(form) != existing) return;
          if (!panel.chooseTarget(before, selection.target(), selection.choices()))
            status.message(
                "The open command kept its inputs. Choose the plan or receipt in the form.");
        });
  }

  private LocalCommandPanel openLocal(CommandForm form, CommandForm.Selection selection) {
    if (form == CommandForm.PLAN) return openPlan(selection.choices(), null);
    var root = site.root();
    var defaults = selection.choices();
    var dialog =
        switch (form) {
          case RENDER ->
              RenderAllPanel.show(
                  parent,
                  root,
                  runs,
                  engines,
                  selection,
                  scene == null ? null : scene.archiveChoices());
          case NOTE -> ReceiptNotePanel.show(parent, root, runs, engines, selection);
          case CHECK -> CheckEvidencePanel.show(parent, root, runs, engines, selection);
          case DRY_RUN ->
              ApplyDryRunPanel.show(parent, root, preferences, runs, engines, selection);
          case FETCH ->
              FetchWorldPanel.show(parent, root, preferences, runs, memory, engines, defaults);
          case APPLY, ROLLBACK ->
              throw new IllegalArgumentException("A world change needs a review");
          case PLAN -> throw new IllegalArgumentException("Planning has its own form");
        };
    if (dialog == null) return null;
    track(form, dialog);
    LocalCommandPanel.attachActions(dialog, actions, memory, servers::recover);
    var panel = (LocalCommandPanel) dialog.getContentPane();
    if (form == CommandForm.RENDER) panel.bindResultAction(commands::openResult);
    if (form == CommandForm.FETCH) panel.snapshotInUse(inputs::usesSnapshot);
    return panel;
  }

  PlanGenerationPanel openPlan(CommandDefaults defaults, PlanOptions options) {
    var root = site.root();
    var panel =
        planPanelForTest == null
            ? new PlanGenerationPanel(root, () -> {})
            : planPanelForTest.apply(root);
    LocalCommandPanel.withOwner(panel, runs);
    LocalCommandPanel.withEngine(panel, engines);
    if (options != null)
      panel.changeStaging(
          options,
          settings -> options.match(standing.freshness(), settings),
          () -> stagingRefusal(options),
          this::openMatchingPlan);
    LocalCommandPanel.withDefaults(panel, defaults);
    panel.attachActions(actions);
    panel.onSubmitted((settings, run) -> {
      lastSettings = settings;
      lastPlan = run;
      planStarts.started(run);
    });
    panel.bindResultAction(commands::openResult);
    if (planPanelForTest == null)
      track(
          CommandForm.PLAN,
          LocalCommandPanel.showDialog(
              parent, options == null ? "Create plan" : "Change stage limit", panel));
    return panel;
  }

  /// A plan the person chose to reuse for the same inputs. One its files arrive for after the
  /// window closed is dropped.
  private void openMatchingPlan(
      SiteState.Planned confirmation, SiteArtifactReads.PlanDisplay read) {
    if (!closed) finished.reused(confirmation, read);
  }

  void openStaging() {
    if (showOpenPlan()) return;
    var freshness = standing.freshness();
    var id = freshness.stagingPlan();
    if (id == null) return;
    var target = commands.target(CommandForm.PLAN, id);
    if (target.version() == null)
      target = target.inspected(freshness.plan(id).designInputs().manifestFingerprint());
    request(CommandForm.PLAN, target, this::showStaging);
  }

  private void showStaging(CommandForm.Selection selection) {
    confirmed.observeStage(selection);
    var options = PlanOptions.from(standing.freshness(), selection);
    var refusal = stagingRefusal(options);
    if (refusal != null) {
      actions.status(refusal);
      return;
    }
    var choices = selection.choices();
    var inputs = options.defaults().inputs();
    if (!choices.snapshots().ids().contains(inputs.snapshot())
        || !choices.registries().ids().contains(inputs.registry())) {
      actions.status("Choose a saved world snapshot and block list before changing staging.");
      return;
    }
    if (!showOpenPlan()) openPlan(choices, options);
  }

  private String stagingRefusal(PlanOptions options) {
    var refusal = actions.unavailableReason(CommandFlow.STAGING);
    if (refusal != null) return refusal;
    if (!options.stillAvailable(standing.freshness())) return PlanOptions.CHANGED;
    return runs.blocked(site.root())
        ? "A command is still using this site. Check its result before trying again."
        : null;
  }

  PlanGenerationPanel.Settings previousPlan() {
    return lastPlan != null && lastPlan.succeeded() ? lastSettings : null;
  }

  boolean showOpenPlan() {
    var dialog = window(CommandForm.PLAN);
    if (dialog == null) return false;
    dialog.toFront();
    return true;
  }

  void readRepeatDefaults(Consumer<CommandDefaults> use) {
    // A closing form's queued window event must not cancel this new read.
    if (window(CommandForm.PLAN) == null) windows.remove(CommandForm.PLAN);
    request(CommandForm.PLAN, null, selection -> use.accept(selection.choices()));
  }

  void refreshFetchSummary() {
    var dialog = window(CommandForm.FETCH);
    if (dialog != null) ((LocalCommandPanel) dialog.getContentPane()).refreshSummary();
  }

  void review(MutationReview.Mode mode, String id) {
    reviewTarget(mode, commands.target(reviewForm(mode), id));
  }

  void reviewTarget(MutationReview.Mode mode, CommandTarget target) {
    var busy = busyReview();
    if (busy != null) {
      busy.toFront();
      return;
    }
    closeReview.run();
    closeReview = () -> {};
    closeReview =
        opener == null
            ? openReview(mode, target)
            : opener.open(
                site.root(), preferences, mutations, mode, target == null ? null : target.id());
  }

  private static CommandForm reviewForm(MutationReview.Mode mode) {
    return mode == MutationReview.Mode.APPLY ? CommandForm.APPLY : CommandForm.ROLLBACK;
  }

  private Runnable openReview(MutationReview.Mode mode, CommandTarget target) {
    var form = reviewForm(mode);
    request(
        form,
        target,
        selection -> {
          var panel =
              new MutationPanel(
                  site.root(), preferences, mutations, mode, engines, MutationReview::capture);
          connectReview(panel);
          panel.openSelection(selection);
          var dialog =
              panel.show(
                  parent, mode == MutationReview.Mode.APPLY ? "Apply plan" : "Roll back a receipt");
          mutation = panel;
          track(form, dialog);
        });
    return () -> close(form);
  }

  private void connectReview(MutationPanel panel) {
    panel.useCommandRuns(runs);
    panel.serverInputs().rememberIn(memory);
    panel.onServerRecovery(servers::recover);
    panel.onOpenReceipt(display::openReceipt);
    panel.planConfirmation(standing::confirmation);
    panel.planNotice(standing::applyNotice);
    // The same date and source label as the receipt list gives.
    panel.receiptDate(saved::date);
    panel.siteUses(inputs::used);
    panel.onCompleted(verification::completed);
    panel.attachActions(actions, check);
  }

  JDialog busyReview() {
    if (mutation == null || !mutation.busyDialog()) return null;
    var apply = window(CommandForm.APPLY);
    return apply != null ? apply : window(CommandForm.ROLLBACK);
  }

  MutationPanel mutation() {
    return mutation;
  }

  void reviewOpener(ReviewOpener opener) {
    this.opener = opener;
  }

  void localOpener(BiConsumer<CommandForm, CommandDefaults> opener) {
    localOpener = opener;
  }

  void planPanelForTest(Function<Path, PlanGenerationPanel> factory) {
    planPanelForTest = factory;
  }

  void artifactsChanged(List<Path> paths) {
    reads.artifactsChanged(paths);
  }

  void mutationForTest(MutationPanel panel) {
    if (mutation != null && mutation != panel) mutation.close();
    mutation = panel;
    connectReview(panel);
  }

  void refresh() {
    var updates = new EnumMap<CommandForm, Consumer<CommandDefaults>>(CommandForm.class);
    windows.forEach((form, dialog) -> {
      if (!dialog.isDisplayable()) return;
      updates.put(
          form,
          defaults -> {
            if (window(form) != dialog) return;
            status.clearProblem("stored-files");
            if (dialog.getContentPane() instanceof LocalCommandPanel local)
              local.refreshDefaults(defaults);
            else if (dialog.getContentPane() instanceof MutationPanel review)
              review.refreshDefaults(defaults);
          });
    });
    reads.refresh(updates);
  }

  private JDialog window(CommandForm form) {
    var dialog = windows.get(form);
    return dialog != null && dialog.isDisplayable() ? dialog : null;
  }

  private void track(CommandForm form, JDialog dialog) {
    windows.put(form, dialog);
    dialog.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent event) {
            if (!windows.remove(form, dialog)) return;
            reads.cancel(form);
            if (dialog.getContentPane() == mutation) mutation = null;
          }
        });
  }

  private void close(CommandForm form) {
    reads.cancel(form);
    var dialog = windows.remove(form);
    if (dialog == null) return;
    if (dialog.getContentPane() instanceof LocalCommandPanel local) local.close();
    else if (dialog.getContentPane() instanceof MutationPanel review) {
      review.close();
      if (mutation == review) mutation = null;
    }
    dialog.dispose();
  }

  @Override
  public void close() {
    closed = true;
    reads.close();
    closeReview.run();
    closeReview = () -> {};
    for (var form : CommandForm.values()) close(form);
    if (mutation != null) {
      mutation.close();
      mutation = null;
    }
  }
}
