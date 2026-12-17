package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;

/// Whether the design waits for a solve before a plan can be made, and which elements it waits for.
///
/// Plan freshness, the toolbar's next step, Create plan and the solve commands all ask this, so it
/// sits apart from all of them: a plan can ask whether a solve is pending without reaching the
/// solve workflow, and a solve can start while the plan stays on show. Every answer is read afresh
/// from the engine, so it holds no state of its own.
final class PendingSolves {
  private final LanguageServer lsp;

  PendingSolves(LanguageServer lsp) {
    this.lsp = lsp;
  }

  /// Whether any element needs a solve. The engine's count is used when it gives one, since it also
  /// counts elements whose findings it has not published.
  boolean any() {
    var count = lsp.pendingSolveCount();
    return count.isPresent()
        ? count.getAsInt() > 0
        : lsp.diagnostics().stream().map(SolveStanding::of).anyMatch(SolveStanding::direct);
  }

  /// The elements whose findings say they need a solve, each named once, in the engine's order.
  List<String> blockingPlan() {
    return lsp.diagnostics().stream()
        .filter(finding -> SolveStanding.of(finding).direct())
        .map(LanguageServer.Diagnostic::namedPart)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  /// What to do before a plan, naming the elements to solve.
  String nextStep() {
    return PlanEvents.solveNextStep(blockingPlan());
  }
}
