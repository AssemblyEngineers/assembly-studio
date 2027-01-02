package org.assemblyengine.studio.workspace.extension;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.editor.RetainedDeclaration;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.jspecify.annotations.Nullable;

/// Owns the run widget's targets on the event thread. A module can report a candidate before the
/// engine catalog confirms it. Leaving the selection keeps that evidence, while requesting a solve
/// binds it to one check and one action registration until the extension takes over.
public final class ElementSolveWorkflow implements AutoCloseable {
  public interface Solver {
    @Nullable Report selectedSolve();

    @Nullable String recallUnavailableReason(Target target);

    /// Whether the selected element's members have been read. A solve action that is off by then is
    /// refusing the element, and is not still waiting to hear about it.
    boolean selectedElementRead();
  }

  /// The standing describes the design. A reason explains unavailable controls, and a candidate can
  /// retain an exact registration while the catalog is still loading.
  public record Report(
      SolveStatus standing,
      @Nullable Target target,
      @Nullable String candidateAction,
      @Nullable String unavailableReason,
      @Nullable Target optionsTarget) {
    public Report(SolveStatus standing) {
      this(standing, null, null, null);
    }

    public Report(
        SolveStatus standing,
        @Nullable Target target,
        @Nullable String candidateAction,
        @Nullable String unavailableReason) {
      this(standing, target, candidateAction, unavailableReason, null);
    }
  }

  /// A popup borrows these registrations for one selection and one retained declaration. Its target
  /// does not depend on the extension offering a command to start another solve.
  public record Options(Target target, long selectionRevision, List<StudioAction> actions) {}

  public record Target(RetainedDeclaration declaration, long connection, long sourceRevision) {
    public static @Nullable Target find(LanguageServer language, String name, @Nullable Path file) {
      long connection = language.connectionGeneration();
      long source = language.designSourceRevision();
      var declaration = RetainedDeclaration.find(language, name, file);
      if (declaration == null) return null;
      var target = new Target(declaration, connection, source);
      return target.sameSource(language) ? target : null;
    }

    static @Nullable Target fromPlanFinding(LanguageServer language, String name) {
      // Plan recovery can point to an element in a check still in flight. The last published
      // declaration locates the selection, but dispatch still requires a matching retained binding.
      var check = Check.capture(language);
      var snapshot = language.elementsSnapshot().orElse(null);
      if (snapshot == null) return null;
      var declarations =
          language.elements().stream()
              .filter(element -> name.equals(element.name()))
              .limit(2)
              .toList();
      if (declarations.size() != 1) return null;
      var element = declarations.getFirst();
      var key =
          new LanguageServer.ElementKey(
              element.path(), element.first(), element.firstCharacter(), snapshot);
      var target =
          new Target(
              new RetainedDeclaration(element, key), check.connection(), check.sourceRevision());
      return language.elementsSnapshot().filter(snapshot::equals).isPresent()
              && check.current(language)
          ? target
          : null;
    }

    String name() {
      return declaration.element().name();
    }

    Path file() {
      return declaration.file();
    }

    boolean sameDeclaration(@Nullable Target other) {
      return other != null
          && connection == other.connection
          && sourceRevision == other.sourceRevision
          && declaration.sameDeclarationSpan(other.declaration);
    }

    boolean sameSource(LanguageServer language) {
      return sourceRevision == language.designSourceRevision()
          && connection == language.connectionGeneration();
    }

    boolean matches(ElementSelection selection) {
      var selectedFile = selection.file();
      return name().equals(selection.current())
          && (selectedFile == null || file().equals(selectedFile));
    }

    public boolean stillRetained(LanguageServer language) {
      return language.retainedTarget(name()).filter(declaration.key()::equals).isPresent()
          && sameSource(language);
    }

    boolean retainedDuringCheck(LanguageServer language) {
      // A check of the same source may temporarily withhold its binding. It can still accept a
      // request to wait, provided the retained snapshot is the one that located this declaration.
      return language.checkingDesign()
          && language.elementsSnapshot().filter(declaration.key().snapshot()::equals).isPresent()
          && sameSource(language);
    }
  }

  /// Plan recovery chooses a declaration first. A recall also has an exact action registration.
  public record Intent(Target target, @Nullable StudioAction registration) {}

  public record Recall(Intent intent, @Nullable String unavailableReason) {
    public String name() {
      return intent.target().name();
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

  private static final class Request {
    private final Target target;
    private final Check check;
    private final Consumer<Runnable> carryOut;
    private @Nullable StudioAction registration;

    Request(Intent intent, Check check, Consumer<Runnable> carryOut) {
      this.target = intent.target();
      this.registration = intent.registration();
      this.check = check;
      this.carryOut = carryOut;
    }
  }

  private final LanguageServer language;
  private final PendingSolves pendingSolves;
  private final ElementSelection selection;
  private final SiteActions actions;
  private final Supplier<? extends Solver> solver;
  private final BooleanSupplier agentWriting;
  private final Map<String, StudioAction> registrations = new HashMap<>();
  private final Runnable stopSelection;
  private final Runnable stopActions;
  private @Nullable Intent remembered;
  private @Nullable Report currentReport;
  private @Nullable Options currentOptions;
  private @Nullable Request pending;
  private @Nullable Request queued;
  private long selectionRevision;
  private boolean closed;

  public ElementSolveWorkflow(
      LanguageServer language,
      PendingSolves pendingSolves,
      ElementSelection selection,
      SiteActions actions,
      Supplier<? extends Solver> solver,
      BooleanSupplier agentWriting) {
    this.language = language;
    this.pendingSolves = pendingSolves;
    this.selection = selection;
    this.actions = actions;
    this.solver = solver;
    this.agentWriting = agentWriting;
    stopSelection =
        selection.onChange(unused -> {
          selectionRevision++;
          retireStaleRequest();
        });
    stopActions =
        actions.subscribe(
            new SiteActions.Listener() {
              @Override
              public void added(StudioAction action) {
                // Each publication supplies a fresh object, even when the id is reused.
                registrations.put(action.id(), action);
              }

              @Override
              public void removed(StudioAction action) {
                registrations.remove(action.id());
              }
            });
  }

  public @Nullable Report refresh() {
    if (closed) return null;
    var report = selectedReport();
    var options = resolveOptions(report);
    // A new report can describe a different solve while reusing the same action IDs, so it always
    // brings new options. A refresh that finds nothing new keeps the options an open menu borrowed.
    if (!Objects.equals(report, currentReport) || !sameCommands(options, currentOptions))
      currentOptions = options;
    currentReport = report;
    var offer = registeredOffer(report);
    if (offer != null) remembered = offer;
    retireStaleRequest();
    var request = pending;
    if (request != null
        && offer != null
        && Objects.requireNonNull(offer.registration()).id().equals(selectedAction()))
      queue(request, offer);
    return report;
  }

  private void queue(Request request, Intent offer) {
    if (!request.target.sameDeclaration(offer.target())) return;
    if (request.registration == null) request.registration = offer.registration();
    if (request.registration != offer.registration()) {
      cancelPending();
    } else if (queued != request && checked(request)) {
      queued = request;
      // Let the selection's other listeners finish before invoking the extension action.
      SwingUtilities.invokeLater(() -> dispatch(request));
    }
  }

  public @Nullable String selectedAction() {
    return currentReport == null ? null : action(currentReport.standing());
  }

  public @Nullable Report currentReport() {
    return currentReport;
  }

  private @Nullable Options resolveOptions(@Nullable Report report) {
    if (report == null || report.optionsTarget() == null) return null;
    var standing = report.standing();
    var commands =
        Stream.concat(standing.detailAction().stream(), standing.undoAction().stream())
            .distinct()
            .map(id -> Actions.has(id) ? Actions.get(id) : registrations.get(id))
            .filter(Objects::nonNull)
            .toList();
    return commands.isEmpty()
        ? null
        : new Options(report.optionsTarget(), selectionRevision, commands);
  }

  /// Compares registrations by identity, because a replacement can look the same.
  private static boolean sameCommands(@Nullable Options now, @Nullable Options before) {
    if (now == null || before == null) return now == before;
    if (!now.target().equals(before.target())
        || now.selectionRevision() != before.selectionRevision()
        || now.actions().size() != before.actions().size()) return false;
    for (int i = 0; i < now.actions().size(); i++)
      if (now.actions().get(i) != before.actions().get(i)) return false;
    return true;
  }

  public @Nullable Options options() {
    var options = currentOptions;
    return options != null
            && options.selectionRevision() == selectionRevision
            && options.target().stillRetained(language)
            && options.actions().stream()
                .allMatch(action -> Actions.has(action.id()) || registered(action))
        ? options
        : null;
  }

  public @Nullable Recall rememberedSolve() {
    if (closed || selection.current() != null || remembered == null) return null;
    var intent = remembered;
    var target = intent.target();
    var bound = Target.find(language, target.name(), null);
    // Only a published offer is remembered, and it carries its registration.
    if (!registered(Objects.requireNonNull(intent.registration()))
        || !target.sameSource(language)
        || bound != null && !target.sameDeclaration(bound)) {
      remembered = null;
      return null;
    }
    var module = solver.get();
    if (module == null) return null;
    var reason = module.recallUnavailableReason(target);
    if (reason == null && bound == null && !target.retainedDuringCheck(language)) {
      reason =
          language.checkingDesign()
              ? "Wait for the design check to finish."
              : "Select " + target.name() + " to solve it.";
    }
    return new Recall(intent, reason);
  }

  /// The elements a plan waits for a solve of, in the engine's order.
  public List<String> needed() {
    return pendingSolves.blockingPlan();
  }

  public @Nullable Intent planTarget(List<String> names) {
    var needed = pendingSolves.blockingPlan();
    for (var name : names) {
      if (!needed.contains(name)) continue;
      var target = Target.fromPlanFinding(language, name);
      if (target != null && locatable(target)) return new Intent(target, null);
    }
    return null;
  }

  /// @param carryOut runs the module's action once the module has read the selection, for a caller
  ///   that has something to tell that action about when the solve was asked for
  public void selectForSolve(Intent intent, Consumer<Runnable> carryOut) {
    retireStaleRequest();
    if (closed || pending != null || agentWriting.getAsBoolean() || !canSelect(intent)) return;
    var check = Check.capture(language);
    var target = intent.target();
    if (!locatable(target) || !check.current(language)) return;
    pending = new Request(intent, check, carryOut);
    selection.select(target.name(), target.file());
  }

  private boolean canSelect(Intent intent) {
    if (intent.registration() == null) return true;
    var recall = rememberedSolve();
    return recall != null && recall.intent() == intent && recall.unavailableReason() == null;
  }

  public boolean waitingForCheck() {
    return pending != null && current(pending) && language.checkingDesign();
  }

  public boolean cancelPending() {
    if (pending == null) return false;
    pending = null;
    queued = null;
    return true;
  }

  private void dispatch(Request request) {
    if (queued == request) queued = null;
    if (!admitted(request)) return;
    // Admission found this registration in a published offer.
    var registration = Objects.requireNonNull(request.registration);
    var invocation = actions.availableInvocation(registration.id());
    if (!admitted(request)) return;
    if (invocation.isEmpty()) {
      // A press starts at once or not at all. Kept, it would start a solve when the action comes
      // back on, as after a running solve or a review.
      if (solver.get().selectedElementRead()) cancelPending();
      return;
    }
    cancelPending();
    request.carryOut.accept(invocation.orElseThrow());
  }

  private boolean admitted(Request request) {
    retireStaleRequest();
    if (pending != request || !checked(request)) return false;
    var report = selectedReport();
    if (report == null) return false;
    var offer = registeredOffer(report);
    if (offer == null || !request.target.sameDeclaration(offer.target())) return false;
    if (request.registration != offer.registration()) {
      cancelPending();
      return false;
    }
    // Reading the report or availability can publish a replacement before the action runs.
    return Objects.requireNonNull(request.registration).id().equals(action(report.standing()))
        && pending == request
        && checked(request)
        && current(request);
  }

  private @Nullable Report selectedReport() {
    var module = solver.get();
    var name = selection.current();
    if (module == null) return null;
    long selected = selectionRevision;
    long connection = language.connectionGeneration();
    var report = module.selectedSolve();
    return report != null
            && name != null
            && name.equals(report.standing().element())
            && selected == selectionRevision
            && connection == language.connectionGeneration()
        ? report
        : null;
  }

  private @Nullable Intent registeredOffer(@Nullable Report report) {
    if (report == null || report.target() == null || !report.target().matches(selection))
      return null;
    var target = report.target();
    if (!target.stillRetained(language)) return null;
    var registration = registrations.get(report.candidateAction());
    return registration == null ? null : new Intent(target, registration);
  }

  private static @Nullable String action(SolveStatus standing) {
    return standing.solveAction().orElse(null);
  }

  private boolean registered(StudioAction registration) {
    return registrations.get(registration.id()) == registration;
  }

  private void retireStaleRequest() {
    var request = pending;
    if (request == null) return;
    if (!current(request) || language.designCurrent() && !sameBoundDeclaration(request.target))
      cancelPending();
  }

  private boolean current(Request request) {
    return !closed
        && !agentWriting.getAsBoolean()
        && request.target.name().equals(selection.current())
        && request.target.file().equals(selection.file())
        && (request.registration == null || registered(request.registration))
        && request.check.current(language);
  }

  private boolean locatable(Target target) {
    return sameBoundDeclaration(target) || target.retainedDuringCheck(language);
  }

  private boolean checked(Request request) {
    return language.designCurrent()
        && language.checkedWithChosenInputs()
        && sameBoundDeclaration(request.target);
  }

  private boolean sameBoundDeclaration(Target target) {
    return target.sameDeclaration(Target.find(language, target.name(), target.file()));
  }

  @Override
  public void close() {
    closed = true;
    cancelPending();
    currentReport = null;
    currentOptions = null;
    remembered = null;
    stopSelection.run();
    stopActions.run();
    registrations.clear();
  }
}
