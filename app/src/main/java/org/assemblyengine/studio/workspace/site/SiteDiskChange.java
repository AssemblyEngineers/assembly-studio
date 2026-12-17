package org.assemblyengine.studio.workspace.site;

import java.nio.file.Path;
import java.util.List;

/// A local writer's report to the workspace about the site's saved inputs.
public sealed interface SiteDiskChange {
  List<Path> paths();

  /// Site-relative files and folders the writer changed.
  record Written(List<Path> paths) implements SiteDiskChange {
    public Written {
      paths = List.copyOf(paths);
    }
  }

  /// The named paths may have changed. An empty list means the writer could not identify them.
  record Recheck(List<Path> paths) implements SiteDiskChange {
    public static final Recheck REQUIRED = new Recheck(List.of());

    public Recheck {
      paths = List.copyOf(paths);
    }
  }
}
