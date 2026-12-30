package org.assemblyengine.studio.workspace.worldchange;

import java.util.List;
import java.util.stream.Collectors;
import org.assemblyengine.studio.cli.MutationEvents;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.StagePresentation;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.FindingReport;
import org.jspecify.annotations.Nullable;

/// The words for a frozen command and for a saved run of one.
///
/// A review and a saved run name the server and the plan or receipt in the same block, so both are
/// built from [#commandFacts(MutationReview)] and a change to one cannot leave the other behind.
final class MutationRunText {
  private MutationRunText() {}

  static final String LEFT_OUT =
      "Studio checked the engine, the servers file and the site’s saved files, and checks them again just before the command runs. It leaves out "
          + ReviewPreparation.LEFT_OUT_FILES
          + ".";

  // The run ended with no process, so the generic "could not determine the result" and its advice
  // to stop child processes would send the person looking for something that never existed.
  private static final String CANCELED_BEFORE_START =
      "The command was cancelled before Studio started it. Nothing was sent to the server.";

  /// The full details beside a frozen review: the command, what it was reviewed against and what
  /// the review cannot know.
  static String reviewDetails(MutationReview frozen) {
    return frozen.invocation().preview()
        + commandFacts(frozen)
        + "\n\n"
        + LEFT_OUT
        + " File hashes can reveal changes, but cannot prove who created a file or which world it"
        + " belongs to. The server may change before this runs. The engine checks again. Refusal,"
        + " failure or cancellation can happen after some changes; a staged command may change only"
        + " part of the world.";
  }

  /// The full details of a saved run, running or finished.
  ///
  /// @param evictionNotice says the result shown before is no longer listed, or is empty
  static String savedRunDetails(MutationRuns.Run run, String evictionNotice) {
    var status =
        run.running()
            ? (run.collectingEvidence()
                ? "Reading the saved records and the ownership index. Wait for this to finish."
                : "Running, then reading the saved records. Cancel asks the command to stop, but cannot undo changes already made.")
            : outcome(run);
    var review = run.review();
    return (evictionNotice.isEmpty() ? "" : evictionNotice + "\n\n")
        + "Saved command result. This does not prove the world’s current state.\n"
        + status
        + "\n\nCommand:\n"
        + review.invocation().preview()
        + commandFacts(review);
  }

  /// What a running command is doing, for the summary above its details.
  static String runningSummary(MutationReview review) {
    return "Sending cells to the server"
        + review
            .planMetadata()
            .filter(p -> p.staged())
            .map(p -> " in " + p.stageUnits().size() + " stages")
            .orElse("")
        + ".\nStopping does not undo cells the server has already changed.";
  }

  /// What a running command is doing, for the heading.
  static String runningHeading(MutationReview review) {
    return (review.mode() == MutationReview.Mode.APPLY
            ? "Applying plan " + CommandDefaults.shortId(review.artifact()) + " to "
            : "Rolling back cells on ")
        + review.server().name();
  }

  /// Says what a finished run could not read of the command's output, or no longer holds of it, or
  /// is empty.
  static String outputCut(MutationRuns.Run run) {
    String kept =
        run.outputCut()
            ? "\nStudio kept only the start of the command’s output with this result."
            : "";
    if (run.outputTooLarge())
      return "\nThe command’s output was too large for Studio to read in full." + kept;
    return run.outputCut() && run.reportRead()
        ? "\nStudio read the command’s output and kept only the start of it with this result."
        : kept;
  }

  /// Process output can identify a receipt even when its local evidence still needs recovery.
  record ReportedResult(@Nullable String receipt, String text, List<EngineFinding> findings) {}

  /// What the engine reported of a finished run: the receipt it named, if any, and its words.
  static ReportedResult reported(MutationOutcome.Result result, MutationReview review) {
    var events = result.reportedEvents();
    if (events == null) return new ReportedResult(null, "", List.of());
    var terminal = events.reportedTerminal();
    var receipt = terminal == null ? null : terminal.receiptId();
    var text = new StringBuilder(warningText(events.warnings()));
    text.append(terminalText(terminal, result.status()));
    text.append(events.blockers());
    if (events.omittedFindings() > 0)
      text.append("\nMore findings not shown: ").append(events.omittedFindings()).append('.');
    if (review.mode() != MutationReview.Mode.APPLY)
      RollbackReport.appendProcess(text, result, false);
    var stages = events.reportedStages();
    if (!stages.isEmpty()) {
      if (receipt == null) receipt = stages.getLast().receiptId();
      text.append("\nFinished stages: ")
          .append(
              stages.stream()
                  .map(s -> Long.toString(StagePresentation.number(s.stage())))
                  .collect(Collectors.joining(", ")));
    }
    return new ReportedResult(
        receipt, text.toString(), terminal == null ? List.of() : terminal.findings());
  }

  /// The warnings stand before how the command ended, in the order the engine sent the two. A
  /// rollback can give the same words for several stages and retries, which are shown once.
  private static String warningText(List<EngineFinding> warnings) {
    return warnings.stream()
        .map(warning -> "\nEngine warning: " + warning.message())
        .distinct()
        .collect(Collectors.joining());
  }

  private static String terminalText(
      MutationEvents.@Nullable Terminal terminal, MutationOutcome.Status status) {
    if (terminal == null) return "";
    if (!terminal.findings().isEmpty())
      return "\nEngine output: " + FindingReport.text(terminal.findings());
    if (terminal.faultMessage() != null) return "\nEngine output: " + terminal.faultMessage();
    if (status != MutationOutcome.Status.REPORTED_SUCCESS) return "";
    return terminal.receiptId() == null
        ? ""
        : "\nRecord: " + CommandDefaults.shortId(terminal.receiptId());
  }

  /// The server, and the plan or receipt with what its record says, as the review read them.
  private static String commandFacts(MutationReview review) {
    var server = review.server();
    return "\n\nServer: "
        + server.name()
        + "\nLoopback port: "
        + server.port()
        + "\nSandbox: "
        + server.sandbox()
        + "\nSites: "
        + server.sites()
        + "\nPlan or applied change: "
        + review.artifact()
        + metadata(review);
  }

  private static String metadata(MutationReview review) {
    if (review.planMetadata().isPresent()) {
      var p = review.planMetadata().orElseThrow();
      return "\nRecorded dimension: "
          + p.dimension()
          + "\nRecorded cells: "
          + p.cells()
          + (p.staged()
              ? "\nRecorded stages: "
                  + p.stageUnits().size()
                  + "\nUnit counts by stage: "
                  + p.stageUnits()
              : "")
          + "\nBlocking findings recorded: "
          + p.blocking()
          + (p.staged()
              ? "\nStage counts describe the stored plan, not the scope that will execute."
              : "");
    }
    if (review.receiptMetadata().isPresent()) {
      var r = review.receiptMetadata().orElseThrow();
      return "\nRecorded kind/state: "
          + r.kind()
          + " / "
          + r.state()
          + "\nOriginal server: "
          + r.originalServer()
          + "\nSelected server: "
          + review.server().name()
          + "\nRecorded plan: "
          + r.planId()
          + "\nRecorded dimension: "
          + r.dimension()
          + "\nOriginal Apply request: "
          + (r.cells().isPresent()
              ? RollbackReport.cells(r.cells().getAsLong())
              : "Cell count unknown")
          + "\nRecorded stage: "
          + (r.stage().isPresent()
              ? Long.toString(StagePresentation.number(r.stage().getAsLong()))
              : "Not recorded")
          + "\nLive review present: "
          + r.liveReviewPresent()
          + (review.mode() == MutationReview.Mode.ROLLBACK_STAGED ? reviewedStages(review) : "");
    }
    return "";
  }

  private static String reviewedStages(MutationReview review) {
    var text = new StringBuilder("\nApplied changes in rollback order");
    for (var stage : review.rollbackScope().orElseThrow().stages())
      text.append('\n')
          .append(stage.label())
          .append(" · ")
          .append(stage.receipt())
          .append(" · ")
          .append(
              stage.cells().isPresent()
                  ? RollbackReport.cells(stage.cells().getAsLong())
                  : stage.tooLarge() ? "record too large to read" : "cell count unknown");
    return text.toString();
  }

  private static String outcome(MutationRuns.Run run) {
    var result = run.outcome();
    boolean notStarted = CompletionEvidence.of(run).canceledBeforeStart();
    var text = new StringBuilder(notStarted ? CANCELED_BEFORE_START : result.summary());
    var observation = run.observation().orElseThrow();
    if (observation.cancellationRequested()) text.append("\nCancellation was requested.");
    if (observation.deadlineReached()) text.append("\nThe local time limit was reached.");
    MutationEventDisplay.appendReport(text, result, run.review().mode());
    text.append(outputCut(run));
    run.evidence()
        .ifPresent(evidence -> {
          text.append("\n\nLocal records read at ").append(evidence.observedAt());
          text.append("\n").append(evidence.reason());
          if (evidence.store() != null)
            text.append("\nSaved records: ").append(evidence.store().status());
          if (evidence.index() != null)
            text.append("\nOwnership index: ").append(evidence.index().status());
          for (var event : evidence.events())
            text.append("\n")
                .append(event.receiptId())
                .append(": ")
                .append(event.status())
                .append("; ")
                .append(event.reason());
          text.append("\nNew record IDs (origin unknown): ")
              .append(evidence.newReceipts().stream().limit(32).toList());
          text.append("\nChanged record files (origin unknown): ")
              .append(evidence.changedReceipts().stream().limit(32).toList());
          if (evidence.newReceipts().size() > 32 || evidence.changedReceipts().size() > 32)
            text.append("\nOnly the first 32 IDs in each list are shown.");
          text.append(
              "\nThese saved results may be out of date. Files and the world may have changed since this command ran.");
        });
    if (notStarted) return text.toString();
    text.append(
        "\nThese process reports do not prove the current state of the world or the saved records. Inspect the site’s records and fetch a world snapshot to check them.");
    var events = result.reportedEvents();
    // This one ended by itself, and another run is how it goes on.
    if (events == null || !events.onlyEarlierCellsLeft())
      text.append(
          " If the command may still be running, check and stop it and its child processes before trying again.");
    return text.toString();
  }
}
