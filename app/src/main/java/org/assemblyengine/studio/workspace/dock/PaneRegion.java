package org.assemblyengine.studio.workspace.dock;

/// Where a pane sits in the default layout.
///
/// The layout reads left, then the center over the bottom, then the right column, which runs the
/// full height of the window. Panes that share a region sit together as tabs.
public enum PaneRegion {
  LEFT,
  CENTER,
  BOTTOM,
  RIGHT
}
