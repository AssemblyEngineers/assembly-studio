package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import org.jspecify.annotations.Nullable;

/// A restore target that no longer holds the version the restore was approved against, or can no
/// longer be written safely. The restore stops at it as a conflict rather than an interruption.
final class TargetChanged extends IOException {
  private final String path;

  TargetChanged(String path, @Nullable IOException cause) {
    super(path, cause);
    this.path = path;
  }

  /// The site-relative path of the target that changed.
  String path() {
    return path;
  }
}
