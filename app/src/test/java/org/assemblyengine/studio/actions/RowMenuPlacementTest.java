package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Point;
import java.awt.Rectangle;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import org.junit.jupiter.api.Test;

/// A row's menu opens with its top on the row's bottom edge, or above the row when the screen has
/// no room below, so the row's name is never under the menu. The screen here is 0 to 1000 tall and
/// every row is 20 tall at y 100 in its component.
class RowMenuPlacementTest {
  private static final Rectangle SCREEN = new Rectangle(0, 0, 1600, 1000);
  private static final Rectangle ROW = new Rectangle(8, 100, 200, 20);

  @Test
  void aMenuThatFitsBelowTheRowOpensOnItsBottomEdge() {
    // The row's top is 300 on screen, so a 200 tall menu ends at 520.
    assertEquals(120, RowMenuPlacement.top(ROW, 200, 300, SCREEN));
  }

  @Test
  void aMenuThatEndsExactlyAtTheScreensBottomStillOpensBelow() {
    assertEquals(120, RowMenuPlacement.top(ROW, 200, 780, SCREEN));
  }

  @Test
  void aMenuWithNoRoomBelowOpensAboveTheRow() {
    // Below would end at 1020, past the screen; above starts at 590 and ends on the row's top.
    assertEquals(-100, RowMenuPlacement.top(ROW, 200, 790, SCREEN));
  }

  @Test
  void aMenuThatFitsOnNeitherSideOpensBelowForSwingToMoveUp() {
    assertEquals(120, RowMenuPlacement.top(ROW, 900, 500, SCREEN));
  }

  @Test
  void theScreensTopInsetCountsAsNoRoomAbove() {
    // A short screen whose top 30 is a menu bar, so a menu may cover 30 to 400.
    var underMenuBar = new Rectangle(0, 30, 1600, 370);
    // Neither side fits: above would start at 20, under the menu bar.
    assertEquals(120, RowMenuPlacement.top(ROW, 200, 220, underMenuBar));
    // Above starts exactly at the menu bar's bottom edge, so it fits there.
    assertEquals(-100, RowMenuPlacement.top(ROW, 200, 230, underMenuBar));
  }

  @Test
  void theMenuKeepsThePointersHorizontalPosition() {
    // A component that is not on screen has no screen to fit, so the menu goes below the row.
    var at = RowMenuPlacement.at(new JPopupMenu(), new JPanel(), ROW, 57);
    assertEquals(new Point(57, 120), at);
  }
}
