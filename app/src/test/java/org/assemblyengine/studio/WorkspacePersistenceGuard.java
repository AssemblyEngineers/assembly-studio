package org.assemblyengine.studio;

import java.awt.EventQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.WorkspaceFrame;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/// JUnit deletes TempDir resources after these callbacks, so queued saves must settle here.
public final class WorkspacePersistenceGuard implements AfterEachCallback, AfterAllCallback {
  @Override
  public void afterEach(ExtensionContext context) throws Exception {
    drain();
  }

  @Override
  public void afterAll(ExtensionContext context) throws Exception {
    drain();
  }

  private static void drain() throws Exception {
    // Disposal can be posted by a test or a window close event. Fence Swing before taking the
    // same snapshot of accepted disk writes as the application takes during Quit.
    CompletableFuture.runAsync(() -> {}, EventQueue::invokeLater)
        .thenCompose(ignored ->
            WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites()).completion())
        .get(8, TimeUnit.SECONDS);
  }
}
