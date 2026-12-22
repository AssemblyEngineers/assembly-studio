package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Rectangle;
import java.util.List;
import org.junit.jupiter.api.Test;

class WindowPlacementTest {
  private static final List<WindowPlacement.Screen> SCREENS =
      List.of(
          new WindowPlacement.Screen(
              new Rectangle(0, 0, 1440, 900), new Rectangle(0, 25, 1440, 875)));

  @Test
  void boundsNoScreenShowsAreNotReturnedTo() {
    // Where a second screen to the right had the window, before it was unplugged.
    assertNull(WindowPlacement.returned(new Rectangle(2000, 140, 520, 300), SCREENS));
    assertNull(WindowPlacement.returned(new Rectangle(-900, -700, 520, 300), SCREENS));
    assertNull(WindowPlacement.returned(null, SCREENS));
  }

  @Test
  void boundsPartlyOnAScreenMoveOntoIt() {
    assertEquals(
        new Rectangle(920, 140, 520, 300),
        WindowPlacement.returned(new Rectangle(1300, 140, 520, 300), SCREENS));
    assertEquals(
        new Rectangle(160, 140, 520, 300),
        WindowPlacement.returned(new Rectangle(160, 140, 520, 300), SCREENS));
  }
}
