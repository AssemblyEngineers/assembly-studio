package org.assemblyengine.studio;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirDeletionStrategy;

/// Deletes a test's temporary folder. A real engine stops writing when Studio kills it. A session
/// of a shared engine runs on threads, which can finish the file they are writing after the session
/// has ended, so its folder is deleted again until nothing is left.
public final class SharedEngineFolders implements TempDirDeletionStrategy {
  private static final long PATIENCE = Duration.ofSeconds(30).toNanos();

  @Override
  public DeletionResult delete(
      Path folder, AnnotatedElementContext element, ExtensionContext context) throws IOException {
    long started = System.nanoTime();
    var result = Standard.INSTANCE.delete(folder, element, context);
    while (SharedEngine.inUse()
        && !result.isSuccessful()
        && System.nanoTime() - started < PATIENCE) {
      try {
        Thread.sleep(50);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return result;
      }
      result = Standard.INSTANCE.delete(folder, element, context);
    }
    return result;
  }
}
