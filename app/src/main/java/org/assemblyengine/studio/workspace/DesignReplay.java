package org.assemblyengine.studio.workspace;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// Runs Undo and Redo of the site's last design edit, and says what happened.
///
/// [DesignHistory] decides which step runs and whether it can. This says the outcome in the status
/// bar, and a refusal also in the preview and the Inspector, where the builder is looking. A replay
/// that ends after the window closes still answers its caller, and changes nothing in the window.
final class DesignReplay {
  private static final String UNDO = "edit.undo-workspace-edit";
  private static final String REDO = "edit.redo-workspace-edit";

  private final EditorPanel editor;
  private final AnnotationsPanel annotations;
  private final ElementInspector inspector;
  private final DesignMessages messages;
  private final StatusBar status;
  private final Runnable replayed;
  private boolean closed;

  /// @param editor holds the design history and runs its steps
  /// @param annotations an annotation being saved, which holds back a replay
  /// @param inspector rereads the element after a step changes it
  /// @param messages says why a replay was refused, in the preview and the Inspector
  /// @param replayed runs after each replay, whatever its outcome, to update what is available
  DesignReplay(
      EditorPanel editor,
      AnnotationsPanel annotations,
      ElementInspector inspector,
      DesignMessages messages,
      StatusBar status,
      Runnable replayed) {
    this.editor = editor;
    this.annotations = annotations;
    this.inspector = inspector;
    this.messages = messages;
    this.status = status;
    this.replayed = replayed;
  }

  void bind(CommandBindings commands) {
    commands.bind(UNDO, this::undo, () -> unavailableReason(false));
    commands.bind(REDO, this::redo, () -> unavailableReason(true));
  }

  /// @return why the undo changed nothing, or empty when it ran
  CompletableFuture<Optional<String>> undo() {
    return replay(false);
  }

  /// @return why the redo changed nothing, or empty when it ran
  CompletableFuture<Optional<String>> redo() {
    return replay(true);
  }

  /// Leaves the window alone when a replay still running ends.
  void close() {
    closed = true;
  }

  private @Nullable String unavailableReason(boolean redo) {
    return annotations.saving()
        ? "Wait for the annotation to be saved."
        : editor.designHistoryReason(redo);
  }

  private CompletableFuture<Optional<String>> replay(boolean redo) {
    String outcome = outcome(redo);
    return editor
        .replayDesign(redo)
        .thenApply(refusal -> {
          if (!closed) {
            if (refusal.isEmpty()) inspector.refresh();
            status.message(refusal.orElse(outcome));
            // The status line is easy to miss, so the refusal also shows where the builder is
            // looking: in the preview and the Inspector.
            if (refusal.isPresent() && !EditorPanel.UNDO_CANCELED.equals(refusal.get()))
              messages.refuse(refusal.get());
            else messages.clearRefusal();
            replayed.run();
          }
          return refusal;
        });
  }

  /// What the status line says once the step has run, named before it runs.
  private String outcome(boolean redo) {
    String name = editor.historyName(redo, true);
    int separator = name.indexOf(' ');
    String named = editor.historyOutcome(redo);
    return named != null
        ? named
        : separator < 0
            ? name + " complete."
            : (redo ? "Redid “" : "Undid “") + name.substring(separator + 1) + "”.";
  }
}
