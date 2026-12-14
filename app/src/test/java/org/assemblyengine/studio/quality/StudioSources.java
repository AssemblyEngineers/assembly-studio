package org.assemblyengine.studio.quality;

import java.nio.file.Path;
import java.util.List;

/// Rules for production UI code apply equally to the desktop and the shared library.
final class StudioSources {
  private StudioSources() {}

  static List<Path> roots() {
    var root = Path.of(System.getProperty("studio.root"));
    return List.of(root.resolve("src/main/java"), root.resolve("app/src/main/java"));
  }
}
