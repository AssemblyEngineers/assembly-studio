package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;

/// The editor's report of what it did to the site's files, to the workspace and to the engine.
///
/// File operations, renames, block moves, solves and workspace edits all write the site's files,
/// and each of them reports here rather than to the editor that owns it. Every report is made on
/// the event thread: the workers that write hand their results back there first.
///
/// The engine hears of a write here, at once, rather than from the site watcher, which polls. It
/// hears only once the open tabs hold the text written: a check of new disk text beside an older
/// open buffer would report findings for a design that never existed.
final class DiskActivity {
  private final LanguageServer engine;
  // Review already reports an agent turn's writes against the builder's edits.
  private BooleanSupplier ownedElsewhere = () -> false;
  private Consumer<SiteDiskChange> diskChanged = change -> {};
  private Runnable filesChanged = () -> {};

  DiskActivity(LanguageServer engine) {
    this.engine = engine;
  }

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

  /// The editor wrote the named files, and the open tabs already hold their text. The engine hears
  /// first, so whatever the workspace does next sees the check the write started. Nothing is
  /// reported for none.
  void written(List<Path> paths) {
    if (paths.isEmpty()) return;
    engine.filesWritten(paths);
    diskChanged.accept(new SiteDiskChange.Written(paths));
  }

  /// The editor wrote the named files as part of a change that is not whole yet: a restore whose
  /// open tabs still have to reload, or the first half of a block move. Only the workspace hears
  /// now; the writer calls [#reportToEngine] once the change is whole.
  void writtenNotYetReported(List<Path> paths) {
    if (!paths.isEmpty()) diskChanged.accept(new SiteDiskChange.Written(paths));
  }

  /// Tells the engine of files the editor wrote, once the open tabs hold their text and the change
  /// is whole, so its check never sees a design that never existed. Leave out a save of an open
  /// document, which the engine already heard of.
  void reportToEngine(List<Path> paths) {
    if (!paths.isEmpty()) engine.filesWritten(paths);
  }

  /// An undo or redo removed or made a file.
  void filesChanged() {
    filesChanged.run();
  }
}
