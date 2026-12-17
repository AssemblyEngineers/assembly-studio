package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.actions.ActionContext;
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
  /// What the window answers about its commands, since their targets and availability are its job.
  interface Commands {
    /// The target `id` names for `form` now, or null for no id.
    CommandTarget target(CommandForm form, String id);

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
  private final LocalCommandRuns runs;
  private final WorkspaceEngine engines;
  private final SiteMemory memory;
  private final SiteInputs inputs;
  private final LocalScene scene;
  private final PlanStanding standing;
  private final ConfirmedPlan confirmed;
  private final FinishedPlans finished;
  private final ServerCommands servers;
  private final StatusBar status;
  private final Component parent;
  private final ActionContext actions;
  private final Commands commands;
  private final PlanStarts planStarts;
  private final FormSlots slots;
  private BiConsumer<CommandForm, CommandDefaults> localOpener;
  private Function<Path, PlanGenerationPanel> planPanelForTest;
  private PlanGenerationPanel.Settings lastSettings;
  private LocalCommandRuns.Entry lastPlan;
  private boolean closed;

  /// Seven kinds of form read and report to the parts below, and each part is one of them. They
  /// were reached through the window before, so the list is the honest size of what forms touch.
  ///
  /// @param memory the site's remembered state, or null for a site that keeps none
  /// @param scene the local site's world scene, or null for a demo site
  /// @param parent what the forms open over
  /// @param actions runs a command as the menus do, and says why one can't run
  CommandForms(
      DemoSite site,
      StudioPreferences preferences,
      LocalCommandRuns runs,
      WorkspaceEngine engines,
      SiteMemory memory,
      SiteInputs inputs,
      LocalScene scene,
      PlanStanding standing,
      ConfirmedPlan confirmed,
      FinishedPlans finished,
      ServerCommands servers,
      StatusBar status,
      FormSlots slots,
      Component parent,
      ActionContext actions,
      Commands commands,
      PlanStarts planStarts) {
    this.site = site;
    this.preferences = preferences;
    this.runs = runs;
    this.engines = engines;
    this.memory = memory;
    this.inputs = inputs;
    this.scene = scene;
    this.standing = standing;
    this.confirmed = confirmed;
    this.finished = finished;
    this.servers = servers;
    this.status = status;
    this.slots = slots;
    this.parent = parent;
    this.actions = actions;
    this.commands = commands;
    this.planStarts = planStarts;
  }

  void open(CommandForm form, String id) {
    openTarget(form, commands.target(form, id));
  }

  void openTarget(CommandForm form, CommandTarget target) {
    var existing = slots.shown(form);
    if (existing == null) {
      // A disposed peer may still have a windowClosed event queued for this slot.
      slots.forgetClosed(form);
      slots.request(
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
    var panel = (LocalCommandPanel) existing.content();
    long before = panel.targetRevision();
    slots.request(
        form,
        target,
        selection -> {
          if (slots.shown(form) != existing) return;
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
    slots.track(form, FormSlots.Shown.of(dialog), () -> {});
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
      slots.track(
          CommandForm.PLAN,
          FormSlots.Shown.of(
              LocalCommandPanel.showDialog(
                  parent, options == null ? "Create plan" : "Change stage limit", panel)),
          () -> {});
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
    slots.request(CommandForm.PLAN, target, this::showStaging);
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
    return slots.raise(CommandForm.PLAN);
  }

  void readRepeatDefaults(Consumer<CommandDefaults> use) {
    // A closing form's queued window event must not cancel this new read.
    slots.forgetClosed(CommandForm.PLAN);
    slots.request(CommandForm.PLAN, null, selection -> use.accept(selection.choices()));
  }

  void refreshFetchSummary() {
    var shown = slots.shown(CommandForm.FETCH);
    if (shown != null) ((LocalCommandPanel) shown.content()).refreshSummary();
  }

  void localOpener(BiConsumer<CommandForm, CommandDefaults> opener) {
    localOpener = opener;
  }

  void planPanelForTest(Function<Path, PlanGenerationPanel> factory) {
    planPanelForTest = factory;
  }

  /// Drops a staged plan's files that arrive from now on. The window closes the slots.
  @Override
  public void close() {
    closed = true;
  }
}
