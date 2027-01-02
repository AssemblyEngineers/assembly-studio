package org.assemblyengine.studio.workspace;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.SolveOwnerText;
import org.assemblyengine.studio.workspace.extension.ElementSolveWorkflow;
import org.assemblyengine.studio.workspace.extension.SolveOwnerLookup;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Why the run widget's solve can't run now, and whether one waits for the design check. The
/// toolbar, the review, the Solve commands and the drawing tools all ask, and each gets the same
/// sentence for the same moment.
///
/// It only answers. Every answer is read afresh from the solve workflow, the selection, the solvers
/// found for it, the loaded extensions and the engine, so it holds no state of its own.
final class SolveAvailability {
  /// Why a solve can't start while the agent writes to the site.
  static final String AGENT_WRITING = "Wait for the agent turn to finish.";

  private final LanguageServer language;
  private final ElementSolveWorkflow solves;
  private final ElementSelection selection;
  private final SolveOwnerLookup owners;
  private final Supplier<ExtensionWorkspace> extensions;
  private final Supplier<ExtensionWorkspace.SolveEngine> engine;
  private final BooleanSupplier agentWriting;
  private final Supplier<@Nullable String> restoreReason;

  /// @param owners the solvers found for a selected element that has no solve of its own
  /// @param extensions the site's extensions, or null for a site that loads none or before they
  ///   load
  /// @param engine whether the engine the solves run with is starting, ready or unavailable
  /// @param agentWriting whether the agent owns the site's files now
  SolveAvailability(
      LanguageServer language,
      ElementSolveWorkflow solves,
      ElementSelection selection,
      SolveOwnerLookup owners,
      Supplier<ExtensionWorkspace> extensions,
      Supplier<ExtensionWorkspace.SolveEngine> engine,
      Supplier<@Nullable String> restoreReason,
      BooleanSupplier agentWriting) {
    this.language = language;
    this.solves = solves;
    this.selection = selection;
    this.owners = owners;
    this.extensions = extensions;
    this.engine = engine;
    this.agentWriting = agentWriting;
    this.restoreReason = restoreReason;
  }

  /// Why the solve the toolbar shows can't run, or null.
  ///
  /// @param report what the selected element's module reports, or null when it reports nothing
  /// @param recall the last solve, offered while nothing is selected, or null
  @Nullable String blockedReason(
      ElementSolveWorkflow.@Nullable Report report, ElementSolveWorkflow.@Nullable Recall recall) {
    var waiting = restoreReason.get();
    if (waiting != null) return waiting;
    if (recall != null) return recall.unavailableReason();
    if (report == null) return idleReason();
    var solve = report.standing();
    if (solve.state() == Contributions.SolveStanding.UNAVAILABLE && solve.solveAction().isEmpty()) {
      var repair = new DesignState(DesignState.site(language, false)).runReason();
      if (repair.isPresent()) return repair.orElseThrow();
    }
    return report.unavailableReason();
  }

  /// Why Solve with nothing selected can't run the last solve, or what it would solve.
  @Nullable String lastSolveReason() {
    var recall = solves.rememberedSolve();
    if (recall != null && recall.unavailableReason() != null) return recall.unavailableReason();
    if (recall != null) return startRefusal();
    var selected = selection.current();
    var modules = extensions.get();
    if (selected != null) {
      var report = solves.currentReport();
      if (report == null)
        return modules == null ? "The engine is not ready." : modules.missingSolveReason();
      var reason = blockedReason(report, null);
      return reason == null ? "Solve runs for the selected element, " + selected + "." : reason;
    }
    var reason = idleReason();
    return reason != null ? reason : "No loaded extension solves this site.";
  }

  /// What Solve offers for the elements that need a solve while nothing is selected, or null. One
  /// element is selected and solved as its module does it. Several, or one that no module can be
  /// asked for, are solved together.
  WorkspaceToolbar.@Nullable Unselected unselectedNeed() {
    return selection.current() != null ? null : neededSolve();
  }

  /// The solve the design waits for, whatever is selected, or null.
  WorkspaceToolbar.@Nullable Unselected neededSolve() {
    var needed = solves.needed();
    if (needed.isEmpty()) return null;
    var modules = extensions.get();
    boolean alone =
        needed.size() == 1
            && modules != null
            && modules.showsSolveSlot()
            && solves.planTarget(needed) != null;
    return alone
        ? WorkspaceToolbar.Unselected.needed(needed.getFirst())
        : WorkspaceToolbar.Unselected.allNeeded();
  }

  /// Why the first element a plan waits for can't be selected and solved, or null.
  @Nullable String forPlanReason() {
    var needed = solves.needed();
    if (needed.isEmpty()) return "No plan is waiting for a solve.";
    var refusal = startRefusal();
    if (refusal != null) return refusal;
    var modules = extensions.get();
    if (modules == null) return "The engine is not ready.";
    if (engine.get() == ExtensionWorkspace.SolveEngine.STARTING) return "The engine is starting.";
    var intent = solves.planTarget(needed);
    if (intent != null) return modules.recallUnavailableReason(intent.target());
    return language.checkingDesign()
        ? "Wait for the design check to finish."
        : "Studio can’t find " + needed.getFirst() + " in the design.";
  }

  /// Why no solve may start now, whatever is selected, or null.
  @Nullable String startRefusal() {
    var waiting = restoreReason.get();
    if (waiting != null) return waiting;
    return agentWriting.getAsBoolean() ? AGENT_WRITING : null;
  }

  /// Why the selected solve offers no options, once the toolbar that shows them exists.
  @Nullable String missingOptionsReason() {
    if (solves.options() != null) return null;
    var modules = extensions.get();
    return modules == null
        ? "The engine is not ready."
        : modules.missingSolveOptionsReason(solves.currentReport() != null);
  }

  /// Whether a solve is held until the design check in flight settles.
  boolean waitingForCheck() {
    var modules = extensions.get();
    return solves.waitingForCheck() || modules != null && modules.solveWaitingForCheck();
  }

  /// Whether Cancel would stop a module's survey that is held for that check, since a module's wait
  /// is given up before the window's own.
  boolean surveyWaitingForCheck() {
    var modules = extensions.get();
    return modules != null && modules.surveyWaitingForCheck();
  }

  /// Keeps the disabled run widget in place while a site with solves waits for its selection or
  /// engine. A null reason leaves it hidden when the current selection has no solve controls.
  private @Nullable String idleReason() {
    var modules = extensions.get();
    if (modules == null || !modules.showsSolveSlot()) return null;
    if (engine.get() == ExtensionWorkspace.SolveEngine.STARTING) return "The engine is starting.";
    var name = selection.current();
    if (name == null) return ElementSelection.SELECT_TO_SOLVE;
    var found = owners.owners();
    if (!found.isEmpty())
      return SolveOwnerText.disabledSolve(
          name, found.stream().map(LanguageServer.Element::name).toList());
    return modules.missingSolveReason();
  }
}
