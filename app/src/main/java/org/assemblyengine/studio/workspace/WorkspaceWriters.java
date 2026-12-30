package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/// A window can disappear before its last annotation write or agent process ends. Retain those
/// barriers by canonical root across window replacement, including any unconfirmed shutdown.
public final class WorkspaceWriters {
  private final ConcurrentHashMap<Path, CompletableFuture<Void>> writers =
      new ConcurrentHashMap<>();

  public void track(Path root, CompletableFuture<Void> shutdown) {
    var pending = writers.merge(root, shutdown, CompletableFuture::allOf);
    pending.thenRun(() -> writers.remove(root, pending));
  }

  CompletableFuture<Void> awaiting(Path root) {
    return writers.getOrDefault(root, CompletableFuture.completedFuture(null)).copy();
  }
}
