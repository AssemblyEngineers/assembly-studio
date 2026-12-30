package org.assemblyengine.studio.workspace.plan;

import java.util.Objects;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Changing the stage limit of the plan on stage: reading that plan, saying why it can't change,
/// and opening the plan form on its stage options.
///
/// The plan is read as the catalog lists it when the request is made. A plan the person then
/// chooses to reuse, whose files arrive after the window closed, is dropped.
public final class PlanStaging implements AutoCloseable {
  private final PlanForm form;
  private final PlanStanding standing;
  private final ConfirmedPlan confirmed;
  private final FinishedPlans finished;
  private final LocalCommandRuns runs;
  private final SiteScope scope;
  private final ActionContext actions;
  private final PlanForm.Submitted submitted;
  private boolean closed;

  /// @param standing the catalog's plans, whose plan on stage this changes
  /// @param confirmed learns the stage limit the form chose its plan with
  /// @param finished opens a saved plan the person chose to reuse
  /// @param runs says whether a command still holds the site
  /// @param actions says why Change stage limit can't run, and shows what happened
  /// @param submitted where a run the form starts is reported
  public PlanStaging(
      PlanForm form,
      PlanStanding standing,
      ConfirmedPlan confirmed,
      FinishedPlans finished,
      LocalCommandRuns runs,
      SiteScope scope,
      ActionContext actions,
      PlanForm.Submitted submitted) {
    this.form = form;
    this.standing = standing;
    this.confirmed = confirmed;
    this.finished = finished;
    this.runs = runs;
    this.scope = scope;
    this.actions = actions;
    this.submitted = submitted;
  }

  public void open() {
    if (form.raise()) return;
    var freshness = standing.freshness();
    var id = freshness.stagingPlan();
    if (id == null) return;
    // Staging takes its plan from the catalog, never from an inspection on display.
    var target = new CommandTarget(scope, id, freshness.planVersion(id));
    if (target.version() == null) {
      // A staging plan is one the catalog lists with the design inputs it was made from.
      var saved = Objects.requireNonNull(freshness.plan(id));
      var made = Objects.requireNonNull(saved.designInputs());
      target = target.inspected(made.manifestFingerprint());
    }
    form.readStaged(target, this::show);
  }

  private void show(CommandForm.Selection selection) {
    confirmed.observeStage(selection);
    var options = PlanOptions.from(standing.freshness(), selection);
    var refusal = refusal(options);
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
    if (form.raise()) return;
    form.showStaged(
        choices,
        panel ->
            panel.changeStaging(
                options,
                settings -> options.match(standing.freshness(), settings),
                () -> refusal(options),
                this::openMatchingPlan),
        submitted);
  }

  private @Nullable String refusal(PlanOptions options) {
    var refusal = actions.unavailableReason(CommandFlow.STAGING);
    if (refusal != null) return refusal;
    if (!options.stillAvailable(standing.freshness())) return PlanOptions.CHANGED;
    return runs.blocked(scope.root())
        ? "A command is still using this site. Check its result before trying again."
        : null;
  }

  private void openMatchingPlan(
      SiteState.Planned confirmation, SiteArtifactReads.PlanDisplay read) {
    if (!closed) finished.reused(confirmation, read);
  }

  @Override
  public void close() {
    closed = true;
  }
}
