package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.inspector.ElementKits;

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
/// @param tabs the window's editor tabs, which hold the text of each `.aekit` file
/// @param world the scene of the 3D view, whose textures the previews of kits draw blocks with
/// @param blockList the site's block list, or null while it has none
/// @param kits what the buttons of a kit's pane ask to change that kit
/// @param users which elements use each kit, for a pane's title
record KitPlaces(
    PaneRegistry panes,
    DockHost dock,
    Component window,
    ActionContext commands,
    Runnable refreshAvailability,
    ToIntFunction<Path> decideConflict,
    ToIntFunction<String> askUnsavedKit,
    LanguageServer language,
    Tabs tabs,
    SceneSource world,
    Supplier<Path> blockList,
    KitCommands kits,
    ElementKits users) {
  /// The editor tabs, as a kit's grid needs them. A `.aekit` file's tab holds its document, and the
  /// grid is another view of it.
  interface Tabs {
    /// Gives the kit of the tab at this canonical path, opening a tab behind the one in front when
    /// the file has none. `refused` runs when no tab opens.
    void open(Path file, Path document, Consumer<KitDocument> opened, Runnable refused);

    /// Selects the tab of the document at this canonical path, whatever name opened it, and puts
    /// the caret at a 1-based line and column.
    void show(Path document, int line, int column);

    /// Selects the document's tab and puts the caret at `offset` of `text`, or where it falls in
    /// the text the tab holds by now.
    void show(Path document, String text, int offset);

    /// Whether a tab holds the document at this canonical path.
    boolean holds(Path document);

    /// Saves the document's tab as Save does.
    ///
    /// @return empty once saved, or why it wasn't
    CompletableFuture<Optional<String>> save(Path document);

    /// Why the editor can't take a file now, or null when it can.
    String busyReason();
  }
}
