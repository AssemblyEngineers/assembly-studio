package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.review.StaleSolves;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The commands that start or stop a solve: the last solve again, the solve a plan waits for, every
/// element that is out of date, and Cancel.
///
/// An element's solve starts by selecting its target, which shows it in the Inspector and the
/// preview and leaves the caret where it is. The workflow then runs the module's action once the
/// module has read the selection, or drops the request if anything changes first or the action is
/// off for an element that has been read.
final class SolveCommands {
  /// Why another solve can't be asked for while one waits in the preview.
  static final String WAITING = ExtensionJobs.SOLVE_WAITING;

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
  private final StaleSolves proposals;
  private final StatusBar status;
  private final Updates updates;
  private final SolvePreview preview;
  private final SolveOrder order;
  private final Supplier<@Nullable String> settlement;

  /// @param extensions the site's extensions, or null for a site that loads none or before they
  ///   load
  /// @param engines the engine a solve of everything out of date runs with
  /// @param proposals the review, which runs and holds a solve of everything out of date
  /// @param preview shows what a solve will run before it runs
  /// @param order what the engine says a solve of everything out of date would run
  /// @param settlement why the world must wait before any new work, or null when clear
  SolveCommands(
      DemoSite site,
      ElementSolveWorkflow solves,
      SolveAvailability availability,
      Supplier<ExtensionWorkspace> extensions,
      WorkspaceEngine engines,
      StaleSolves proposals,
      StatusBar status,
      Updates updates,
      SolvePreview preview,
      SolveOrder order,
      Supplier<@Nullable String> settlement) {
    this.site = site;
    this.solves = solves;
    this.availability = availability;
    this.extensions = extensions;
    this.engines = engines;
    this.proposals = proposals;
    this.status = status;
    this.updates = updates;
    this.preview = preview;
    this.order = order;
    this.settlement = settlement;
  }

  void bind(CommandBindings commands) {
    commands.bind("solve.last-element", this::solveLast, availability::lastSolveReason);
    commands.bind("solve.out-of-date", this::solveOutOfDate, this::outOfDateReason);
    commands.bind(
        "solve.for-plan",
        this::solveNeeded,
        () -> status.hasAction("solve.for-plan") ? null : availability.forPlanReason());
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

  /// A request that was refused for this solve is already waiting for it, so the elements are
  /// solved whether or not the status bar still offers to.
  private void solveNeeded() {
    var needed = solves.needed();
    // With nothing left to solve, a standing offer is what says so.
    if (needed.isEmpty()) status.runAction("solve.for-plan");
    else solveForPlan(needed);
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
    if (preview.waiting()) {
      refuseWhileWaiting();
      return;
    }
    // The module asks for its solve only once it has read the selection, and keys pressed until
    // then are the builder typing on.
    var typed = preview.typing();
    updates.choosing();
    solves.selectForSolve(intent, action -> preview.carryOut(typed, action));
    updates.chosen();
  }

  /// Says that another solve waits, and gives its card the keys to answer it with.
  private void refuseWhileWaiting() {
    status.message(WAITING);
    preview.takeKeys(preview.typing());
  }

  /// Solves every element that is out of date as one review set, against the world snapshot and
  /// block list the design checks use. The preview shows the command and the elements first, unless
  /// the builder has turned it off.
  private void solveOutOfDate() {
    // The command stays available while a solve waits, so that asking again reaches its card.
    if (preview.waiting()) {
      refuseWhileWaiting();
      return;
    }
    var why = outOfDateReason();
    if (why != null) {
      status.message(why);
      return;
    }
    order.forget();
    var request = new OutOfDate();
    if (preview.ask(request::read, request::start, () -> {}) == null) {
      request.capture();
      request.start();
    }
  }

  /// The preview rereads the request on confirmation. Keep that exact invocation through closing
  /// the card, since the language server can publish another selection on its reader thread.
  private final class OutOfDate {
    private @Nullable Invocation reviewed;

    private Invocation capture() {
      var engine = engines.current().orElse(null);
      var context = site.lsp().chosenContext().orElse(null);
      var invocation =
          StaleSolve.invocation(
              engine == null ? Path.of("ae").toAbsolutePath() : engine.executable(),
              site.root(),
              SolveContent.snapshot(context),
              SolveContent.registry(context),
              site.world().orElse(null));
      // Only a test answers the command without an engine.
      reviewed = engine == null ? null : invocation.with(engine);
      return invocation;
    }

    private SolveContent read() {
      return SolveContent.outOfDate(
          site.lsp(), order::current, StaleSolve.shown(capture()), outOfDateReason());
    }

    private void start() {
      var why = outOfDateReason();
      if (why != null) {
        status.message(why);
        return;
      }
      if (reviewed != null
          && !engines.current().equals(java.util.Optional.ofNullable(reviewed.engine()))) {
        status.message("The engine changed. Review the solve again.");
        return;
      }
      proposals.solveOutOfDate(reviewed);
    }
  }

  /// Why the solve of everything out of date can't run, apart from a solve waiting in the preview.
  private @Nullable String outOfDateReason() {
    if (site.isDemo()) return "Solving requires a local site. The demo changes no files.";
    var waiting = settlement.get();
    if (waiting != null) return waiting;
    try {
      var scope = new SiteScope(site);
      new SiteWriteLock(scope.root(), scope.world()).checkLayout();
      var world = scope.inspection();
      if (world != null) {
        world.checkCurrent();
        world.checkSolveLayout();
      }
    } catch (IOException | SecurityException changed) {
      return "The site or assembly changed. Reopen it before solving. " + changed.getMessage();
    }
    return proposals.solveOutOfDateReason(engines.current().isPresent());
  }

  private void cancel() {
    var modules = extensions.get();
    // The waiting solve is the one in front of the builder, and nothing of it has run.
    if (preview.waiting()) preview.cancel();
    else if (proposals.staleSolveRunning()) proposals.cancelStaleSolve();
    else if (modules != null && modules.solveWaitingForCheck()) modules.cancelSolveWait();
    else {
      solves.cancelPending();
      updates.cancelled();
    }
  }

  private @Nullable String cancelReason() {
    return preview.waiting() || proposals.staleSolveRunning() || availability.waitingForCheck()
        ? null
        : "No solve is running or waiting for the design check.";
  }
}
