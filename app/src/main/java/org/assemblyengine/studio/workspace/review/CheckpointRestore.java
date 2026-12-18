package org.assemblyengine.studio.workspace.review;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.BackupFailed;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.RestoreApproval;
import org.assemblyengine.studio.workspace.editor.RestoredFiles;

/// Putting a checkpoint's files back, from the editor's agreement to reserve its tabs until the
/// tabs are reconciled with the restored files, and recovering a saved copy, which is such a
/// restore.
///
/// Review's files are reserved only after the editor has agreed, so a refusal leaves both free.
/// Once agreed, every path out, completed, interrupted or failed, ends both reservations.
final class CheckpointRestore {
  static final String CHANGED = "The open files changed or are busy. Review them before restoring.";

  /// Asks which saved copy to recover, or empty to cancel.
  @FunctionalInterface
  interface RecoveryChoice {
    Optional<Long> choose(List<CheckpointStore.Saved> saved);
  }

  /// Asks whether to make a recovery, showing what it writes and deletes.
  @FunctionalInterface
  interface RecoveryConfirmation {
    boolean confirm(CheckpointStore.Recovery recovery, long backup);
  }

  /// What a restore reads and changes of Review. All calls are made on the event thread.
  interface Review {
    /// Why no restore can start now, or null when one can.
    String blocked();

    /// The decision that asked for the restore is over.
    void endDecision();

    /// The site's file list after the restore.
    void published(DemoSite.Listing files);

    /// The restore was cut short; says what it did.
    void interrupted(String outcome, List<String> reloadFailures);

    /// Whether the failure is the decision's subject moving, which Review has already reported.
    boolean moved(Throwable failure);

    /// The restore ended, so Review's commands and waiting work can follow.
    void settled();

    /// Says what was restored and offers to recover the backup.
    void restored(boolean agent, String outcome, long backup, List<String> reloadFailures);
  }

  private final EditorPanel editor;
  private final CheckpointReview checkpoints;
  private final Supplier<Proposal> proposal;
  private final ReviewSteps steps;
  private final StatusBar status;
  private final Review review;
  private RecoveryChoice recoveryChoice;
  private RecoveryConfirmation recoveryConfirmation;
  private boolean closed;

  CheckpointRestore(
      EditorPanel editor,
      CheckpointReview checkpoints,
      Supplier<Proposal> proposal,
      ReviewSteps steps,
      StatusBar status,
      CheckpointDialogs dialogs,
      Review review) {
    this.editor = editor;
    this.checkpoints = checkpoints;
    this.proposal = proposal;
    this.steps = steps;
    this.status = status;
    this.review = review;
    recoveryChoice = dialogs::chooseSavedCopy;
    recoveryConfirmation = dialogs::confirmRecovery;
  }

  void recoveryForTest(RecoveryChoice choice, RecoveryConfirmation confirmation) {
    recoveryChoice = choice;
    recoveryConfirmation = confirmation;
  }

  /// Swing can dispatch another action during confirmation. Recheck ownership and the approved
  /// checkpoint before reserving the tabs. The store verifies the bytes on its worker.
  void restore(
      DecisionSubject subject,
      RestoreApproval approval,
      ProposalWork.Operation<CheckpointReview.Restored> operation,
      BiConsumer<CheckpointReview.Restored, List<String>> complete) {
    if (closed) return;
    var blocked = review.blocked();
    if (blocked == null
        && (!approval.covers(proposal.get().checkpoint()) || !editor.beginRestore(approval)))
      blocked = CHANGED;
    if (blocked != null) {
      review.endDecision();
      status.message(blocked);
      return;
    }
    steps.beginFileChange();
    steps.checkpointStep(
        subject,
        () -> checkpoints.restore(operation),
        result -> {
          editor.syncAfterRestore(
              RestoredFiles.from(result.applied()),
              approval.revisions(),
              false,
              failures -> {
                finish();
                review.published(result.files());
                result
                    .interruption()
                    .ifPresentOrElse(
                        interruption -> {
                          review.endDecision();
                          review.interrupted(interruption, failures);
                        },
                        () -> complete.accept(result, failures));
              });
        },
        this::failed);
  }

  private void failed(Throwable failure) {
    review.endDecision();
    finish();
    if (review.moved(failure)) return;
    // The backup must succeed before the store records a restore or changes the site files.
    if (failure instanceof BackupFailed backup) {
      steps.problem(
          "Studio couldn’t save a local backup. No site files changed.",
          "Check disk space and write access to the backup folder, then try again.",
          backup.getCause().toString(),
          null,
          null,
          null);
      return;
    }
    steps.problem(
        "Studio couldn’t restore these files. Review them again.",
        failure.toString(),
        null,
        null,
        null);
  }

  private void finish() {
    steps.endFileChange();
    editor.finishFileReconciliation();
    review.settled();
  }

  /// Lists the saved copies, lets the builder choose and confirm one, then puts it back after
  /// saving today's files as a copy of their own. It changes only local files.
  void recover() {
    var owner = proposal.get();
    steps.background(
        owner::savedCheckpoints,
        saved -> {
          if (saved.isEmpty()) {
            status.message(
                "No saved checkpoint to recover. Studio saves one each time it puts files back.");
            return;
          }
          var chosen = recoveryChoice.choose(saved);
          if (chosen.isEmpty()) return;
          steps.background(
              () -> proposal.get().pendingRecovery(chosen.get()), this::confirmRecovery);
        });
  }

  /// Asks to confirm the recovery, then restores it.
  void confirmRecovery(CheckpointStore.Recovery recovery) {
    var plan = recovery.plan();
    if (plan.empty()) {
      status.message("Your files already match checkpoint " + recovery.id() + ".");
      return;
    }
    var approval = new RestoreApproval(editor.openTabs(), plan, proposal.get().checkpoint());
    var unsaved = approval.unsaved();
    if (!unsaved.isEmpty()) {
      status.message(
          "Save or undo your edits to "
              + unsaved.stream().map(Path::toString).collect(Collectors.joining(", "))
              + " before recovering checkpoint "
              + recovery.id()
              + ".");
      return;
    }
    if (!recoveryConfirmation.confirm(recovery, proposal.get().nextNumber())) return;
    restore(
        null,
        approval,
        () -> checkpoints.recover(proposal.get(), recovery),
        (result, failures) ->
            review.restored(
                false,
                "Checkpoint "
                    + recovery.id()
                    + " recovered. Your files from before are saved as checkpoint "
                    + result.backup()
                    + ".",
                result.backup(),
                failures));
  }

  /// A restore asked for after close does nothing.
  void close() {
    closed = true;
  }
}
