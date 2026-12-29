package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.studio.checkpoint.CheckpointStore.AppliedRestore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.jspecify.annotations.Nullable;

/// A restore stopped at a target whose approved version could no longer be verified. The paths
/// already applied can be reconciled with the editor, and the saved copy can be recovered.
public final class RestoreConflict extends IOException {
  private final String path;
  private final @Nullable Checkpoint source;
  private final Restoration completed;
  private final long backup;

  RestoreConflict(
      String path,
      @Nullable Checkpoint source,
      Restoration completed,
      long backup,
      @Nullable IOException cause) {
    super(
        "The restore stopped because Studio couldn’t verify the reviewed version of " + path + ".",
        cause);
    this.path = Objects.requireNonNull(path);
    this.source = source;
    this.completed = Objects.requireNonNull(completed);
    this.backup = backup;
  }

  /// The site-relative path where the restore stopped.
  public String path() {
    return path;
  }

  /// The parts of the restore completed before the conflict.
  public Restoration completed() {
    return completed;
  }

  /// Only the session that discovered the conflict can publish the completed files. A saved
  /// conflict describes old writes and must never replace the editor's current baseline.
  public Optional<AppliedRestore> applied() {
    return Optional.ofNullable(source).map(checkpoint -> new AppliedRestore(checkpoint, completed));
  }

  /// The number of the saved copy from before this restore, when the operation made one.
  public OptionalLong backup() {
    return backup == 0 ? OptionalLong.empty() : OptionalLong.of(backup);
  }
}
