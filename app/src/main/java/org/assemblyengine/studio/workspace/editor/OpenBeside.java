package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The files of a site that something beside the editor's tabs holds open and may write: the kit
/// grids. A grid and a tab must never write over each other, so a grid keeps its file from opening
/// as text, and an operation that writes the site's files waits for the grid's unsaved work, holds
/// its painting and saving while it runs, and has it read the file again. The editor also asks for
/// that reading whenever its own tabs follow the disk. Called on the event thread.
public interface OpenBeside {
  /// Whether one holds this document, by canonical path, so that it opens no text tab now.
  ///
  /// @param asked whether the builder asked for this file, as opposed to a restored tab
  default boolean claim(Path document, boolean asked) {
    return false;
  }

  /// The files with work not yet on disk or being written, relative to the site.
  default List<Path> unsaved() {
    return List.of();
  }

  /// The files whose unsaved work a restore may drop once the builder has agreed, relative to the
  /// site, each with the revision of that work.
  default Map<Path, Long> droppable() {
    return Map.of();
  }

  /// Drops the unsaved work on files a restore has just written or deleted, which the builder
  /// agreed to lose. Those written are read again by the next [#reread].
  default void drop(Set<Path> written, Set<Path> deleted) {}

  /// Makes painting and saving wait, for the reason given, until [#release].
  default void hold(String reason) {}

  default void release() {}

  /// Reads again each file the disk no longer agrees with.
  default void reread() {}
}
