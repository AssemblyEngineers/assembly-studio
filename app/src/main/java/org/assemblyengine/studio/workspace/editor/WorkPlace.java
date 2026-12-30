package org.assemblyengine.studio.workspace.editor;

import java.awt.Window;
import java.nio.file.Path;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.jspecify.annotations.Nullable;

/// Where the builder is working at one moment: the selected element, the finding selected in the
/// list, the source caret, how many design edits have been made, the window in front and the state
/// of the docked panes.
///
/// A jump to a finding records this when it is asked for and lands only if it is unchanged once the
/// finding's file has been read. The editor already drops a read that a newer source navigation
/// replaced, but the builder can move on without touching the editor, by picking in the preview or
/// opening another pane.
///
/// @param window the top-level window in front, not a palette or floating pane that may close while
///   the file is read
public record WorkPlace(
    @Nullable String element,
    @Nullable Path file,
    Findings.@Nullable Finding selectedFinding,
    EditorNavigation.@Nullable Location source,
    long designRevision,
    Window window,
    DockHost.SourceJumpState dock) {}
