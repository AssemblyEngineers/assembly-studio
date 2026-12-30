package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// What creating a design file, and moving a block into one, need of the editor: its open text, its
/// off-thread file access and its move of a block between tabs. The editor is the one in Studio.
public interface DesignFileEditing {
  /// Whether the editor is saving, reloading, formatting or opening a file now.
  boolean isBusy();

  /// Why a file command must wait now, or null when the editor is not busy. Every command that may
  /// not start beside a save, reload, format or open gives this reason, in these words.
  default @Nullable String busyReason() {
    return isBusy() ? "Wait for the current file operation." : null;
  }

  /// Opens `file` in a tab, or selects the tab that has it.
  void open(Path file);

  /// The text of an open tab, read without the engine or the disk.
  Optional<String> openDesignText(Path file);

  /// Runs `work` off the event thread with the site's other file operations, then gives its result
  /// to `done` on the event thread.
  <T> void siteIo(Supplier<T> work, Consumer<T> done);

  /// What moving the block a finding names would save, captured now.
  EditorPanel.MoveOffer offerMove(BlockMove.Finding finding, @Nullable Path existing);

  /// Moves the block `offer` names to `destination`, unless `unavailable` gives a reason first.
  void moveBlock(
      EditorPanel.MoveOffer offer,
      BlockMove.Destination destination,
      Supplier<@Nullable String> unavailable,
      Consumer<BlockMove.Outcome> done);
}
