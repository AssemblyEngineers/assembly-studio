package org.assemblyengine.studio.workspace.worldchange;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget.Validation;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.jspecify.annotations.Nullable;

/// Advances the reviewed reads, then checks Apply receipts or compares a completed rollback against
/// the saved snapshot. Once both reads finish, retries use those same saved inputs.
public final class OperationFollowThrough {
  public enum Phase {
    /// The command finished and the builder chose to read the world later.
    DEFERRED,
    REFRESHING,
    READ_FAILED,
    VERIFYING,
    CHECK_FAILED,
    COMPARISON_FAILED,
    MATCH,
    DIFFERENCES,
    INCOMPLETE,
    /// The rollback follow-up has a result, which may be unavailable.
    ROLLED_BACK
  }

  /// What the review froze and the command reported.
  ///
  /// @param apply whether it was an Apply, as against a Roll back
  /// @param server the server's name, for the sentences
  /// @param reads the snapshot and block list reads the review showed, in order
  /// @param receipts the receipts the command reported, in stage order
  /// @param executable the engine that ran the command, which runs the checks
  /// @param site the site's folder
  /// @param plan the plan the command applied or rolled back, or null in a record that names none
  /// @param baseline the snapshot the command was reviewed against, or null when it had none
  /// @param target what the review fingerprinted, or null in a record without it
  /// @param reversals every recorded rollback pair, in execution order, or empty without a binding
  public record Operation(
      boolean apply,
      String server,
      List<Invocation> reads,
      List<String> receipts,
      Path executable,
      Path site,
      @Nullable String plan,
      @Nullable String baseline,
      // javac drops a qualified annotation from a compact constructor's parameter, and an
      // incremental compile then reads target as non-null. So ReadTarget is imported and written
      // plain.
      @Nullable ReadTarget target,
      List<Receipt> reversals) {
    Operation(
        boolean apply,
        String server,
        List<Invocation> reads,
        List<String> receipts,
        Path executable,
        Path site,
        @Nullable String plan,
        @Nullable String baseline,
        @Nullable ReadTarget target) {
      this(apply, server, reads, receipts, executable, site, plan, baseline, target, List.of());
    }

    Operation(
        boolean apply,
        String server,
        List<Invocation> reads,
        List<String> receipts,
        Path executable,
        Path site) {
      this(apply, server, reads, receipts, executable, site, null, null, null);
    }

    public Operation {
      reads = List.copyOf(reads);
      receipts = List.copyOf(new LinkedHashSet<>(receipts));
      reversals = List.copyOf(reversals);
      Objects.requireNonNull(server);
      Objects.requireNonNull(executable);
      Objects.requireNonNull(site);
      if (!reversals.isEmpty()
          && (apply || !receipts.equals(reversals.stream().map(Receipt::id).toList())))
        throw new IllegalArgumentException(
            "Rollback receipt pairs must match the full receipt order");
    }

    Path readConfiguration() {
      return FetchWorld.reviewedConfiguration(reads, executable, site, server);
    }

    boolean matchesReviewedTarget() {
      return validateReviewedTarget() == Validation.MATCH;
    }

    Validation validateReviewedTarget() {
      if (target == null) return Validation.INVALID;
      try {
        return target.validate(executable, site, readConfiguration());
      } catch (IllegalArgumentException invalid) {
        return Validation.INVALID;
      }
    }

    boolean matchesComparison(Query query) {
      return !apply
          && query.server().equals(server)
          && query.planId().equals(plan)
          && query.receipts().equals(reversals);
    }
  }

  /// Where an operation is, with what is still to be checked.
  ///
  /// @param snapshot the digest of the read made for this operation, or null before it
  /// @param unchecked the Apply receipts still to be checked against it
  /// @param text the sentence the status and the Run drawer give
  /// @param restoration the compared counts or explicit unavailability for a rollback
  /// @param differingCells how many cells the checks found different, or empty when no check said
  public record State(
      Operation operation,
      Phase phase,
      @Nullable String snapshot,
      List<String> unchecked,
      List<String> differences,
      String text,
      Optional<RollbackComparison> restoration,
      OptionalLong differingCells) {
    public State(
        Operation operation,
        Phase phase,
        @Nullable String snapshot,
        List<String> unchecked,
        List<String> differences,
        String text,
        Optional<RollbackComparison> restoration) {
      this(
          operation,
          phase,
          snapshot,
          unchecked,
          differences,
          text,
          restoration,
          OptionalLong.empty());
    }

    State(
        Operation operation,
        Phase phase,
        @Nullable String snapshot,
        List<String> unchecked,
        List<String> differences,
        String text) {
      this(operation, phase, snapshot, unchecked, differences, text, Optional.empty());
    }

    State(
        Operation operation,
        Phase phase,
        @Nullable String snapshot,
        List<String> unchecked,
        String text) {
      this(operation, phase, snapshot, unchecked, List.of(), text);
    }

    boolean waitingForRegistry() {
      return snapshot != null && (phase == Phase.READ_FAILED || phase == Phase.REFRESHING);
    }

    List<Invocation> outstandingReads() {
      if (waitingForRegistry()) return List.of(operation.reads().getLast());
      return snapshot == null ? operation.reads() : List.of();
    }

    public String retryLabel() {
      return phase == Phase.COMPARISON_FAILED
          ? "Retry rollback comparison"
          : "Verify last operation";
    }

    public State {
      unchecked = List.copyOf(unchecked);
      differences = List.copyOf(differences);
      Objects.requireNonNull(restoration);
      Objects.requireNonNull(differingCells);
    }
  }

  record ReadResult(@Nullable String snapshot, boolean complete, @Nullable String registry) {
    ReadResult(@Nullable String snapshot, boolean complete) {
      this(snapshot, complete, null);
    }
  }

  enum ComparisonFailure {
    CONNECTION,
    TARGET,
    TIMEOUT,
    REPLY
  }

  /// Runs the follow-up and answers on the event thread.
  interface Runner {
    /// A staged snapshot keeps the original pair for validation. Only its block list may run.
    void read(List<Invocation> reads, @Nullable String staged, Consumer<ReadResult> done);

    /// Publishes the refreshed inputs only after the current operation accepts the pair.
    default void publishRead(ReadResult result) {}

    /// @param done what the check reported, or null when it did not report a result
    void check(Invocation check, Consumer<CheckEvents.@Nullable Result> done);

    /// The query uses the observation this follow-through accepted. The operation may be superseded
    /// while the reviewed target is checked. The answer carries a comparison or why there is none.
    default void compare(
        Operation operation,
        Query query,
        BooleanSupplier current,
        BiConsumer<@Nullable RollbackComparison, @Nullable ComparisonFailure> done) {
      done.accept(null, ComparisonFailure.CONNECTION);
    }
  }

  private final Runner runner;
  private final BooleanSupplier open;
  private final Consumer<State> changed;
  private @Nullable State state;
  // The cells each check of this operation found different, by applied change. A check from an
  // earlier session left only its verdict, so a total needs every one of them.
  private final Map<String, Long> differing = new HashMap<>();

  OperationFollowThrough(Runner runner, Consumer<State> changed) {
    this(runner, () -> true, changed);
  }

  OperationFollowThrough(Runner runner, BooleanSupplier open, Consumer<State> changed) {
    this.runner = Objects.requireNonNull(runner);
    this.open = Objects.requireNonNull(open);
    this.changed = Objects.requireNonNull(changed);
  }

  @Nullable State state() {
    return state;
  }

  /// Takes over a command the engine reported finished.
  ///
  /// @param refresh whether the review's reads are to run now
  void completed(Operation operation, boolean refresh) {
    if (!open.getAsBoolean()) return;
    differing.clear();
    if (operation.reads().isEmpty()) {
      set(
          operation,
          Phase.INCOMPLETE,
          null,
          List.of(),
          List.of(),
          OperationStatusText.withoutReads(operation));
    } else if (refresh) refresh(operation, null);
    else
      set(
          operation,
          Phase.DEFERRED,
          null,
          outstanding(operation),
          List.of(),
          OperationStatusText.deferred(operation));
  }

  /// Why [#resume] cannot run now, or null.
  @Nullable String unavailableReason() {
    if (!open.getAsBoolean()) return "This site is closed.";
    if (state == null) return "No completed operation is waiting to be checked.";
    return switch (state.phase()) {
      case REFRESHING -> "The reviewed reads are in progress.";
      case VERIFYING ->
          state.operation().apply()
              ? "The operation is being checked."
              : "The rollback comparison is in progress.";
      case DEFERRED, READ_FAILED, CHECK_FAILED, COMPARISON_FAILED -> null;
      case INCOMPLETE -> incompleteReason();
      case MATCH, DIFFERENCES -> "The last operation has been checked.";
      case ROLLED_BACK -> "The rollback follow-up has finished.";
    };
  }

  private @Nullable String incompleteReason() {
    var state = Objects.requireNonNull(this.state); // Read only for an operation that is held.
    if (state.unchecked().isEmpty()) return "Nothing more can be checked for this operation.";
    return needsNewReceiptCheck(state) ? OperationStatusText.checkNeedsReview(state) : null;
  }

  /// Resumes the outstanding reads or the work against the already saved snapshot.
  void resume() {
    if (unavailableReason() != null) return;
    var state = Objects.requireNonNull(this.state); // Having none is one of the reasons above.
    var operation = state.operation();
    if (state.phase() == Phase.COMPARISON_FAILED) compare(operation, state.snapshot());
    else if (state.snapshot() == null || state.waitingForRegistry())
      refresh(operation, state.snapshot());
    else if (operation.apply())
      verify(operation, state.snapshot(), state.unchecked(), state.differences());
    else compare(operation, state.snapshot());
  }

  private boolean active(State expected) {
    return state == expected && open.getAsBoolean();
  }

  private static List<String> outstanding(Operation operation) {
    return operation.apply() ? operation.receipts() : List.of();
  }

  private void refresh(Operation operation, @Nullable String staged) {
    var refreshing =
        set(
            operation,
            Phase.REFRESHING,
            staged,
            outstanding(operation),
            List.of(),
            staged == null
                ? "Reading the world on " + operation.server() + " again."
                : "Reading the block list for the saved snapshot.");
    if (!active(refreshing)) return;
    if (operation.target() == null && operation.reversals().isEmpty()) {
      read(refreshing);
      return;
    }
    Thread.startVirtualThread(() -> {
      var validation = operation.validateReviewedTarget();
      SwingUtilities.invokeLater(() -> targetValidated(refreshing, validation));
    });
  }

  private void targetValidated(State refreshing, Validation validation) {
    if (!active(refreshing)) return;
    switch (validation) {
      case MATCH -> read(refreshing);
      case UNAVAILABLE -> targetUnavailable(refreshing);
      case CHANGED -> retireRead(refreshing.operation(), "The engine or servers file has changed.");
      case INVALID ->
          retireRead(refreshing.operation(), "Studio couldn’t use the reviewed target.");
    }
  }

  private void targetUnavailable(State refreshing) {
    var operation = refreshing.operation();
    // Failed access leaves the review unverified. Keep the original target and any saved snapshot
    // so the next confirmation can retry the remaining reads against that same target.
    String retry =
        refreshing.waitingForRegistry()
            ? " The snapshot is saved. Restore access and retry the block list read."
            : " Restore access, then use Verify last operation to review the reads again.";
    set(
        operation,
        Phase.READ_FAILED,
        refreshing.snapshot(),
        refreshing.unchecked(),
        refreshing.differences(),
        OperationStatusText.finished(operation)
            + " Studio couldn’t access the reviewed engine, site folder or servers file."
            + retry);
  }

  private void retireRead(Operation operation, String reason) {
    set(
        operation,
        Phase.INCOMPLETE,
        null,
        List.of(),
        List.of(),
        OperationStatusText.finished(operation)
            + " "
            + reason
            + " Open Fetch world to review the current target.");
  }

  private void read(State refreshing) {
    if (!active(refreshing)) return;
    var operation = refreshing.operation();
    var target = operation.target();
    var reads =
        target == null
            ? operation.reads()
            : operation.reads().stream().map(read -> read.withReadTarget(target)).toList();
    runner.read(reads, refreshing.snapshot(), result -> readFinished(refreshing, result));
  }

  private void readFinished(State refreshing, ReadResult result) {
    if (!active(refreshing)) return;
    var operation = refreshing.operation();
    String snapshot = result.snapshot();
    String staged = refreshing.snapshot();
    boolean valid = snapshot != null && snapshot.matches("[0-9a-f]{64}");
    if (!result.complete() || !valid || (staged != null && !staged.equals(snapshot))) {
      if (staged == null && valid) staged = snapshot;
      set(
          operation,
          Phase.READ_FAILED,
          staged,
          outstanding(operation),
          List.of(),
          OperationStatusText.readFailed(operation, staged != null));
      return;
    }
    runner.publishRead(result);
    if (!active(refreshing)) return;
    Objects.requireNonNull(snapshot); // A read without a digest was refused above.
    if (operation.apply()) verify(operation, snapshot, operation.receipts(), List.of());
    else compare(operation, snapshot);
  }

  private void compare(Operation operation, @Nullable String snapshot) {
    Query query;
    try {
      // A record without a plan or a snapshot can't be compared, which the catch below handles.
      query =
          new Query(
              Objects.requireNonNull(operation.plan()),
              operation.server(),
              Objects.requireNonNull(snapshot),
              operation.reversals());
    } catch (IllegalArgumentException | NullPointerException invalid) {
      missingReversals(operation, snapshot);
      return;
    }
    if (operation.target() == null || operation.reads().isEmpty()) {
      missingReversals(operation, snapshot);
      return;
    }
    var comparing =
        set(
            operation,
            Phase.VERIFYING,
            query.snapshot(),
            List.of(),
            List.of(),
            "Comparing the rollback with saved snapshot "
                + CommandDefaults.shortId(query.snapshot())
                + ".");
    if (!active(comparing)) return;
    runner.compare(
        operation,
        query,
        () -> active(comparing),
        (result, failure) -> comparisonFinished(comparing, result, failure));
  }

  private void comparisonFinished(
      State comparing, @Nullable RollbackComparison result, @Nullable ComparisonFailure failure) {
    if (!active(comparing)) return;
    var operation = comparing.operation();
    var snapshot = comparing.snapshot();
    if (failure != null) {
      comparisonRetry(
          operation,
          snapshot,
          Optional.empty(),
          OperationStatusText.comparisonFailed(operation, failure));
    } else if (result instanceof Unavailable unavailable
        && unavailable.reason() == RollbackComparison.Reason.UNREADABLE) {
      comparisonRetry(
          operation,
          snapshot,
          Optional.of(result),
          OperationStatusText.comparisonUnreadable(operation));
    } else {
      var compared = Objects.requireNonNull(result); // The runner had no failure to give.
      rollbackResult(
          operation, snapshot, compared, OperationStatusText.comparison(operation, compared));
    }
  }

  private void comparisonRetry(
      Operation operation,
      @Nullable String snapshot,
      Optional<RollbackComparison> outcome,
      String text) {
    set(
        new State(
            operation, Phase.COMPARISON_FAILED, snapshot, List.of(), List.of(), text, outcome));
  }

  private void missingReversals(Operation operation, @Nullable String snapshot) {
    rollbackResult(
        operation,
        snapshot,
        new Unavailable(RollbackComparison.Reason.RECEIPTS),
        OperationStatusText.missingReversals(operation));
  }

  private void rollbackResult(
      Operation operation, @Nullable String snapshot, RollbackComparison result, String text) {
    set(
        new State(
            operation,
            Phase.ROLLED_BACK,
            snapshot,
            List.of(),
            List.of(),
            text,
            Optional.of(result)));
  }

  private void verify(
      Operation operation, String snapshot, List<String> receipts, List<String> differences) {
    if (receipts.isEmpty()) {
      set(
          operation,
          Phase.INCOMPLETE,
          snapshot,
          List.of(),
          differences,
          OperationStatusText.finished(operation)
              + " The world was read again. There is no saved record to check.");
      return;
    }
    verify(
        operation, snapshot, receipts, 0, new ArrayList<>(), new ArrayList<>(differences), false);
  }

  private void verify(
      Operation operation,
      String snapshot,
      List<String> receipts,
      int at,
      List<String> unchecked,
      List<String> differences,
      boolean failed) {
    if (at == receipts.size()) {
      finish(operation, snapshot, unchecked, differences, failed);
      return;
    }
    var id = receipts.get(at);
    var outstanding = new ArrayList<>(unchecked);
    outstanding.addAll(receipts.subList(at, receipts.size()));
    var checking =
        set(
            operation,
            Phase.VERIFYING,
            snapshot,
            outstanding,
            differences,
            "Checking applied change " + CommandDefaults.shortId(id) + ".");
    if (!active(checking)) return;
    Invocation check;
    try {
      check = CheckEvidence.invocation(operation.executable(), operation.site(), id, snapshot);
      if (operation.target() != null)
        check = check.with(new Engine(operation.executable())).withReadTarget(operation.target());
      if (!operation.reads().isEmpty()) check = check.inWorld(operation.reads().getFirst().world());
    } catch (IllegalArgumentException unusable) {
      unchecked.add(id);
      verify(operation, snapshot, receipts, at + 1, unchecked, differences, true);
      return;
    }
    runner.check(
        check,
        result -> {
          if (!active(checking)) return;
          boolean didFail =
              switch (result) {
                case CheckEvents.Landed landed -> !matchesPlan(operation, landed.planId());
                case CheckEvents.Differs differs -> !matchesPlan(operation, differs.planId());
                case CheckEvents.NotChecked ignored -> false;
                case null, default -> true;
              };
          if (!didFail && result instanceof CheckEvents.Differs differs) {
            differences.add(id);
            differs.cells().ifPresent(cells -> differing.put(id, cells));
          } else if (didFail
              || !(result instanceof CheckEvents.Landed landed
                  && landed.coverage() == CheckEvents.Coverage.FULL)) unchecked.add(id);
          verify(operation, snapshot, receipts, at + 1, unchecked, differences, failed || didFail);
        });
  }

  private static boolean matchesPlan(Operation operation, @Nullable String reported) {
    return operation.plan() == null || operation.plan().equals(reported);
  }

  private void finish(
      Operation operation,
      String snapshot,
      List<String> unchecked,
      List<String> differences,
      boolean failed) {
    var phase =
        failed
            ? Phase.CHECK_FAILED
            : !unchecked.isEmpty()
                ? Phase.INCOMPLETE
                : !differences.isEmpty() ? Phase.DIFFERENCES : Phase.MATCH;
    set(
        new State(
            operation,
            phase,
            snapshot,
            unchecked,
            differences,
            OperationStatusText.checked(operation, snapshot, unchecked, differences, phase),
            Optional.empty(),
            differingCells(differences)));
  }

  private OptionalLong differingCells(List<String> differences) {
    if (differences.isEmpty() || !differing.keySet().containsAll(differences))
      return OptionalLong.empty();
    return OptionalLong.of(differences.stream().mapToLong(differing::get).sum());
  }

  /// Whether there is unfinished work to keep for the next time the site opens. An earlier Apply
  /// can keep its saved evidence even when the remaining checks need a new review.
  public static boolean pending(State state) {
    return switch (state.phase()) {
      case DEFERRED, READ_FAILED, CHECK_FAILED, COMPARISON_FAILED, REFRESHING, VERIFYING -> true;
      case INCOMPLETE -> !state.unchecked().isEmpty();
      case MATCH, DIFFERENCES, ROLLED_BACK -> false;
    };
  }

  /// Takes back what an earlier session left pending, showing it without running anything: a
  /// network command never resumes on startup, and the reads are confirmed again before they run.
  void restore(State saved) {
    if (!open.getAsBoolean()) return;
    var operation = saved.operation();
    if (needsNewReceiptCheck(saved)) {
      // A path from an earlier session cannot establish which engine produced the evidence.
      set(
          operation,
          Phase.INCOMPLETE,
          saved.snapshot(),
          saved.unchecked(),
          saved.differences(),
          OperationStatusText.checkNeedsReview(saved));
      return;
    }
    var phase =
        switch (saved.phase()) {
          case REFRESHING -> Phase.READ_FAILED;
          case VERIFYING -> operation.apply() ? Phase.CHECK_FAILED : Phase.COMPARISON_FAILED;
          default -> saved.phase();
        };
    if (!operation.apply() && restoreRollback(saved, phase)) return;
    if ((saved.snapshot() == null || saved.waitingForRegistry())
        && (operation.target() == null || operation.reads().isEmpty())) {
      set(
          operation,
          Phase.INCOMPLETE,
          null,
          List.of(),
          List.of(),
          OperationStatusText.finished(operation)
              + " Open Fetch world to review a new read for this earlier operation.");
      return;
    }
    set(
        operation,
        phase,
        saved.snapshot(),
        saved.unchecked(),
        saved.differences(),
        OperationStatusText.restored(operation));
  }

  private static boolean needsNewReceiptCheck(State saved) {
    return saved.operation().apply()
        && saved.operation().target() == null
        && saved.snapshot() != null
        && !saved.unchecked().isEmpty();
  }

  private boolean restoreRollback(State saved, Phase phase) {
    var operation = saved.operation();
    boolean comparisonPending = phase == Phase.COMPARISON_FAILED || phase == Phase.CHECK_FAILED;
    boolean noReviewedTarget = operation.target() == null || operation.reads().isEmpty();
    if (operation.reversals().isEmpty() && (comparisonPending || noReviewedTarget)) {
      missingReversals(operation, saved.snapshot());
      return true;
    }
    if (comparisonPending) {
      if (saved.snapshot() == null || noReviewedTarget) {
        set(
            operation,
            Phase.INCOMPLETE,
            saved.snapshot(),
            List.of(),
            List.of(),
            OperationStatusText.withoutReviewedComparison(operation));
        return true;
      }
      comparisonRetry(
          operation,
          saved.snapshot(),
          saved.restoration(),
          saved.restoration().isPresent()
              ? OperationStatusText.comparisonUnreadable(operation)
              : OperationStatusText.comparisonPending(operation));
      return true;
    }
    return false;
  }

  static String encode(State state) {
    return PendingOperationCodec.encode(state);
  }

  static @Nullable State decode(String text, Path site) {
    return PendingOperationCodec.decode(text, site);
  }

  private State set(
      Operation operation,
      Phase phase,
      @Nullable String snapshot,
      List<String> unchecked,
      List<String> differences,
      String text) {
    return set(new State(operation, phase, snapshot, unchecked, differences, text));
  }

  private State set(State next) {
    state = next;
    changed.accept(next);
    return next;
  }
}
