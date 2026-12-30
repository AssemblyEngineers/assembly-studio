package org.assemblyengine.studio.workspace.dock;

import io.github.andrewauclair.moderndocking.api.DockingAPI;
import io.github.andrewauclair.moderndocking.layouts.ApplicationLayout;
import io.github.andrewauclair.moderndocking.layouts.DockingAnchorPanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingLayoutNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSimplePanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSplitPanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingTabPanelNode;
import io.github.andrewauclair.moderndocking.layouts.WindowLayout;
import java.util.Collection;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// Removes the old, lossy kit placements from a parsed native arrangement. A legacy key has no
/// reliable document identity. Leaving it in the tree would make ModernDocking try to construct an
/// unregistered pane and abort the whole restore.
final class DockingKitPlacements {
  private static final Pattern LEGACY_KEY = Pattern.compile("kit\\.[0-9a-f]{1,8}");

  private DockingKitPlacements() {}

  /// The parsed layout belongs to this restore, so its retained branches can be reparented.
  static ApplicationLayout retainUnambiguousPlacements(
      ApplicationLayout saved, DockingAPI docking) {
    var kept = new ApplicationLayout(retainWindow(saved.getMainFrameLayout(), docking));
    for (var floating : saved.getFloatingFrameLayouts()) {
      var frame = retainWindow(floating, docking);
      if (frame.getRootNode() != null || toolbarIds(frame).findAny().isPresent())
        kept.addFrame(frame);
    }
    return kept;
  }

  private static WindowLayout retainWindow(WindowLayout saved, DockingAPI docking) {
    saved.getWestAutoHideToolbarIDs().removeIf(DockingKitPlacements::legacyKey);
    saved.getEastAutoHideToolbarIDs().removeIf(DockingKitPlacements::legacyKey);
    saved.getSouthAutoHideToolbarIDs().removeIf(DockingKitPlacements::legacyKey);
    if (legacyKey(saved.getMaximizedDockable())) saved.setMaximizedDockable(null);
    var root = retainNode(saved.getRootNode(), docking);
    return root == saved.getRootNode() ? saved : withRoot(saved, root);
  }

  /// A copy of a window's layout over another tree.
  static WindowLayout withRoot(WindowLayout saved, @Nullable DockingLayoutNode root) {
    if (root != null) root.setParent(null);
    var kept =
        saved.hasSizeAndLocationInformation()
            ? new WindowLayout(
                saved.isMainFrame(), saved.getLocation(), saved.getSize(), saved.getState(), root)
            : new WindowLayout(root);
    kept.setWestAutoHideToolbarIDs(saved.getWestAutoHideToolbarIDs());
    kept.setEastAutoHideToolbarIDs(saved.getEastAutoHideToolbarIDs());
    kept.setSouthAutoHideToolbarIDs(saved.getSouthAutoHideToolbarIDs());
    toolbarIds(kept).forEach(id -> kept.setSlidePosition(id, saved.slidePosition(id)));
    kept.setMaximizedDockable(saved.getMaximizedDockable());
    return kept;
  }

  private static Stream<String> toolbarIds(WindowLayout window) {
    return Stream.of(
            window.getWestAutoHideToolbarIDs(),
            window.getEastAutoHideToolbarIDs(),
            window.getSouthAutoHideToolbarIDs())
        .flatMap(Collection::stream);
  }

  private static @Nullable DockingLayoutNode retainNode(
      @Nullable DockingLayoutNode node, DockingAPI docking) {
    return switch (node) {
      case DockingSimplePanelNode pane -> legacyKey(pane.getPersistentID()) ? null : pane;
      case DockingAnchorPanelNode pane -> legacyKey(pane.getPersistentID()) ? null : pane;
      case DockingSplitPanelNode split -> retainSplit(split, docking);
      case DockingTabPanelNode tabs -> retainTabs(tabs, docking);
      case null, default -> node;
    };
  }

  private static @Nullable DockingLayoutNode retainSplit(
      DockingSplitPanelNode split, DockingAPI docking) {
    var left = retainNode(split.getLeft(), docking);
    var right = retainNode(split.getRight(), docking);
    if (left == split.getLeft() && right == split.getRight()) return split;
    if (left == null) return right;
    if (right == null) return left;
    split.replaceChild(split.getLeft(), left);
    split.replaceChild(split.getRight(), right);
    return split;
  }

  private static @Nullable DockingTabPanelNode retainTabs(
      DockingTabPanelNode tabs, DockingAPI docking) {
    var original = tabs.getPersistentIDs();
    var kept = original.stream().filter(tab -> !legacyKey(tab.getPersistentID())).toList();
    var selected = tabs.getSelectedTabID();
    if (kept.size() == original.size() && !legacyKey(selected)) return tabs;
    if (kept.isEmpty()) return null;
    var first = kept.getFirst();
    var group =
        new DockingTabPanelNode(
            docking,
            first.getPersistentID(),
            first.getClassName(),
            first.getAnchor(),
            first.getTitleText(),
            first.getTabText(),
            first.getProperties());
    for (var tab : kept.subList(1, kept.size()))
      group.addTab(
          tab.getPersistentID(),
          tab.getClassName(),
          tab.getAnchor(),
          tab.getTitleText(),
          tab.getTabText(),
          tab.getProperties());
    group.bringToFront(group.findNode(selected));
    return group;
  }

  private static boolean legacyKey(@Nullable String id) {
    return id != null && LEGACY_KEY.matcher(id).matches();
  }
}
