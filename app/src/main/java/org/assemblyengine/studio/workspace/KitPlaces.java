package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;

/// Where a window opens kit files, and what it asks the builder about them.
///
/// @param panes where each open kit's pane is listed
/// @param dock shows a kit's pane
/// @param window what the kit file picker opens over
/// @param commands the window's commands and status line
/// @param refreshAvailability asks every surface that offers a command to say again whether it can
///   run
/// @param decideConflict what to do with a kit file that changed on disk under unsaved painting
/// @param askUnsavedKit whether to save a kit's unsaved painting before its extension turns off: 0
///   saves
/// @param language reads and paints the site's `.aekit` files, and hears of their saves
/// @param texts the window's text tabs
/// @param world the scene of the 3D view, whose textures the previews of kits draw blocks with
/// @param blockList the site's block list, or null while it has none
record KitPlaces(
    PaneRegistry panes,
    DockHost dock,
    Component window,
    ActionContext commands,
    Runnable refreshAvailability,
    ToIntFunction<Path> decideConflict,
    ToIntFunction<String> askUnsavedKit,
    LanguageServer language,
    TextViews texts,
    SceneSource world,
    Supplier<Path> blockList) {
  /// The text tabs, as a kit's grid needs them.
  interface TextViews {
    /// Selects the tab holding the document at this canonical path, and says whether one does.
    boolean show(Path document, boolean focus);

    /// Whether a tab holds the document at this canonical path.
    boolean holds(Path document);

    /// Opens a site file as text at a 1-based line and column. `settled` runs once the tab is open
    /// or will not be.
    void open(Path file, int line, int column, Runnable settled);

    /// Why the editor can't take a file now, or null when it can.
    String busyReason();
  }
}
