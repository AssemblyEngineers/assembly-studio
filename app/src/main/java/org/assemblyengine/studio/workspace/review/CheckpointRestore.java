package org.assemblyengine.studio.workspace.review;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.BackupFailed;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.RestoreApproval;
import org.assemblyengine.studio.workspace.editor.RestoreSummary;
import org.assemblyengine.studio.workspace.editor.RestoredFiles;

/// Putting a checkpoint's files back, from the editor's agreement to reserve its tabs until the
/// tabs are reconciled with the restored files, recovering a saved copy, which is such a restore,
/// and telling of a restore the last run of Studio did not finish.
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

  /// Says what a recovery put back and offers to recover the backup it saved. Called on the event
  /// thread.
  @FunctionalInterface
  interface Recovered {
    void recovered(String outcome, long backup, List<String> reloadFailures);
  }

  private final EditorPanel editor;
  private final CheckpointReview checkpoints;
  private final OpenReview review;
  private final ReviewReturn decisions;
  private final ReviewSteps steps;
  private final StatusBar status;
  private final Consumer<DemoSite.Listing> published;
  private final Runnable openWaiting;
  private final Supplier<String> blocked;
  private RecoveryChoice recoveryChoice;
  private RecoveryConfirmation recoveryConfirmation;
  private Consumer<String> notice;

  /// @param decisions ends the decision that asked for a restore
  /// @param published takes the site's file list after a restore
  /// @param openWaiting offers a job result that waited for Review, once a restore has ended
  /// @param blocked why no restore can start now, or null when one can; asked on the event thread
  CheckpointRestore(
      EditorPanel editor,
      CheckpointReview checkpoints,
      OpenReview review,
      ReviewReturn decisions,
      ReviewSteps steps,
      StatusBar status,
      CheckpointDialogs dialogs,
      Consumer<DemoSite.Listing> published,
      Runnable openWaiting,
      Supplier<String> blocked) {
    this.editor = editor;
    this.checkpoints = checkpoints;
    this.review = review;
    this.decisions = decisions;
    this.steps = steps;
    this.status = status;
    this.published = published;
    this.openWaiting = openWaiting;
    this.blocked = blocked;
    recoveryChoice = dialogs::chooseSavedCopy;
    recoveryConfirmation = dialogs::confirmRecovery;
    notice = dialogs::inform;
  }

  void recoveryForTest(RecoveryChoice choice, RecoveryConfirmation confirmation) {
    recoveryChoice = choice;
    recoveryConfirmation = confirmation;
  }

  /// Replaces how a finished restore is told, for a test with no window.
  void noticeForTest(Consumer<String> next) {
    notice = next;
  }

  /// Swing can dispatch another action during confirmation. Recheck ownership and the approved
  /// checkpoint before reserving the tabs. The store verifies the bytes on its worker.
  ///
  /// @param moved whether a failure is the decision's subject moving, which Review has already
  ///   reported
  void restore(
      DecisionSubject subject,
      RestoreApproval approval,
      ProposalWork.Operation<CheckpointReview.Restored> operation,
      BiConsumer<CheckpointReview.Restored, List<String>> complete,
      Predicate<Throwable> moved) {
    if (review.closed()) return;
    var why = blocked.get();
    if (why == null
        && (!approval.covers(review.proposal().checkpoint()) || !editor.beginRestore(approval)))
      why = CHANGED;
    if (why != null) {
      decisions.endDecision();
      status.message(why);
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
                published.accept(result.files());
                result
                    .interruption()
                    .ifPresentOrElse(
                        interruption -> {
                          decisions.endDecision();
                          interrupted(interruption, failures);
                        },
                        () -> complete.accept(result, failures));
              });
        },
        failure -> failed(failure, moved));
  }

  private void failed(Throwable failure, Predicate<Throwable> moved) {
    decisions.endDecision();
    finish();
    if (moved.test(failure)) return;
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
    // A refusal is in words for the builder, so it shows without opening Details.
    if (failure instanceof CheckpointStore.Refused) {
      steps.problem(
          "Studio couldn’t restore these files.",
          failure.getMessage(),
          failure.toString(),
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

  /// The restore ended, so Review's commands and waiting work can follow.
  private void finish() {
    steps.endFileChange();
    editor.finishFileReconciliation();
    review.refreshActions();
    review.changed();
    openWaiting.run();
  }

  /// Lists the saved copies, lets the builder choose and confirm one, then puts it back after
  /// saving today's files as a copy of their own. It changes only local files.
  void recover(Recovered told) {
    var owner = review.proposal();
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
              () -> review.proposal().pendingRecovery(chosen.get()),
              recovery -> confirmRecovery(recovery, told));
        });
  }

  /// Asks to confirm the recovery, then restores it.
  void confirmRecovery(CheckpointStore.Recovery recovery, Recovered told) {
    var plan = recovery.plan();
    if (plan.empty()) {
      status.message("Your files already match checkpoint " + recovery.id() + ".");
      return;
    }
    var approval = new RestoreApproval(editor.openTabs(), plan, review.proposal().checkpoint());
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
    if (!recoveryConfirmation.confirm(recovery, review.proposal().nextNumber())) return;
    restore(
        null,
        approval,
        () -> checkpoints.recover(review.proposal(), recovery),
        (result, failures) ->
            told.recovered(
                "Checkpoint "
                    + recovery.id()
                    + " recovered. Your files from before are saved as checkpoint "
                    + result.backup()
                    + "."
                    + result.notRestored(),
                result.backup(),
                failures),
        // A recovery has no decision subject, so nothing it does can be reported as one moving.
        failure -> false);
  }

  /// Says what became of a restore the last run of Studio did not finish, now that `opened` has
  /// finished or stopped it. Saying so once, here, is the only time the person hears of it.
  void reportStartup(Proposal opened, DemoSite.Listing files) {
    opened.recovered().ifPresent(restore -> recovered(opened, restore, files));
    opened
        .interruptedRestore()
        .ifPresent(stopped -> {
          stopped.applied().ifPresent(restore -> publishStartupFiles(restore, files));
          interrupted(RestoreSummary.stopped(stopped), List.of());
        });
  }

  private void recovered(
      Proposal opened, CheckpointStore.AppliedRestore restore, DemoSite.Listing files) {
    var done = restore.plan();
    var text =
        "Studio finished a restore that was cut short. It wrote "
            + count(done.written().size(), "file")
            + " and deleted "
            + count(done.deleted().size(), "file")
            + (opened.reopened() ? ". The proposal is open for review again." : ".");
    status.message("Finished a restore that was cut short.");
    publishStartupFiles(restore, files);
    notice.accept(text);
  }

  /// A restore was cut short; says what it did.
  private void interrupted(String outcome, List<String> reloadFailures) {
    var text = withReloadWarning(outcome, reloadFailures);
    status.message(text);
    notice.accept(text);
    if (review.isOpen()) review.stale();
  }

  private void publishStartupFiles(CheckpointStore.AppliedRestore restore, DemoSite.Listing files) {
    published.accept(files);
    editor.syncAfterStartup(
        RestoredFiles.from(restore),
        failures -> {
          if (!failures.isEmpty())
            status.message(
                "The files were restored, but Studio couldn’t reload "
                    + String.join(", ", failures));
        });
  }

  /// Reload can fail after the copy is saved. Both outcomes are said together.
  static String withReloadWarning(String outcome, List<String> reloadFailures) {
    if (reloadFailures.isEmpty()) return outcome;
    return outcome + " Studio couldn’t reload " + String.join(", ", reloadFailures);
  }

  private static String count(int number, String noun) {
    return number + " " + noun + (number == 1 ? "" : "s");
  }
}
