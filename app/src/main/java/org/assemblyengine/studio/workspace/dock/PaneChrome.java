package org.assemblyengine.studio.workspace.dock;

import javax.swing.JComponent;
import org.jspecify.annotations.Nullable;

/// A pane that draws its own header in a docked window, in place of the host's tab strip, and takes
/// the host's pane options button into that header.
public interface PaneChrome {
  /// The component that serves as the pane's header.
  JComponent paneHeader();

  /// Places the host's pane options button in the header, or removes it when `options` is null.
  void paneOptions(@Nullable JComponent options);
}
