package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.engine.SiteInputs;
import org.assemblyengine.studio.workspace.plan.PlanFreshness;
import org.assemblyengine.studio.workspace.plan.PlanSource;
import org.assemblyengine.studio.workspace.plan.PlanStanding;
import org.assemblyengine.studio.workspace.plan.PlanUse;
import org.assemblyengine.studio.workspace.plan.SavedArtifactCatalog;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The toolbar's next step on a local site, and whether it may run now.
///
/// Render and Apply are offered only for the newest plan's catalog use, as the Plan pane has read
/// it, and Plan only after the engine has checked the design as it stands. It holds no state: each
/// answer is read afresh from the facts it weighs, so a late catalog or check leaves nothing stale.
final class NextStep {
  /// What the editor says of the design files.
  record Design(BooleanSupplier unsaved, BooleanSupplier restoring, BooleanSupplier opening) {}

  /// Work that holds the next step back, from owners the window builds after this one.
  record Busy(BooleanSupplier agentTurn, BooleanSupplier reviewOpen) {}

  private final boolean demo;
  private final WorkspaceEngine engines;
  private final LanguageServer lsp;
  private final Design design;
  private final SavedArtifactCatalog saved;
  private final SiteInputs inputs;
  private final PendingSolves pending;
  private final Supplier<PlanStanding> standing;
  private final Busy busy;

  /// @param standing the plans' standing, read only once the catalog offers Render, since the plans
  ///   are built after the first question
  NextStep(
      boolean demo,
      WorkspaceEngine engines,
      LanguageServer lsp,
      Design design,
      SavedArtifactCatalog saved,
      SiteInputs inputs,
      PendingSolves pending,
      Supplier<PlanStanding> standing,
      Busy busy) {
    this.demo = demo;
    this.engines = engines;
    this.lsp = lsp;
    this.design = design;
    this.saved = saved;
    this.inputs = inputs;
    this.pending = pending;
    this.standing = standing;
    this.busy = busy;
  }

  /// The commands the toolbar offers, in order, or none on a demo site or with no engine.
  List<String> commands() {
    if (!offered()) return List.of();
    var next = nextCommands();
    // The other steps work on saved files. Only a plan waits for the engine's check of the design.
    return PlanSource.check(lsp) == PlanSource.Check.AVAILABLE
        ? next
        : next.stream().filter(id -> !id.equals(CommandFlow.PLAN)).toList();
  }

  /// Why the toolbar's `id` is shown but waits, or null.
  @Nullable String waitReason(String id) {
    if (!offered()) return null;
    if (id.equals(CommandFlow.APPLY)) return applyWaitReason(id);
    if (!id.equals(CommandFlow.PLAN)) return null;
    var source = PlanSource.read(lsp);
    return source.toolbarWait(commandFlow(source.errors()));
  }

  /// Why the toolbar's Render or Apply can't open the newest plan now, given why the command itself
  /// can't run, or null. Both the plan and its version come from `freshness`, the publication that
  /// supplied the toolbar's choice.
  @Nullable String planCommandRefusal(
      String id, PlanFreshness freshness, @Nullable String commandReason) {
    if (!id.equals(CommandFlow.APPLY)) return commandReason;
    var plans = standing.get();
    var newest = freshness.facts().newestPlan();
    var reason = plans.catalogApplyReason(freshness, newest, commandReason);
    return newestPlanRefusal(reason, commandReason, newest, plans.showsPlan());
  }

  /// The toolbar and menu Apply take the newest saved plan, whatever the Plan pane shows. A reason
  /// about that plan says "This plan", which named nothing when no plan was open, so it first says
  /// which plan it means. A reason that holds for every plan, such as a missing engine, is left as
  /// it is.
  static @Nullable String newestPlanRefusal(
      @Nullable String reason,
      @Nullable String commandReason,
      @Nullable String newest,
      boolean planOpen) {
    if (reason == null || reason.equals(commandReason) || newest == null || newest.isBlank())
      return reason;
    var lead = planOpen ? "" : "No plan is open. ";
    var next = PlanEvidence.FINDINGS.equals(reason) ? " Show the current plan to see them." : "";
    return lead
        + "Apply uses the newest saved plan, "
        + CommandDefaults.shortId(newest)
        + ". "
        + reason
        + next;
  }

  /// The form the toolbar's Render or Apply opens.
  static CommandForm planForm(String id) {
    return id.equals(CommandFlow.APPLY) ? CommandForm.APPLY : CommandForm.RENDER;
  }

  private boolean offered() {
    return !demo && engines.current().isPresent();
  }

  private @Nullable String applyWaitReason(String id) {
    if (!nextCommands().contains(id)) return null;
    var freshness = standing.get().freshness();
    var plan = standing.get().catalogUse(freshness, freshness.facts().newestPlan());
    return plan.waitingForRead() ? PlanUse.READING_PLAN : null;
  }

  private CommandFlow commandFlow(boolean designErrors) {
    var state =
        design.unsaved().getAsBoolean()
            ? CommandFlow.Design.EDITED
            : noAuthoredElements() ? CommandFlow.Design.EMPTY : CommandFlow.Design.SAVED;
    return new CommandFlow(saved.facts(), inputs.used(), activity(designErrors), state);
  }

  private CommandFlow.Activity activity(boolean designErrors) {
    if (!saved.loaded() || design.restoring().getAsBoolean() || design.opening().getAsBoolean())
      return CommandFlow.Activity.OPENING;
    if (busy.agentTurn().getAsBoolean()) return CommandFlow.Activity.AGENT_TURN;
    if (busy.reviewOpen().getAsBoolean()) return CommandFlow.Activity.REVIEW;
    if (pending.any()) return CommandFlow.Activity.PENDING_SOLVE;
    return designErrors ? CommandFlow.Activity.DESIGN_ERRORS : CommandFlow.Activity.READY;
  }

  private List<String> nextCommands() {
    var next = commandFlow(PlanSource.hasErrors(lsp)).next();
    if (!next.contains(CommandFlow.RENDER)) return next;
    var freshness = standing.get().freshness();
    var newest = freshness.facts().newestPlan();
    var plan = standing.get().catalogUse(freshness, newest);
    return next.stream()
        .filter(action ->
            switch (action) {
              case CommandFlow.APPLY ->
                  plan.waitingForRead()
                      || standing.get().catalogApplyReason(freshness, newest, null) == null;
              case CommandFlow.RENDER -> !plan.omitRender();
              default -> true;
            })
        .toList();
  }

  /// Whether the engine has checked the design as it stands and found no element in it, which is a
  /// site with only its settings. Unknown until a check has bound, so nothing is said on a guess.
  boolean noAuthoredElements() {
    return lsp.designCurrent() && lsp.elements().isEmpty() && !design.unsaved().getAsBoolean();
  }
}
