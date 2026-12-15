package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Retains bounded local process observations independently of any workspace view. */
public final class MutationRuns {
  public interface Command {
    ProcessRunner.Result run(Invocation invocation);

    default ProcessRunner.Result run(Invocation invocation, Consumer<byte[]> output) {
      return run(invocation);
    }

    void cancel();
  }

  /** A process observation is not independent confirmation of a world or receipt outcome. */
  public record Observation(
      ProcessRunner.Result process,
      MutationReview.Failure reviewFailure,
      boolean cancellationRequested,
      boolean deadlineReached,
      boolean unexpectedFailure) {}

  private record Execution(
      ProcessRunner.Result process,
      MutationReview.Failure reviewFailure,
      boolean unexpectedFailure) {
    private static Execution refused(MutationReview.Failure reason) {
      return new Execution(null, reason, false);
    }
  }

  public final class Run {
    private final MutationReview review;
    private final CompletableFuture<Observation> completion = new CompletableFuture<>();
    private final CompletableFuture<Void> validated = new CompletableFuture<>();
    private final AtomicBoolean cancellation = new AtomicBoolean();
    private final AtomicBoolean deadline = new AtomicBoolean();
    private volatile Command command;
    private final AtomicBoolean cancellationDelivered = new AtomicBoolean();
    private volatile Observation finalObservation;
    private volatile MutationEvidence.Result evidence;
    private volatile boolean collectingEvidence;
    private SiteCommandOwnership.Lease lease;
    private volatile Path canonicalSite;
    private final StageProgress stages;

    public int lastReportedStage() {
      return stages == null ? 0 : stages.finished();
    }

    private Run(MutationReview review) {
      this.review = review;
      var count = review.planMetadata().map(plan -> plan.stageUnits().size()).orElse(0);
      stages =
          count > 0 ? new StageProgress(review.artifact(), review.server().name(), count) : null;
    }

    public MutationReview review() {
      return review;
    }

    public boolean running() {
      return finalObservation == null;
    }

    public boolean ownershipUnresolved() {
      var observation = finalObservation;
      return observation != null
          && (observation.unexpectedFailure()
              || (observation.process() != null
                  && observation.process().lifecycle().releaseBlocked()));
    }

    public boolean collectingEvidence() {
      return collectingEvidence && running();
    }

    public Optional<MutationEvidence.Result> evidence() {
      return Optional.ofNullable(evidence);
    }

    public boolean cancellationRequested() {
      return cancellation.get();
    }

    public boolean deadlineReached() {
      return deadline.get();
    }

    public Optional<Observation> observation() {
      return Optional.ofNullable(finalObservation);
    }

    /// A launched command can leave pending or partial receipts even when its outcome is unknown.
    public boolean savedFilesMayHaveChanged() {
      var observation = finalObservation;
      if (observation == null) return false;
      return observation.unexpectedFailure()
          || (observation.process() != null
              && observation.process().lifecycle().launch() == ProcessRunner.Launch.LAUNCHED)
          || (evidence != null
              && (!evidence.newReceipts().isEmpty() || !evidence.changedReceipts().isEmpty()));
    }

    /// Completes once the review has been checked again and the command is about to start. A run
    /// refused before that, or cancelled before it could start, never completes it normally, so
    /// what depends on a run having been let through, such as remembering its server, does not
    /// happen for one that was not.
    public CompletionStage<Void> validated() {
      return validated.minimalCompletionStage();
    }

    public CompletionStage<Observation> completion() {
      return completion.minimalCompletionStage();
    }

    /** Requests local cancellation without interrupting observation of the eventual result. */
    public void cancel() {
      requestCancellation(false);
    }

    private void requestCancellation(boolean timedOut) {
      synchronized (this) {
        if (!running()) return;
        if (timedOut) deadline.set(true);
        cancellation.set(true);
      }
      deliverCancellation();
    }

    private void deliverCancellation() {
      Command current = command;
      if (cancellation.get()
          && current != null
          && cancellationDelivered.compareAndSet(false, true)) {
        Thread.startVirtualThread(current::cancel);
      }
    }

    private void execute() {
      Execution execution = new Execution(null, null, false);
      ScheduledExecutorService timer = null;
      boolean pending = true;
      try {
        timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
        Path canonical = ownership.resolve(review.site());
        canonicalSite = canonical;
        lease = ownership.acquire(canonical);
        ownership.end();
        pending = false;
        execution = executeReviewed(canonical, timer);
      } catch (MutationReview.ReviewException e) {
        execution = Execution.refused(e.reason());
      } catch (Throwable e) {
        execution = Execution.refused(MutationReview.Failure.UNAVAILABLE);
      } finally {
        if (pending) ownership.end();
        validated.cancel(false);
        if (timer != null) timer.shutdownNow();
        finish(execution);
      }
    }

    private Execution executeReviewed(Path canonical, ScheduledExecutorService timer)
        throws IOException, MutationReview.ReviewException {
      if (lease == null) return Execution.refused(MutationReview.Failure.UNAVAILABLE);
      // The reviewed path must still name the leased site on both sides of the disk checks.
      if (!canonical.equals(ownership.resolve(review.site())))
        return Execution.refused(MutationReview.Failure.CHANGED);
      review.revalidate();
      if (!canonical.equals(ownership.resolve(review.site())))
        return Execution.refused(MutationReview.Failure.CHANGED);

      command = Objects.requireNonNull(commands.get());
      synchronized (this) {
        // Cancellation accepted before this boundary must not launch a world command.
        if (cancellation.get()) return new Execution(null, null, false);
      }
      validated.complete(null);
      deliverCancellation();
      return runCommand(timer);
    }

    private Execution runCommand(ScheduledExecutorService timer) {
      var alarm =
          timer.schedule(
              () -> requestCancellation(true), timeout.toMillis(), TimeUnit.MILLISECONDS);
      ProcessRunner.Result process = null;
      try {
        try {
          process =
              stages == null
                  ? command.run(review.invocation())
                  : command.run(review.invocation(), stages);
        } finally {
          alarm.cancel(false);
        }
        return new Execution(process, null, false);
      } catch (Throwable e) {
        if (e instanceof MutationReview.ReviewException refusal)
          return new Execution(process, refusal.reason(), false);
        // Once the command is entered, an executor failure cannot establish termination.
        return new Execution(process, null, true);
      }
    }

    private Observation observe(Execution execution) {
      return new Observation(
          execution.process(),
          execution.reviewFailure(),
          cancellation.get(),
          deadline.get(),
          execution.unexpectedFailure());
    }

    private MutationEvidence.Result inspectEvidence(Observation observation) {
      try {
        var outcome =
            MutationOutcome.interpret(
                observation, review.mode(), review.artifact(), review.server().name());
        var process = observation.process();
        if (lease == null
            || observation.unexpectedFailure()
            || (process != null && process.lifecycle().releaseBlocked()))
          return MutationEvidence.unavailable();
        return Objects.requireNonNull(inspections.apply(review, outcome));
      } catch (RuntimeException e) {
        return MutationEvidence.unavailable();
      }
    }

    private void finish(Execution execution) {
      synchronized (this) {
        command = null;
        collectingEvidence = true;
      }
      // Hold the lease through disk inspection. Cancellation may still be recorded here.
      evidence = inspectEvidence(observe(execution));
      Observation observation;
      synchronized (this) {
        collectingEvidence = false;
        observation = observe(execution);
        finalObservation = observation;
      }
      if (lease != null && !ownershipUnresolved()) lease.release();
      synchronized (MutationRuns.this) {
        if (!ownershipUnresolved()) active.remove(review.site(), this);
        trimHistory();
      }
      // Listeners may submit another run or touch Swing. Never invoke them under the owner lock.
      completion.complete(observation);
      notifyCompletion(this);
    }
  }

  private static final int HISTORY_LIMIT = 100;
  private final Map<Path, Run> active = new ConcurrentHashMap<>();
  private final List<Run> history = new ArrayList<>();
  private final CopyOnWriteArrayList<Runnable> completionListeners = new CopyOnWriteArrayList<>();
  private final SiteListeners<Consumer<Run>> siteListeners = new SiteListeners<>();
  private final SiteCommandOwnership ownership;
  private final Supplier<Command> commands;
  private final Duration timeout;
  private final BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result>
      inspections;

  public MutationRuns() {
    this(new SiteCommandOwnership());
  }

  public MutationRuns(SiteCommandOwnership ownership) {
    this(
        ownership,
        () -> {
          var runner = new ProcessRunner(1024 * 1024);
          return new Command() {
            public ProcessRunner.Result run(Invocation invocation) {
              return runner.run(invocation);
            }

            public ProcessRunner.Result run(Invocation invocation, Consumer<byte[]> output) {
              return runner.run(invocation, output);
            }

            public void cancel() {
              runner.cancel();
            }
          };
        },
        Duration.ofMinutes(2),
        MutationEvidence::inspect);
  }

  MutationRuns(Supplier<Command> commands, Duration timeout) {
    this(new SiteCommandOwnership(), commands, timeout, MutationEvidence::inspect);
  }

  MutationRuns(
      Supplier<Command> commands,
      Duration timeout,
      BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result> inspections) {
    this(new SiteCommandOwnership(), commands, timeout, inspections);
  }

  MutationRuns(
      SiteCommandOwnership ownership,
      Supplier<Command> commands,
      Duration timeout,
      BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result> inspections) {
    this.ownership = Objects.requireNonNull(ownership);
    this.inspections = Objects.requireNonNull(inspections);
    this.commands = Objects.requireNonNull(commands);
    if (timeout == null || timeout.isNegative() || timeout.isZero() || timeout.toMillis() < 1)
      throw new IllegalArgumentException("timeout must be positive");
    this.timeout = timeout;
  }

  /** Called only after deliberate final confirmation; validation and launch run off the EDT. */
  public synchronized Run submit(MutationReview review) {
    Objects.requireNonNull(review);
    if (active.containsKey(review.site()))
      throw new IllegalStateException(
          "An Apply or Roll back command may still be running for this site. Check and stop it and its child processes before trying again.");
    ownership.begin();
    var run = new Run(review);
    active.put(review.site(), run);
    history.add(run);
    trimHistory();
    try {
      Thread.ofVirtual().name("studio-mutation").start(run::execute);
    } catch (RuntimeException | Error e) {
      active.remove(review.site(), run);
      history.remove(run);
      ownership.end();
      throw e;
    }
    return run;
  }

  public synchronized List<Run> history(Path site) {
    return history.stream().filter(run -> run.review.site().equals(site)).toList();
  }

  /** Caller resolves the site off the EDT before querying retained canonical observations. */
  public synchronized List<Run> historyForCanonical(Path canonicalSite) {
    return history.stream().filter(run -> canonicalSite.equals(run.canonicalSite)).toList();
  }

  public boolean active() {
    return !active.isEmpty();
  }

  public boolean active(Path site) {
    return active.containsKey(site) || ownership.blocked(site);
  }

  public SiteCommandOwnership ownership() {
    return ownership;
  }

  public Runnable onCompletion(Runnable listener) {
    completionListeners.add(Objects.requireNonNull(listener));
    return () -> completionListeners.remove(listener);
  }

  /** Observes completed commands for a workspace's already resolved site. */
  public Runnable onCompletion(Path canonicalSite, Consumer<Run> listener) {
    return siteListeners.add(canonicalSite, listener);
  }

  private void notifyCompletion(Run run) {
    var site = run.canonicalSite == null ? run.review.site() : run.canonicalSite;
    siteListeners.publish(site, listener -> listener.accept(run));
    for (var callback : completionListeners) {
      try {
        callback.run();
      } catch (RuntimeException ignored) {
        // Keep legacy observers independent of the workspace and of one another.
      }
    }
  }

  private void trimHistory() {
    while (history.size() > HISTORY_LIMIT) {
      var finished =
          history.stream().filter(run -> !run.running() && !run.ownershipUnresolved()).findFirst();
      if (finished.isEmpty()) return;
      history.remove(finished.get());
    }
  }
}
