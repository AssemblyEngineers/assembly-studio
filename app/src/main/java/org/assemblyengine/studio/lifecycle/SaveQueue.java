package org.assemblyengine.studio.lifecycle;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/// Serializes accepted settings writes without making their callers or unrelated site reads wait.
public final class SaveQueue {
  @FunctionalInterface
  public interface Write {
    void run() throws IOException;
  }

  private final Executor worker;
  private final ConcurrentHashMap<Path, CompletableFuture<Void>> pending =
      new ConcurrentHashMap<>();

  public SaveQueue(String workerName) {
    worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().name(workerName, 0).factory());
  }

  public synchronized CompletableFuture<Void> enqueue(Path file, Write write) {
    var result = new CompletableFuture<Void>();
    pending.put(file, result);
    worker.execute(() -> {
      try {
        write.run();
        result.complete(null);
      } catch (IOException | RuntimeException failure) {
        result.completeExceptionally(failure);
      } finally {
        pending.remove(file, result);
      }
    });
    return result.copy();
  }

  /// An opening window needs only the preceding saves of the same file.
  public CompletableFuture<Void> forFile(Path file) {
    var last = pending.get(file);
    return last == null
        ? CompletableFuture.completedFuture(null)
        : last.handle((ignored, failed) -> null);
  }

  /// Captures the writes that are already accepted. Failures are reported by their original
  /// callers.
  public CompletableFuture<Void> flush() {
    return CompletableFuture.allOf(pending.values().toArray(CompletableFuture<?>[]::new))
        .handle((ignored, failed) -> null);
  }
}
