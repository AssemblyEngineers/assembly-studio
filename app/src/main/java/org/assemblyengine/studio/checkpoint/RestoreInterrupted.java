package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.util.OptionalLong;
import org.assemblyengine.studio.checkpoint.CheckpointStore.AppliedRestore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;

/// An I/O failure after one or more restore steps were confirmed. The cause is the original
/// failure. A recorded restore leaves its journal pending for recovery.
public final class RestoreInterrupted extends IOException {
  private final AppliedRestore applied;
  private final long backup;

  RestoreInterrupted(Checkpoint source, Restoration completed, long backup, IOException cause) {
    super(cause.getMessage(), cause);
    this.applied = new AppliedRestore(source, completed);
    this.backup = backup;
  }

  /// The restore steps confirmed before the failure. A mutation that throws is excluded because a
  /// journaled retry must check its outcome on disk.
  public Restoration completed() {
    return applied.plan();
  }

  /// The checkpoint supplies the saved editor baseline for the confirmed writes.
  public AppliedRestore applied() {
    return applied;
  }

  /// The number of the saved copy from before the restore, when the operation made one.
  public OptionalLong backup() {
    return backup == 0 ? OptionalLong.empty() : OptionalLong.of(backup);
  }
}
