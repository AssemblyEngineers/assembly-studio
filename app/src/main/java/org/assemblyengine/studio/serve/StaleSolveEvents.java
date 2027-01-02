package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The events of `ae --json solve --stale`, checked against the vendored `solve-events` schema and
/// against each other: the review set must hold one result for each job the run announced, in the
/// same order, so Studio never offers a set the run did not make.
public final class StaleSolveEvents {
  private static final ContractSchema SCHEMA = ContractSchema.named("guarded/solve-events");

  private StaleSolveEvents() {}

  /// One job of the run, in solve order.
  ///
  /// @param result the job's saved result, present once the job has ended
  public record Job(
      String element,
      String component,
      String solver,
      String id,
      Optional<JobClient.Result> result) {}

  /// How the run ended.
  public sealed interface Outcome permits ReviewSet, Refused, Failed, Cancelled, Invalid {}

  /// The builder cancelled the run, and Studio offers nothing from it. Either the run was stopped
  /// before it ended, or it had already finished when the cancel came. Studio stops the command and
  /// its worker when it cannot send a cancellation request. The job folders it had created may
  /// remain.
  ///
  /// @param jobs the jobs that had started, in solve order
  /// @param finished whether every one of them had finished, so their folders hold whole results
  public record Cancelled(List<Job> jobs, boolean finished) implements Outcome {
    public Cancelled {
      jobs = List.copyOf(jobs);
    }
  }

  /// Where a run is, as its events say so far: the element of the job that runs, how many jobs have
  /// started, and the job's own count of work, when it has given one.
  ///
  /// @param done the job's work done, or -1 before it reports any
  /// @param total the job's total, or -1 when it has none
  public record Progress(String element, int job, long done, long total) {}

  /// Folds one more event of a run into where it is, or returns `now` for an event that does not
  /// move it. Events are checked in full only once the run ends, by [#parse].
  public static @Nullable Progress progress(
      @Nullable Progress now, java.util.@Nullable Map<String, @Nullable Object> event) {
    if (event == null) return now;
    return switch (String.valueOf(event.get("event"))) {
      case "job" ->
          event.get("element") instanceof String element
              ? new Progress(element, now == null ? 1 : now.job() + 1, -1, -1)
              : now;
      case "progress" ->
          now == null || !(event.get("done") instanceof Long done)
              ? now
              : new Progress(
                  now.element(),
                  now.job(),
                  done,
                  event.get("total") instanceof Long total ? total : -1);
      default -> now;
    };
  }

  /// Reads the jobs a run had started from the output it gave before it was stopped.
  public static List<Job> started(@Nullable String stdout) {
    var jobs = new ArrayList<Job>();
    if (stdout == null) return jobs;
    for (var line : stdout.split("\n")) {
      try {
        var event = Json.object(Objects.requireNonNull(Json.parse(line)));
        // Nothing checked these lines against the schema, so one that lacks a member is skipped.
        if ("job".equals(event.get("event"))
            && event.get("element") instanceof String element
            && event.get("component") instanceof String component
            && event.get("solver") instanceof String solver
            && event.get("job") instanceof String id)
          jobs.add(new Job(element, component, solver, id, Optional.empty()));
      } catch (IllegalArgumentException | ClassCastException partial) {
        // The last line of a stopped run can be cut short; the lines before it still count.
      }
    }
    return jobs;
  }

  /// A job skipped because a proposal made its input stale.
  public record Deferred(String element, String blockedBy) {}

  /// Every started job ended `done`. Deferred jobs wait in solve order outside the review set. An
  /// empty set means nothing was out of date, and the run wrote nothing.
  public record ReviewSet(List<Job> jobs, List<Deferred> deferred) implements Outcome {
    public ReviewSet(List<Job> jobs) {
      this(jobs, List.of());
    }

    public ReviewSet {
      jobs = List.copyOf(jobs);
      deferred = List.copyOf(deferred);
    }
  }

  /// The run refused before any job, or a job stopped or failed and the run ended without a review
  /// set.
  ///
  /// @param jobs the jobs that started, the last with its result when the run gave one
  public record Refused(List<EngineFinding> findings, List<Job> jobs) implements Outcome {
    public Refused {
      findings = List.copyOf(findings);
      jobs = List.copyOf(jobs);
    }

    /// The `AE8029` `cycle` findings, each naming the elements of one loop of digest reads.
    public List<EngineFinding> cycles() {
      return findings.stream()
          .filter(f -> f.code().equals("AE8029") && f.cause().equals("cycle"))
          .toList();
    }

    /// The job whose result ended the run, when one did.
    public Optional<Job> ended() {
      return jobs.isEmpty() || jobs.getLast().result().isEmpty()
          ? Optional.empty()
          : Optional.of(jobs.getLast());
    }
  }

  /// The engine reported a fault. Any job directory the run made is gone.
  public record Failed(String message) implements Outcome {}

  /// The output did not follow the contract.
  public record Invalid(String reason) implements Outcome {}

  /// Reads the complete standard output and exit status of one run.
  public static Outcome parse(@Nullable String stdout, int exit) {
    try {
      if (stdout == null || !stdout.endsWith("\n")) throw bad("the output does not end a line");
      var lines = stdout.substring(0, stdout.length() - 1).split("\n", -1);
      var events = new ArrayList<Map<String, @Nullable Object>>();
      for (var line : lines) {
        Object event = Json.parse(line);
        if (event instanceof Map<?, ?> row && row.get("findings") instanceof List<?> findings)
          for (var finding : findings) ContractSchema.upgradeLegacyFinding(finding);
        SCHEMA.validate(event);
        events.add(Json.object(Objects.requireNonNull(event)));
      }
      if (events.size() < 2
          || !"started".equals(events.getFirst().get("event"))
          || !Boolean.TRUE.equals(events.getFirst().get("stale")))
        throw bad("the run did not start a solve of out of date elements");
      var jobs = new ArrayList<Job>();
      for (var event : events.subList(1, events.size() - 1)) {
        switch (Wire.string(event, "event")) {
          case "job" ->
              jobs.add(
                  new Job(
                      Wire.string(event, "element"),
                      Wire.string(event, "component"),
                      Wire.string(event, "solver"),
                      Wire.string(event, "job"),
                      Optional.empty()));
          case "progress" -> {
            if (jobs.isEmpty()) throw bad("progress came before a job");
          }
          default -> throw bad("an event came after the run ended");
        }
      }
      var last = events.getLast();
      return switch (Wire.string(last, "event")) {
        case "finished" -> {
          if (exit != 0) throw bad("a finished run exited " + exit);
          var review = Wire.array(last, "review");
          if (review.size() != jobs.size())
            throw bad("the review set does not hold one result for each job");
          var set = new ArrayList<Job>();
          for (int i = 0; i < jobs.size(); i++) {
            var result = JobClient.Result.ofStandalone(review.get(i));
            var job = jobs.get(i);
            if (!result.job().equals(job.id()))
              throw bad("the review set is not in the order the jobs ran");
            set.add(withResult(job, result));
          }
          var deferred = deferred(last, set);
          checkGuards(set, !deferred.isEmpty());
          yield new ReviewSet(set, deferred);
        }
        case "refused" -> {
          if (exit != 1) throw bad("a refused run exited " + exit);
          var findings = new ArrayList<EngineFinding>();
          for (var finding : Wire.array(last, "findings"))
            findings.add(EngineFinding.parse(Json.object(finding)));
          if (last.get("result") != null) {
            var result = JobClient.Result.ofStandalone(last.get("result"));
            if (jobs.isEmpty() || !jobs.getLast().id().equals(result.job()))
              throw bad("the refusal names a job the run did not start last");
            jobs.set(jobs.size() - 1, withResult(jobs.getLast(), result));
          }
          yield new Refused(findings, jobs);
        }
        case "failed" -> {
          if (exit != 3 && exit != 4) throw bad("a failed run exited " + exit);
          yield new Failed(Wire.string(Wire.object(last, "fault"), "message"));
        }
        default -> throw bad("the run did not end");
      };
    } catch (IllegalArgumentException | ClassCastException e) {
      return new Invalid(String.valueOf(e.getMessage()));
    }
  }

  private static List<Deferred> deferred(Map<String, @Nullable Object> last, List<Job> jobs) {
    if (!last.containsKey("deferred")) return List.of();
    if (jobs.isEmpty()) throw bad("the run deferred jobs without a proposal");
    var pending = new HashSet<>(Wire.array(last, "pending"));
    // A started job can itself need another solve, but it cannot have been skipped.
    var started = new HashSet<String>();
    for (var job : jobs) started.add(job.element());
    var skipped = new HashSet<String>();
    var waiting = new ArrayList<Deferred>();
    for (var row : Wire.array(last, "deferred")) {
      var element = Wire.string(row, "element");
      var blockedBy = Wire.string(row, "blockedBy");
      if (!pending.contains(element))
        throw bad("the deferred job for " + element + " is not pending");
      if (started.contains(element) || !skipped.add(element))
        throw bad("the run lists the job for " + element + " twice");
      waiting.add(new Deferred(element, blockedBy));
    }
    // Dependents name the original blocking input, even when their prerequisite comes later.
    for (var job : waiting)
      if (skipped.contains(job.blockedBy()))
        throw bad("the job for " + job.element() + " waits for a deferred job");
    return waiting;
  }

  private static void checkGuards(List<Job> jobs, boolean hasDeferred) {
    var results = jobs.stream().map(job -> job.result().orElseThrow()).toList();
    if (hasDeferred || results.stream().anyMatch(r -> r.guard().isPresent()))
      GuardedReview.fingerprint(results);
  }

  private static Job withResult(Job job, JobClient.Result result) {
    return new Job(job.element(), job.component(), job.solver(), job.id(), Optional.of(result));
  }

  private static IllegalArgumentException bad(String reason) {
    return new IllegalArgumentException(reason);
  }
}
