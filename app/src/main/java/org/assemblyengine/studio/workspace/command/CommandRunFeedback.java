package org.assemblyengine.studio.workspace.command;

import java.util.Objects;
import java.util.function.Predicate;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.RenderBatch;
import org.jspecify.annotations.Nullable;

/// Interprets a local run for its result summary, details and follow-up.
public final class CommandRunFeedback {
  public static final String LATE_TERMINATION =
      "Studio confirmed the tracked processes stopped. The command outcome is still unknown.";

  private CommandRunFeedback() {}

  /// Findings can accompany a created plan. Only a successful submission opens its result.
  static boolean opensResult(String operation, LocalCommandRuns.Entry entry) {
    if (entry == null || !entry.succeeded()) return false;
    return switch (operation) {
      case "renderAll" -> true;
      case "planGeneration" ->
          // A plan command that succeeded has a report.
          Objects.requireNonNull(entry.report()).observation() instanceof CommandReport.Plan plan
              && plan.result() instanceof PlanEvents.Finished;
      default -> false;
    };
  }

  static String details(LocalCommandRuns.Entry entry, boolean historyEvicted) {
    String state = detailedState(entry);
    if (entry.cancellationRequested())
      state +=
          entry.running()
              ? "\nCancellation requested; waiting for the command to finish…"
              : "\nCancellation was requested.";
    if (entry.deadlineReached()) state += "\nTime limit reached; cancellation has been requested.";
    return (historyEvicted
            ? "The previous result is no longer listed. Showing the latest saved result.\n\n"
            : "")
        + state
        + "\n\nCommand\n"
        + entry.preview()
        + "\n\n"
        + entry.resultText();
  }

  private static String detailedState(LocalCommandRuns.Entry entry) {
    if (entry.running())
      return entry.reconciling()
          ? "Updating open editors. The result will appear when this finishes."
          : "Running. The result will appear when the command finishes.";
    if (entry.reconciliationBlocked())
      return "The command finished, but Studio couldn’t update open editors. Check the files and reopen the site before running another command.";
    if (entry.releaseBlocked())
      return "The command may still be running. Check and stop it and its child processes before trying again. "
          + (entry.followingTermination()
              ? "This site stays blocked until Studio confirms the tracked processes have stopped."
              : "This site stays blocked in this Studio session.");
    if (entry.terminationWasUnconfirmed()) return LATE_TERMINATION;
    return "Command finished.";
  }

  static String summary(
      String operation, LocalCommandRuns.Entry entry, Predicate<String> snapshotInUse) {
    if (entry.running()) return entry.reconciling() ? "Updating open editors…" : "Running command…";
    if (entry.reconciliationBlocked())
      return "The command finished, but open editors could not be updated. Check the files and reopen the site before running another command.";
    if (entry.releaseBlocked())
      return "The command may still be running. Check and stop it and its child processes before trying again. Its output cannot prove what changed in the world.";
    if (entry.terminationWasUnconfirmed()) return LATE_TERMINATION;
    return finishedSummary(operation, entry, snapshotInUse);
  }

  private static String finishedSummary(
      String operation, LocalCommandRuns.Entry entry, Predicate<String> snapshotInUse) {
    var report = entry.report();
    if (report != null && report.observation() instanceof CommandReport.Stopped)
      return report.headline();
    var batch = entry.batchReport();
    var stopped = batch == null ? null : stoppedStep(operation, batch, snapshotInUse);
    if (stopped != null) return stopped;
    if (entry.renderFailure()) return "Render failed.";
    var observed = report == null ? null : describeObservation(report.observation());
    if (observed != null) return observed;
    var batchResult = batch == null ? null : describeBatch(operation, batch, snapshotInUse);
    if (batchResult != null) return batchResult;
    if (entry.cancellationRequested()) return "Command cancelled. Open the raw result for details.";
    return report == null ? "Command finished." : report.headline();
  }

  private static @Nullable String describeObservation(
      CommandReport.@Nullable Observation observation) {
    return switch (observation) {
      case CommandReport.Plan plan ->
          switch (plan.result()) {
            case PlanEvents.Finished finished ->
                "Plan " + finished.planId().substring(0, 10) + " created. " + finished.counted();
            case PlanEvents.Refused refused ->
                refused.needsSolve()
                    ? refused.solveNextStep()
                    : "No plan created. " + refused.findings().size() + " findings.";
            default -> "Planning failed. Open the raw result for details.";
          };
      case CommandReport.Check check ->
          switch (check.result()) {
            case CheckEvents.Landed landed ->
                switch (landed.coverage()) {
                  case FULL ->
                      "The world snapshot matches this applied change. The server may have changed since it was fetched.";
                  case PARTIAL ->
                      "The world snapshot matches the checked cells of this applied change. Later claims cover the other written cells. The server may have changed since it was fetched.";
                  case NONE ->
                      "No cells were checked because later claims cover every written cell.";
                };
            case CheckEvents.Differs ignored ->
                "The world snapshot differs from this applied change. Open the raw result for details.";
            case CheckEvents.NotChecked unchecked ->
                "This applied change could not be checked.\n"
                    + FindingReport.text(unchecked.findings());
            default -> "The check failed. Open the raw result for details.";
          };
      case null, default -> null;
    };
  }

  private static @Nullable String describeBatch(
      String operation, RenderBatch.Result batch, Predicate<String> snapshotInUse) {
    long completed = completedSteps(batch);
    return switch (operation) {
      case "renderAll" ->
          rendersCreated(completed)
              + (completed < batch.children().size()
                  ? " Rendering stopped before all views finished."
                  : "");
      case "fetchWorld" ->
          completed == batch.children().size()
              ? "World snapshot and block list fetched."
              : FetchCommandFeedback.failure(batch, snapshotInUse);
      default -> null;
    };
  }

  /// A process that stopped before launch has no engine result. Earlier steps can still count.
  private static @Nullable String stoppedStep(
      String operation, RenderBatch.Result batch, Predicate<String> snapshotInUse) {
    var step =
        batch.children().stream()
            .filter(child ->
                child.report() != null
                    && child.report().observation() instanceof CommandReport.Stopped)
            .findFirst()
            .orElse(null);
    if (step == null) return null;
    if (operation.equals("fetchWorld")) {
      return FetchCommandFeedback.stoppedBeforeStart(batch, step, snapshotInUse);
    }
    if (operation.equals("renderAll")) {
      long completed = completedSteps(batch);
      return (completed == 0
              ? "No renders created. The first render"
              : rendersCreated(completed) + " The next render")
          + " stopped with an error before it started. "
          + CommandReport.Stopped.DETAILS;
    }
    return Objects.requireNonNull(step.report()).headline(); // The filter saw one.
  }

  private static long completedSteps(RenderBatch.Result batch) {
    return batch.children().stream()
        .filter(child -> child.status() == RenderBatch.Status.RENDERED)
        .count();
  }

  private static String rendersCreated(long count) {
    return count + (count == 1 ? " render created." : " renders created.");
  }
}
