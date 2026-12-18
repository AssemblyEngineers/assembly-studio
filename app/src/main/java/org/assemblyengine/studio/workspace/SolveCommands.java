package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// The commands that start or stop a solve: the last solve again, the solve a plan waits for, every
/// element that is out of date, and Cancel.
///
/// An element's solve starts by selecting its target, which shows it in the Inspector and the
/// preview and leaves the caret where it is. The workflow then runs the module's action once the
/// module has read the selection, or drops the request if anything changes first.
final class SolveCommands {
  /// What the window updates as a solve's target is chosen, in this order.
  interface Updates {
    /// A solve is about to select its target, so what was on show before gives way to it.
    void choosing();

    /// The solve's target has been asked for.
    void chosen();

    /// A solve waiting for its target was cancelled.
    void cancelled();
  }

  private final DemoSite site;
  private final ElementSolveWorkflow solves;
  private final SolveAvailability availability;
  private final Supplier<ExtensionWorkspace> extensions;
  private final WorkspaceEngine engines;
  private final ProposalController proposals;
  private final StatusBar status;
  private final Updates updates;

  /// @param extensions the site's extensions, or null for a site that loads none or before they
  ///   load
  /// @param engines the engine a solve of everything out of date runs with
  /// @param proposals the review, which runs and holds a solve of everything out of date
  SolveCommands(
      DemoSite site,
      ElementSolveWorkflow solves,
      SolveAvailability availability,
      Supplier<ExtensionWorkspace> extensions,
      WorkspaceEngine engines,
      ProposalController proposals,
      StatusBar status,
      Updates updates) {
    this.site = site;
    this.solves = solves;
    this.availability = availability;
    this.extensions = extensions;
    this.engines = engines;
    this.proposals = proposals;
    this.status = status;
    this.updates = updates;
  }

  void bind(CommandBindings commands) {
    commands.bind("solve.last-element", this::solveLast, availability::lastSolveReason);
    commands.bind("solve.out-of-date", this::solveOutOfDate, this::outOfDateReason);
    commands.bind(
        "solve.for-plan",
        () -> status.runAction("solve.for-plan"),
        () -> status.hasAction("solve.for-plan") ? null : "No plan is waiting for a solve.");
    commands.bind("solve.cancel", this::cancel, this::cancelReason);
  }

  /// Says which elements a plan waits for, with a Solve action that `solve` follows.
  void offerForPlan(List<String> names, Consumer<List<String>> solve) {
    String step = PlanEvents.solveNextStep(names);
    if (names.isEmpty()) status.message(step);
    else status.message(step, "solve.for-plan", "Solve", () -> solve.accept(names));
  }

  /// Solves the first of `names` that a plan still waits for.
  void solveForPlan(List<String> names) {
    var target = solves.planTarget(names);
    if (target == null) status.message("The listed elements no longer need a solve.");
    else start(target);
  }

  /// Solve with nothing selected selects the last solve's target, then solves it once its module
  /// has read it.
  private void solveLast() {
    var recall = solves.rememberedSolve();
    if (recall != null && recall.unavailableReason() == null) start(recall.intent());
  }

  private void start(ElementSolveWorkflow.Intent intent) {
    var refusal = availability.startRefusal();
    if (refusal != null) {
      status.message(refusal);
      return;
    }
    updates.choosing();
    solves.selectForSolve(intent);
    updates.chosen();
  }

  /// Solves every element that is out of date as one review set, against the world snapshot and
  /// block list the design checks use.
  private void solveOutOfDate() {
    var why = outOfDateReason();
    if (why != null) {
      status.message(why);
      return;
    }
    var engine = engines.current().orElse(null);
    if (engine == null) {
      // Only a test answers the command without an engine.
      proposals.solveOutOfDate(null);
      return;
    }
    var context = site.lsp().chosenContext().orElse(null);
    var invocation =
        StaleSolve.invocation(
                engine.executable(),
                site.root(),
                context == null || context.snapshot() == null
                    ? null
                    : context.snapshot().selector(),
                context == null || context.registry() == null
                    ? null
                    : context.registry().selector())
            .with(engine);
    proposals.solveOutOfDate(invocation);
  }

  private String outOfDateReason() {
    if (site.isDemo()) return "Solving requires a local site. The demo changes no files.";
    return proposals.solveOutOfDateReason(engines.current().isPresent());
  }

  private void cancel() {
    var modules = extensions.get();
    if (proposals.staleSolveRunning()) proposals.cancelStaleSolve();
    else if (modules != null && modules.solveWaitingForCheck()) modules.cancelSolveWait();
    else {
      solves.cancelPending();
      updates.cancelled();
    }
  }

  private String cancelReason() {
    return proposals.staleSolveRunning() || availability.waitingForCheck()
        ? null
        : "No solve is running or waiting for the design check.";
  }
}
