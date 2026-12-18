package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;

/// The editor's report to the workspace of what it did to the site's files.
///
/// File operations, renames, block moves, solves and workspace edits all write the site's files,
/// and each of them reports here rather than to the editor that owns it. Every report is made on
/// the event thread: the workers that write hand their results back there first.
final class DiskActivity {
  // Review already reports an agent turn's writes against the builder's edits.
  private BooleanSupplier ownedElsewhere = () -> false;
  private Consumer<SiteDiskChange> diskChanged = change -> {};
  private Runnable filesChanged = () -> {};

  /// Sets who hears of editor disk activity. A later call replaces the listener.
  void onSiteDiskChange(Consumer<SiteDiskChange> listener) {
    diskChanged = listener;
  }

  /// Sets what is told, on the event thread, when an undo or redo removed or made a file, so the
  /// site's file list is read again.
  void onSiteFilesChanged(Runnable told) {
    filesChanged = told;
  }

  /// Sets what says whether another owner, such as Review, reports the disk's changes now.
  void ownedElsewhere(BooleanSupplier owned) {
    ownedElsewhere = owned;
  }

  boolean ownedElsewhere() {
    return ownedElsewhere.getAsBoolean();
  }

  /// Something may have changed on disk, but the writer cannot say what.
  void recheck() {
    diskChanged.accept(SiteDiskChange.Recheck.REQUIRED);
  }

  /// The named files may have changed on disk.
  void recheck(List<Path> paths) {
    diskChanged.accept(new SiteDiskChange.Recheck(paths));
  }

  /// The editor wrote the named files. Nothing is reported for none.
  void written(List<Path> paths) {
    if (!paths.isEmpty()) diskChanged.accept(new SiteDiskChange.Written(paths));
  }

  /// An undo or redo removed or made a file.
  void filesChanged() {
    filesChanged.run();
  }
}
