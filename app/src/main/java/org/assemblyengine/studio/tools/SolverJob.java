package org.assemblyengine.studio.tools;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.jspecify.annotations.Nullable;

/// Owns the session's solver work on the EDT. A start owns the worker slot before it has an id. A
/// cancel acknowledgement releases the slot while the run waits for its report. A new solve,
/// connection change or close can retire that run before the report arrives.
final class SolverJob {
  sealed interface Update {
    record Status(String text) implements Update {}

    record Failure(String text, Throwable cause, @Nullable String action) implements Update {}

    record Started(JobClient.BoundStart start, JobClient.Solver solver) implements Update {}

    record ConnectionLost(long generation) implements Update {}
  }

  private enum Cancellation {
    NONE,
    REQUESTED,
    IN_FLIGHT,
    REFUSED,
    ACKNOWLEDGED;

    boolean inProgress() {
      return this == REQUESTED || this == IN_FLIGHT;
    }
  }

  private static final class Run {
    final long generation;
    final long connectionLifetime;
    final JobClient client;
    @Nullable String id;
    Cancellation cancellation = Cancellation.NONE;
    boolean unreadableResult;
    boolean resultReadFailed;

    Run(long generation, long connectionLifetime, JobClient client) {
      this.generation = generation;
      this.connectionLifetime = connectionLifetime;
      this.client = client;
    }

    boolean holdsWorker() {
      return cancellation != Cancellation.ACKNOWLEDGED;
    }
  }

  private record Completed(long generation, JobClient.Result result) {}

  private static final String CANCEL_ACTION = "tools.cancel-job";
  private static final String CANCELLING = "Cancelling job…";

  private final ServeChannel channel;
  private final Consumer<Update> publish;
  private @Nullable Run current;
  private @Nullable Completed completed;
  // A host disconnect also invalidates late ids on channels that cannot report a new generation.
  private long connectionLifetime;

  SolverJob(ServeChannel channel, Consumer<Update> publish) {
    this.channel = channel;
    this.publish = publish;
  }

  @Nullable String jobId() {
    var run = current;
    return run != null && run.holdsWorker() ? run.id : null;
  }

  boolean pending() {
    return current != null && current.holdsWorker();
  }

  JobClient.@Nullable Result result() {
    return completed == null ? null : completed.result();
  }

  @Nullable String cancelUnavailableReason() {
    var run = current;
    if (run == null || !run.holdsWorker()) return "No tool job is running.";
    return run.cancellation.inProgress() ? "Wait for the tool job to stop." : null;
  }

  void start(JobClient.Solver solver, Target target) {
    long generation = channel.generation();
    var pinned =
        ServeChannel.pinned(channel, generation, () -> onEdt(() -> connectionLost(generation)));
    var run = new Run(generation, connectionLifetime, new JobClient(pinned));
    current = run;
    completed = null;
    status("Starting job…");
    if (!owns(run)) return;
    run.client
        .startForReview(solver.component(), solver.name(), target)
        .whenCompleteAsync(
            (start, failure) -> startFinished(run, solver, start, failure), SolverJob::onEdt);
  }

  private void startFinished(
      Run run,
      JobClient.Solver solver,
      JobClient.@Nullable BoundStart start,
      @Nullable Throwable failure) {
    if (!owns(run)) {
      if (start != null
          && run.connectionLifetime == connectionLifetime
          && run.generation == channel.generation()) run.client.cancel(start.started().job());
      return;
    }
    if (failure != null) {
      current = null;
      publish.accept(new Update.Failure("The job couldn’t start.", failure, null));
      return;
    }

    // The binding listener can already cancel or retire this id. Publish the identity first and
    // let the listener's transitions stand when it returns.
    // A start that did not fail has a value.
    var started = Objects.requireNonNull(start);
    var id = started.started().job();
    run.id = id;
    publish.accept(new Update.Started(started, solver));
    if (!owns(run)) return;
    if (run.cancellation == Cancellation.NONE) {
      status("Job running.");
    } else if (run.cancellation == Cancellation.REQUESTED) {
      status(CANCELLING);
      sendRequestedCancel(run);
    }
    if (owns(run)) {
      run.client
          .result(id)
          .whenCompleteAsync((result, failed) -> resultRead(run, result, failed), SolverJob::onEdt);
    }
  }

  void cancel() {
    // Cancel is offered only while a run holds the worker.
    var run = Objects.requireNonNull(current);
    run.cancellation = Cancellation.REQUESTED;
    status(CANCELLING);
    sendRequestedCancel(run);
  }

  private void sendRequestedCancel(Run run) {
    if (!owns(run) || run.id == null || run.cancellation != Cancellation.REQUESTED) return;
    run.cancellation = Cancellation.IN_FLIGHT;
    run.client
        .cancel(run.id)
        .whenCompleteAsync((nothing, failure) -> cancelFinished(run, failure), SolverJob::onEdt);
  }

  private void cancelFinished(Run run, @Nullable Throwable failure) {
    if (!owns(run)) return;
    if (run.unreadableResult) {
      finishUnreadableResult();
      return;
    }
    if (failure != null) {
      run.cancellation = Cancellation.REFUSED;
      publish.accept(new Update.Failure("Studio couldn’t cancel the job.", failure, CANCEL_ACTION));
      return;
    }
    run.cancellation = Cancellation.ACKNOWLEDGED;
    if (run.resultReadFailed) current = null;
    status("Job cancelled.");
  }

  private void resultRead(Run run, JobClient.@Nullable Result result, @Nullable Throwable failure) {
    if (!owns(run)) return;
    if (failure != null && JobClient.UnreadableResult.matches(failure)) {
      if (run.cancellation == Cancellation.IN_FLIGHT) run.unreadableResult = true;
      else finishUnreadableResult();
      return;
    }
    if (failure == null && !Objects.requireNonNull(result).job().equals(run.id))
      failure = new IllegalArgumentException("The engine returned a result for a different job.");
    if (failure != null) {
      run.resultReadFailed = true;
      if (!run.holdsWorker()) current = null;
      publish.accept(
          new Update.Failure(
              "Studio couldn’t read the result. The job may still be running.",
              failure,
              CANCEL_ACTION));
      return;
    }
    var answered = Objects.requireNonNull(result);
    completed = new Completed(run.generation, answered);
    current = null;
    status(resultMessage(answered));
  }

  private void finishUnreadableResult() {
    current = null;
    status(JobClient.UnreadableResult.MESSAGE);
  }

  void progress(JobClient.Progress progress, long generation) {
    var run = current;
    if (run == null || run.generation != generation || !progress.job().equals(jobId())) return;
    if (run.cancellation.inProgress()) return;
    status(
        "Job progress: "
            + progress.done()
            + (progress.total().isPresent() ? " / " + progress.total().getAsLong() : "")
            + ".");
  }

  /// Before a start returns its id there is no way to match the worker's stop list.
  boolean workerStopped(long generation, List<?> ids) {
    var run = current;
    if (run == null || !run.holdsWorker() || run.generation != generation) return false;
    if (run.id != null && !ids.contains(run.id)) return false;
    current = null;
    return true;
  }

  boolean tracksRunOn(long generation) {
    return current != null && current.generation == generation;
  }

  boolean hasStateFromAnotherConnection(long generation) {
    return (current != null && current.generation != generation)
        || (completed != null && completed.generation() != generation);
  }

  void disconnect() {
    connectionLifetime++;
    current = null;
    completed = null;
  }

  void close() {
    var run = current;
    current = null;
    if (run != null && run.holdsWorker() && run.id != null) run.client.cancel(run.id);
  }

  private boolean owns(Run run) {
    if (current != run) return false;
    // A reply can pass the transport's pin before its continuation reaches the EDT.
    if (run.generation == channel.generation()) return true;
    connectionLost(run.generation);
    return false;
  }

  private void connectionLost(long generation) {
    publish.accept(new Update.ConnectionLost(generation));
  }

  private void status(String text) {
    publish.accept(new Update.Status(text));
  }

  private static String resultMessage(JobClient.Result result) {
    String summary = result.report().summary();
    String outcome =
        switch (result.outcome()) {
          case DONE -> "Job done.";
          case STOPPED -> "Job stopped.";
          case FAILED -> "Job failed.";
          case CANCELLED -> "Job cancelled.";
        };
    String refused =
        result.refused().map(reason -> " Edit unavailable: " + reason + ".").orElse("");
    return outcome + (summary.isEmpty() ? "" : " " + summary) + refused;
  }

  private static void onEdt(Runnable task) {
    if (SwingUtilities.isEventDispatchThread()) task.run();
    else SwingUtilities.invokeLater(task);
  }
}
