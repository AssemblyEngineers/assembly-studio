package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.RecordLimits;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Retains bounded local process observations independently of any workspace view. */
public final class MutationRuns {
  private static final Logger LOG = LoggerFactory.getLogger(MutationRuns.class);

  public interface Command {
    ProcessRunner.Result run(Invocation invocation);

    default ProcessRunner.Result run(Invocation invocation, Consumer<byte[]> output) {
      return run(invocation);
    }

    default ProcessRunner.Result runReviewed(
        MutationReview review, @Nullable Consumer<byte[]> output) {
      return output == null ? run(review.invocation()) : run(review.invocation(), output);
    }

    void cancel();
  }

  /// The follow-up read choice recorded when the command was submitted.
  public enum ReadChoice {
    /// The submitter supplied no choice.
    UNRECORDED,
    /// The review offered no reads.
    NONE,
    AFTER_COMMAND,
    LATER
  }

  /** A process observation is not independent confirmation of a world or receipt outcome. */
  public record Observation(
      ProcessRunner.@Nullable Result process,
      MutationReview.@Nullable Failure reviewFailure,
      boolean cancellationRequested,
      boolean deadlineReached,
      boolean unexpectedFailure) {
    /// Whether the run ended before its command was handed to the executor, so that nothing can
    /// have reached a server. Every later ending has a process result or an unexpected failure.
    public boolean commandNeverEntered() {
      return process == null && !unexpectedFailure;
    }
  }

  private record Execution(
      ProcessRunner.@Nullable Result process,
      MutationReview.@Nullable Failure reviewFailure,
      boolean unexpectedFailure) {
    private static Execution refused(MutationReview.Failure reason) {
      return new Execution(null, reason, false);
    }
  }

  public final class Run {
    private final MutationReview review;
    private final ReadChoice readChoice;
    private final CompletableFuture<Observation> completion = new CompletableFuture<>();
    private final CompletableFuture<Void> validated = new CompletableFuture<>();
    private final AtomicBoolean cancellation = new AtomicBoolean();
    private final AtomicBoolean deadline = new AtomicBoolean();
    private volatile @Nullable Command command;
    private final AtomicBoolean cancellationDelivered = new AtomicBoolean();
    private volatile @Nullable Observation finalObservation;
    private long settlementOrder;
    private volatile MutationEvidence.@Nullable Result evidence;
    private volatile MutationOutcome.@Nullable Result outcome;
    private volatile boolean outputCut;
    private volatile boolean reportRead = true;
    private volatile boolean outputTooLarge;
    private volatile boolean collectingEvidence;
    private volatile boolean ownershipRetired;
    private volatile SiteCommandOwnership.@Nullable Lease lease;
    private volatile @Nullable Path canonicalSite;
    private volatile @Nullable UUID recoveryId;
    private final @Nullable StageProgress stages;

    public int lastReportedStage() {
      return stages == null ? 0 : stages.finished();
    }

    private Run(MutationReview review, ReadChoice readChoice) {
      this.review = review;
      this.readChoice = readChoice;
      var count = review.planMetadata().map(plan -> plan.stageUnits().size()).orElse(0);
      stages =
          count > 0
              ? new StageProgress(
                  review.artifact(), review.server().name(), count, review.recordFolder())
              : null;
    }

    public MutationReview review() {
      return review;
    }

    public ReadChoice readChoice() {
      return readChoice;
    }

    public boolean running() {
      return finalObservation == null;
    }

    public boolean ownershipUnresolved() {
      return !ownershipRetired && terminationWasUnconfirmed();
    }

    /// The saved result continues to lack termination evidence even if the lease later retires.
    public boolean terminationWasUnconfirmed() {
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

    /// How the command's report reads. It was read once, off the event thread, before the run
    /// settled, and holds counts and a few cells, so it can be asked for anywhere.
    public MutationOutcome.Result outcome() {
      if (finalObservation == null) throw new IllegalStateException("The run has not settled.");
      // The report is read, or marked unread, before the observation is published.
      return Objects.requireNonNull(outcome);
    }

    /// Whether the command printed more than [#observation] still holds.
    public boolean outputCut() {
      return outputCut;
    }

    /// Whether the report was interpreted, whatever then became of the run.
    public boolean reportRead() {
      return reportRead;
    }

    /// Whether Studio ran out of memory for the command's output, before or while reading it.
    public boolean outputTooLarge() {
      return outputTooLarge;
    }

    /// Ordered before the lease is released. The recipient can use this after completion even when
    /// dispatch delivers results in a different order.
    public long settlementOrder() {
      if (finalObservation == null) throw new IllegalStateException("The run has not settled.");
      return settlementOrder;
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
        execution = refused(e.reason());
      } catch (Throwable e) {
        // The refusal shown to the user does not say what failed.
        LOG.error("A world command could not be started", TraceOnly.of(e));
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
      if (lease == null) return refused(MutationReview.Failure.UNAVAILABLE);
      // The reviewed path must still name the leased site on both sides of the disk checks.
      if (!canonical.equals(ownership.resolve(review.site())))
        return refused(MutationReview.Failure.CHANGED);
      review.revalidate();
      if (!canonical.equals(ownership.resolve(review.site())))
        return refused(MutationReview.Failure.CHANGED);

      command = Objects.requireNonNull(commands.get());
      synchronized (this) {
        // Cancellation accepted before this boundary must not launch a world command.
        if (cancellation.get()) return new Execution(null, null, false);
      }
      validated.complete(null);
      deliverCancellation();
      return runCommand(timer);
    }

    private Execution refused(MutationReview.Failure reason) {
      CommandLog.refused(review.invocation(), reason.name());
      return Execution.refused(reason);
    }

    private Execution runCommand(ScheduledExecutorService timer) {
      var alarm =
          timer.schedule(
              () -> requestCancellation(true), timeout.toMillis(), TimeUnit.MILLISECONDS);
      try {
        var entered = Objects.requireNonNull(command);
        var process = entered.runReviewed(review, stages);
        return new Execution(Objects.requireNonNull(process), null, false);
      } catch (Throwable e) {
        // Once the command is entered, no failure of the executor says whether a process began or
        // ended, whatever its type. Observation.commandNeverEntered relies on this.
        LOG.error("The command runner failed, so its outcome is unknown", TraceOnly.of(e));
        return new Execution(null, null, true);
      } finally {
        alarm.cancel(false);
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

    /// Reads the command's report, then the saved records against it. Whatever goes wrong, an Error
    /// for want of memory included, the run settles as uncertain rather than not at all.
    private void read(Observation observation) {
      outputTooLarge =
          observation.process() instanceof ProcessRunner.IoFailure failed
              && failed.cause().getCause() instanceof OutOfMemoryError;
      MutationOutcome.Result full = null;
      try {
        full = reading.apply(observation, review);
        evidence = inspectEvidence(observation, full);
        outcome = full.kept();
      } catch (Throwable e) {
        LOG.error("Could not read a world command result", TraceOnly.of(e));
        reportRead = full != null;
        if (!reportRead && e instanceof OutOfMemoryError) outputTooLarge = true;
        outcome = MutationOutcome.unread(observation);
        evidence = MutationEvidence.unavailable();
      }
    }

    private MutationEvidence.Result inspectEvidence(
        Observation observation, MutationOutcome.Result full) {
      try {
        var process = observation.process();
        if (lease == null
            || observation.unexpectedFailure()
            || (process != null && process.lifecycle().releaseBlocked()))
          return MutationEvidence.unavailable();
        return Objects.requireNonNull(inspections.apply(review, full));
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
      read(observe(execution));
      var kept = kept(execution);
      Observation observation;
      synchronized (this) {
        collectingEvidence = false;
        observation = observe(kept);
        settlementOrder = settlements.incrementAndGet();
        finalObservation = observation;
      }
      boolean retained = ownershipUnresolved();
      if (!retained) retireOwnership(observation);
      // Listeners may submit another run or touch Swing. Never invoke them under the owner lock.
      completion.complete(observation);
      if (retained
          && lease != null
          && !observation.unexpectedFailure()
          && observation.process() != null)
        observation
            .process()
            .lifecycle()
            .terminationConfirmation()
            .ifPresent(confirmation ->
                confirmation.thenRunAsync(
                    () -> retireLateOwnership(observation), Thread::startVirtualThread));
      notifyCompletion(this);
    }

    /// The execution with no more of the command's output than the history holds.
    private Execution kept(Execution execution) {
      try {
        outputCut = KeptOutput.cuts(execution.process());
        return new Execution(
            KeptOutput.of(execution.process()),
            execution.reviewFailure(),
            execution.unexpectedFailure());
      } catch (Throwable e) {
        // Keeping it all costs memory. Not settling would keep the site.
        LOG.error("Could not shorten the output of a world command", TraceOnly.of(e));
        outputCut = false;
        return execution;
      }
    }

    private void retireLateOwnership(Observation observation) {
      retireOwnership(observation);
      // This changes admission and what can be read from disk. The captured result stays settled.
      // Only a run that leased its site can have kept it.
      lateExitListeners.publish(
          Objects.requireNonNull(canonicalSite), listener -> listener.accept(this));
    }

    private void retireOwnership(Observation observation) {
      if (recovery != null && ownership.owns(lease, canonicalSite)) rememberRecovery(observation);
      // Close also checks the shared lease. Mark the run before releasing it so lease listeners
      // see that both blockers have cleared. Admission keeps the active entry until release.
      ownershipRetired = true;
      if (lease != null) lease.release();
      synchronized (MutationRuns.this) {
        active.remove(review.site(), this);
        trimHistory();
      }
    }

    private void rememberRecovery(Observation observation) {
      var process = observation.process();
      if (process == null || process.lifecycle().launch() != ProcessRunner.Launch.LAUNCHED) return;
      var journal = Objects.requireNonNull(recovery);
      try {
        var settled = Objects.requireNonNull(outcome);
        if (!MutationRecovery.uncertain(settled, Objects.requireNonNull(evidence))) return;
        var record = MutationRecovery.from(Objects.requireNonNull(canonicalSite), review, settled);
        recoveryId = record.invocationId();
        // Close and Quit can take their disk barriers as soon as the lease is released.
        journal.remember(record);
      } catch (Throwable failure) {
        // The lease is released after this, whatever happened here.
        journal.reportSaveFailure();
      }
    }

    private boolean blocksAdmission() {
      return !ownershipRetired || ownership.owns(lease, canonicalSite);
    }
  }

  private static final int HISTORY_LIMIT = 100;
  private final Map<Path, Run> active = new ConcurrentHashMap<>();
  private final Set<Run> awaitingHandoff = new HashSet<>();
  private final AtomicLong settlements = new AtomicLong();
  private final List<Run> history = new ArrayList<>();
  private final CopyOnWriteArrayList<Runnable> completionListeners = new CopyOnWriteArrayList<>();
  private final SiteListeners<Consumer<Run>> siteListeners = new SiteListeners<>();
  private final SiteListeners<Consumer<Run>> lateExitListeners = new SiteListeners<>();
  private final SiteCommandOwnership ownership;
  private final Supplier<Command> commands;
  private final Duration timeout;
  private final @Nullable MutationRecoveryStore recovery;
  private final BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result>
      inspections;
  // Tests replace it, to make the reading of a report fail.
  BiFunction<Observation, MutationReview, MutationOutcome.Result> reading =
      (observation, review) ->
          MutationOutcome.interpret(
              observation,
              review.mode(),
              review.artifact(),
              review.server().name(),
              review.recordFolder());

  public MutationRuns() {
    this(new SiteCommandOwnership());
  }

  public MutationRuns(SiteCommandOwnership ownership) {
    this(ownership, null);
  }

  /// Adds local recovery in the preferences folder. Opening the owner does no journal I/O.
  public MutationRuns(SiteCommandOwnership ownership, @Nullable Path preferencesDirectory) {
    this(
        ownership,
        () -> {
          // A rollback lists each cell it left, and past the limit Studio stops the command.
          var runner = new ProcessRunner(RecordLimits.DEFAULT.outputBytes());
          return new Command() {
            public ProcessRunner.Result runReviewed(
                MutationReview review, @Nullable Consumer<byte[]> output) {
              var world = review.world();
              if (world == null) return Command.super.runReviewed(review, output);
              return runner.scoped(review.invocation(), world, output);
            }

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
        MutationEvidence::inspect,
        preferencesDirectory);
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
    this(ownership, commands, timeout, inspections, null);
  }

  MutationRuns(
      SiteCommandOwnership ownership,
      Supplier<Command> commands,
      Duration timeout,
      BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result> inspections,
      @Nullable Path preferencesDirectory) {
    this.ownership = Objects.requireNonNull(ownership);
    this.inspections = Objects.requireNonNull(inspections);
    this.commands = Objects.requireNonNull(commands);
    if (timeout == null || timeout.isNegative() || timeout.isZero() || timeout.toMillis() < 1)
      throw new IllegalArgumentException("timeout must be positive");
    this.timeout = timeout;
    recovery =
        preferencesDirectory == null ? null : new MutationRecoveryStore(preferencesDirectory);
  }

  /** Called only after deliberate final confirmation; validation and launch run off the EDT. */
  public Run submit(MutationReview review) {
    return submit(review, ReadChoice.UNRECORDED, false);
  }

  /// Keeps close admission blocked until the recipient has handled the result. Process ownership
  /// still ends at settlement. Scheduling and delivery happen outside the owner's lock.
  public Run submit(MutationReview review, Executor dispatch, Consumer<Run> receive) {
    return submit(review, ReadChoice.UNRECORDED, dispatch, receive);
  }

  /// Called after final confirmation. Records the choice before launch and keeps close admission
  /// blocked through result delivery, just like [#submit(MutationReview, Executor, Consumer)].
  public Run submit(
      MutationReview review, ReadChoice readChoice, Executor dispatch, Consumer<Run> receive) {
    Objects.requireNonNull(readChoice);
    Objects.requireNonNull(dispatch);
    Objects.requireNonNull(receive);
    var run = submit(review, readChoice, true);
    run.completion
        .thenRunAsync(() -> receive.accept(run), dispatch)
        .whenComplete((ignored, failure) -> finishHandoff(run, failure));
    return run;
  }

  private synchronized Run submit(MutationReview review, ReadChoice readChoice, boolean handoff) {
    Objects.requireNonNull(review);
    var previous = active.get(review.site());
    if (previous != null && previous.blocksAdmission())
      throw new IllegalStateException(
          "An Apply or Roll back command may still be running for this site. Check and stop it and its child processes before trying again.");
    ownership.begin();
    var run = new Run(review, readChoice);
    active.put(review.site(), run);
    if (handoff) awaitingHandoff.add(run);
    history.add(run);
    trimHistory();
    try {
      Thread.ofVirtual().name("studio-mutation").start(run::execute);
    } catch (RuntimeException | Error e) {
      active.remove(review.site(), run);
      awaitingHandoff.remove(run);
      history.remove(run);
      ownership.end();
      throw e;
    }
    return run;
  }

  /// The workspace may close once all results promised to this site have been received.
  public synchronized boolean awaitingHandoff(Path site) {
    return awaitingHandoff.stream()
        .anyMatch(run -> site.equals(run.review.site()) || site.equals(run.canonicalSite));
  }

  private void finishHandoff(Run run, @Nullable Throwable failure) {
    synchronized (this) {
      awaitingHandoff.remove(run);
    }
    if (failure != null) LOG.error("Could not deliver world command result", TraceOnly.of(failure));
  }

  public synchronized List<Run> history(Path site) {
    return history.stream().filter(run -> run.review.site().equals(site)).toList();
  }

  /** Caller resolves the site off the EDT before querying retained canonical observations. */
  public synchronized List<Run> historyForCanonical(Path canonicalSite) {
    return history.stream().filter(run -> canonicalSite.equals(run.canonicalSite)).toList();
  }

  /// Reads saved observations without bringing them into this session's command history.
  public CompletableFuture<List<MutationRecovery>> readRecovery(Path canonicalSite) {
    if (recovery == null) return CompletableFuture.completedFuture(List.of());
    return recovery
        .readForSite(canonicalSite)
        .thenApply(records -> {
          var current = new HashSet<@Nullable UUID>();
          for (var run : historyForCanonical(canonicalSite)) current.add(run.recoveryId);
          return records.stream()
              .filter(record -> !current.contains(record.invocationId()))
              .toList();
        });
  }

  public boolean recoverySaveFailed() {
    return recovery != null && recovery.saveFailed();
  }

  public static int recoveryLimit() {
    return MutationRecoveryStore.MAX_RECORDS;
  }

  public static CompletableFuture<Void> flushRecoveryWrites() {
    return MutationRecoveryStore.flushWrites();
  }

  public boolean active() {
    return active.values().stream().anyMatch(Run::blocksAdmission);
  }

  public boolean active(Path site) {
    var run = active.get(site);
    return (run != null && run.blocksAdmission()) || ownership.blocked(site);
  }

  /// The mutation holding this site's command lease, if any. A local command can hold the same kind
  /// of lease, and a preparing mutation may be waiting for it.
  public Optional<Run> leaseHolder(Path site) {
    return active.values().stream().filter(run -> ownership.owns(run.lease, site)).findFirst();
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

  /// Reports confirmed late exit on a worker thread once the run has released its site lease. The
  /// run still carries the observation and receipt evidence saved at result capture.
  public Runnable onLateExit(Path canonicalSite, Consumer<Run> listener) {
    return lateExitListeners.add(canonicalSite, listener);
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
