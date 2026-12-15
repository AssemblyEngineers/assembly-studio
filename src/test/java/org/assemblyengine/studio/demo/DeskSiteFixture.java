package org.assemblyengine.studio.demo;

import java.nio.file.Path;
import org.assemblyengine.studio.lsp.LanguageServer;

public final class DeskSiteFixture {
  private DeskSiteFixture() {}

  public static DemoSite local(Path root, LanguageServer language) {
    return new DemoSite(root, language, false, DemoSite.scanFiles(root));
  }
}
