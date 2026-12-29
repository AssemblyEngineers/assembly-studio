package org.assemblyengine.studio.workspace.site;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;

/// Whether the design waits for a solve before a plan can be made, and which elements it waits for.
///
/// Plan freshness, the toolbar's next step, Create plan and the solve commands all ask this, so it
/// sits apart from all of them: a plan can ask whether a solve is pending without reaching the
/// solve workflow, and a solve can start while the plan stays on show. Every answer is read afresh
/// from the engine, so it holds no state of its own.
public final class PendingSolves {
  private final LanguageServer lsp;
  private final BooleanSupplier planBuilt;

  public PendingSolves(LanguageServer lsp) {
    this(lsp, () -> false);
  }

  /// @param planBuilt whether the newest plan's build is all that has changed since it was made
  public PendingSolves(LanguageServer lsp, BooleanSupplier planBuilt) {
    this.lsp = lsp;
    this.planBuilt = planBuilt;
  }

  /// Whether any element needs a solve. The engine's count is used when it gives one, since it also
  /// counts elements whose findings it has not published.
  public boolean any() {
    var count = lsp.pendingSolveCount();
    return count.isPresent()
        ? count.getAsInt() > 0
        : lsp.diagnostics().stream().map(SolveStanding::of).anyMatch(SolveStanding::direct);
  }

  /// The elements whose findings say they need a solve, each named once, in the engine's order.
  public List<String> blockingPlan() {
    return lsp.diagnostics().stream()
        .filter(finding -> SolveStanding.of(finding).direct())
        .map(LanguageServer.Diagnostic::namedPart)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  /// What to do before a plan, naming the elements to solve.
  public String nextStep() {
    var names = blockingPlan();
    return !names.isEmpty() && onlyOutOfDate() && planBuilt.getAsBoolean()
        ? PlanEvents.solveAfterBuild(names)
        : PlanEvents.solveNextStep(names);
  }

  /// An element that was never solved did not get that way from a build.
  private boolean onlyOutOfDate() {
    return lsp.diagnostics().stream()
        .map(SolveStanding::of)
        .filter(SolveStanding::direct)
        .allMatch(standing -> standing == SolveStanding.STALE);
  }
}
