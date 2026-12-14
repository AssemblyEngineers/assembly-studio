package org.assemblyengine.studio;

import java.time.Duration;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/// JUnit deletes TempDir resources after these callbacks. Closing a workspace only asks its engine
/// to stop, and the engine's processes write scene tiles into the site until they end, so every
/// closed engine must have ended here or the deletion meets a file written while it runs.
public final class EngineExitGuard implements AfterEachCallback, AfterAllCallback {
  // A closed engine is killed two seconds after its polite shutdown; this leaves time for the kill.
  private static final Duration BOUND = Duration.ofSeconds(5);

  @Override
  public void afterEach(ExtensionContext context) {
    LiveLanguageServer.awaitClosed(BOUND);
  }

  @Override
  public void afterAll(ExtensionContext context) {
    LiveLanguageServer.awaitClosed(BOUND);
  }
}
