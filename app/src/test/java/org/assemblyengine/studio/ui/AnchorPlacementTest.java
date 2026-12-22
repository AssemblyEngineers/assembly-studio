package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import javax.swing.JButton;
import org.assemblyengine.studio.theme.StudioTheme;
import org.junit.jupiter.api.Test;

/// A tooltip that asks for a side opens clear of its component, and flips when the screen has no
/// room on that side. The screen here is 1600 by 1000, the component 200 by 24, the tip 120 by 30
/// and the gap 4.
class AnchorPlacementTest {
  private static final Rectangle SCREEN = new Rectangle(0, 0, 1600, 1000);
  private static final Dimension FIELD = new Dimension(200, 24);
  private static final Dimension TIP = new Dimension(120, 30);
  private static final int GAP = 4;

  @Test
  void helpOpensUnderItsFieldWithAGap() {
    var at = place(AnchorPlacement.Side.BELOW, new Point(300, 400));
    assertEquals(new Point(0, 28), at);
    assertFalse(covers(at, TIP, FIELD));
  }

  @Test
  void helpWithNoRoomBelowOpensAboveItsField() {
    // Below would end at 980 + 28 + 30, past the screen's 1000.
    var at = place(AnchorPlacement.Side.BELOW, new Point(300, 980));
    assertEquals(new Point(0, -34), at);
    assertFalse(covers(at, TIP, FIELD));
  }

  @Test
  void aTipBesideItsButtonStaysOnTheButtonsRow() {
    var at = place(AnchorPlacement.Side.BESIDE, new Point(16, 8));
    assertEquals(new Point(204, -3), at);
    assertFalse(covers(at, TIP, FIELD));
  }

  @Test
  void aTipWithNoRoomAfterItsButtonOpensBeforeIt() {
    // After would end at 1500 + 204 + 120, past the screen's 1600.
    var at = place(AnchorPlacement.Side.BESIDE, new Point(1500, 8));
    assertEquals(new Point(-124, -3), at);
    assertFalse(covers(at, TIP, FIELD));
  }

  @Test
  void aTipThatFitsOnNeitherSideOpensAfterForSwingToMoveBack() {
    var tall = new Dimension(120, 990);
    assertEquals(
        new Point(0, 28),
        AnchorPlacement.tip(AnchorPlacement.Side.BELOW, FIELD, tall, new Point(0, 400), SCREEN, 4));
  }

  @Test
  void aRowMenuFlipsAtTheSamePoint() {
    // The row menu's own cases: a 200 tall menu under a 20 tall row whose top is at 790 on screen.
    assertEquals(-100, AnchorPlacement.after(100, 20, 200, 790, 0, 1000));
    assertEquals(120, AnchorPlacement.after(100, 20, 200, 780, 0, 1000));
  }

  @Test
  void aComponentThatAskedForNoSideLeavesItsTipUnderThePointer() {
    var button = new JButton("Site");
    button.setToolTipText("A site with a long name");
    var event = new MouseEvent(button, MouseEvent.MOUSE_MOVED, 0, 0, 4, 4, 0, false);
    assertNull(AnchorPlacement.tip(button, event));
    AnchorPlacement.tipOn(button, AnchorPlacement.Side.BELOW);
    button.setSize(FIELD);
    assertEquals(
        button.getHeight() + StudioTheme.px("space-4"), AnchorPlacement.tip(button, event).y);
  }

  private static Point place(AnchorPlacement.Side side, Point origin) {
    return AnchorPlacement.tip(side, FIELD, TIP, origin, SCREEN, GAP);
  }

  private static boolean covers(Point at, Dimension tip, Dimension anchor) {
    return new Rectangle(at, tip).intersects(new Rectangle(anchor));
  }
}
