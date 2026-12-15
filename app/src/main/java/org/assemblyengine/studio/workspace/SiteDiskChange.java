package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;

/// A local writer's report to the workspace about the site's saved inputs.
sealed interface SiteDiskChange {
  /// Site-relative files and folders the writer changed.
  record Written(List<Path> paths) implements SiteDiskChange {
    public Written {
      paths = List.copyOf(paths);
    }
  }

  /// The writer cannot establish the changed paths or whether their contents differ.
  enum Recheck implements SiteDiskChange {
    REQUIRED
  }
}
