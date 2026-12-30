package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.Timer;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.review.CheckpointReview.Opened;
import org.jspecify.annotations.Nullable;

/// Holds the site's write commands until the worker publishes a complete open. A busy lock is
/// retried automatically. A changed file needs an explicit choice for the exact versions shown.
final class PendingRestore {
  private static final String KEY = "pending-restore";
  private final Timer retry = new Timer(1000, event -> retry());
  private final ReviewSteps steps;
  private final CheckpointReview checkpoints;
  private final CheckpointDialogs dialogs;
  private final StatusBar status;
  private final BooleanSupplier editorUnavailable;
  private final Consumer<Opened> completed;
  private final Path root;
  private @Nullable Proposal waiting;
  private @Nullable RestoreConflict conflict;
  private @Nullable String reason;
  private boolean settling;

  PendingRestore(
      ReviewSteps steps,
      CheckpointReview checkpoints,
      CheckpointDialogs dialogs,
      StatusBar status,
      BooleanSupplier editorUnavailable,
      Consumer<Opened> completed,
      Path root) {
    this.steps = steps;
    this.checkpoints = checkpoints;
    this.dialogs = dialogs;
    this.status = status;
    this.editorUnavailable = editorUnavailable;
    this.completed = completed;
    this.root = root;
    retry.setRepeats(false);
  }

  @Nullable String reason() {
    return reason;
  }

  boolean pending() {
    return reason != null;
  }

  String caption() {
    return conflict != null && conflict.canResolve() ? "Review changed files…" : "Retry restore";
  }

  /// Only the worker asks the store about the lock. Availability checks use this cached answer.
  boolean pause(Opened opened) {
    var proposal = opened.proposal();
    if (opened.conflict() != null) {
      stopped(opened.conflict());
    } else if (proposal != null && proposal.waitingForRestore().isPresent()) {
      waiting = proposal;
      reason = proposal.waitingForRestore().orElseThrow();
      show();
      retry.restart();
    } else {
      // The journal finished. The resulting tab reload still has to publish before writes resume.
      retry.stop();
      settling = pending();
      return false;
    }
    return true;
  }

  private void stopped(RestoreConflict stopped) {
    retry.stop();
    waiting = null;
    conflict = stopped;
    reason = stopped.getMessage();
    show();
  }

  private void show() {
    status.persistentProblem(KEY, reason, ProposalController.RECOVER, caption(), this::request);
  }

  void request() {
    if (!pending() || settling || steps.busy()) return;
    var stopped = conflict;
    if (stopped != null && stopped.canResolve()) {
      dialogs.resolve(
          stopped,
          keep -> {
            if (conflict == stopped && !steps.busy())
              run(() -> Optional.of(resolve(stopped, keep)));
          });
    } else retry();
  }

  private void retry() {
    if (!pending() || settling) return;
    if (steps.busy() || editorUnavailable.getAsBoolean()) {
      if (waiting != null) retry.restart();
      return;
    }
    var proposal = waiting;
    run(() -> {
      if (proposal == null) return Optional.of(checkpoints.resumed(checkpoints.open(root)));
      if (!proposal.retryPendingRestore()) return Optional.empty();
      return Optional.of(checkpoints.resumed(checkpoints.opened(proposal)));
    });
  }

  private Opened resolve(RestoreConflict stopped, boolean keep) throws IOException {
    stopped.resolveAll(keep);
    return checkpoints.resumed(checkpoints.open(root));
  }

  private void run(ProposalWork.Operation<Optional<Opened>> operation) {
    retry.stop();
    steps.siteStep(
        operation,
        () -> {},
        (result, problem) -> {
          if (!pending()) return;
          if (problem instanceof RestoreConflict stopped) stopped(stopped);
          else if (problem != null) failed(problem.getMessage());
          else if (result.isEmpty()) retry.restart();
          else {
            var opened = result.orElseThrow();
            if (opened.proposal() == null && opened.conflict() == null) failed(opened.reason());
            else completed.accept(opened);
          }
        });
  }

  private void failed(@Nullable String message) {
    waiting = null;
    conflict = null;
    reason = "Studio couldn’t finish the restore. " + message;
    show();
  }

  void close() {
    retry.stop();
    waiting = null;
    conflict = null;
    reason = null;
    settling = false;
    status.clearProblem(KEY);
  }
}
