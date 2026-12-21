package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.util.List;
import org.assemblyengine.studio.view3d.SceneProjection.Sight;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.junit.jupiter.api.Test;

class SceneProjectionTest {
  private static final Extent CELL = new Extent(0, 0, 0, 0, 0, 0);
  private static final Rectangle FULL = new Rectangle(0, 0, 640, 480);
  private static final Camera CAMERA = new Camera(0.5, 0.5, 0.5, 0, 0, 40);

  @Test
  void theUsableAreaAndScaleAreEachPartOfVisibility() {
    assertEquals(Sight.IN, new SceneProjection(CAMERA, 640, 480, FULL).sight(CELL, 8));
    var far = new Camera(0.5, 0.5, 0.5, 0, 0, 4000);
    assertEquals(Sight.TOO_SMALL, new SceneProjection(far, 640, 480, FULL).sight(CELL, 8));
    var underControls = new Rectangle(0, 0, 250, 480);
    var obstructed = new SceneProjection(CAMERA, 640, 480, underControls);
    assertEquals(Sight.OUT, obstructed.sight(CELL, 8));
    assertNull(obstructed.frameCentered(CELL, 8));
    assertEquals(Sight.UNKNOWN, new SceneProjection(CAMERA, 0, 0, FULL).sight(CELL, 8));
  }

  @Test
  void onlyAnExplicitCloserFrameMovesAnAlreadyContainedCell() {
    var projection = new SceneProjection(CAMERA, 640, 480, FULL);
    assertNull(projection.frameClipped(CELL, 8, false));
    var framing = projection.frameClipped(CELL, 8, true);
    assertNotNull(framing);
    assertTrue(framing.distance() < CAMERA.distance());
    assertEquals(CAMERA.yaw(), framing.yaw());
    assertEquals(CAMERA.pitch(), framing.pitch());
    var framed = new SceneProjection(framing, 640, 480, FULL);
    assertEquals(Sight.IN, framed.sight(CELL, 8));
  }

  @Test
  void framingBesideAFloatingPaletteKeepsTheSubjectInTheClearPart() {
    var site = new Extent(0, 0, 0, 24, 6, 24);
    var camera = new Camera(12, 3, 12, 0.6, 0.5, 60);
    // A palette 106 wide floats 8 in from the left edge, and framing keeps 8 clear of it.
    var palette = new Rectangle(8, 8, 106, 300);
    int clear = palette.x + palette.width + 8;
    var beside = new SceneProjection(camera, 640, 480, FULL, false, clear);
    var plain = new SceneProjection(camera, 640, 480, FULL);

    for (var fitted : List.of(beside.frameCentered(site, 8), beside.frameClipped(site, 8, true))) {
      assertNotNull(fitted);
      var bounds = beside.withCamera(fitted).screenBounds(site);
      assertFalse(bounds.intersects(palette), bounds + " lies under the palette");
      assertTrue(bounds.getMinX() >= clear + 8, bounds.toString());
      assertTrue(bounds.getMaxX() <= FULL.width - 8, bounds.toString());
      // Centered in the clear part, not on the lens.
      double middle = (clear + FULL.width) / 2.0;
      assertEquals(middle, bounds.getCenterX(), 24);
      assertEquals(camera.yaw(), fitted.yaw());
      assertEquals(camera.pitch(), fitted.pitch());
    }
    // With nothing floating over the scene, framing is what it was.
    var none = new SceneProjection(camera, 640, 480, FULL, false, Integer.MIN_VALUE);
    assertEquals(plain.frameCentered(site, 8), none.frameCentered(site, 8));
    assertEquals(plain.frameClipped(site, 8, true), none.frameClipped(site, 8, true));
  }
}
