package org.assemblyengine.studio.workspace.plan;

import java.util.function.Supplier;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.site.CommandBindings;

/// The commands that work on one saved plan chosen by id: Compare, Render and Note.
///
/// Each is refused only while no plan is known, by the last read's list and the plans made or
/// selected since, and each captures its plan's target when it is chosen.
public final class SavedPlanCommands {
  private final CommandTargetCapture targets;
  private final LocalCommandForms local;
  private final PlanComparison comparison;
  private final Supplier<KnownPlans> known;
  private final boolean demo;

  /// @param known the plans the last read listed and those seen since, read when asked
  public SavedPlanCommands(
      CommandTargetCapture targets,
      LocalCommandForms local,
      PlanComparison comparison,
      Supplier<KnownPlans> known,
      boolean demo) {
    this.targets = targets;
    this.local = local;
    this.comparison = comparison;
    this.known = known;
    this.demo = demo;
  }

  public void bind(CommandBindings commands) {
    commands.bindPlan("plan.compare", comparison::open, () -> known.get().compareReason());
    commands.bindPlan(
        "plan.render",
        plan -> open(CommandForm.RENDER, plan),
        () ->
            demo
                ? "Studio shows saved renders in the demo. Open a local site to create new renders."
                : known.get().noneReason("render"));
    commands.bindPlan(
        "plan.note",
        plan -> open(CommandForm.NOTE, plan),
        () ->
            demo
                ? "Recording inspected renders requires a local site."
                : known.get().noneReason("record renders for"));
  }

  private void open(CommandForm form, String id) {
    local.open(form, targets.target(form, id));
  }
}
