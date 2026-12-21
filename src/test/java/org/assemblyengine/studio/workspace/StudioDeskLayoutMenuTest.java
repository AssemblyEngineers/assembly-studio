package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Point;
import java.awt.Rectangle;
import org.junit.jupiter.api.Test;

/// The Layout button sits near the right end of the top bar, and its menu once hung from the
/// button's left edge and ran past the window. These tests hold where the menu goes instead.
class StudioDeskLayoutMenuTest {
  private static final int MARGIN = 6;

  @Test
  void theMenuHangsFromTheButtonsRightEdge() {
    var button = new Rectangle(1260, 6, 70, 28);
    var at = StudioDesk.layoutMenuOrigin(button, 200, 1440, MARGIN);
    assertEquals(new Point(70 - 200, 28), at, "the menu's right edge meets the button's");
    assertEquals(button.x + button.width, button.x + at.x + 200);
  }

  @Test
  void aButtonAtTheWindowsEdgeKeepsTheMenuInside() {
    var button = new Rectangle(1400, 6, 40, 28);
    var at = StudioDesk.layoutMenuOrigin(button, 200, 1440, MARGIN);
    assertEquals(1440 - MARGIN, button.x + at.x + 200, "the menu keeps the margin from the edge");
  }

  @Test
  void aMenuWiderThanTheRoomLeftOfTheButtonStartsAtTheMargin() {
    var button = new Rectangle(20, 6, 70, 28);
    var at = StudioDesk.layoutMenuOrigin(button, 200, 1440, MARGIN);
    assertEquals(MARGIN, button.x + at.x);
  }
}
