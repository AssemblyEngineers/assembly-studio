package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.ToIntFunction;
import org.assemblyengine.studio.actions.ActionContext;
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
record KitPlaces(
    PaneRegistry panes,
    DockHost dock,
    Component window,
    ActionContext commands,
    Runnable refreshAvailability,
    ToIntFunction<Path> decideConflict,
    ToIntFunction<String> askUnsavedKit) {}
