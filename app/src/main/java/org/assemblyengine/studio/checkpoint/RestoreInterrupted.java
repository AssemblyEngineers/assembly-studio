package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;

/// An I/O failure after one or more restore steps were confirmed. The cause is the original
/// failure. A recorded restore leaves its journal pending for recovery.
public final class RestoreInterrupted extends IOException {
  private final Restoration completed;

  RestoreInterrupted(Restoration completed, IOException cause) {
    super(cause.getMessage(), cause);
    this.completed = completed;
  }

  /// The restore steps confirmed before the failure. A mutation that throws is excluded because a
  /// journaled retry must check its outcome on disk.
  public Restoration completed() {
    return completed;
  }
}
