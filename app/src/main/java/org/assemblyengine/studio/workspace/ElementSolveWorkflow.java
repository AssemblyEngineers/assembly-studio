package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;

/// Owns the run widget's element targets on the event thread. The remembered target can be reused
/// across checks. A pending request belongs to one selection and one check, until the extension
/// action takes over. Leaving the selection or replacing the check retires that request.
final class ElementSolveWorkflow implements AutoCloseable {
  record Target(String name, Path file) {
    boolean matches(String selected, Path source) {
      return name.equals(selected) && file.equals(source);
    }
  }

  private record Check(long connection, long requestRevision, long sourceRevision) {
    static Check capture(LanguageServer language) {
      return new Check(
          language.connectionGeneration(),
          language.designCheckRevision(),
          language.designSourceRevision());
    }

    boolean current(LanguageServer language) {
      // A session can replace its delegate between reading the generation and the revisions.
      return equals(capture(language)) && connection == language.connectionGeneration();
    }
  }

  private record Request(Target target, Check check) {}

  private final LanguageServer language;
  private final ElementSelection selection;
  private final SiteActions actions;
  private final Supplier<SolveStatus> solver;
  private final BooleanSupplier agentWriting;
  private final Runnable stopSelection;
  private Target remembered;
  private SolveStatus standing;
  private Request pending;
  private Request queued;
  private boolean closed;

  ElementSolveWorkflow(
      LanguageServer language,
      ElementSelection selection,
      SiteActions actions,
      Supplier<SolveStatus> solver,
      BooleanSupplier agentWriting) {
    this.language = language;
    this.selection = selection;
    this.actions = actions;
    this.solver = solver;
    this.agentWriting = agentWriting;
    stopSelection = selection.onChange(unused -> retireStaleRequest());
  }

  SolveStatus refresh() {
    if (closed) return null;
    standing = reportedStanding();
    if (standing != null) {
      var target = declaration(standing.element(), selection.file());
      if (target != null) remembered = target;
    }
    retireStaleRequest();
    var request = pending;
    if (request != null && queued != request && action(standing) != null && checked(request)) {
      queued = request;
      // Let the selection's other listeners finish before invoking the extension action.
      SwingUtilities.invokeLater(() -> dispatch(request));
    }
    return standing;
  }

  String selectedAction() {
    return action(standing);
  }

  boolean hasStanding() {
    return standing != null;
  }

  Target rememberedTarget() {
    if (selection.current() != null
        || remembered == null
        || language.state() == LanguageServer.State.RELOADING) return null;
    return declaration(remembered.name(), remembered.file());
  }

  List<String> elementsBlockingPlan() {
    return language.diagnostics().stream()
        .filter(finding -> SolveStanding.of(finding).direct())
        .map(LanguageServer.Diagnostic::namedPart)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  Target planTarget(List<String> names) {
    var needed = elementsBlockingPlan();
    for (var name : names) {
      if (!needed.contains(name)) continue;
      var target = declaration(name, null);
      if (target != null) return target;
    }
    return null;
  }

  void selectForSolve(Target target) {
    if (closed || agentWriting.getAsBoolean()) return;
    var check = Check.capture(language);
    if (declaration(target.name(), target.file()) == null || !check.current(language)) return;
    pending = new Request(target, check);
    selection.select(target.name(), target.file());
  }

  boolean waitingForCheck() {
    return pending != null && current(pending) && language.checkingDesign();
  }

  boolean cancelPending() {
    if (pending == null) return false;
    pending = null;
    queued = null;
    return true;
  }

  private void dispatch(Request request) {
    if (queued == request) queued = null;
    if (pending != request) return;
    retireStaleRequest();
    if (pending != request || !checked(request)) return;
    var id = action(reportedStanding());
    if (id == null) return;
    var invocation = actions.availableInvocation(id);
    if (invocation.isEmpty()) return;
    // Checking availability can change the solver's report before the action runs.
    if (!id.equals(action(reportedStanding()))
        || pending != request
        || !checked(request)
        || !current(request)) return;
    cancelPending();
    invocation.orElseThrow().run();
  }

  private SolveStatus reportedStanding() {
    var reported = solver.get();
    return reported != null && reported.element().equals(selection.current()) ? reported : null;
  }

  private static String action(SolveStatus standing) {
    return standing == null ? null : standing.solveAction().orElse(null);
  }

  private void retireStaleRequest() {
    if (pending != null && !current(pending)) cancelPending();
  }

  private boolean current(Request request) {
    return !closed
        && !agentWriting.getAsBoolean()
        && request.target().matches(selection.current(), selection.file())
        && request.check().current(language);
  }

  private boolean checked(Request request) {
    var target = request.target();
    return language.designCurrent()
        && language.checkedWithChosenInputs()
        && declaration(target.name(), target.file()) != null;
  }

  private Target declaration(String name, Path file) {
    Target target = null;
    for (var element : language.elements()) {
      if (!name.equals(element.name())) continue;
      var source = Path.of(element.path());
      if (file != null && !file.equals(source)) continue;
      if (target != null) return null;
      target = new Target(name, source);
    }
    return target;
  }

  @Override
  public void close() {
    closed = true;
    cancelPending();
    standing = null;
    stopSelection.run();
  }
}
