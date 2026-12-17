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
    assertEquals(131, WorkspaceFit.drawerCap(397));
    assertEquals(132, WorkspaceFit.drawerCap(398));
    assertEquals(306, WorkspaceFit.drawerCap(572));
  }
}
