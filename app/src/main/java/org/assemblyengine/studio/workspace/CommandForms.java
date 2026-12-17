package org.assemblyengine.studio.workspace;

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
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;

/// Owns a site's command dialogs from the first disk read through disposal. Apply and rollback
/// share one review window. Independent local commands may stay open together.
final class CommandForms implements AutoCloseable {
  interface ReviewOpener {
    Runnable open(
        Path site,
        StudioPreferences preferences,
        MutationRuns runs,
        MutationReview.Mode mode,
        String target);
  }

  private final WorkspaceView workspace;
  private final DemoSite site;
  private final StudioPreferences preferences;
  private final MutationRuns mutations;
  private final CommandFormReads reads;
  private final PlanWorkflow planning;
  private final EnumMap<CommandForm, JDialog> windows = new EnumMap<>(CommandForm.class);
  private ReviewOpener opener;
  private BiConsumer<CommandForm, CommandDefaults> localOpener;
  private Function<Path, PlanGenerationPanel> planPanelForTest;
  private Runnable closeReview = () -> {};
  private MutationPanel mutation;
  private PlanGenerationPanel.Settings lastSettings;
  private LocalCommandRuns.Entry lastPlan;

  CommandForms(
      WorkspaceView workspace,
      DemoSite site,
      StudioPreferences preferences,
      MutationRuns mutations) {
    this.workspace = workspace;
    this.site = site;
    this.preferences = preferences;
    this.mutations = mutations;
    reads = new CommandFormReads(this::snapshot, this::failed);
    planning = new PlanWorkflow(workspace, this, site.lsp());
  }

  /// Capture the accepted inputs on the event thread before reading the filesystem.
  private Callable<CommandDefaults> snapshot(Set<CommandForm> forms) {
    var accepted = site.lsp().context().orElse(null);
    var memory = workspace.siteMemory();
    var state = memory == null ? null : memory.state();
    // A workspace's live archive choice can change while these artifact reads are waiting.
    boolean readArchive = workspace.localScene() == null && forms.contains(CommandForm.RENDER);
    return () ->
        CommandDefaults.load(site.root(), preferences, accepted, state, forms, readArchive);
  }

  private void failed(Throwable failure, Runnable retry) {
    workspace.showWorkspaceProblem(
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
          workspace.statusBar().clearProblem("stored-files");
          var refusal = selection.refusal();
          if (refusal == null && selection.plan() != null)
            refusal =
                workspace.inspectedPlanCommandReason(
                    form, selection.target().id(), selection.plan());
          if (refusal == null) {
            show.accept(selection);
          } else if (CommandForm.PLAN_MISSING.equals(refusal)) {
            workspace.planUnavailable(selection.choices());
          } else {
            workspace.statusBar().message(refusal);
          }
        });
  }

  void open(CommandForm form, String id) {
    openTarget(form, workspace.commandTarget(form, id));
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
          if (!panel.chooseTarget(before, selection.target(), selection.choices())) {
            workspace
                .statusBar()
                .message(
                    "The open command kept its inputs. Choose the plan or receipt in the form.");
          }
        });
  }

  private LocalCommandPanel openLocal(CommandForm form, CommandForm.Selection selection) {
    if (form == CommandForm.PLAN) return openPlan(selection.choices(), null);
    var root = site.root();
    var runs = workspace.commandRuns();
    var engines = workspace.engines();
    var defaults = selection.choices();
    var dialog =
        switch (form) {
          case RENDER -> {
            var scene = workspace.localScene();
            yield RenderAllPanel.show(
                workspace,
                root,
                runs,
                engines,
                selection,
                scene == null ? null : scene.archiveChoices());
          }
          case NOTE -> ReceiptNotePanel.show(workspace, root, runs, engines, selection);
          case CHECK -> CheckEvidencePanel.show(workspace, root, runs, engines, selection);
          case DRY_RUN ->
              ApplyDryRunPanel.show(workspace, root, preferences, runs, engines, selection);
          case FETCH ->
              FetchWorldPanel.show(
                  workspace, root, preferences, runs, workspace.siteMemory(), engines, defaults);
          case APPLY, ROLLBACK ->
              throw new IllegalArgumentException("A world change needs a review");
          case PLAN -> throw new IllegalArgumentException("Planning has its own form");
        };
    if (dialog == null) return null;
    track(form, dialog);
    LocalCommandPanel.attachActions(
        dialog, workspace, workspace.siteMemory(), workspace::recoverServerInputs);
    var panel = (LocalCommandPanel) dialog.getContentPane();
    if (form == CommandForm.RENDER) panel.bindResultAction(workspace::commandResultAction);
    if (form == CommandForm.FETCH) panel.snapshotInUse(workspace::usesSnapshot);
    return panel;
  }

  PlanGenerationPanel openPlan(CommandDefaults defaults, PlanOptions options) {
    var root = site.root();
    var panel =
        planPanelForTest == null
            ? new PlanGenerationPanel(root, () -> {})
            : planPanelForTest.apply(root);
    LocalCommandPanel.withOwner(panel, workspace.commandRuns());
    LocalCommandPanel.withEngine(panel, workspace.engines());
    if (options != null)
      panel.changeStaging(
          options,
          settings -> options.match(workspace.planFreshness(), settings),
          () -> stagingRefusal(options),
          workspace::openMatchingPlan);
    LocalCommandPanel.withDefaults(panel, defaults);
    panel.attachActions(workspace);
    panel.onSubmitted((settings, run) -> {
      lastSettings = settings;
      lastPlan = run;
      planning.started(run);
    });
    panel.bindResultAction(workspace::commandResultAction);
    if (planPanelForTest == null)
      track(
          CommandForm.PLAN,
          LocalCommandPanel.showDialog(
              workspace, options == null ? "Create plan" : "Change stage limit", panel));
    return panel;
  }

  void openStaging() {
    if (showOpenPlan()) return;
    var freshness = workspace.planFreshness();
    var id = freshness.stagingPlan();
    if (id == null) return;
    var target = workspace.commandTarget(CommandForm.PLAN, id);
    if (target.version() == null)
      target = target.inspected(freshness.plan(id).designInputs().manifestFingerprint());
    request(CommandForm.PLAN, target, this::showStaging);
  }

  private void showStaging(CommandForm.Selection selection) {
    workspace.observeStageOrigin(selection);
    var options = PlanOptions.from(workspace.planFreshness(), selection);
    var refusal = stagingRefusal(options);
    if (refusal != null) {
      workspace.status(refusal);
      return;
    }
    var choices = selection.choices();
    var inputs = options.defaults().inputs();
    if (!choices.snapshots().ids().contains(inputs.snapshot())
        || !choices.registries().ids().contains(inputs.registry())) {
      workspace.status("Choose a saved world snapshot and block list before changing staging.");
      return;
    }
    if (!showOpenPlan()) openPlan(choices, options);
  }

  private String stagingRefusal(PlanOptions options) {
    var refusal = workspace.unavailableReason(CommandFlow.STAGING);
    if (refusal != null) return refusal;
    if (!options.stillAvailable(workspace.planFreshness())) return PlanOptions.CHANGED;
    return workspace.commandRuns().blocked(site.root())
        ? "A command is still using this site. Check its result before trying again."
        : null;
  }

  PlanGenerationPanel.Settings previousPlan() {
    return lastPlan != null && lastPlan.succeeded() ? lastSettings : null;
  }

  PlanWorkflow planning() {
    return planning;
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
    reviewTarget(mode, workspace.commandTarget(reviewForm(mode), id));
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
                  site.root(),
                  preferences,
                  mutations,
                  mode,
                  workspace.engines(),
                  MutationReview::capture);
          connectReview(panel);
          panel.openSelection(selection);
          var dialog =
              panel.show(
                  workspace,
                  mode == MutationReview.Mode.APPLY ? "Apply plan" : "Roll back a receipt");
          mutation = panel;
          track(form, dialog);
        });
    return () -> close(form);
  }

  private void connectReview(MutationPanel panel) {
    panel.useCommandRuns(workspace.commandRuns());
    panel.serverInputs().rememberIn(workspace.siteMemory());
    panel.onServerRecovery(workspace::recoverServerInputs);
    panel.onOpenReceipt(workspace::openReceipt);
    panel.planConfirmation(workspace::planConfirmation);
    panel.planNotice(workspace::applyPlanNotice);
    panel.receiptDate(workspace::receiptDate);
    panel.siteUses(workspace::siteUses);
    panel.onCompleted(workspace::operationCompleted);
    panel.attachActions(workspace, workspace.operationCheck());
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
            workspace.statusBar().clearProblem("stored-files");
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
    planning.close();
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
