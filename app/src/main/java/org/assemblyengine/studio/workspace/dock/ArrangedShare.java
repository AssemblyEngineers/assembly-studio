package org.assemblyengine.studio.workspace.dock;

import io.github.andrewauclair.moderndocking.api.DockingAPI;
import io.github.andrewauclair.moderndocking.layouts.ApplicationLayout;
import io.github.andrewauclair.moderndocking.layouts.DockingLayoutNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSplitPanelNode;

/// The editor's share as a saved arrangement holds it: the proportion of the split with the editor
/// on one side and the preview on the other. An arrangement with no such split holds no share.
final class ArrangedShare {
  private ArrangedShare() {}

  /// The share the arrangement holds, or NaN when it holds none.
  static double read(ApplicationLayout arrangement, PaneLayout panes) {
    var pair = pair(arrangement.getMainFrameLayout().getRootNode(), panes);
    if (pair == null) return Double.NaN;
    double share = pair.getDividerProportion();
    return share > 0 && share < 1 ? share : Double.NaN;
  }

  /// Gives the arrangement the chosen share, unless it is NaN. The library hands out a maximized
  /// window's own saved tree, which then holds the chosen share too until the fit that follows a
  /// restore.
  static void write(
      DockingAPI docking, ApplicationLayout arrangement, PaneLayout panes, double share) {
    var window = arrangement.getMainFrameLayout();
    var pair = pair(window.getRootNode(), panes);
    if (pair == null || Double.isNaN(share)) return;
    var parent = pair.getParent();
    var chosen =
        new DockingSplitPanelNode(
            docking, pair.getLeft(), pair.getRight(), pair.getOrientation(), share, "");
    if (parent == null) {
      arrangement.setMainFrame(DockingKitPlacements.withRoot(window, chosen));
    } else {
      parent.replaceChild(pair, chosen);
    }
  }

  private static DockingSplitPanelNode pair(DockingLayoutNode node, PaneLayout panes) {
    if (panes.preview() == null || !(node instanceof DockingSplitPanelNode split)) return null;
    if (holds(split.getLeft(), panes.center().getFirst())
        && holds(split.getRight(), panes.preview())) return split;
    var first = pair(split.getLeft(), panes);
    return first != null ? first : pair(split.getRight(), panes);
  }

  /// Whether `node` is the tab group of `pane`, and not a split with the pane somewhere inside.
  private static boolean holds(DockingLayoutNode node, PaneSpec pane) {
    return !(node instanceof DockingSplitPanelNode) && node.findNode(pane.id()) != null;
  }
}
