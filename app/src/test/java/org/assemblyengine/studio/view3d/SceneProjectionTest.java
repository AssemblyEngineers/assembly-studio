package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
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
}
