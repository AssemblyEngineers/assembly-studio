package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.checkpoint.RestoreConflict;

/// Describes the part that actually reached disk. A stopped restore is never a completed decision.
final class RestoreSummary {
  private RestoreSummary() {}

  static String stopped(RestoreConflict conflict) {
    var completed = conflict.completed();
    int changed = completed.written().size() + completed.deleted().size();
    String progress =
        switch (changed) {
          case 0 -> "No files changed.";
          case 1 -> "Studio changed 1 file before stopping.";
          default -> "Studio changed " + changed + " files before stopping.";
        };
    String backup =
        conflict.backup().isPresent()
            ? " The earlier files are saved as checkpoint " + conflict.backup().getAsLong() + "."
            : "";
    return "Restore stopped at "
        + conflict.path()
        + ". Studio couldn’t confirm that the file still matched your review. "
        + progress
        + backup;
  }
}
