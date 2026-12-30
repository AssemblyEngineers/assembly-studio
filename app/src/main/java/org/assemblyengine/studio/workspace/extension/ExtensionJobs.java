package org.assemblyengine.studio.workspace.extension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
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
import org.assemblyengine.studio.extensions.WorldModuleFiles;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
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
import org.jspecify.annotations.Nullable;

/// One module's worker jobs. All public operations and observations belong to the EDT; protocol
/// requests run in the background. A request's jobId is a published solver or survey name of this
/// component, not a worker job digest. Arguments name an element, or give a path, line and
/// character with optional snapshot. The path is site-relative with slash separators and no empty,
/// dot or parent segments; positions are nonnegative decimal int strings, and snapshot is a
/// lowercase 64-digit SHA-256 digest. Unknown keys, missing values and malformed values throw
/// IllegalArgumentException before I/O. Updates use pending, running, cancelling and the Engine's
/// lowercase terminal outcome names. Progress is a fraction, or -1 when the worker has not supplied
/// a usable total.
public final class ExtensionJobs implements Jobs, AutoCloseable {
  private static final Set<String> ARGUMENTS = Set.of("path", "line", "character", "snapshot");

  /// Why a solve is refused while another waits in the preview.
  public static final String SOLVE_WAITING =
      "Start or cancel the solve that is waiting for you first.";

  private final String componentId;
  private @Nullable WorldModuleFiles world;
  private final @Nullable LanguageServer lsp;
  private final DesignDocuments editor;
  private final @Nullable JobClient client;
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
  private @Nullable Handle active;
  private boolean closed;
  private Window window = Window.NONE;
  private Supplier<List<String>> selection = List::of;

  /// What one solve would run.
  ///
  /// @param element the element's name, or null when the engine has not named it
  /// @param unavailable why it can't start now, or null
  public record Solve(
      @Nullable String element, String component, String solver, @Nullable String unavailable) {}

  /// What one survey would run.
  ///
  /// @param name what the survey is called on screen
  /// @param box the cells it reads
  /// @param settings each given value by what its setting is called on screen, in declared order
  /// @param path the design file for new elements
  /// @param unavailable why it can't start now, or null
  public record Survey(
      String name,
      Box box,
      Map<String, String> settings,
      String path,
      @Nullable String unavailable) {}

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
          public @Nullable Runnable ask(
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
    @Nullable Runnable ask(
        Supplier<Solve> solve, Runnable start, Runnable cancel, BooleanSupplier typed);

    /// As [#ask], for a survey.
    default @Nullable Runnable askSurvey(
        Supplier<Survey> survey, Runnable start, Runnable cancel, BooleanSupplier typed) {
      return null;
    }

    /// Has the builder draw the box of a survey, with the box gesture of the drawing tools.
    ///
    /// @param title what the drawing is called while it is open
    /// @param drawn given the box, once the drawing has closed
    /// @param abandoned run when the drawing closes without one
    /// @return what takes the drawing down
    /// @throws ExtensionCalls.Refusal if nothing can be drawn now, with why
    default Runnable drawBox(String title, Consumer<Box> drawn, Runnable abandoned) {
      throw new ExtensionCalls.Refusal("Studio has nowhere to draw a box.");
    }

    /// Gives the waiting question the keys, for a solve refused because of it.
    ///
    /// @param typed what [#typing] returned when the refused solve was asked for
    void takeKeys(BooleanSupplier typed);

    /// Told when a module's solve goes ahead, which is when what the window says about the last one
    /// no longer stands.
    void starting();

    /// Asks for Studio's solve of everything out of date, or returns why it can't start.
    Optional<String> solveOutOfDate();

    /// Shows in the 3D view a place a survey stopped at. A window with no view shows nothing.
    default void showStop(JobClient.Stop stop) {}
  }

  public ExtensionJobs(
      String componentId,
      @Nullable LanguageServer lsp,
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
      @Nullable LanguageServer lsp,
      @Nullable JobClient client,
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
  public void world(WorldModuleFiles files) {
    requireEdt();
    world = files;
  }

  public void window(Window shownIn) {
    window = Objects.requireNonNull(shownIn);
  }

  /// Sets how the names of the selected elements are read, for a survey of the selection.
  public void selection(Supplier<List<String>> names) {
    selection = Objects.requireNonNull(names);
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
    admit();
    Objects.requireNonNull(request);
    if (request.jobId() == null || !request.jobId().matches("[a-z][a-z0-9_]*")) {
      throw new IllegalArgumentException(
          "jobId must name a published solver, not a worker job id.");
    }
    var target = target(request);
    var element = requestedElement(request, target);
    var typed = window.typing();
    var handle = open(new Handle(element, null, request.stopReasonsForBuilders()));
    onceListed(
        handle,
        offered -> {
          if (offered.solvers().stream()
              .noneMatch(solver ->
                  solver.component().equals(componentId)
                      && solver.name().equals(request.jobId()))) {
            handle.problem("failed", notOffered(offered, request.jobId()));
            return;
          }
          askThenStart(
              handle,
              typed,
              () ->
                  window.ask(
                      () -> solveAsItStands(request, target),
                      () -> startAnswered(handle, request),
                      handle::requestCancel,
                      typed),
              solveLaunch(request, target));
        });
    return handle;
  }

  @Override
  public OwnedJob startSurvey(SurveyRequest request) {
    admit();
    Objects.requireNonNull(request);
    var box = request.area() == SurveyArea.SELECTION ? selectionBounds() : null;
    var typed = window.typing();
    var handle = new Handle(null, request.jobId(), false);
    handle.box = box;
    open(handle);
    onceListed(handle, offered -> survey(handle, request, offered, typed));
    return handle;
  }

  private void admit() {
    requireEdt();
    if (closed) throw new IllegalStateException("The module’s jobs are closed.");
    requireRunningEngine();
    // A second request cannot replace the active job or its notice.
    if (busy())
      throw new IllegalStateException(
          "This extension already has a "
              + Objects.requireNonNull(active).noun()
              + " in progress.");
    if (window.waiting()) {
      window.takeKeys(window.typing());
      notice.accept(new Notice(SOLVE_WAITING, null));
      throw new ExtensionCalls.Refusal(SOLVE_WAITING);
    }
  }

  private Handle open(Handle handle) {
    handles.add(handle);
    active = handle;
    notice.accept(null);
    return handle;
  }

  /// Asks the engine what the site's components register, and goes on with a job that still stands.
  private void onceListed(Handle handle, Consumer<JobClient.Offered> then) {
    background(handle.ownedClient::offered)
        .whenComplete((offered, failure) ->
            onEdt(() -> {
              if (handle.stoppedBeforeStart()) return;
              if (!handle.currentConnection()) {
                handle.connectionChanged();
                return;
              }
              if (failure != null) handle.fail(failure);
              else then.accept(offered);
            }));
    changed.run();
  }

  /// Holds the request to what the survey declares, then finds its box.
  private void survey(
      Handle handle, SurveyRequest request, JobClient.Offered offered, BooleanSupplier typed) {
    var survey =
        offered.surveys().stream()
            .filter(s -> s.component().equals(componentId) && s.name().equals(request.jobId()))
            .findFirst()
            .orElse(null);
    if (survey == null) {
      handle.problem("failed", surveyNotOffered(offered, request.jobId()));
      return;
    }
    var refused =
        SurveySettings.refused(
            JobPreviews.name(survey.name()), survey.settings(), request.settings());
    if (refused.isPresent()) {
      var details = "Survey: " + survey.name() + "\nExtension: " + componentId;
      handle.problem("failed", new Notice(refused.orElseThrow(), details));
      return;
    }
    if (handle.box == null) drawThenSurvey(handle, survey, request);
    else askThenSurvey(handle, survey, request, typed);
  }

  private void drawThenSurvey(Handle handle, JobClient.Survey survey, SurveyRequest request) {
    var name = JobPreviews.name(survey.name());
    handle.waitingForStart = true;
    // Set first: the drawing tools are open to the builder only while this job says it draws.
    handle.drawing = true;
    try {
      handle.dismiss =
          window.drawBox(
              name + " box",
              box -> drawn(handle, survey, request, box),
              () -> {
                handle.dismiss = () -> {};
                handle.requestCancel();
              });
    } catch (ExtensionCalls.Refusal refusal) {
      handle.problem("failed", new Notice(refusal.getMessage(), null));
      return;
    }
    handle.publish(new Update("pending", "Draw the box for " + name + ".", -1));
  }

  private void drawn(Handle handle, JobClient.Survey survey, SurveyRequest request, Box box) {
    handle.dismiss = () -> {};
    if (handle.stoppedBeforeStart()) return;
    handle.drawing = false;
    handle.waitingForStart = false;
    handle.box = box;
    if (!handle.currentConnection()) {
      handle.connectionChanged();
      return;
    }
    // The keys that drew the box are not typing that came after the question.
    askThenSurvey(handle, survey, request, window.typing());
  }

  private void askThenSurvey(
      Handle handle, JobClient.Survey survey, SurveyRequest request, BooleanSupplier typed) {
    var launch = surveyLaunch(survey, request);
    askThenStart(
        handle,
        typed,
        () ->
            window.askSurvey(
                // The question is asked only once the box is drawn or taken from the selection.
                () -> surveyAsItStands(survey, request, Objects.requireNonNull(handle.box)),
                () -> surveyAnswered(handle, launch),
                handle::requestCancel,
                typed),
        launch);
  }

  private Survey surveyAsItStands(JobClient.Survey survey, SurveyRequest request, Box box) {
    var labelled = new HashMap<String, Integer>();
    for (var setting : survey.settings()) labelled.merge(setting.label(), 1, Integer::sum);
    var settings = new LinkedHashMap<String, String>();
    for (var setting : survey.settings()) {
      var value = request.settings().get(setting.name());
      if (value == null) continue;
      // The engine lets two settings share a label, and the card has to show what each was given.
      var shown =
          Objects.requireNonNull(labelled.get(setting.label())) > 1
              ? setting.label() + " (" + setting.name() + ")"
              : setting.label();
      settings.put(shown, value);
    }
    var unavailable = lsp == null ? null : EngineReadiness.refusal(lsp.state()).orElse(null);
    return new Survey(
        JobPreviews.name(survey.name()),
        box,
        Collections.unmodifiableMap(settings),
        request.path(),
        unavailable);
  }

  /// One box around the boxes of the selected elements, as the engine last reported them.
  private Box selectionBounds() {
    var names = selection.get();
    if (names.isEmpty())
      throw refuse("Select what the survey should cover, then run it again.", null);
    if (lsp == null || !lsp.designCurrent()) throw selectionUnplaced();
    @Nullable Box bounds = null;
    for (var name : names) {
      var box =
          lsp.elements().stream()
              .filter(element -> element.name().equals(name) && element.box() != null)
              .map(LanguageServer.Element::box)
              .findFirst()
              .orElseThrow(() ->
                  refuse(
                      "Studio can’t tell where "
                          + name
                          + " is, so a survey can’t cover the selection. Fetch the world first if"
                          + " this site has none.",
                      null));
      bounds = around(bounds, box);
    }
    // The selection has at least one name.
    return Objects.requireNonNull(bounds);
  }

  /// Why the selection has no place yet, which is only worth waiting for while a check runs.
  private ExtensionCalls.Refusal selectionUnplaced() {
    var unplaced = "Studio can’t tell where the selection is until the design is checked";
    if (lsp == null || lsp.checkingDesign()) return refuse(unplaced + ".", null);
    if (errorRefusesSolve())
      return refuse(
          "Studio can’t tell where the selection is while the design has errors. Fix them, then"
              + " run the survey again.",
          "view.findings");
    return refuse(unplaced + " again.", null);
  }

  /// Whether an error stands that could be why the engine refused. The engine refuses neither a
  /// solve nor a survey over one that judges only the finished plan.
  private boolean errorRefusesSolve() {
    return lsp != null && lsp.diagnostics().stream().anyMatch(SolveStanding::refusesSolve);
  }

  private static Box around(@Nullable Box bounds, LanguageServer.Box box) {
    if (bounds == null)
      return new Box(
          new Cell(box.minX(), box.minY(), box.minZ()),
          new Cell(box.maxX(), box.maxY(), box.maxZ()));
    var min = bounds.min();
    var max = bounds.max();
    return new Box(
        new Cell(
            Math.min(min.x(), box.minX()),
            Math.min(min.y(), box.minY()),
            Math.min(min.z(), box.minZ())),
        new Cell(
            Math.max(max.x(), box.maxX()),
            Math.max(max.y(), box.maxY()),
            Math.max(max.z(), box.maxZ())));
  }

  /// A survey is named apart from a solver that does not exist: the component has it, and it is
  /// started another way.
  private Notice notOffered(JobClient.Offered offered, String jobId) {
    boolean survey =
        offered.surveys().stream()
            .anyMatch(s -> s.component().equals(componentId) && s.name().equals(jobId));
    String component = JobPreviews.name(componentId);
    String details = (survey ? "Survey: " : "Solver: ") + jobId + "\nExtension: " + componentId;
    return new Notice(
        survey
            ? component + " offers " + jobId + " as a survey, not as a solver."
            : component + " doesn’t provide the requested solver.",
        details);
  }

  private Notice surveyNotOffered(JobClient.Offered offered, String jobId) {
    boolean solver =
        offered.solvers().stream()
            .anyMatch(s -> s.component().equals(componentId) && s.name().equals(jobId));
    String component = JobPreviews.name(componentId);
    String details = (solver ? "Solver: " : "Survey: ") + jobId + "\nExtension: " + componentId;
    return new Notice(
        solver
            ? component + " offers " + jobId + " as a solver, not as a survey."
            : component + " doesn’t provide the requested survey.",
        details);
  }

  private @Nullable String requestedElement(Request request, @Nullable Target target) {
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

  private void askThenStart(
      Handle handle, BooleanSupplier typed, Supplier<@Nullable Runnable> ask, Launch launch) {
    // A solve asked for elsewhere may have reached the preview while the jobs were listed.
    if (window.waiting()) {
      window.takeKeys(typed);
      handle.problem("failed", new Notice(SOLVE_WAITING, null));
      return;
    }
    handle.waitingForStart = true;
    var dismiss = ask.get();
    if (dismiss == null) {
      handle.waitingForStart = false;
      saveAndStart(handle, launch);
      return;
    }
    handle.dismiss = dismiss;
    handle.publish(
        new Update("pending", "Waiting for you to start the " + handle.noun() + ".", -1));
  }

  /// Whether a job the builder has just started in the preview still stands.
  private boolean answered(Handle handle) {
    handle.waitingForStart = false;
    handle.dismiss = () -> {};
    if (handle.stoppedBeforeStart()) return false;
    if (!handle.currentConnection()) {
      handle.connectionChanged();
      return false;
    }
    return true;
  }

  /// Starts a solve the builder has just asked for in the preview, against the element as it is
  /// now.
  private void startAnswered(Handle handle, Request request) {
    if (!answered(handle)) return;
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
    saveAndStart(handle, solveLaunch(request, target));
  }

  private void surveyAnswered(Handle handle, Launch launch) {
    if (!answered(handle)) return;
    handle.publish(new Update("pending", "Starting the survey.", -1));
    if (handle.stoppedBeforeStart()) return;
    saveAndStart(handle, launch);
  }

  /// What a request would solve against the design as it is now. A request by position names no
  /// element of its own, so the name is read again each time. While the elements Studio holds may
  /// not match the text, that name can be another block's, and the solve waits. With no name on
  /// show nothing is claimed, and the engine decides what is at the position.
  private Solve solveAsItStands(Request request, @Nullable Target target) {
    var element = requestedElement(request, target);
    var shown = element != null ? element : elementAt(target);
    boolean fromPosition = !request.arguments().containsKey("element") && shown != null;
    return new Solve(shown, componentId, request.jobId(), fromPosition ? positionUnknown() : null);
  }

  private @Nullable String positionUnknown() {
    if (lsp == null || lsp.designCurrent()) return null;
    return lsp.checkingDesign()
        ? EditorPanel.SOLVE_ADMISSION_WAIT
        : "Studio can’t tell which element is there until the design is checked.";
  }

  /// The name of the element whose block holds a position, for a request that names a position.
  private @Nullable String elementAt(@Nullable Target target) {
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

  private void saveAndStart(Handle handle, Launch launch) {
    if (!handle.currentConnection()) {
      handle.connectionChanged();
      return;
    }
    if (!launch.stands(handle)) return;
    if (!editor.hasUnsavedDesignFiles()) {
      if (launch.waitsForCheck()) handle.afterSave(launch);
      else launch.send(handle);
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
      else handle.afterSave(launch);
    });
  }

  private Launch solveLaunch(Request request, @Nullable Target target) {
    return new Launch() {
      @Override
      public boolean stands(Handle handle) {
        return targetStillSelected(handle, request, target);
      }

      // A check that began after the element was named holds no binding to compare it with yet.
      @Override
      public boolean waitsForCheck() {
        return target == null || boundAfterCheck(request);
      }

      @Override
      public void resume(Handle handle) {
        var name = request.arguments().get("element");
        if (name == null) {
          // Only a request by element name can be without a target.
          send(handle, Objects.requireNonNull(target));
          return;
        }
        var named = namedTarget(name);
        var current =
            named.filter(key ->
                target == null
                    || (key.path().equals(target.path()) && key.start().equals(target.start())));
        if (current.isPresent()) send(handle, current.orElseThrow());
        else if (named.isPresent())
          handle.problem(
              "failed",
              new Notice("The selected element changed before the solve could start.", null));
        else handle.finish(new Update("failed", unlocated(name).getMessage(), 0), false);
      }

      @Override
      public void send(Handle handle) {
        // A launch without a target waits for the check, which resumes it instead.
        send(handle, Objects.requireNonNull(target));
      }

      private void send(Handle handle, Target at) {
        handle.send(() ->
            handle
                .ownedClient
                .startForReview(componentId, request.jobId(), at)
                .thenApply(bound -> {
                  var job = bound.started().job();
                  return new Begun(
                      job,
                      () ->
                          previews.started(
                              job,
                              componentId,
                              handle.generation,
                              bound.binding(),
                              bound.requestedAt()));
                }));
      }
    };
  }

  private Launch surveyLaunch(JobClient.Survey survey, SurveyRequest request) {
    return new Launch() {
      @Override
      public boolean waitsForCheck() {
        return lsp != null && lsp.checkingDesign();
      }

      @Override
      public void send(Handle handle) {
        // A survey goes to the engine only after its box is known.
        var box = Objects.requireNonNull(handle.box);
        var cells = new JobClient.Cells(point(box.min()), point(box.max()));
        var settings = SurveySettings.wire(survey.settings(), request.settings());
        handle.send(() ->
            handle
                .ownedClient
                .startSurvey(
                    componentId,
                    survey.name(),
                    cells,
                    settings,
                    request.path(),
                    world == null ? null : world.assembly())
                .thenApply(started ->
                    new Begun(
                        started.job(),
                        () ->
                            previews.surveyStarted(
                                started.job(), componentId, handle.generation, survey.name()))));
      }
    };
  }

  private static Point point(Cell cell) {
    return new Point(cell.x(), cell.y(), cell.z());
  }

  private boolean targetStillSelected(Handle handle, Request request, @Nullable Target target) {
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

  private static @Nullable String saveFailure(EditorPanel.SaveOutcome saved) {
    // An outcome that was not painted always carries its reason.
    if (saved.completion() == EditorPanel.SaveCompletion.NOT_PAINTED)
      return Objects.requireNonNull(saved.error()).getMessage();
    if (saved.error() != null) {
      // Only an outcome that was not painted has an error without a file.
      var path = Objects.requireNonNull(saved.path());
      return SaveFailureMessage.create(path, saved.error()).replace('\n', ' ');
    }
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
  private ExtensionCalls.Refusal refuse(String sentence, @Nullable String actionId) {
    notice.accept(new Notice(sentence, null, actionId, null));
    return new ExtensionCalls.Refusal(sentence);
  }

  public boolean busy() {
    requireEdt();
    return active != null;
  }

  /// What this module's job is doing, such as "Solving grade", or null when no job is active.
  public @Nullable String activeJob() {
    requireEdt();
    if (active == null) return null;
    if (active.drawing) return "Waiting for you to draw the " + active.title() + " box";
    if (active.ended != null) return "The " + active.noun() + " has ended";
    if (active.resultUnavailable) {
      // Stop publishes the update before it sends the cancellation request.
      if (active.cancelled) return "Stopping " + active.theJob();
      return active.survey == null ? "Solve status unknown" : "Survey status unknown";
    }
    return active.waitingForStart
        ? "Waiting for you to start " + active.theJob()
        : active.working();
  }

  /// Whether this module's job keeps the drawing tools closed. A survey that waits for its box
  /// needs them.
  public boolean blocksTools() {
    requireEdt();
    return active != null && !active.drawing;
  }

  /// Whether the job that is running or waiting is a survey.
  public boolean surveying() {
    requireEdt();
    return active != null && active.survey != null;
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

  private static @Nullable Object valueAt(Jobs.Subject subject, @Nullable MemberValue value) {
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

  /// Whether what is held for that check is a survey, which the controls that stop it name.
  public boolean surveyWaitingForCheck() {
    return waitingForCheck() && surveying();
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

  private @Nullable Target target(Request request) {
    var args = request.arguments();
    if (args.keySet().equals(Set.of("element"))) {
      // The one key is "element", and a request holds no null.
      var element = Objects.requireNonNull(args.get("element"));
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

  private static String validatedTargetPath(@Nullable String path) {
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

  private static int position(@Nullable String value, String name) {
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

  private Jobs.Subject localSubject(Jobs.Subject subject) {
    return world == null ? subject : world.localSubject(subject);
  }

  private Report asReport(JobClient.Report report) {
    return new Report(
        report.summary(),
        report.stops().stream()
            .map(stop ->
                new Stop(
                    stop.reason(),
                    new Box(cell(stop.box().min()), cell(stop.box().max())),
                    stop.subject().map(this::localSubject)))
            .toList());
  }

  private static Cell cell(Point point) {
    return new Cell(point.x(), point.y(), point.z());
  }

  /// What goes to the engine once the builder has had their say, and what must still hold first.
  private interface Launch {
    /// Whether what was asked for still stands. When it does not, the handle has been told why.
    default boolean stands(Handle handle) {
      return true;
    }

    /// Whether it can only start once the design check in flight settles.
    boolean waitsForCheck();

    /// Goes on after a save or that check.
    default void resume(Handle handle) {
      send(handle);
    }

    void send(Handle handle);
  }

  /// A job the engine has started, and what binds its result to what Studio asked for.
  private record Begun(String job, Runnable bind) {}

  private final class Handle implements OwnedJob {
    private final Set<Consumer<Update>> listeners = new LinkedHashSet<>();
    private final long startedAt = runs.now();
    private Update update;
    private @Nullable String id;
    private Runnable unsubscribe = () -> {};
    private boolean waitingForDesign;
    private boolean waitingForStart;
    private Runnable dismiss = () -> {};
    private boolean cancelled;
    private boolean cancelling;
    private boolean cancelConfirmed;
    private boolean resultUnavailable;
    private @Nullable String contactFailure;
    private boolean terminal;
    private boolean released;
    private boolean observing;
    private boolean wentAhead;
    private @Nullable Runnable ended;
    private volatile boolean startSent;
    private JobPreviews.@Nullable Data data;
    private final long generation = lsp == null ? 0 : lsp.connectionGeneration();

    /// The design's text as it was when the job was asked for.
    private final long askedRevision = lsp == null ? 0 : lsp.designSourceRevision();

    private final JobClient ownedClient =
        // admit() refuses a job when there is neither a language server nor a client.
        lsp == null
            ? Objects.requireNonNull(client)
            : new JobClient(
                new ServeChannel() {
                  @Override
                  public CompletableFuture<Object> request(
                      String method, @Nullable Map<String, Object> params) {
                    if (!currentConnection())
                      return CompletableFuture.failedFuture(
                          new LanguageServer.EngineRestartedException());
                    if (method.equals("ae/job/start")) startSent = true;
                    return lsp.request(method, params, generation);
                  }

                  @Override
                  public CompletableFuture<List<String>> dateDesigns() {
                    return lsp.dateDesigns()
                        .thenApply(reported -> {
                          // The run reads what was just reported, so its stops are of the source
                          // after that report.
                          if (!reported.isEmpty()) sourceRevision = lsp.designSourceRevision();
                          return reported;
                        });
                  }

                  @Override
                  public boolean notify(
                      String method, Map<String, Object> params, Object coalesceKey) {
                    throw new UnsupportedOperationException();
                  }

                  @Override
                  public Runnable subscribe(
                      String method, Consumer<Map<String, @Nullable Object>> listener) {
                    return lsp.subscribe(method, listener);
                  }
                });
    private volatile long sourceRevision;

    private @Nullable String element;
    private final @Nullable String survey;
    private final boolean builderReason;
    private @Nullable Box box;
    private boolean drawing;

    Handle(@Nullable String element, @Nullable String survey, boolean builderReason) {
      this.builderReason = builderReason;
      this.element = element;
      this.survey = survey;
      update =
          new Update("pending", "Checking the " + (survey == null ? "solver." : "survey."), -1);
    }

    private String noun() {
      return survey == null ? "solve" : "survey";
    }

    private String title() {
      // Only a survey has a title.
      return JobPreviews.name(Objects.requireNonNull(survey));
    }

    private boolean currentConnection() {
      return lsp == null || generation == lsp.connectionGeneration();
    }

    private void connectionChanged() {
      if (terminal || closed) return;
      if (!startSent) {
        problem(
            "failed",
            new Notice(
                "The engine connection changed before the " + noun() + " could start.", null));
        return;
      }
      goingAhead();
      String message =
          "Studio lost contact with "
              + theJob()
              + ". It may still be running."
              + " Check and stop it before trying again."
              + " Its result does not show what changed in the world.";
      problem(
          "failed",
          new Notice(message, withContactDetails("The original engine connection changed.")));
    }

    private String theJob() {
      if (survey != null) return "the " + title() + " survey";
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

    private String working() {
      if (survey != null) return "Running " + title();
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
    public Optional<Box> surveyedBox() {
      requireEdt();
      return Optional.ofNullable(box);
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
      finish("cancelled", (survey == null ? "Solve" : "Survey") + " cancelled.", 0);
      return true;
    }

    private void afterSave(Launch launch) {
      if (lsp == null) {
        launch.send(this);
        return;
      }
      // Saving starts a design check, even though the editor text did not change.
      var savedVersions = lsp.fileVersions();
      waitingForDesign = true;
      Runnable resume = () -> startChecked(launch, savedVersions);
      unsubscribe = lsp.onChange(() -> onEdt(resume));
      resume.run();
      // Said as Accept says it while a press waits for the same check.
      if (waitingForDesign && !terminal)
        publish(new Update("pending", EditorPanel.SOLVE_ADMISSION_WAIT, -1));
    }

    private void startChecked(Launch launch, Map<String, Integer> savedVersions) {
      if (!waitingForDesign || terminal) return;
      // Only a job with a language server waits for a check.
      var sameEngine = generation == Objects.requireNonNull(lsp).connectionGeneration();
      if (sameEngine && lsp.checkingDesign()) return;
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
            "failed",
            new Notice("The design files changed before the " + noun() + " could start.", null));
        return;
      }
      launch.resume(this);
    }

    private void send(Supplier<CompletableFuture<Begun>> begin) {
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
                return begin.get();
              })
          .whenComplete((begun, failure) -> onEdt(() -> startedJob(begun, failure)));
    }

    private void progressFailed(Throwable failure) {
      if (!closed && !terminal && !released && contactFailure == null && currentConnection())
        notice.accept(
            new Notice(
                "Studio couldn’t read a progress update for " + theJob() + ".",
                explanation(failure),
                id == null ? null : "tools.cancel-job",
                id == null ? null : this::stopIfCurrent));
    }

    private void startedJob(@Nullable Begun begun, @Nullable Throwable failure) {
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
                "Studio couldn’t confirm that " + theJob() + " started.",
                describe(cause),
                "language.disconnect");
          } else {
            fail(cause);
          }
        }
        return;
      }
      // Without a failure there is a job.
      var started = Objects.requireNonNull(begun);
      id = started.job();
      started.bind().run();
      // A late start reply supplies the job ID needed to stop it after cancellation or release.
      if (cancelled || closed || released) {
        cancelStarted();
        return;
      }
      goingAhead();
      var message = working() + ".";
      publish(new Update("running", message, -1));
      if (!released && !cancelled)
        notice.accept(
            new Notice(message, "Job ID: " + id, "tools.cancel-job", this::stopIfCurrent, false));
      observeResult();
    }

    private void observeResult() {
      if (observing || closed || terminal) return;
      observing = true;
      // A job is observed once the engine has named it.
      var job = Objects.requireNonNull(id);
      background(() -> ownedClient.result(job))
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
              working()
                  + ": "
                  + progress.done()
                  + (total.isPresent() ? " of " + total.getAsLong() : "")
                  + " complete.",
              fraction));
    }

    private void result(JobClient.@Nullable Result reply, @Nullable Throwable failure) {
      if (terminal || closed) return;
      if (!currentConnection()) {
        connectionChanged();
        return;
      }
      boolean unreadable = JobClient.UnreadableResult.matches(failure);
      if (!unreadable
          && (failure != null
              || !Objects.requireNonNull(id).equals(Objects.requireNonNull(reply).job()))) {
        missingResult(reply, failure);
        return;
      }
      // Do not release ownership while an outstanding cancel can still affect the same job id.
      if (cancelling) {
        ended = () -> result(reply, failure);
        publish(
            new Update(
                "cancelling",
                "The " + noun() + " has ended. Studio is checking the stop.",
                update.progress()));
        return;
      }
      if (unreadable) {
        finish("failed", JobClient.UnreadableResult.MESSAGE, 1);
        return;
      }
      var result = Objects.requireNonNull(reply);
      Report local;
      try {
        local = asReport(result.report());
      } catch (IllegalArgumentException foreign) {
        finish("failed", JobClient.UnreadableResult.MESSAGE, 1);
        return;
      }
      var report =
          survey == null
              ? JobReport.of(result, Instant.now())
              : JobReport.ofSurvey(result, Instant.now());
      boolean preview = retainResultForReview(result);
      String message = resultMessage(result, preview);
      if (!released) recordRun(report, result);
      boolean reportAvailable = showResultReport(result, report, message, preview);
      finish(new Update(report.outcome(), message, 1, Optional.of(local)), !reportAvailable);
      // Publish the terminal update first so any notice from opening the result stays visible.
      if (preview) completedJob.accept(id);
    }

    private void missingResult(JobClient.@Nullable Result result, @Nullable Throwable failure) {
      resultUnavailable = true;
      String detail =
          failure != null
              ? explanation(failure)
              : "Received result for " + Objects.requireNonNull(result).job() + ".";
      if (cancelConfirmed) {
        finish("cancelled", gone(), update.progress());
      } else {
        lostContact(
            failure != null
                ? "Studio couldn’t read the result of " + theJob() + "."
                : "The engine returned a result for a different " + noun() + ".",
            detail,
            "tools.cancel-job");
      }
    }

    private String gone() {
      return "The " + noun() + " is no longer running.";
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
                ? (survey == null ? "Solve" : "Survey") + " complete."
                : result.edit().isPresent()
                    ? "Studio requested a stop and didn’t open the "
                        + noun()
                        + " result for review."
                    : noReview(result);
        case CANCELLED -> (survey == null ? "Solve" : "Survey") + " stopped.";
        case STOPPED ->
            element == null ? "The " + noun() + " stopped." : "Solve stopped for " + element + ".";
        case FAILED -> "Studio couldn’t finish " + theJob() + ".";
      };
    }

    private void recordRun(JobReport report, JobClient.Result result) {
      if (survey == null) runs.solverReport(startedAt, report, result.outcome());
      else runs.surveyReport(startedAt, report, result.outcome(), result.report().stops());
    }

    // The places a survey stopped at, which the notice and the run can show.
    private List<Notice.Place> places(JobClient.Result result) {
      if (survey == null) return List.of();
      return result.report().stops().stream()
          .map(stop -> new Notice.Place(JobReport.placeName(stop), () -> window.showStop(stop)))
          .toList();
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
                () -> runs.select(run),
                true,
                survey == null ? null : "Open survey report",
                places(result)));
      }
      return reportAvailable;
    }

    private String noReview(JobClient.Result result) {
      var refusal = result.refused().orElse(null);
      if (refusal == null) return "The " + noun() + " finished without a result to review.";
      return switch (refusal) {
        case SYNTAX -> "A syntax finding prevented Studio from opening the " + noun() + " result.";
        case LOCKED_LIBRARY ->
            "The " + noun() + " result can’t change an element in a locked library.";
        case UNKNOWN_ELEMENT -> "The design no longer has the solved element.";
        case CONTENT_MODIFIED ->
            "The design changed before Studio could open the " + noun() + " result.";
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
              startSent ? "Stopping the " + noun() + "." : "Cancelling the " + noun() + " request.",
              update.progress()));
      if (id != null) cancelStarted();
    }

    private void cancelStarted() {
      if (cancelling || cancelConfirmed) return;
      cancelling = true;
      var job = Objects.requireNonNull(id);
      background(() -> ownedClient.cancel(job))
          .whenComplete((ignored, failure) ->
              onEdt(() -> {
                cancelling = false;
                if (terminal || closed) return;
                if (!currentConnection()) {
                  connectionChanged();
                  return;
                }
                if (ended != null) {
                  var finish = ended;
                  ended = null;
                  finish.run();
                  return;
                }
                if (failure == null) {
                  // Cancel returns null even when the solver already finished. Only the
                  // result says which outcome won and carries the engine's report.
                  cancelConfirmed = true;
                  if (released || resultUnavailable) finish("cancelled", gone(), update.progress());
                  else observeResult();
                } else {
                  cancelled = false;
                  // Stop pressed before the start was answered leaves this solve unannounced.
                  goingAhead();
                  lostContact(
                      "Studio couldn’t stop " + theJob() + ".",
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
            default -> whyNotStarted(failure);
          };
      // The engine answers this way both after an edit and for as long as no design has bound.
      if (failure instanceof ServeError.ContentModified && uneditedWithErrors()) {
        problem(
            "failed",
            new Notice(
                "The design has errors. Fix them, then run the " + noun() + " again.",
                describe(failure),
                "view.findings",
                null));
        return;
      }
      problem(
          "AE8027".equals(code) ? "legacy-store" : "failed",
          new Notice(message, describe(failure)));
    }

    private boolean uneditedWithErrors() {
      return lsp != null && lsp.designSourceRevision() == askedRevision && errorRefusesSolve();
    }

    private String whyNotStarted(Throwable failure) {
      if (failure instanceof ServeError.ContentModified)
        return "The design changed before the " + noun() + " could start.";
      if (failure instanceof LanguageServer.EngineRestartedException)
        // The exception is made with its sentence.
        return Objects.requireNonNull(failure.getMessage());
      if (survey != null
          && failure instanceof ServeError refusal
          && refusal.data().get("path") instanceof String path)
        return "The engine can’t put new elements in " + path + ".";
      return "Studio couldn’t start " + theJob() + ".";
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
      drawing = false;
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
      if (cancelConfirmed && !terminal) finish("cancelled", gone(), update.progress());
      unsubscribe.run();
      unsubscribe = () -> {};
      if (terminal) handles.remove(this);
    }
  }
}
