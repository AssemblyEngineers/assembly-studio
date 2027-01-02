package org.assemblyengine.studio.serve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The `ae/job/` namespace of `ae serve`: the solvers a site offers and the long work they do in
/// the worker. A job's files go to its own directory under `.ae/jobs/` or `.ae-world/jobs/`, and
/// nothing changes in the site's data until the builder accepts the solved file.
///
/// Futures complete, and the progress listener runs, on the thread that reads the connection. They
/// are not on the event dispatch thread, so a caller that touches Swing moves to it. [#result]
/// waits for the job to end, so it can take as long as the job does, up to the connection's request
/// timeout.
public final class JobClient {
  private static final ContractSchema JOBS = ContractSchema.named("serve-jobs");
  private static final ContractSchema JOB = ContractSchema.named("guarded/serve-job");
  private static final ContractSchema PENDING = ContractSchema.named("serve-pending-solves");

  private final ServeChannel channel;

  public JobClient(ServeChannel channel) {
    this.channel = channel;
  }

  /// Confines requests and replies for ids issued by one engine connection.
  public JobClient onConnection(long generation) {
    return new JobClient(ServeChannel.pinned(channel, generation, () -> {}));
  }

  /// A solver a component's authoring module registered.
  ///
  /// @param kinds the element kinds it works on
  public record Solver(String component, String name, List<String> kinds) {
    public Solver {
      kinds = List.copyOf(kinds);
    }
  }

  /// A survey a component's authoring module registered, and what it takes.
  ///
  /// @param settings in the order declared
  public record Survey(String component, String name, List<Setting> settings) {
    public Survey {
      settings = List.copyOf(settings);
    }

    private static Survey of(Object json) {
      return new Survey(
          Wire.string(json, "component"),
          Wire.string(json, "name"),
          Wire.array(json, "settings").stream().map(Setting::of).toList());
    }
  }

  /// One setting a survey declares, with the facts Studio holds a given value to.
  ///
  /// @param type `INTEGER`, `NUMBER`, `CHOICE`, `RESOURCE_ID` or `NAME`
  /// @param words the words of a choice, empty for another type
  /// @param label what the setting is called on screen, or its name
  /// @param minimum the lowest value, a `Long` or the text of an exact number, or null
  /// @param maximum the highest value, as `minimum`
  public record Setting(
      String name,
      String type,
      boolean required,
      List<String> words,
      String label,
      @Nullable Object minimum,
      @Nullable Object maximum) {
    public Setting {
      words = List.copyOf(words);
    }

    private static Setting of(Object json) {
      var members = Json.object(json);
      var name = Wire.string(json, "name");
      return new Setting(
          name,
          Wire.string(json, "type"),
          Wire.string(json, "presence").equals("required"),
          members.get("words") == null ? List.of() : Wire.strings(json, "words"),
          Wire.optionalString(json, "label").orElse(name),
          members.get("minimum"),
          members.get("maximum"));
    }
  }

  /// The result of `ae/job/list`.
  public record Offered(List<Solver> solvers, List<Survey> surveys) {
    public Offered {
      solvers = List.copyOf(solvers);
      surveys = List.copyOf(surveys);
    }

    private static Offered of(Object json) {
      var solvers =
          Wire.array(json, "jobs").stream()
              .map(solver ->
                  new Solver(
                      Wire.string(solver, "component"),
                      Wire.string(solver, "name"),
                      Wire.strings(solver, "kinds")))
              .toList();
      // The member is left out when there are none.
      var surveys =
          Json.object(json).containsKey("surveys")
              ? Wire.array(json, "surveys").stream().map(Survey::of).toList()
              : List.<Survey>of();
      return new Offered(solvers, surveys);
    }
  }

  /// One element that `ae solve --stale` would solve.
  ///
  /// @param element the element's name
  /// @param kind the element's kind
  /// @param component the component of its solver, empty as [#solver] is
  /// @param solver the one solver that works on the kind, empty when none or several do
  /// @param finding the finding that makes the element wait for a solve
  public record PendingSolve(
      String element,
      String kind,
      Optional<String> component,
      Optional<String> solver,
      EngineFinding finding) {
    private static PendingSolve of(Object json) {
      return new PendingSolve(
          Wire.string(json, "element"),
          Wire.string(json, "kind"),
          Wire.optionalString(json, "component"),
          Wire.optionalString(json, "solver"),
          EngineFinding.parse(Wire.object(json, "finding")));
    }
  }

  /// The result of `ae/job/pending`.
  ///
  /// @param snapshot the retained snapshot the answer is of
  /// @param solves the elements in the order a run solves them, empty when the engine does not know
  ///   what is pending. A known list may still hold nothing.
  /// @param refused what a run would refuse with before its first job
  public record Pending(
      String snapshot, Optional<List<PendingSolve>> solves, List<EngineFinding> refused) {
    public Pending {
      solves = solves.map(List::copyOf);
      refused = List.copyOf(refused);
    }

    private static Pending of(Object json) {
      var solves =
          Json.object(json).get("pending") == null
              ? Optional.<List<PendingSolve>>empty()
              : Optional.of(Wire.array(json, "pending").stream().map(PendingSolve::of).toList());
      var refused =
          Wire.array(json, "refused").stream()
              .map(finding -> EngineFinding.parse(Json.object(finding)))
              .toList();
      return new Pending(Wire.string(json, "snapshot"), solves, refused);
    }
  }

  /// The result of `ae/job/start`.
  ///
  /// @param job the job's id, the lowercase SHA-256 digest the engine works out
  /// @param directory the root-relative job directory under `.ae/jobs/` or `.ae-world/jobs/`
  public record Started(String job, String directory) {}

  /// The `ae/job/progress` notification.
  ///
  /// @param done the work done so far
  /// @param total the work in all, or empty when the job cannot tell
  public record Progress(String job, long done, OptionalLong total) {
    static Progress of(Object json) {
      return new Progress(
          Wire.string(json, "job"),
          Wire.integer(json, "done"),
          Wire.optionalInteger(json, "total"));
    }
  }

  /// How a job ended.
  public enum Outcome {
    DONE,
    STOPPED,
    FAILED,
    CANCELLED
  }

  /// Why a finished job has no edit to apply, though it ended `done`.
  public enum Refusal {
    SYNTAX,
    LOCKED_LIBRARY,
    UNKNOWN_ELEMENT,
    CONTENT_MODIFIED,
    STORE_MODIFIED
  }

  /// A place the solver stopped on.
  ///
  /// @param reason a text from the solver
  /// @param box the cells it concerns
  /// @param subject the design address supplied by the solver, if any
  public record Stop(
      String reason, Span box, Optional<Jobs.Subject> subject, Optional<StopPlace> place) {
    public Stop(String reason, Span box, Optional<Jobs.Subject> subject) {
      this(reason, box, subject, Optional.empty());
    }

    public Stop(String reason, Span box) {
      this(reason, box, Optional.empty());
    }

    private static Stop of(Object value) {
      var stop = Json.object(value);
      return new Stop(
          Wire.string(stop, "reason"), Span.of(Wire.value(value, "box")), subjectOf(stop));
    }

    private static Optional<Jobs.Subject> subjectOf(Map<String, @Nullable Object> stop) {
      if (stop.get("subject") == null) return Optional.empty();
      var subject = Wire.object(stop, "subject");
      var row = Wire.optionalInteger(subject, "row");
      return Optional.of(
          new Jobs.Subject(
              Wire.string(subject, "element"),
              Wire.string(subject, "member"),
              row.isPresent()
                  ? OptionalInt.of(Math.toIntExact(row.getAsLong()))
                  : OptionalInt.empty(),
              Wire.optionalString(subject, "field")));
    }
  }

  /// What the solver reports.
  public record Report(String summary, List<Stop> stops) {
    public Report {
      stops = List.copyOf(stops);
    }
  }

  /// The result of `ae/job/result`.
  ///
  /// @param files the site-relative paths of the files in the job's directory but `worker.log`, in
  ///   code point order
  /// @param edit the edit that accepts the result, present only for a `done` job the engine could
  ///   build one for
  /// @param refused why a `done` job has no edit, when it has none
  /// @param guardedResult the complete wire result for a guarded offer, or null
  public record Result(
      String job,
      Outcome outcome,
      List<String> files,
      Report report,
      Optional<WorkspaceEdit> edit,
      Optional<Refusal> refused,
      @Nullable String guardedResult) {
    public Result(
        String job,
        Outcome outcome,
        List<String> files,
        Report report,
        Optional<WorkspaceEdit> edit,
        Optional<Refusal> refused) {
      this(job, outcome, files, report, edit, refused, null);
    }

    public Result {
      files = List.copyOf(files);
    }

    /// A guarded acceptance sends the complete result, including wire fields the preview omits.
    public Optional<WorkspaceEdit.SolveGuard> guard() {
      return edit.flatMap(e ->
          e.changes().stream()
              .filter(WorkspaceEdit.SolveGuard.class::isInstance)
              .map(WorkspaceEdit.SolveGuard.class::cast)
              .findFirst());
    }

    public Optional<WorkspaceEdit.SurveyGuard> surveyGuard() {
      return edit.flatMap(e ->
          e.changes().stream()
              .filter(WorkspaceEdit.SurveyGuard.class::isInstance)
              .map(WorkspaceEdit.SurveyGuard.class::cast)
              .findFirst());
    }

    public boolean guarded() {
      return guard().isPresent() || surveyGuard().isPresent();
    }

    static Result of(Object json) {
      return of(json, false);
    }

    /// Reads a result as `ae solve` saves it, whose `refused` is the reason itself or null.
    public static Result ofStandalone(Object json) {
      return of(json, true);
    }

    private static Result of(Object json, boolean standalone) {
      var object = Json.object(json);
      var report = Wire.object(json, "report");
      var stops = Wire.array(report, "stops").stream().map(Stop::of).toList();
      var outcome = Outcome.valueOf(Wire.string(json, "outcome").toUpperCase(Locale.ROOT));
      if (!standalone && outcome == Outcome.STOPPED)
        stops = StopPlace.attach(stops, object.get("stopPlaces"));
      var edit =
          object.get("edit") == null
              ? Optional.<WorkspaceEdit>empty()
              : Optional.of(WorkspaceEdit.of(object.get("edit")));
      var job = Wire.string(json, "job");
      var files = Wire.strings(json, "files");
      var guarded = edit.isPresent() && checkGuard(job, edit.get(), files);
      return new Result(
          job,
          outcome,
          files,
          new Report(Wire.string(report, "summary"), stops),
          edit,
          object.get("refused") == null
              ? Optional.empty()
              : Optional.of(
                  Refusal.valueOf(
                      (standalone
                              ? Wire.string(json, "refused")
                              : Wire.string(Wire.object(json, "refused"), "reason"))
                          .toUpperCase(Locale.ROOT))),
          guarded ? Json.encode(json) : null);
    }

    private static void checkSurveyGuard(
        String job,
        List<WorkspaceEdit.Change> changes,
        WorkspaceEdit.SurveyGuard guard,
        boolean world) {
      if (!world
          || !guard.job().equals(job)
          || guard != changes.getLast()
          || changes.size() < 2
          || changes.stream()
              .limit(changes.size() - 1)
              .anyMatch(c ->
                  !(c instanceof WorkspaceEdit.DataFile || c instanceof WorkspaceEdit.DesignFile)))
        throw new IllegalArgumentException("The survey condition does not match this result.");
    }

    private static boolean checkGuard(String job, WorkspaceEdit edit, List<String> files) {
      var changes = edit.changes();
      boolean world = files.stream().anyMatch(file -> file.startsWith(".ae-world/jobs/"));
      boolean table = false;
      for (var change : changes) {
        if (change instanceof WorkspaceEdit.SolutionBindings) {
          if (table || changes.size() < 2 || change != changes.get(changes.size() - 2) || !world)
            throw new IllegalArgumentException("The solution bindings are out of order.");
          table = true;
        }
        if (change instanceof WorkspaceEdit.SurveyGuard guard) {
          checkSurveyGuard(job, changes, guard, world);
          return true;
        }
        if (change instanceof WorkspaceEdit.SolveGuard guard) {
          if (!guard.job().equals(job) || change != changes.getLast() || world != table)
            throw new IllegalArgumentException(
                "The solve condition belongs to a different result or is out of order.");
          return true;
        }
      }
      if (table || world)
        throw new IllegalArgumentException("The world offer is missing its conditions.");
      return false;
    }
  }

  /// The solvers the site's components register, in code point order of component and name.
  public CompletableFuture<List<Solver>> list() {
    return offered().thenApply(Offered::solvers);
  }

  /// The solvers and surveys the site's components register, each in code point order of component
  /// and name.
  public CompletableFuture<Offered> offered() {
    return Calls.request(channel, "ae/job/list", null, JOBS, null, Offered::of);
  }

  /// What `ae solve --stale` would solve of the design the engine last checked, and in what order.
  /// It registers no job and writes nothing, and the engine answers it while a job runs. An engine
  /// without it refuses with `-32601` or `-32602`.
  public CompletableFuture<Pending> pending() {
    return Calls.request(channel, "ae/job/pending", null, PENDING, null, Pending::of);
  }

  /// Starts a job. Starting one whose id names a job that runs returns that job and starts no
  /// other.
  public CompletableFuture<Started> start(String component, String solver, Target target) {
    var params = new LinkedHashMap<String, Object>();
    params.put("component", component);
    params.put("solver", solver);
    params.put("target", target.toJson());
    return Calls.request(
        channel,
        "ae/job/start",
        params,
        JOB,
        "started",
        json -> new Started(Wire.string(json, "job"), Wire.string(json, "directory")));
  }

  /// A box of cells for a survey, inclusive on every axis.
  public record Cells(Point min, Point max) {
    private Map<String, Object> toJson() {
      return Map.of(
          "min", List.of(min.x(), min.y(), min.z()), "max", List.of(max.x(), max.y(), max.z()));
    }
  }

  /// Starts a survey's job. Its proposal comes back through [#result], as a solve's does.
  ///
  /// @param settings by name, a `Long` for an integer and text for every other type
  /// @param path the design file for new elements, relative to the site
  public CompletableFuture<Started> startSurvey(
      String component, String survey, Cells box, Map<String, Object> settings, String path) {
    return startSurvey(component, survey, box, settings, path, null);
  }

  public CompletableFuture<Started> startSurvey(
      String component,
      String survey,
      Cells box,
      Map<String, Object> settings,
      String path,
      @Nullable String assembly) {
    var params = new LinkedHashMap<String, Object>();
    params.put("component", component);
    params.put("survey", survey);
    if (assembly != null) params.put("assembly", assembly);
    params.put("boxes", List.of(box.toJson()));
    params.put("settings", settings);
    params.put("path", path);
    return Calls.request(
        channel,
        "ae/job/start",
        params,
        JOB,
        "started",
        json -> new Started(Wire.string(json, "job"), Wire.string(json, "directory")));
  }

  public record Binding(String path, String element, java.util.Set<String> solvedMembers) {
    public Binding {
      solvedMembers = java.util.Set.copyOf(solvedMembers);
    }
  }

  /// @param requestedAt the [System#nanoTime] before the engine read anything for the job
  public record BoundStart(Started started, Binding binding, long requestedAt) {}

  /// Pin both requests to the same binding, so a result cannot authorize its own destination.
  public CompletableFuture<BoundStart> startForReview(
      String component, String solver, Target target) {
    var workspace = new WorkspaceClient(channel);
    var pin = target.snapshot().orElse(null);
    // Reporting outside changes replaces the compile a caller's pin was taken from, so the pin is
    // checked first, while that compile still answers.
    CompletableFuture<?> chosen =
        pin == null
            ? CompletableFuture.completedFuture(null)
            : workspace.members(target.path(), target.start(), pin);
    return chosen
        .thenCompose(checked -> channel.dateDesigns())
        .thenCompose(reported -> {
          long requestedAt = System.nanoTime();
          // With its own file unchanged the element stands where it did, in the newer compile.
          var kept = reported.isEmpty() || reported.contains(target.path()) ? pin : null;
          return workspace
              .members(target.path(), target.start(), kept)
              .thenCompose(members ->
                  start(component, solver, target.at(members.retained().snapshot()))
                      .thenApply(started ->
                          new BoundStart(
                              started,
                              new Binding(
                                  target.path(),
                                  members.element().name(),
                                  members.solved().keySet()),
                              requestedAt)));
        });
  }

  /// The result of a job, once it has ended.
  public CompletableFuture<Result> result(String job) {
    return Calls.request(
        channel,
        "ae/job/result",
        Map.of("job", job),
        JOB,
        "result",
        Result::of,
        (json, bad) -> malformedResult(job, json, bad));
  }

  private static MalformedReply malformedResult(String job, Object json, RuntimeException bad) {
    if (json instanceof Map<?, ?> reply && terminalReply(job, reply))
      return new UnreadableResult(bad);
    return new MalformedReply("ae/job/result", bad);
  }

  /// Only the outer result establishes that the worker has finished. A newer Engine can change the
  /// contents of the report, edit or refusal without changing that fact.
  private static boolean terminalReply(String job, Map<?, ?> reply) {
    if (!job.equals(reply.get("job"))
        || !(reply.get("outcome") instanceof String outcome)
        || !(reply.get("files") instanceof List<?>)
        || !(reply.get("report") instanceof Map<?, ?>)
        || !reply.containsKey("edit")) return false;
    var edit = reply.get("edit");
    return switch (outcome) {
      case "done" ->
          edit instanceof Map<?, ?> && !reply.containsKey("refused")
              || edit == null && reply.get("refused") instanceof Map<?, ?>;
      case "stopped", "failed", "cancelled" -> edit == null && !reply.containsKey("refused");
      default -> false;
    };
  }

  /// The matching job ended, but its full result failed validation. Never expose a partial edit.
  public static final class UnreadableResult extends MalformedReply {
    public static final String MESSAGE =
        "The job finished, but Studio couldn’t read its result. Update Studio and try again.";

    private UnreadableResult(RuntimeException cause) {
      super("ae/job/result", cause);
    }

    public static boolean matches(@Nullable Throwable failure) {
      while (failure instanceof CompletionException && failure.getCause() != null)
        failure = failure.getCause();
      return failure instanceof UnreadableResult;
    }
  }

  /// Ends a running job as `cancelled` and removes its directory. A job that has ended is left as
  /// it is.
  public CompletableFuture<Void> cancel(String job) {
    return Calls.requestNothing(channel, "ae/job/cancel", Map.of("job", job));
  }

  /// Ends a running job as `cancelled` and removes its directory whether or not it had ended, which
  /// is what the client does after it has applied the result.
  public CompletableFuture<Void> discard(String job) {
    return Calls.requestNothing(channel, "ae/job/discard", Map.of("job", job));
  }

  /// Listens for `ae/job/progress`. The listener runs on the connection's reader thread. A
  /// notification that breaks the schema goes to `malformed` and the listener stays.
  public Runnable subscribeProgress(
      Consumer<Progress> listener, Consumer<MalformedReply> malformed) {
    return Calls.subscribe(
        channel, "ae/job/progress", JOB, "progress", Progress::of, listener, malformed);
  }

  /// As [#subscribeProgress], also giving the generation of the connection the progress was read
  /// from, since job ids are only unique within one connection.
  public Runnable subscribeProgressWithGeneration(
      ObjLongConsumer<Progress> listener, Consumer<MalformedReply> malformed) {
    return Calls.subscribe(
        channel, "ae/job/progress", JOB, "progress", Progress::of, listener, malformed);
  }
}
