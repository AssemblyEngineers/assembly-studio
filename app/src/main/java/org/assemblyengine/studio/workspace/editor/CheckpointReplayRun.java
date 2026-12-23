package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.checkpoint.RestoreInterrupted;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.workspace.editor.EditorFileOperations.DiskRead;
import org.assemblyengine.studio.workspace.editor.EditorFileOperations.OpenDocument;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;

/// One undo or redo of an accepted proposal, replayed from its checkpoint.
///
/// The replay writes on the editor's file thread and is published on the event thread. The editor
/// is held from the moment the targets are captured until the shared history has published its
/// drafts, so no file command or format can start against a half-restored site.
final class CheckpointReplayRun {
  /// What a replay needs of the editor that runs it. All calls are made on the event thread.
  interface Host {
    /// Takes a tab whose file the replay deleted out of the strip.
    void unmount(Tab tab);

    /// Reports the restored files and reloads their tabs, then answers `done` with failures.
    void syncAfterRestore(
        RestoredFiles files,
        TabRevisions approved,
        boolean keepHistory,
        Consumer<List<String>> done);

    /// Tells the builder what the shared history could not do.
    void report(String text);

    /// The files that something beside the tabs has unsaved work on.
    List<Path> unsavedBeside();

    /// Makes writes from beside the tabs wait until [#releaseBeside].
    void holdBeside();

    /// Lets those writes go on, and has the files read again.
    void releaseBeside();
  }

  private record Replay(
      CheckpointStore.Restoration restored, String problem, CheckpointStore.PendingReplay pending) {
    static Replay failed(Throwable failure, CheckpointStore.PendingReplay pending) {
      var completed = failure instanceof RestoreInterrupted stopped ? stopped.completed() : null;
      var problem =
          failure.getMessage() == null
              ? "This acceptance could not be replayed."
              : failure.getMessage();
      return new Replay(completed, problem, pending);
    }
  }

  private final DesignHistory history;
  private final OpenFiles files;
  private final EditorFileQueue queue;
  private final EditorFileOperations fileOperations;
  private final EditorGate gate;
  private final WorkspaceEditing editing;
  private final TabBuffers buffers;
  private final Host host;

  CheckpointReplayRun(
      DesignHistory history,
      OpenFiles files,
      EditorFileQueue queue,
      EditorFileOperations fileOperations,
      EditorGate gate,
      WorkspaceEditing editing,
      TabBuffers buffers,
      Host host) {
    this.history = history;
    this.files = files;
    this.queue = queue;
    this.fileOperations = fileOperations;
    this.gate = gate;
    this.editing = editing;
    this.buffers = buffers;
    this.host = host;
  }

  /// Replays `decision` backward, or forward when `redo`, and answers `done` with why it stopped,
  /// or null. A tab with edits the history cannot keep refuses the replay before anything starts.
  void start(
      Proposal proposal,
      Proposal.Acceptance decision,
      boolean redo,
      CheckpointStore.Discard discard,
      Consumer<String> done) {
    var retry = history.checkpointReplayContinuation();
    var painted = host.unsavedBeside();
    for (var change : decision.files().changes())
      if (painted.contains(Path.of(change.path()))) {
        done.accept(refusal(decision, redo, change.path()));
        return;
      }
    var targets = new HashMap<String, OpenDocument>();
    for (var change : decision.files().changes()) {
      var path = Path.of(change.path());
      var tab = files.tab(path);
      if (tab == null) continue;
      if (OpenFiles.dirty(tab) && !history.retainVisibleReplayDraft(tab.editor, redo)) {
        done.accept(refusal(decision, redo, change.path()));
        return;
      }
      targets.put(change.path(), OpenDocument.capture(tab));
    }
    // A replay may advance the saved baseline under a draft that stays in its editor.
    var approved =
        TabRevisions.capture(
            files.all().stream()
                .filter(tab ->
                    retry == null
                        ? !history.retainsVisibleReplayDraft(tab.editor.file())
                        : !OpenFiles.dirty(tab))
                .toList());
    // Reserve the editor and keep typing out of the tabs until the replay is published.
    gate.setBusy(true);
    editing.tabsEditable(false);
    host.holdBeside();
    queue.submit(deliver -> {
      var replay = restore(proposal, decision, redo, discard, retry);
      var observations =
          replay.problem() == null
              ? List.<DiskRead>of()
              : EditorFileOperations.readRefusedReplay(targets, replay.restored());
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> publish(decision, redo, approved, replay, observations, done));
    });
  }

  private static String refusal(Proposal.Acceptance decision, boolean redo, String file) {
    return "Studio can’t "
        + (redo ? "redo" : "undo")
        + " "
        + DesignHistory.acceptanceTitle(decision)
        + " because "
        + file
        + " has changed. Your changes are kept.";
  }

  private static Replay restore(
      Proposal proposal,
      Proposal.Acceptance decision,
      boolean redo,
      CheckpointStore.Discard discard,
      CheckpointStore.PendingReplay retry) {
    try {
      return new Replay(
          proposal.replayAcceptanceForHistory(decision, redo, discard, retry), null, null);
    } catch (CheckpointStore.PendingReplay pending) {
      return Replay.failed(pending.failure(), pending);
    } catch (RestoreConflict stopped) {
      return new Replay(stopped.completed(), RestoreSummary.stopped(stopped), null);
    } catch (IOException | RuntimeException refused) {
      return Replay.failed(refused, null);
    }
  }

  private void publish(
      Proposal.Acceptance decision,
      boolean redo,
      TabRevisions approved,
      Replay replay,
      List<DiskRead> observations,
      Consumer<String> done) {
    history.checkpointReplayJournal(replay.pending());
    fileOperations.showRefusedReplay(observations);
    if (replay.restored() == null) {
      finish(done, replay.problem());
      return;
    }
    var source = redo ? decision.files().after() : decision.files().before();
    var restored =
        RestoredFiles.from(new CheckpointStore.AppliedRestore(source, replay.restored()));
    var approval = reconcileTabs(restored, approved, replay.problem() == null);
    restored.deleted().forEach(file -> history.replayedRevision(file, null));
    host.syncAfterRestore(
        restored,
        approval,
        true,
        failures -> {
          // Reloading the tabs told the engine of the restored files.
          if (!failures.isEmpty())
            host.report(
                "The files were restored, but Studio couldn’t reload "
                    + String.join("; ", failures));
          finish(done, replay.problem());
        });
  }

  private TabRevisions reconcileTabs(
      RestoredFiles restored, TabRevisions approved, boolean completed) {
    var reopened =
        history.reopenReplayEditors(
            restored.written().keySet(), DesignHistory.ReopenReason.RECREATED);
    if (completed) {
      for (var tab : List.copyOf(files.all())) {
        if (approved.includes(tab)
            && restored.deleted().contains(tab.editor.file())
            && history.shouldPark(tab.editor)) park(tab);
      }
    } else history.checkpointReplayStopped(restored);
    // After a partial undo, the deleted file must stay open for immediate draft recovery.
    return TabRevisions.capture(
        files.all().stream()
            .filter(tab -> approved.includes(tab) || reopened.contains(tab.editor))
            .filter(tab -> !deletesDraft(restored, tab))
            .toList());
  }

  private boolean deletesDraft(RestoredFiles restored, Tab tab) {
    var file = tab.editor.file();
    return restored.deleted().contains(file) && history.hasReplayDraft(file);
  }

  /// Replay confirmed deletion. Publish it before the draft can reopen against a recreated file.
  private void park(Tab tab) {
    history.parkDeletedDraft(tab.editor, _ -> buffers.reopen(tab));
    tab.buffer.removedDuringEdit();
    host.unmount(tab);
  }

  private void finish(Consumer<String> done, String problem) {
    // The shared history still has to publish its drafts into the reconciled editors.
    try {
      done.accept(problem);
    } finally {
      gate.setBusy(false);
      editing.tabsEditable(true);
      host.releaseBeside();
      gate.changed();
    }
  }
}
