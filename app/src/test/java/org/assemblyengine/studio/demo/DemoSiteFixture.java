package org.assemblyengine.studio.demo;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer;

/// Builds a local workspace model backed by a test's language server.
public final class DemoSiteFixture {
  private DemoSiteFixture() {}

  /// The caller supplies the site root and its initial relative design paths in editor order.
  /// Keeping the supplied paths and server intact lets replies refer to the same files Studio sees.
  public static DemoSite localWithFakeLanguage(
      Path root, LanguageServer language, List<Path> designFiles) {
    return new DemoSite(root, language, false, designFiles);
  }
}
