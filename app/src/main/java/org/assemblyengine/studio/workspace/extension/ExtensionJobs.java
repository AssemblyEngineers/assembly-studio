package org.assemblyengine.studio.workspace.extension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.workspace.editor.DesignDocuments;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.ReportedStop;
import org.assemblyengine.studio.workspace.review.JobPreviews;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.SaveFailureMessage;

/// One module's worker jobs. All public operations and observations belong to the EDT; protocol
/// requests run in the background. A request's jobId is a published solver name of this component,
/// not a worker job digest. Arguments name an element, or give a path, line and character with
/// optional snapshot. The path is site-relative with slash separators and no empty, dot or parent
/// segments; positions are nonnegative decimal int strings, and snapshot is a lowercase 64-digit
/// SHA-256 digest. Unknown keys, missing values and malformed values throw IllegalArgumentException
/// before I/O. Updates use pending, running, cancelling and the Engine's lowercase terminal outcome
/// names. Progress is a fraction, or -1 when the worker has not supplied a usable total.
public final class ExtensionJobs implements Jobs, AutoCloseable {
  private static final Set<String> ARGUMENTS = Set.of("path", "line", "character", "snapshot");

  /// Why a solve is refused while another waits in the preview.
  public static final String SOLVE_WAITING =
      "Start or cancel the solve that is waiting for you first.";

  private final String componentId;
  private final LanguageServer lsp;
  private final DesignDocuments editor;
  private final JobClient client;
  private final Consumer<String> status;
  private final Consumer<Notice> notice;
  private final Consumer<String> completedJob;
  private final RunLog runs;
  private final JobPreviews previews;
  private final Runnable changed;
  private final Set<Handle> handles = new LinkedHashSet<>();
  private final Map<String, Stops> stoppedElements = new LinkedHashMap<>();

  private record Stops(
      long generation, long sourceRevision, boolean builderReason, List<JobClient.Stop> values) {}

  private boolean presentationFailed;
  private Handle active;
  private boolean closed;
  private Window window = Window.NONE;

  /// What one solve would run.
  ///
  /// @param element the element's name, or null when the engine has not named it
  /// @param unavailable why it can't start now, or null
  public record Solve(String element, String component, String solver, String unavailable) {}

  /// What the window does for a module's solves before they reach the engine.
  public interface Window {
    /// No window: solves start at once and there is no solve of everything out of date.
    Window NONE =
        new Window() {
          @Override
          public boolean waiting() {
            return false;
          }

          @Override
          public BooleanSupplier typing() {
            return () -> false;
          }

          @Override
          public Runnable ask(
              Supplier<Solve> solve, Runnable start, Runnable cancel, BooleanSupplier typed) {
            return null;
          }

          @Override
          public void takeKeys(BooleanSupplier typed) {}

          @Override
          public void starting() {}

          @Override
          public Optional<String> solveOutOfDate() {
            throw new UnsupportedOperationException("This window has no solve of its own.");
          }
        };

    /// Whether a solve waits for the builder to start it.
    boolean waiting();

    /// Starts noting whether a key is pressed, for a question that opens later than it is asked
    /// for. What it returns says so when asked.
    BooleanSupplier typing();

    /// Shows what a solve would run and waits for the builder.
    ///
    /// @param solve what would run, read again each time the question is looked at
    /// @param typed what [#typing] returned when the solve was asked for
    /// @return what takes the question down, or null when solves start at once
    Runnable ask(Supplier<Solve> solve, Runnable start, Runnable cancel, BooleanSupplier typed);

    /// Gives the waiting question the keys, for a solve refused because of it.
    ///
    /// @param typed what [#typing] returned when the refused solve was asked for
    void takeKeys(BooleanSupplier typed);

    /// Told when a module's solve goes ahead, which is when what the window says about the last one
    /// no longer stands.
    void starting();

    /// Asks for Studio's solve of everything out of date, or returns why it can't start.
    Optional<String> solveOutOfDate();
  }

  public ExtensionJobs(
      String componentId,
      LanguageServer lsp,
      DesignDocuments editor,
      RunLog runs,
      JobPreviews previews,
      Consumer<String> status,
      Consumer<Notice> notice,
      Consumer<String> completedJob,
      Runnable changed) {
    this(componentId, lsp, null, editor, runs, previews, status, notice, completedJob, changed);
  }

  ExtensionJobs(
      String componentId,
      JobClient client,
      DesignDocuments editor,
      RunLog runs,
      JobPreviews previews,
      Consumer<String> status,
      Consumer<Notice> notice,
      Consumer<String> completedJob,
      Runnable changed) {
    this(
        componentId,
        null,
        Objects.requireNonNull(client),
        editor,
        runs,
        previews,
        status,
        notice,
        completedJob,
        changed);
  }

  private ExtensionJobs(
      String componentId,
      LanguageServer lsp,
      JobClient client,
      DesignDocuments editor,
      RunLog runs,
      JobPreviews previews,
      Consumer<String> status,
      Consumer<Notice> notice,
      Consumer<String> completedJob,
      Runnable changed) {
    this.componentId = Objects.requireNonNull(componentId);
    this.lsp = lsp;
    this.client = client;
    this.editor = Objects.requireNonNull(editor);
    this.runs = Objects.requireNonNull(runs);
    this.previews = Objects.requireNonNull(previews);
    this.status = Objects.requireNonNull(status);
    this.notice = Objects.requireNonNull(notice);
    this.completedJob = Objects.requireNonNull(completedJob);
    this.changed = Objects.requireNonNull(changed);
  }

  /// Sets the window that shows each solve before it starts.
  public void window(Window shownIn) {
    window = Objects.requireNonNull(shownIn);
  }

  @Override
  public void solveOutOfDate() {
    requireEdt();
    if (closed) throw new IllegalStateException("The module’s jobs are closed.");
    var why = window.solveOutOfDate();
    if (why.isPresent()) {
      if (window.waiting()) window.takeKeys(window.typing());
      var refusal = new Notice(why.orElseThrow(), null);
      // A running solve keeps its notice, which holds its Stop.
      if (active == null) notice.accept(refusal);
      else status.accept(refusal.message());
      throw new ExtensionCalls.Refusal(why.orElseThrow());
    }
    // An earlier refusal of this extension no longer stands. A running solve keeps its notice.
    if (active == null) notice.accept(null);
  }

  @Override
  public OwnedJob start(Request request) {
    requireEdt();
    if (closed) throw new IllegalStateException("The module’s jobs are closed.");
    requireRunningEngine();
    // A second request cannot replace the active solve or its notice.
    if (busy()) throw new IllegalStateException("This extension already has a solve in progress.");
    if (window.waiting()) {
      window.takeKeys(window.typing());
      notice.accept(new Notice(SOLVE_WAITING, null));
      throw new ExtensionCalls.Refusal(SOLVE_WAITING);
    }
    Objects.requireNonNull(request);
    if (request.jobId() == null || !request.jobId().matches("[a-z][a-z0-9_]*")) {
      throw new IllegalArgumentException(
          "jobId must name a published solver, not a worker job id.");
    }
    var target = target(request);
    var element = requestedElement(request, target);
    var typed = window.typing();
    var handle = new Handle(element, request.stopReasonsForBuilders());
    handles.add(handle);
    active = handle;
    notice.accept(null);
    background(handle.ownedClient::offered)
        .whenComplete((offered, failure) ->
            onEdt(() -> {
              if (handle.stoppedBeforeStart()) return;
              if (!handle.currentConnection()) {
                handle.connectionChanged();
                return;
              }
              if (failure != null) {
                handle.fail(failure);
              } else if (offered.solvers().stream()
                  .noneMatch(solver ->
                      solver.component().equals(componentId)
                          && solver.name().equals(request.jobId()))) {
                handle.problem("failed", notOffered(offered, request.jobId()));
              } else {
                askThenStart(handle, request, target, typed);
              }
            }));
    changed.run();
    return handle;
  }

  /// A survey is named apart from a solver that does not exist: the component has it, and Studio is
  /// what cannot run it.
  private Notice notOffered(JobClient.Offered offered, String jobId) {
    boolean survey =
        offered.surveys().stream()
            .anyMatch(s -> s.component().equals(componentId) && s.name().equals(jobId));
    String component = JobPreviews.name(componentId);
    String details = (survey ? "Survey: " : "Solver: ") + jobId + "\nExtension: " + componentId;
    return new Notice(
        survey
            ? component + " offers " + jobId + " as a survey, which Studio can’t run yet."
            : component + " doesn’t provide the requested solver.",
        details);
  }

  private String requestedElement(Request request, Target target) {
    var element = request.arguments().get("element");
    if (element == null && target != null && lsp != null) {
      element =
          lsp.elements().stream()
              .filter(e ->
                  e.path().equals(target.path())
                      && e.first() == target.start().line()
                      && e.firstCharacter() == target.start().character())
              .map(LanguageServer.Element::name)
              .findFirst()
              .orElse(null);
    }
    return element;
  }

  private void askThenStart(Handle handle, Request request, Target target, BooleanSupplier typed) {
    // A solve asked for elsewhere may have reached the preview while the solvers were listed.
    if (window.waiting()) {
      window.takeKeys(typed);
      handle.problem("failed", new Notice(SOLVE_WAITING, null));
      return;
    }
    handle.waitingForStart = true;
    var dismiss =
        window.ask(
            () -> solveAsItStands(request, target),
            () -> startAnswered(handle, request),
            handle::requestCancel,
            typed);
    if (dismiss == null) {
      handle.waitingForStart = false;
      saveAndStart(handle, request, target);
      return;
    }
    handle.dismiss = dismiss;
    handle.publish(new Update("pending", "Waiting for you to start the solve.", -1));
  }

  /// Starts a solve the builder has just asked for in the preview, against the element as it is
  /// now.
  private void startAnswered(Handle handle, Request request) {
    handle.waitingForStart = false;
    handle.dismiss = () -> {};
    if (handle.stoppedBeforeStart()) return;
    if (!handle.currentConnection()) {
      handle.connectionChanged();
      return;
    }
    Target target;
    try {
      target = target(request);
    } catch (ExtensionCalls.Refusal refusal) {
      handle.finish(new Update("failed", refusal.getMessage(), 0), false);
      return;
    }
    // The preview showed the element the design has there now, which edits may have changed.
    handle.element = requestedElement(request, target);
    handle.publish(new Update("pending", "Starting the solve.", -1));
    if (handle.stoppedBeforeStart()) return;
    saveAndStart(handle, request, target);
  }

  /// What a request would solve against the design as it is now. A request by position names no
  /// element of its own, so the name is read again each time. While the elements Studio holds may
  /// not match the text, that name can be another block's, and the solve waits. With no name on
  /// show nothing is claimed, and the engine decides what is at the position.
  private Solve solveAsItStands(Request request, Target target) {
    var element = requestedElement(request, target);
    var shown = element != null ? element : elementAt(target);
    boolean fromPosition = !request.arguments().containsKey("element") && shown != null;
    return new Solve(shown, componentId, request.jobId(), fromPosition ? positionUnknown() : null);
  }

  private String positionUnknown() {
    if (lsp == null || lsp.designCurrent()) return null;
    return lsp.checkingDesign()
        ? EditorPanel.SOLVE_ADMISSION_WAIT
        : "Studio can’t tell which element is there until the design is checked.";
  }

  /// The name of the element whose block holds a position, for a request that names a position.
  private String elementAt(Target target) {
    if (target == null || lsp == null) return null;
    long line = target.start().line();
    long character = target.start().character();
    return lsp.elements().stream()
        .filter(e ->
            e.path().equals(target.path())
                && (line > e.first() || line == e.first() && character >= e.firstCharacter())
                && (line < e.last() || line == e.last() && character < e.endCharacter()))
        .map(LanguageServer.Element::name)
        .findFirst()
        .orElse(null);
  }

  private void saveAndStart(Handle handle, Request request, Target target) {
    if (!handle.currentConnection()) {
      handle.connectionChanged();
      return;
    }
    if (!targetStillSelected(handle, request, target)) return;
    if (!editor.hasUnsavedDesignFiles()) {
      // A check that began after the element was named holds no binding to compare it with yet.
      if (target == null || boundAfterCheck(request)) handle.afterSave(request, target);
      else handle.start(request, target);
      return;
    }
    if (editor.isBusy()) {
      handle.problem(
          "failed", new Notice("The editor is still working on the design files.", null));
      return;
    }
    handle.publish(new Update("pending", "Saving design files.", -1));
    if (handle.stoppedBeforeStart()) return;
    editor.saveDesignFiles(saved -> {
      if (handle.stoppedBeforeStart()) return;
      if (!handle.currentConnection()) {
        handle.connectionChanged();
        return;
      }
      String failure = saveFailure(saved);
      if (failure != null) handle.problem("failed", new Notice(failure, null));
      else handle.afterSave(request, target);
    });
  }

  private boolean targetStillSelected(Handle handle, Request request, Target target) {
    var name = request.arguments().get("element");
    if (target == null
        || name == null
        || boundAfterCheck(request)
        || namedTarget(name).equals(Optional.of(target))) return true;
    handle.problem(
        "failed", new Notice("The selected element changed before the solve could start.", null));
    return false;
  }

  /// Whether a named element can only be compared with the binding once the check in flight
  /// settles: a save or a file changed on disk starts a check without changing the element.
  private boolean boundAfterCheck(Request request) {
    return request.arguments().get("element") != null && lsp != null && lsp.checkingDesign();
  }

  private static String saveFailure(EditorPanel.SaveOutcome saved) {
    if (saved.completion() == EditorPanel.SaveCompletion.NOT_PAINTED)
      return saved.error().getMessage();
    if (saved.error() != null)
      return SaveFailureMessage.create(saved.path(), saved.error()).replace('\n', ' ');
    if (saved.result() == StudioDocument.SaveResult.CONFLICT)
      return "Studio couldn’t save "
          + saved.path()
          + " because it changed on disk. Your edits are still open.";
    if (saved.completion() == EditorPanel.SaveCompletion.NEWER_EDITS)
      return "The design files changed while Studio was saving them.";
    return null;
  }

  /// Refuses only when no engine can receive the request. Findings in the design, a stale solution
  /// among them, are not Studio's to weigh: the engine admits a start or refuses it with its own
  /// reason, which the job then reports.
  private void requireRunningEngine() {
    if (lsp == null && client == null)
      throw refuse("The engine isn’t connected.", "engine.settings");
    if (lsp == null) return;
    var refusal = EngineReadiness.refusal(lsp.state());
    if (refusal.isPresent()) throw refuse(refusal.orElseThrow(), "engine.settings");
  }

  /// Says in the solve's notice why Studio refuses the request, and returns the refusal to throw,
  /// which is the builder's next step and never reported as the extension's failure.
  private ExtensionCalls.Refusal refuse(String sentence, String actionId) {
    notice.accept(new Notice(sentence, null, actionId, null));
    return new ExtensionCalls.Refusal(sentence);
  }

  public boolean busy() {
    requireEdt();
    return active != null;
  }

  /// What this module's job is doing, such as "Solving grade", or null when no job is active.
  public String activeJob() {
    requireEdt();
    if (active == null) return null;
    return active.waitingForStart ? "Waiting for you to start " + active.solve() : active.solving();
  }

  public boolean presentationFailed() {
    return presentationFailed;
  }

  @Override
  public Optional<StopAge> latestStop(String element) {
    requireEdt();
    var stopped = stoppedElements.get(element);
    return stopped != null && currentConnection(stopped)
        ? Optional.of(stopAge(stopped))
        : Optional.empty();
  }

  /// The newest stop of any element: a current one outranks one the source has been edited since.
  public Optional<StopAge> anyStop() {
    requireEdt();
    boolean earlier = false;
    for (var stops : stoppedElements.values()) {
      if (!currentConnection(stops)) continue;
      if (stopAge(stops) == StopAge.CURRENT) return Optional.of(StopAge.CURRENT);
      earlier = true;
    }
    return earlier ? Optional.of(StopAge.EARLIER) : Optional.empty();
  }

  private boolean currentConnection(Stops stops) {
    return lsp == null || stops.generation() == lsp.connectionGeneration();
  }

  private StopAge stopAge(Stops stops) {
    return lsp != null && stops.sourceRevision() != lsp.designSourceRevision()
        ? StopAge.EARLIER
        : StopAge.CURRENT;
  }

  public List<ReportedStop> stopsFor(String element) {
    ArrayList<ReportedStop> result = null;
    for (var entry : stoppedElements.entrySet()) {
      var stops = entry.getValue();
      if (!currentConnection(stops)) continue;
      boolean earlier = stopAge(stops) == StopAge.EARLIER;
      for (var stop : stops.values()) {
        var subject = stop.subject().orElse(null);
        if (element.equals(subject == null ? entry.getKey() : subject.element())) {
          if (result == null) result = new ArrayList<>();
          result.add(new ReportedStop(stop, stops.builderReason(), earlier));
        }
      }
    }
    return result == null ? List.of() : List.copyOf(result);
  }

  /// Retire only the notices whose addressed value the write replaced. Other stops still describe
  /// the last attempt, and the complete report remains in Runs.
  public boolean memberWritten(ElementInspector.MemberChange edit) {
    boolean changed = false;
    for (var stops = stoppedElements.entrySet().iterator(); stops.hasNext(); ) {
      var entry = stops.next();
      var report = entry.getValue();
      if (report.values().stream().noneMatch(stop -> replaced(stop, edit))) continue;
      var remaining = report.values().stream().filter(stop -> !replaced(stop, edit)).toList();
      changed = true;
      if (remaining.isEmpty()) stops.remove();
      else
        entry.setValue(
            new Stops(
                report.generation(), report.sourceRevision(), report.builderReason(), remaining));
    }
    return changed;
  }

  private static boolean replaced(JobClient.Stop stop, ElementInspector.MemberChange edit) {
    var subject = stop.subject().orElse(null);
    return subject != null && replaced(subject, edit);
  }

  private static boolean replaced(Jobs.Subject subject, ElementInspector.MemberChange edit) {
    if (!subject.element().equals(edit.element()) || !subject.member().equals(edit.member()))
      return false;
    return !Objects.equals(valueAt(subject, edit.before()), valueAt(subject, edit.after()));
  }

  private static Object valueAt(Jobs.Subject subject, MemberValue value) {
    int row = subject.row().orElse(-1);
    if (row < 0) return value;
    return switch (value) {
      case MemberValue.RecordsValue records when row < records.rows().size() ->
          subject.field().isPresent()
              ? records.rows().get(row).get(subject.field().get())
              : records.rows().get(row);
      case MemberValue.PositionsValue positions when row < positions.points().size() ->
          positions.points().get(row);
      case MemberValue.ElementsValue elements when row < elements.names().size() ->
          elements.names().get(row);
      case MemberValue.IntegersValue integers when row < integers.values().size() ->
          integers.values().get(row);
      case null, default -> null;
    };
  }

  /// Cancels only this module's pending or running work, retaining completed observations.
  public void cancelRunning() {
    requireEdt();
    if (active != null) active.requestCancel();
  }

  /// Whether this module's solve is held until the design check in flight settles, when it starts
  /// by itself.
  public boolean waitingForCheck() {
    requireEdt();
    return active != null && active.waitingForDesign && !active.terminal;
  }

  public void connectionChanged() {
    requireEdt();
    if (active != null && !active.currentConnection()) active.connectionChanged();
  }

  @Override
  public void close() {
    requireEdt();
    if (closed) return;
    closed = true;
    for (var handle : new ArrayList<>(handles)) handle.close();
    handles.clear();
    stoppedElements.clear();
    active = null;
    changed.run();
  }

  private Optional<Target> namedTarget(String element) {
    if (lsp == null) return Optional.empty();
    return lsp.retainedTarget(element)
        .map(key ->
            Target.of(key.path(), new Position(key.line(), key.character())).at(key.snapshot()));
  }

  private Target target(Request request) {
    var args = request.arguments();
    if (args.keySet().equals(Set.of("element"))) {
      var element = args.get("element");
      var bound = namedTarget(element);
      if (bound.isPresent()) return bound.orElseThrow();
      // While a check is in flight the engine retains no binding to resolve the name in: a
      // just-drawn element, a save, or a file changed on disk. The start waits for the check.
      if (lsp != null && lsp.checkingDesign()) return null;
      throw unlocated(element);
    }
    for (var key : args.keySet()) {
      if (!ARGUMENTS.contains(key)) {
        throw new IllegalArgumentException("Unexpected job argument: " + key + ".");
      }
    }
    var path = validatedTargetPath(args.get("path"));
    var snapshot = Optional.ofNullable(args.get("snapshot"));
    if (snapshot.isPresent() && !snapshot.orElseThrow().matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException("snapshot must be a lowercase 64-digit SHA-256 digest.");
    }
    return new Target(
        path,
        new Position(
            position(args.get("line"), "line"), position(args.get("character"), "character")),
        snapshot);
  }

  private static String validatedTargetPath(String path) {
    if (path == null
        || path.isBlank()
        || path.indexOf('\\') >= 0
        || path.indexOf(':') >= 0
        || path.chars().anyMatch(Character::isISOControl)) {
      throw new IllegalArgumentException("path must be a site-relative slash-separated file path.");
    }
    for (var segment : path.split("/", -1)) {
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        throw new IllegalArgumentException("path must not contain empty, dot or parent segments.");
      }
    }
    return path;
  }

  private ExtensionCalls.Refusal unlocated(String element) {
    return refuse("Studio couldn’t find a unique element named " + element + ".", "view.findings");
  }

  private static int position(String value, String name) {
    if (value != null && value.matches("[0-9]+")) {
      try {
        return Integer.parseInt(value);
      } catch (NumberFormatException ignored) {
        // The API positions have the same bounded representation as the protocol client.
      }
    }
    throw new IllegalArgumentException(name + " must be a nonnegative decimal int string.");
  }

  private static <T> CompletableFuture<T> background(Supplier<CompletableFuture<T>> request) {
    return CompletableFuture.supplyAsync(request).thenCompose(future -> future);
  }

  private static void onEdt(Runnable task) {
    SwingUtilities.invokeLater(task);
  }

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Module jobs must be used on the event dispatch thread.");
    }
  }

  private static String explanation(Throwable failure) {
    return describe(unwrap(failure));
  }

  private static Throwable unwrap(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null) {
      failure = failure.getCause();
    }
    return failure;
  }

  private static String describe(Throwable failure) {
    if (failure instanceof ServeError refusal) return refusal.refusal().details();
    return ExtensionCalls.details(failure);
  }

  private static Report asReport(JobClient.Report report) {
    return new Report(
        report.summary(),
        report.stops().stream()
            .map(stop ->
                new Stop(
                    stop.reason(),
                    new Box(cell(stop.box().min()), cell(stop.box().max())),
                    stop.subject()))
            .toList());
  }

  private static Cell cell(Point point) {
    return new Cell(point.x(), point.y(), point.z());
  }

  private final class Handle implements OwnedJob {
    private final Set<Consumer<Update>> listeners = new LinkedHashSet<>();
    private final long startedAt = runs.now();
    private Update update = new Update("pending", "Checking the solver.", -1);
    private String id;
    private Runnable unsubscribe = () -> {};
    private boolean waitingForDesign;
    private boolean waitingForStart;
    private Runnable dismiss = () -> {};
    private boolean cancelled;
    private boolean cancelling;
    private boolean cancelConfirmed;
    private boolean resultUnavailable;
    private String contactFailure;
    private boolean terminal;
    private boolean released;
    private boolean observing;
    private boolean wentAhead;
    private JobClient.Result ended;
    private volatile boolean startSent;
    private JobPreviews.Data data;
    private final long generation = lsp == null ? 0 : lsp.connectionGeneration();
    private final JobClient ownedClient =
        lsp == null
            ? client
            : new JobClient(
                new ServeChannel() {
                  @Override
                  public CompletableFuture<Object> request(
                      String method, Map<String, Object> params) {
                    if (!currentConnection())
                      return CompletableFuture.failedFuture(
                          new LanguageServer.EngineRestartedException());
                    if (method.equals("ae/job/start")) startSent = true;
                    return lsp.request(method, params, generation);
                  }

                  @Override
                  public boolean notify(
                      String method, Map<String, Object> params, Object coalesceKey) {
                    throw new UnsupportedOperationException();
                  }

                  @Override
                  public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
                    return lsp.subscribe(method, listener);
                  }
                });
    private long sourceRevision;

    private String element;
    private final boolean builderReason;

    Handle(String element, boolean builderReason) {
      this.builderReason = builderReason;
      this.element = element;
    }

    private boolean currentConnection() {
      return lsp == null || generation == lsp.connectionGeneration();
    }

    private void connectionChanged() {
      if (terminal || closed) return;
      if (!startSent) {
        problem(
            "failed",
            new Notice("The engine connection changed before the solve could start.", null));
        return;
      }
      goingAhead();
      String message =
          "Studio lost contact with "
              + solve()
              + ". It may still be running."
              + " Check and stop it before trying again."
              + " Its result does not show what changed in the world.";
      problem(
          "failed",
          new Notice(message, withContactDetails("The original engine connection changed.")));
    }

    private String solve() {
      return element == null ? "the solve" : "the solve for " + element;
    }

    private void lostContact(String headline, String details, String actionId) {
      String message =
          headline
              + " It may still be running. Check and stop it before trying again."
              + " Its result does not show what changed in the world.";
      if (contactFailure == null) contactFailure = details;
      notice.accept(
          new Notice(
              message,
              withContactDetails(details),
              actionId,
              id == null ? null : this::stopIfCurrent));
      publish(new Update(cancelled ? "cancelling" : "running", message, update.progress()));
    }

    private String withContactDetails(String detail) {
      return contactFailure == null || contactFailure.equals(detail)
          ? detail
          : contactFailure + "\n\n" + detail;
    }

    private void stopIfCurrent() {
      if (active == this && currentConnection() && !cancelConfirmed) requestCancel();
    }

    private String solving() {
      return element == null ? "Solving" : "Solving " + element;
    }

    /// The solve is running, or may be. Until then the last stop of its element and what the window
    /// says about the last solve still stand, since a solve can be cancelled or refused first.
    private void goingAhead() {
      // Later signs of the same solve must not undo what has been said or stopped since.
      if (wentAhead) return;
      wentAhead = true;
      stoppedElements.remove(element);
      window.starting();
    }

    @Override
    public Optional<ProposedData> proposedData() {
      requireEdt();
      return data != null && data.pending() ? Optional.of(data) : Optional.empty();
    }

    @Override
    public Update current() {
      requireEdt();
      return update;
    }

    @Override
    public Registration follow(Consumer<Update> listener) {
      requireEdt();
      if (closed || released) throw new IllegalStateException("The owned job is closed.");
      Objects.requireNonNull(listener);
      // Each registration has its own identity, even when a consumer follows twice.
      Consumer<Update> subscription = listener::accept;
      listeners.add(subscription);
      return () -> {
        requireEdt();
        listeners.remove(subscription);
      };
    }

    private boolean stoppedBeforeStart() {
      if (terminal) return true;
      if (!cancelled && !closed) return false;
      finish("cancelled", "Solve cancelled.", 0);
      return true;
    }

    private void afterSave(Request request, Target target) {
      if (lsp == null) {
        start(request, target);
        return;
      }
      // Saving starts a design check, even though the editor text did not change.
      var savedVersions = lsp.fileVersions();
      waitingForDesign = true;
      Runnable resume = () -> startChecked(request, target, savedVersions);
      unsubscribe = lsp.onChange(() -> onEdt(resume));
      resume.run();
      // Said as Accept says it while a press waits for the same check.
      if (waitingForDesign && !terminal)
        publish(new Update("pending", EditorPanel.SOLVE_ADMISSION_WAIT, -1));
    }

    private void startChecked(Request request, Target target, Map<String, Integer> savedVersions) {
      if (!waitingForDesign || terminal) return;
      if (generation == lsp.connectionGeneration() && lsp.checkingDesign()) return;
      waitingForDesign = false;
      unsubscribe.run();
      unsubscribe = () -> {};
      if (stoppedBeforeStart()) return;
      var refusal = EngineReadiness.refusal(lsp.state());
      if (!currentConnection()) {
        connectionChanged();
        return;
      }
      if (refusal.isPresent()) {
        problem("failed", new Notice(refusal.orElseThrow(), null, "engine.settings", null));
        return;
      }
      if (editor.hasUnsavedDesignFiles() || !savedVersions.equals(lsp.fileVersions())) {
        problem(
            "failed", new Notice("The design files changed before the solve could start.", null));
        return;
      }
      var name = request.arguments().get("element");
      if (name == null) {
        start(request, target);
      } else {
        var named = namedTarget(name);
        var current =
            named.filter(key ->
                target == null
                    || (key.path().equals(target.path()) && key.start().equals(target.start())));
        if (current.isPresent()) start(request, current.orElseThrow());
        else if (named.isPresent())
          problem(
              "failed",
              new Notice("The selected element changed before the solve could start.", null));
        else {
          var issue = unlocated(name);
          finish(new Update("failed", issue.getMessage(), 0), false);
        }
      }
    }

    private void start(Request request, Target target) {
      var solver = request.jobId();
      try {
        unsubscribe =
            ownedClient.subscribeProgress(
                progress -> onEdt(() -> progress(progress)),
                failure -> onEdt(() -> progressFailed(failure)));
      } catch (RuntimeException | LinkageError failure) {
        fail(failure);
        return;
      }
      sourceRevision = lsp == null ? 0 : lsp.designSourceRevision();
      background(
              () -> {
                if (lsp == null) startSent = true;
                return ownedClient.startForReview(componentId, solver, target);
              })
          .whenComplete((started, failure) -> onEdt(() -> startedJob(started, failure)));
    }

    private void progressFailed(Throwable failure) {
      if (!closed && !terminal && !released && contactFailure == null && currentConnection())
        notice.accept(
            new Notice(
                "Studio couldn’t read a progress update for " + solve() + ".",
                explanation(failure),
                id == null ? null : "tools.cancel-job",
                id == null ? null : this::stopIfCurrent));
    }

    private void startedJob(JobClient.BoundStart started, Throwable failure) {
      if (!currentConnection()) {
        connectionChanged();
        return;
      }
      if (failure != null) {
        if (!terminal) {
          var cause = unwrap(failure);
          if (startSent
              && !(cause instanceof ServeError)
              && !(cause instanceof LanguageServer.EngineRestartedException)
              && !closed) {
            goingAhead();
            lostContact(
                "Studio couldn’t confirm that " + solve() + " started.",
                describe(cause),
                "language.disconnect");
          } else {
            fail(cause);
          }
        }
        return;
      }
      id = started.started().job();
      previews.started(id, componentId, generation, started.binding());
      // A late start reply supplies the job ID needed to stop it after cancellation or release.
      if (cancelled || closed || released) {
        cancelStarted();
        return;
      }
      goingAhead();
      var message = solving() + ".";
      publish(new Update("running", message, -1));
      if (!released && !cancelled)
        notice.accept(
            new Notice(message, "Job ID: " + id, "tools.cancel-job", this::stopIfCurrent, false));
      observeResult();
    }

    private void observeResult() {
      if (observing || closed || terminal) return;
      observing = true;
      background(() -> ownedClient.result(id))
          .whenComplete((result, error) -> onEdt(() -> result(result, error)));
    }

    private void progress(JobClient.Progress progress) {
      if (closed
          || released
          || terminal
          || cancelled
          || contactFailure != null
          || !currentConnection()
          || !progress.job().equals(id)) return;
      var total = progress.total();
      double fraction =
          total.isPresent() && total.getAsLong() > 0
              ? Math.min(1, (double) progress.done() / total.getAsLong())
              : -1;
      publish(
          new Update(
              "running",
              solving()
                  + ": "
                  + progress.done()
                  + (total.isPresent() ? " of " + total.getAsLong() : "")
                  + " complete.",
              fraction));
    }

    private void result(JobClient.Result result, Throwable failure) {
      if (terminal || closed) return;
      if (!currentConnection()) {
        connectionChanged();
        return;
      }
      if (failure != null || !id.equals(result.job())) {
        missingResult(result, failure);
        return;
      }
      // Do not release ownership while an outstanding cancel can still affect the same job id.
      if (cancelling) {
        ended = result;
        publish(
            new Update(
                "cancelling",
                "The solve has ended. Studio is checking the stop.",
                update.progress()));
        return;
      }
      var report = JobReport.of(result, Instant.now());
      boolean preview = retainResultForReview(result);
      String message = resultMessage(result, preview);
      if (!released) runs.solverReport(startedAt, report, result.outcome());
      boolean reportAvailable = showResultReport(result, report, message, preview);
      finish(
          new Update(report.outcome(), message, 1, Optional.of(asReport(result.report()))),
          !reportAvailable);
      // Publish the terminal update first so any notice from opening the result stays visible.
      if (preview) completedJob.accept(id);
    }

    private void missingResult(JobClient.Result result, Throwable failure) {
      resultUnavailable = true;
      String detail =
          failure != null ? explanation(failure) : "Received result for " + result.job() + ".";
      if (cancelConfirmed) {
        finish("cancelled", "The solve is no longer running.", update.progress());
      } else {
        lostContact(
            failure != null
                ? "Studio couldn’t read the result of " + solve() + "."
                : "The engine returned a result for a different solve.",
            detail,
            "tools.cancel-job");
      }
    }

    private boolean retainResultForReview(JobClient.Result result) {
      boolean preview =
          result.outcome() == JobClient.Outcome.DONE
              && result.edit().isPresent()
              && !cancelled
              && !released
              && (lsp == null || generation == lsp.connectionGeneration());
      if (!released
          && !cancelled
          && result.outcome() == JobClient.Outcome.STOPPED
          && element != null) {
        stoppedElements.put(
            element, new Stops(generation, sourceRevision, builderReason, result.report().stops()));
      }
      if (preview) data = previews.offer(componentId, result, generation);
      return preview;
    }

    private String resultMessage(JobClient.Result result, boolean preview) {
      return switch (result.outcome()) {
        case DONE ->
            preview
                ? "Solve complete."
                : result.edit().isPresent()
                    ? "Studio requested a stop and didn’t open the solve result for review."
                    : noReview(result);
        case CANCELLED -> "Solve stopped.";
        case STOPPED ->
            element == null ? "The solve stopped." : "Solve stopped for " + element + ".";
        case FAILED -> "Studio couldn’t finish " + solve() + ".";
      };
    }

    private boolean showResultReport(
        JobClient.Result result, JobReport report, String message, boolean preview) {
      boolean addressedStop =
          result.outcome() == JobClient.Outcome.STOPPED
              && element != null
              && !result.report().stops().isEmpty();
      boolean reportAvailable =
          !preview
              && !addressedStop
              && !released
              && result.outcome() != JobClient.Outcome.CANCELLED
              && result.edit().isEmpty();
      if (reportAvailable) {
        var run = runs.selected();
        notice.accept(
            new Notice(
                message,
                "Job ID: "
                    + id
                    + "\n"
                    + report.summary()
                    + (report.stops().isEmpty() ? "" : "\n" + String.join("\n", report.stops())),
                "view.runs",
                () -> runs.select(run)));
      }
      return reportAvailable;
    }

    private static String noReview(JobClient.Result result) {
      var refusal = result.refused().orElse(null);
      if (refusal == null) return "The solve finished without a result to review.";
      return switch (refusal) {
        case SYNTAX -> "A syntax finding prevented Studio from opening the solve result.";
        case LOCKED_LIBRARY -> "The solve result can’t change an element in a locked library.";
        case UNKNOWN_ELEMENT -> "The design no longer has the solved element.";
        case CONTENT_MODIFIED -> "The design changed before Studio could open the solve result.";
        case STORE_MODIFIED -> "The files from the earlier solve changed during this solve.";
      };
    }

    @Override
    public void cancel() {
      requireEdt();
      if (released) return;
      requestCancel();
    }

    private void requestCancel() {
      if (terminal || closed || cancelling || cancelConfirmed) return;
      if (!currentConnection()) {
        connectionChanged();
        return;
      }
      if (contactFailure != null && id == null) return;
      cancelled = true;
      if (waitingForDesign || waitingForStart) {
        stoppedBeforeStart();
        return;
      }
      publish(
          new Update(
              "cancelling",
              startSent ? "Stopping the solve." : "Cancelling the solve request.",
              update.progress()));
      if (id != null) cancelStarted();
    }

    private void cancelStarted() {
      if (cancelling || cancelConfirmed) return;
      cancelling = true;
      background(() -> ownedClient.cancel(id))
          .whenComplete((ignored, failure) ->
              onEdt(() -> {
                cancelling = false;
                if (terminal || closed) return;
                if (!currentConnection()) {
                  connectionChanged();
                  return;
                }
                if (ended != null) {
                  var result = ended;
                  ended = null;
                  result(result, null);
                  return;
                }
                if (failure == null) {
                  // Cancel returns null even when the solver already finished. Only the
                  // result says which outcome won and carries the engine's report.
                  cancelConfirmed = true;
                  if (released || resultUnavailable)
                    finish("cancelled", "The solve is no longer running.", update.progress());
                  else observeResult();
                } else {
                  cancelled = false;
                  // Stop pressed before the start was answered leaves this solve unannounced.
                  goingAhead();
                  lostContact(
                      "Studio couldn’t stop " + solve() + ".",
                      explanation(failure),
                      "tools.cancel-job");
                  observeResult();
                }
              }));
    }

    private void fail(Throwable failure) {
      failure = unwrap(failure);
      String code =
          failure instanceof ServeError refusal
                  && refusal.data().get("code") instanceof String value
              ? value
              : "";
      String message =
          switch (code) {
            case "AE8027" -> "The files from the earlier solve are in an older location.";
            case "AE8028" ->
                "The files from the earlier solve no longer match an element in this site.";
            default ->
                failure instanceof ServeError.ContentModified
                    ? "The design changed before the solve could start."
                    : failure instanceof LanguageServer.EngineRestartedException
                        ? failure.getMessage()
                        : "Studio couldn’t start " + solve() + ".";
          };
      problem(
          "AE8027".equals(code) ? "legacy-store" : "failed",
          new Notice(message, describe(failure)));
    }

    private void problem(String state, Notice problem) {
      if (!closed && !released) notice.accept(problem);
      finish(new Update(state, problem.message(), update.progress()), false);
    }

    private void finish(String state, String message, double progress) {
      finish(new Update(state, message, progress));
    }

    private void finish(Update observation) {
      finish(observation, true);
    }

    private void finish(Update observation, boolean showStatus) {
      terminal = true;
      waitingForStart = false;
      dismiss.run();
      dismiss = () -> {};
      unsubscribe.run();
      unsubscribe = () -> {};
      if (active == this) active = null;
      if (!closed && showStatus) notice.accept(null);
      boolean presented = publish(observation);
      if (released) handles.remove(this);
      if (!closed && !released && presented && showStatus) status.accept(observation.message());
    }

    private boolean publish(Update next) {
      update = next;
      if (closed) return true;
      changed.run();
      if (released) return true;
      boolean presented = true;
      for (var listener : new ArrayList<>(listeners)) {
        if (closed || released) break;
        if (!listeners.contains(listener)) continue;
        boolean delivered =
            ExtensionCalls.call(
                componentId,
                "job update",
                () -> {
                  listener.accept(next);
                  return true;
                },
                () -> false);
        presented &= delivered;
      }
      if (!presented && !presentationFailed) {
        presentationFailed = true;
        changed.run();
      }
      return presented;
    }

    @Override
    public void close() {
      requireEdt();
      if (released) return;
      listeners.clear();
      if (data != null) data.release();
      if (!terminal) {
        cancelled = true;
        if (id != null) cancelStarted();
      }
      released = true;
      if (waitingForDesign || waitingForStart) stoppedBeforeStart();
      if (cancelConfirmed && !terminal)
        finish("cancelled", "The solve is no longer running.", update.progress());
      unsubscribe.run();
      unsubscribe = () -> {};
      if (terminal) handles.remove(this);
    }
  }
}
