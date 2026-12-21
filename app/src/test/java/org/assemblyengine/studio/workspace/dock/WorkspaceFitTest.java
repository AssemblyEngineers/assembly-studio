package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class WorkspaceFitTest {
  @Test
  void defaultDrawerHeightKeepsItsMinimumAndRoundsToTheNearestPixel() {
    assertEquals(132, WorkspaceFit.drawer(500));
    assertEquals(132, WorkspaceFit.drawer(540));
    assertEquals(133, WorkspaceFit.drawer(541));
    assertEquals(221, WorkspaceFit.drawer(900));
  }

  @Test
  void drawerCapLeavesTheDividerAndWorkAreaAboveIt() {
    // The drawer sits under the work in one region, so a hairline parts them.
    int above = DockOverlay.px("pane-line") + DockOverlay.px("layout-preview-min-height");
    assertEquals(131, WorkspaceFit.drawerCap(131 + above));
    assertEquals(132, WorkspaceFit.drawerCap(132 + above));
    assertEquals(306, WorkspaceFit.drawerCap(306 + above));
  }
}
