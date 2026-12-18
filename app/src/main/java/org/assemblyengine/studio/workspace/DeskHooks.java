package org.assemblyengine.studio.workspace;

import javax.swing.JComponent;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;

/// What the desk host adds to the window beyond placing panes: its own toolbar controls, the
/// sidebar around the preview's tools, and the strip that follows a world operation. The window
/// calls these only on a host that has them.
interface DeskHooks {
  /// Adds the host's controls to the window's toolbar.
  void configureToolbar(WorkspaceToolbar toolbar);

  /// The component that holds the preview's tools, built around the toolbar's own.
  JComponent previewTools(WorkspaceToolbar toolbar);

  /// Shows the state of the world operation the window follows.
  void operationChanged(OperationFollowThrough.State state);
}
