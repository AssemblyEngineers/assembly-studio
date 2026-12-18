package org.assemblyengine.studio.checkpoint;

/// Reaches the checkpoint package's package-private seams from tests in other packages, so the
/// seams stay out of the public surface the workspace uses.
public final class CheckpointTestHooks {
  private CheckpointTestHooks() {}

  /// Makes `store` change the site's files through `writes`, for a test that fails a restore
  /// partway in a store a proposal opened.
  public static void replaceWrites(CheckpointStore store, FileWrites writes) {
    store.replaceWritesForTest(writes);
  }
}
