package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Replay;
import org.jspecify.annotations.Nullable;

/// Which checkpoint folders stay on disk. A folder survives only while the store's state or restore
/// record names it, or editor history holds a lease on it; [#sweep] removes every other one.
///
/// Leases are counted: each [#pin] needs its own [#release]. They live only as long as the store
/// object, since the editor history that takes them does too.
///
/// Not locked: the store calls it only under its own lock.
final class CheckpointRetention {
  /// Whether the store's own files name the checkpoint folder `name`.
  interface Named {
    /// @param id the folder's number, or -1 when its name is not a number
    boolean names(String name, long id);
  }

  private final Path checkpoints;
  private final Map<Long, Integer> pins = new HashMap<>();
  // Only a published draft taken directly from a leased checkpoint can return to it.
  private final Map<Long, Checkpoint> draftBases = new HashMap<>();

  CheckpointRetention(Path checkpoints) {
    this.checkpoints = checkpoints;
  }

  /// Leases both sides of `replay` for editor history.
  void pin(Replay replay) {
    pins.merge(replay.before().id(), 1, Integer::sum);
    pins.merge(replay.after().id(), 1, Integer::sum);
  }

  void rememberDraft(Checkpoint draft, Checkpoint base) {
    if (pins.containsKey(base.id()) && draft.sameFiles(base)) draftBases.put(draft.id(), base);
  }

  @Nullable Checkpoint draftBase(Checkpoint draft) {
    return draftBases.get(draft.id());
  }

  /// Returns one lease on each side of `replay`. Releasing a side with no lease does nothing.
  void release(Replay replay) {
    for (long id : new long[] {replay.before().id(), replay.after().id()}) {
      pins.computeIfPresent(id, (_, count) -> count == 1 ? null : count - 1);
      if (!pins.containsKey(id)) draftBases.values().removeIf(base -> base.id() == id);
    }
  }

  /// Removes every checkpoint folder neither `named` nor a lease keeps, left by an undone accept, a
  /// forgotten checkpoint or a crash before the state was written. A folder that cannot be listed
  /// or removed stays; it is wasted space, and the next sweep tries again.
  void sweep(Named named) {
    if (!Files.isDirectory(checkpoints)) return;
    try (Stream<Path> children = Files.list(checkpoints)) {
      for (var child : children.toList()) {
        var name = child.getFileName().toString();
        long id = parseCheckpointId(name);
        if (!pins.containsKey(id) && !named.names(name, id)) {
          draftBases.remove(id);
          StoreFiles.deleteTree(child);
        }
      }
    } catch (IOException unreadable) {
      // What is left is wasted space and nothing else; the next sweep tries again.
    }
  }

  private static long parseCheckpointId(String value) {
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      return -1;
    }
  }
}
