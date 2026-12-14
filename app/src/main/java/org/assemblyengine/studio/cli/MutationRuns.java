package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/** Retains bounded local process observations independently of any workspace view. */
public final class MutationRuns {
  public interface Command {
    ProcessRunner.Result run(Invocation invocation);

    default ProcessRunner.Result run(
        Invocation invocation, java.util.function.Consumer<byte[]> output) {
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

    /// Completes once the review has been checked again and the command is about to start. A run
    /// refused before that, or cancelled before it could start, never completes it normally, so
    /// what depends on a run having been let through, such as remembering its server, does not
    /// happen for one that was not.
    public java.util.concurrent.CompletionStage<Void> validated() {
      return validated.minimalCompletionStage();
    }

    public java.util.concurrent.CompletionStage<Observation> completion() {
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
      ProcessRunner.Result process = null;
      MutationReview.Failure failure = null;
      boolean unexpected = false;
      java.util.concurrent.ScheduledExecutorService timer = null;
      boolean pending = true;
      boolean launched = false;
      try {
        timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
        Path canonical = ownership.resolve(review.site());
        canonicalSite = canonical;
        lease = ownership.acquire(canonical);
        ownership.end();
        pending = false;
        if (lease == null) {
          failure = MutationReview.Failure.UNAVAILABLE;
          return;
        }
        if (!canonical.equals(ownership.resolve(review.site()))) {
          failure = MutationReview.Failure.CHANGED;
          return;
        }
        review.revalidate();
        if (!canonical.equals(ownership.resolve(review.site()))) {
          failure = MutationReview.Failure.CHANGED;
          return;
        }
        command = Objects.requireNonNull(commands.get());
        synchronized (this) {
          // Cancellation accepted before this boundary must not launch a world command.
          if (cancellation.get()) return;
        }
        // After the boundary: a run stopped before it started reached no server, so nothing
        // that waits on this, such as remembering the server, happens for it.
        validated.complete(null);
        deliverCancellation();
        var alarm =
            timer.schedule(
                () -> {
                  requestCancellation(true);
                },
                timeout.toMillis(),
                TimeUnit.MILLISECONDS);
        try {
          launched = true;
          process =
              stages == null
                  ? command.run(review.invocation())
                  : command.run(review.invocation(), stages);
        } finally {
          alarm.cancel(false);
        }
      } catch (java.io.IOException | SecurityException e) {
        if (launched) unexpected = true;
        else failure = MutationReview.Failure.UNAVAILABLE;
      } catch (MutationReview.ReviewException e) {
        failure = e.reason();
      } catch (Throwable e) {
        // An executor failure cannot establish termination; retain site ownership.
        unexpected = launched;
        if (!launched) failure = MutationReview.Failure.UNAVAILABLE;
      } finally {
        if (pending) ownership.end();
        validated.cancel(false);
        if (timer != null) timer.shutdownNow();
        synchronized (this) {
          command = null;
          collectingEvidence = true;
        }
        try {
          var processObservation =
              new Observation(process, failure, cancellation.get(), deadline.get(), unexpected);
          var outcome =
              MutationOutcome.interpret(
                  processObservation, review.mode(), review.artifact(), review.server().name());
          evidence =
              lease == null
                      || unexpected
                      || (process != null && process.lifecycle().releaseBlocked())
                  ? MutationEvidence.unavailable()
                  : Objects.requireNonNull(inspections.apply(review, outcome));
        } catch (RuntimeException e) {
          evidence = MutationEvidence.unavailable();
        }
        Observation observation;
        synchronized (this) {
          collectingEvidence = false;
          observation =
              new Observation(process, failure, cancellation.get(), deadline.get(), unexpected);
          finalObservation = observation;
        }
        if (lease != null && !ownershipUnresolved()) lease.release();
        synchronized (MutationRuns.this) {
          if (!ownershipUnresolved()) active.remove(review.site(), this);
          trimHistory();
        }
        // Listeners may submit another run or touch Swing. Never invoke them under the owner lock.
        completion.complete(observation);
        for (var listener : completionListeners) {
          try {
            listener.run();
          } catch (RuntimeException ignored) {
            // A view observer cannot change a completed command's outcome or ownership.
          }
        }
      }
    }
  }

  private static final int HISTORY_LIMIT = 100;
  private final java.util.Map<Path, Run> active = new ConcurrentHashMap<>();
  private final List<Run> history = new ArrayList<>();
  private final java.util.concurrent.CopyOnWriteArrayList<Runnable> completionListeners =
      new java.util.concurrent.CopyOnWriteArrayList<>();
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

            public ProcessRunner.Result run(
                Invocation invocation, java.util.function.Consumer<byte[]> output) {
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

  private void trimHistory() {
    while (history.size() > HISTORY_LIMIT) {
      var finished =
          history.stream().filter(run -> !run.running() && !run.ownershipUnresolved()).findFirst();
      if (finished.isEmpty()) return;
      history.remove(finished.get());
    }
  }
}
