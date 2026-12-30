package org.assemblyengine.studio.workspace.worldchange;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.jspecify.annotations.Nullable;

/// What a settled run's evidence shows, before anyone decides what to tell the person.
///
/// The process report and Studio's reading of the saved receipts are two separate witnesses. A
/// report of success that the receipts do not confirm is not a completion, and a launched process
/// whose end was never observed says nothing about the world.
///
/// @param reported what the process output claimed
/// @param saved Studio's reading of the site's receipts after the run, if it made one
/// @param terminationUnconfirmed whether Studio never saw the command stop
/// @param ownershipUnresolved whether the site is still held for a command that may be running
/// @param beforeLaunch whether the run ended before Studio handed the command to its executor
/// @param cancelRequested whether a cancel was accepted before the run settled
record CompletionEvidence(
    MutationOutcome.Result reported,
    Optional<MutationEvidence.Result> saved,
    boolean terminationUnconfirmed,
    boolean ownershipUnresolved,
    boolean beforeLaunch,
    boolean cancelRequested) {

  /// @throws IllegalStateException when the run has not settled, which has no evidence yet
  static CompletionEvidence of(Run run) {
    var observation =
        run.observation().orElseThrow(() -> new IllegalStateException("The run has not settled."));
    return new CompletionEvidence(
        run.outcome(),
        run.evidence(),
        run.terminationWasUnconfirmed(),
        run.ownershipUnresolved(),
        observation.commandNeverEntered(),
        observation.cancellationRequested());
  }

  boolean reportedSuccess() {
    return reported.status() == MutationOutcome.Status.REPORTED_SUCCESS;
  }

  /// Whether the saved receipts back every claim of the report.
  boolean savedRecordsAgree() {
    return saved.map(result -> result.status() == MutationEvidence.Status.CONSISTENT).orElse(false);
  }

  /// A cancel that was accepted before the command could start, so no process ever ran.
  boolean canceledBeforeStart() {
    return beforeLaunch && cancelRequested && reported.status() == MutationOutcome.Status.UNKNOWN;
  }

  /// The review failed its last check, so Studio never launched the command.
  boolean refusedBeforeLaunch() {
    return beforeLaunch && reported.status() == MutationOutcome.Status.REVIEW_REFUSED;
  }

  /// Whether the report names only cells that an earlier change left behind.
  boolean onlyEarlierCellsLeft() {
    var events = reported.reportedEvents();
    return reported.status() == MutationOutcome.Status.REPORTED_REFUSAL
        // A refusal is only ever read from the report's events.
        && Objects.requireNonNull(events).onlyEarlierCellsLeft();
  }

  /// The server that the saved records say the change with the ID `receipt` was sent to, or empty
  /// when they do not say. The command that reports a change may have named another server.
  Optional<String> sentTo(@Nullable String receipt) {
    return saved.map(MutationEvidence.Result::store).stream()
        .flatMap(store -> store.receipts().stream())
        .filter(entry -> entry.id().equals(receipt))
        .map(ReceiptStoreInspection.Receipt::server)
        .findFirst();
  }

  /// The findings whose cells can be shown for a command that named `server`. An AE6019 directly
  /// after its AE6007 is about a transaction this command sent. Any other names a change that may
  /// have gone to another world, so its record has to say it was sent to this server.
  List<EngineFinding> inWorldOf(String server, List<EngineFinding> findings) {
    var placed = new ArrayList<EngineFinding>();
    EngineFinding before = null;
    for (var finding : findings) {
      if (!finding.notPutBack()
          || (before != null && "AE6007".equals(before.code()))
          || sentTo(finding.name()).equals(Optional.of(server))) placed.add(finding);
      before = finding;
    }
    return placed;
  }

  boolean stagesReported() {
    var events = reported.reportedEvents();
    return events != null && !events.reportedStages().isEmpty();
  }

  /// The receipts the report names, stage by stage and then the terminal one, each once.
  List<String> reportedReceipts() {
    var receipts = new LinkedHashSet<String>();
    var events = reported.reportedEvents();
    if (events == null) return List.of();
    for (var stage : events.reportedStages())
      if (stage.receiptId() != null) receipts.add(stage.receiptId());
    var terminal = events.reportedTerminal();
    if (terminal != null && terminal.receiptId() != null) receipts.add(terminal.receiptId());
    return new ArrayList<>(receipts);
  }
}
