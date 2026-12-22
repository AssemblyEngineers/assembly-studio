package org.assemblyengine.studio.workspace.worldchange;

import java.util.List;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Reason;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ComparisonFailure;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;

/// Keeps the scope and the next action explicit in the strip and status bar.
final class OperationStatusText {
  private OperationStatusText() {}

  static String finished(Operation operation) {
    return (operation.apply() ? "Applied" : "Rolled back") + " on " + operation.server() + ".";
  }

  static String withoutReads(Operation operation) {
    return finished(operation)
        + (operation.apply()
            ? " No follow-up read was reviewed. Open Fetch world to review one."
            : " Rollback comparison is unavailable because no snapshot refresh was reviewed.");
  }

  static String deferred(Operation operation) {
    return finished(operation)
        + (operation.apply() ? " Verification is pending." : " Snapshot refresh is pending.")
        + " Verify last operation shows the reads for review.";
  }

  static String readFailed(Operation operation, boolean snapshotSaved) {
    String pending =
        operation.apply() ? "Verification is pending." : "Snapshot refresh is pending.";
    return finished(operation)
        + (snapshotSaved
            ? " Snapshot saved. " + pending + " Retry the block list read."
            : " Studio couldn’t refresh the world. "
                + pending
                + " Verify last operation reviews both the world snapshot and block list reads again.");
  }

  static String restored(Operation operation) {
    String pending =
        operation.apply() ? "Verification is pending." : "Snapshot refresh is pending.";
    return (operation.apply() ? "Applied" : "Rolled back")
        + " on "
        + operation.server()
        + " in an earlier session. "
        + pending
        + (!operation.apply() && operation.reversals().isEmpty()
            ? " The saved rollback details are incomplete."
            : "")
        + " Verify last operation shows what it runs.";
  }

  static String checkNeedsReview(State saved) {
    return "Open Check applied change against world. Use saved snapshot "
        + saved.snapshot()
        + (saved.unchecked().size() == 1 ? " and applied change " : " and applied changes ")
        + String.join(", ", saved.unchecked())
        + ". Studio can’t identify the engine used for the earlier Apply.";
  }

  static String comparisonFailed(Operation operation, ComparisonFailure failure) {
    return retryComparison(
        operation,
        switch (failure) {
          case CONNECTION -> "Studio couldn’t complete the comparison with the reviewed engine.";
          case TARGET -> "The reviewed engine or servers file changed.";
          case TIMEOUT -> "The rollback comparison timed out.";
          case REPLY -> "The engine returned a rollback comparison Studio couldn’t validate.";
        });
  }

  static String comparisonPending(Operation operation) {
    return retryComparison(operation, "Rollback comparison is pending.");
  }

  static String comparisonUnreadable(Operation operation) {
    return retryComparison(operation, reason(Reason.UNREADABLE));
  }

  private static String retryComparison(Operation operation, String problem) {
    return finished(operation)
        + " "
        + problem
        + " Retry uses the same saved snapshot and reviewed engine.";
  }

  static String missingReversals(Operation operation) {
    return finished(operation)
        + " Rollback comparison is unavailable. The saved rollback details are incomplete.";
  }

  static String withoutReviewedComparison(Operation operation) {
    return finished(operation)
        + " Rollback comparison is unavailable. Studio needs the reviewed engine and saved snapshot.";
  }

  static String comparison(Operation operation, RollbackComparison result) {
    return finished(operation)
        + " "
        + switch (result) {
          case Compared compared -> compared(compared);
          case Unavailable unavailable ->
              "Rollback comparison is unavailable. " + reason(unavailable.reason());
        };
  }

  private static String compared(Compared result) {
    if (fullMatch(result))
      return result.compared()
          + (result.compared() == 1
              ? " rollback position matches its"
              : " rollback positions match their")
          + " original block states in the saved snapshot.";
    String summary =
        result.compared() == 0
            ? "No rollback positions were compared with the saved snapshot."
            : "In the saved snapshot, "
                + result.different()
                + " of "
                + result.compared()
                + " compared rollback positions differ from their original block states.";
    if (result.left() == 0) return summary;
    return summary
        + " The rollback left "
        + result.left()
        + (result.left() == 1 ? " position alone." : " positions alone.");
  }

  static boolean fullMatch(Compared result) {
    return result.compared() > 0 && result.different() == 0 && result.left() == 0;
  }

  private static String reason(Reason reason) {
    return switch (reason) {
      case RECEIPTS -> "The engine couldn’t use the saved rollback records.";
      case SNAPSHOT -> "The engine couldn’t use the saved snapshot.";
      case DIMENSION -> "The snapshot and rollback refer to different dimensions.";
      case EARLY -> "Studio can’t confirm that the snapshot was taken after the rollback.";
      case COVERAGE -> "The saved snapshot doesn’t cover every rollback position.";
      case OVERLAP -> "The saved rollback records cover some of the same positions.";
      case LIMIT -> "There is more saved rollback data than the engine can compare.";
      case UNREADABLE -> "The engine couldn’t read the saved comparison data.";
      case UNSUPPORTED -> "The connected engine version doesn’t support rollback comparison.";
    };
  }

  static String checked(
      Operation operation,
      String snapshot,
      List<String> unchecked,
      List<String> differences,
      Phase phase) {
    int total = operation.receipts().size();
    String read = " snapshot " + CommandDefaults.shortId(snapshot);
    if (phase == Phase.MATCH)
      return "Applied and verified on "
          + operation.server()
          + ". "
          + (total == 1 ? "The applied change matches" : "All " + total + " applied changes match")
          + read
          + ".";
    var text = new StringBuilder(finished(operation));
    if (!differences.isEmpty())
      text.append(" ")
          .append(differences.size())
          .append(" of ")
          .append(total)
          .append(total == 1 ? " applied change differs" : " applied changes differ")
          .append(" from")
          .append(read)
          .append(". Open the check in Run for the cells.");
    if (!unchecked.isEmpty()) {
      text.append(" ")
          .append(unchecked.size())
          .append(" of ")
          .append(total)
          .append(total == 1 ? " applied change was" : " applied changes were")
          .append(" not checked against")
          .append(read)
          .append(". Open the check in Run for the reason.");
      if (phase == Phase.CHECK_FAILED)
        text.append(" Verify last operation retries the outstanding checks.");
    }
    return text.toString();
  }
}
