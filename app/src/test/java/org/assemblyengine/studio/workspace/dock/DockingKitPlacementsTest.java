package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.andrewauclair.moderndocking.layouts.ApplicationLayout;
import io.github.andrewauclair.moderndocking.layouts.DockingSimplePanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSplitPanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingTabPanelNode;
import io.github.andrewauclair.moderndocking.layouts.WindowLayout;
import java.awt.Dimension;
import java.awt.Point;
import java.util.List;
import javax.swing.JSplitPane;
import org.junit.jupiter.api.Test;

class DockingKitPlacementsTest {
  private static final String LEGACY = "kit." + Integer.toHexString("Aa.kit".hashCode());
  private static final String CURRENT = "kit." + "a".repeat(64);
  private static final String PANE = "Pane";

  @Test
  void removingKitHashesKeepsOtherTabsSplitsAndWindowPlacement() {
    assertEquals(LEGACY, "kit." + Integer.toHexString("BB.kit".hashCode()));
    var tabs = new DockingTabPanelNode(null, LEGACY, PANE, "", "Kit", "Kit");
    tabs.addTab("site", PANE, "", "Site", "Site");
    tabs.addTab(CURRENT, PANE, "", "Another kit", "Another kit");
    var obsolete =
        new DockingSplitPanelNode(
            null, pane("editor"), pane(LEGACY), JSplitPane.VERTICAL_SPLIT, .65, "");
    var split =
        new DockingSplitPanelNode(null, tabs, obsolete, JSplitPane.HORIZONTAL_SPLIT, .42, "");
    var bounds = new Point(80, 60);
    var size = new Dimension(1440, 900);
    var main = new WindowLayout(true, bounds, size, 0, split);
    main.setWestAutoHideToolbarIDs(List.of("annotations", LEGACY));
    main.setSlidePosition("annotations", .24);
    main.setMaximizedDockable(LEGACY);
    var saved = new ApplicationLayout(main);
    saved.addFrame(new WindowLayout(false, bounds, size, 0, pane(LEGACY)));
    saved.addFrame(new WindowLayout(false, bounds, size, 0, pane("findings")));

    var retained = DockingKitPlacements.retainUnambiguousPlacements(saved, null);
    var window = retained.getMainFrameLayout();
    assertEquals(bounds, window.getLocation());
    assertEquals(size, window.getSize());
    assertEquals(List.of("annotations"), window.getWestAutoHideToolbarIDs());
    assertEquals(.24, window.slidePosition("annotations"));
    assertNull(window.getMaximizedDockable());
    assertEquals(1, retained.getFloatingFrameLayouts().size());
    assertEquals("findings", simpleId(retained.getFloatingFrameLayouts().getFirst()));
    var kept = assertInstanceOf(DockingSplitPanelNode.class, window.getRootNode());
    assertEquals(.42, kept.getDividerProportion());
    assertEquals(JSplitPane.HORIZONTAL_SPLIT, kept.getOrientation());
    assertEquals(
        "editor",
        assertInstanceOf(DockingSimplePanelNode.class, kept.getRight()).getPersistentID());
    var keptTabs = assertInstanceOf(DockingTabPanelNode.class, kept.getLeft());
    assertEquals(
        List.of("site", CURRENT),
        keptTabs.getPersistentIDs().stream().map(DockingSimplePanelNode::getPersistentID).toList());
    assertEquals("site", keptTabs.getSelectedTabID());
  }

  private static String simpleId(WindowLayout window) {
    return assertInstanceOf(DockingSimplePanelNode.class, window.getRootNode()).getPersistentID();
  }

  private static DockingSimplePanelNode pane(String id) {
    return new DockingSimplePanelNode(null, id, PANE, "", id, id);
  }
}
