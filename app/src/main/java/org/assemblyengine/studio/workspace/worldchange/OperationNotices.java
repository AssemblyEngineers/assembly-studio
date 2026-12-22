package org.assemblyengine.studio.workspace.worldchange;

import java.util.function.Consumer;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;

/// What the status bar says while a finished Apply or Roll back is read back and checked.
///
/// A sentence is kept as a result only once nothing more can settle it: every receipt matched, a
/// rollback's comparison matched in full, or nothing more can be checked, which its sentence says.
/// While a read, check or comparison could still settle the outcome, the sentence is a message or a
/// problem with the action that does, so an operation is never kept as more certain than its check
/// made it. The sentences themselves come from [OperationStatusText].
public final class OperationNotices {
  private final StatusBar status;
  private final SiteOperationVerification verification;
  private final SiteActions actions;
  private final Consumer<String> run;

  /// @param verification the operation being checked, which retries a failed save of its progress
  /// @param actions the site's extension actions, one of which may show a rollback's results
  /// @param run runs a command as the menus do
  public OperationNotices(
      StatusBar status,
      SiteOperationVerification verification,
      SiteActions actions,
      Consumer<String> run) {
    this.status = status;
    this.verification = verification;
    this.actions = actions;
    this.run = run;
  }

  /// The check moved on to `state`, which is the operation's latest.
  public void changed(State state) {
    status.persistentProblem("verification-load", null, null, null, null);
    status.clearProblem("verification-save");
    show(state);
  }

  /// A save of the check's progress finished, or failed.
  public void saved(SiteOperationVerification.Checkpoint checkpoint) {
    if (checkpoint.failed()) {
      status.problem(
          "verification-save",
          "Studio couldn’t save verification progress. Check that Studio’s settings folder is writable.",
          "status.retry",
          "Retry saving progress",
          () -> verification.retrySave(checkpoint));
    } else {
      status.clearProblem("verification-save");
      show(checkpoint.state());
    }
  }

  /// The progress saved from an earlier session could not be read.
  public void unreadable() {
    status.persistentProblem(
        "verification-load",
        verification.unavailableReason()
            + " Open History in the Plan pane to review what was applied.",
        "view.plan",
        "Open Plan",
        () -> run.accept("view.plan"));
  }

  private void show(State state) {
    var text = state.text();
    switch (state.phase()) {
      case READ_FAILED, CHECK_FAILED, COMPARISON_FAILED ->
          status.problem(
              "operation",
              text,
              OperationVerificationCommand.ID,
              state.retryLabel(),
              () -> run.accept(OperationVerificationCommand.ID));
      case DEFERRED, INCOMPLETE, DIFFERENCES -> {
        status.clearProblem("operation");
        if (state.phase() == Phase.INCOMPLETE && state.unchecked().isEmpty()) status.result(text);
        else {
          var action =
              state.phase() == Phase.DIFFERENCES ? "view.runs" : OperationVerificationCommand.ID;
          status.message(
              text,
              action,
              state.phase() == Phase.DIFFERENCES ? "Open Run" : "Verify last operation",
              () -> run.accept(action));
        }
      }
      case REFRESHING, VERIFYING -> {
        status.clearProblem("operation");
        status.message(text);
      }
      case MATCH -> {
        status.clearProblem("operation");
        status.result(text);
      }
      case ROLLED_BACK -> rolledBack(state, text);
    }
  }

  private void rolledBack(State state, String text) {
    status.clearProblem("operation");
    if (state.restoration().orElse(null) instanceof Compared compared
        && OperationStatusText.fullMatch(compared)) {
      status.result(text);
    } else if (actions.has("studio.results")) {
      status.message(text, "studio.results", "Results", () -> run.accept("studio.results"));
    } else {
      status.message(text);
    }
  }
}
