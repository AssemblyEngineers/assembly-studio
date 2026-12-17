package org.assemblyengine.studio.workspace.editor;

import java.util.OptionalLong;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.checkpoint.RestoreInterrupted;

/// Describes the part that actually reached disk. A stopped restore is never a completed decision.
public final class RestoreSummary {
  private RestoreSummary() {}

  public static String stopped(RestoreConflict conflict) {
    return "Restore stopped at "
        + conflict.path()
        + ". Studio couldn’t confirm that the file still matched your review. "
        + conflictProgress(changedFiles(conflict.completed()))
        + savedCopy(conflict.backup());
  }

  public static String stopped(RestoreInterrupted interruption) {
    int changed = changedFiles(interruption.completed());
    return "Restore stopped after a file error. Studio confirmed "
        + changed
        + (changed == 1 ? " file change." : " file changes.")
        + savedCopy(interruption.backup())
        + " Reopen the site so Studio can check whether it can finish the restore.";
  }

  private static int changedFiles(Restoration completed) {
    return completed.written().size() + completed.deleted().size();
  }

  private static String conflictProgress(int changed) {
    return switch (changed) {
      case 0 -> "No files changed.";
      case 1 -> "Studio changed 1 file before stopping.";
      default -> "Studio changed " + changed + " files before stopping.";
    };
  }

  private static String savedCopy(OptionalLong backup) {
    return backup.isPresent()
        ? " The earlier files are saved as checkpoint " + backup.getAsLong() + "."
        : "";
  }
}
