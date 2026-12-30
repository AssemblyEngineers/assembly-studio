package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import org.assemblyengine.studio.artifacts.ConversionPreview.Finding;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.WorldConversion;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.worldchange.PendingOperationStore;

/// The shell suspends opens before starting this worker. Closing the window only requests shutdown,
/// so the worker also waits for disk barriers and the actual serve process tree.
public final class ConversionSession implements WorldConversion.Session {
  private final StudioPreferences preferences;
  private final CompletableFuture<Void> closed;
  private final Consumer<WorldConversion.Layout> reopen;

  public ConversionSession(
      StudioPreferences preferences,
      CompletableFuture<Void> closed,
      Consumer<WorldConversion.Layout> reopen) {
    this.preferences = preferences;
    this.closed = closed;
    this.reopen = reopen;
  }

  @Override
  public void closeAndWait(Path root) throws IOException {
    try {
      closed.join();
      WorkspaceFrame.closeWrites(preferences.flushWrites()).completion().join();
    } catch (CompletionException failed) {
      throw new IOException("Studio couldn’t finish closing " + root, failed);
    }
    if (!LiveLanguageServer.awaitClosed(Duration.ofSeconds(10))
        || LiveLanguageServer.holdsSite(root))
      throw new IOException("Studio’s serve process may still be running for " + root);
  }

  @Override
  public List<Finding> refusals(Path root) throws IOException {
    try {
      return PendingOperationStore.unfinished(preferences.directory(), root).stream()
          .map(file ->
              new Finding(file.toString(), "Finish verifying the world operation in Studio first."))
          .toList();
    } catch (CompletionException unreadable) {
      throw new IOException(
          "Studio couldn’t check pending world operations for " + root, unreadable);
    }
  }

  @Override
  public void reopen(WorldConversion.Layout layout, WorldInspection.Result inspection) {
    reopen.accept(layout);
  }
}
