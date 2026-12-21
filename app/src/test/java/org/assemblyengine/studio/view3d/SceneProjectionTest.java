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
    var palette = new Rectangle(8, 8, 160, 300);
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

  @Test
  void aRecordedCameraFitsItsSubjectBesideThePalette() {
    // A recorded sample knows its subject only as the sphere Camera.framing showed.
    var site = new Extent(0, 0, 0, 24, 6, 24);
    var recorded = Camera.framing(new double[] {0, 0, 0}, new double[] {24, 6, 24}, 0.6, 0.5);
    var palette = new Rectangle(8, 8, 160, 300);
    int clear = palette.x + palette.width + 8;
    var beside = new SceneProjection(recorded, 640, 480, FULL, false, clear);

    var fitted = beside.frameRecorded(recorded, null, 8);
    assertNotNull(fitted);
    var bounds = beside.withCamera(fitted).screenBounds(site);
    assertTrue(bounds.getMinX() >= clear + 8, bounds + " lies under the palette");
    assertTrue(bounds.getMaxX() <= FULL.width - 8, bounds.toString());
    assertEquals((clear + FULL.width) / 2.0, bounds.getCenterX(), 24);
    assertTrue(fitted.distance() >= recorded.distance());
    assertEquals(recorded.yaw(), fitted.yaw());
    assertEquals(recorded.pitch(), fitted.pitch());
    // A pane with no room leaves the recorded camera alone.
    assertNull(
        new SceneProjection(recorded, 0, 0, new Rectangle()).frameRecorded(recorded, null, 8));
  }

  @Test
  void aRecordedCameraIsRefitWithoutAPaletteOnlyWhenItsSubjectOverflows() {
    // A narrow pane with no palette still clips a subject recorded for a wider one.
    var site = new Extent(0, 0, 0, 48, 2, 12);
    var recorded = Camera.framing(new double[] {0, 0, 0}, new double[] {48, 2, 12}, 0.6, 0.5);
    var narrow = new Rectangle(0, 0, 240, 480);
    var pane = new SceneProjection(recorded, 240, 480, narrow);

    var fitted = pane.frameRecorded(recorded, null, 8);
    assertNotNull(fitted);
    var bounds = pane.withCamera(fitted).screenBounds(site);
    assertTrue(bounds.getMinX() >= 8 && bounds.getMaxX() <= 232, bounds.toString());
    assertEquals(recorded.yaw(), fitted.yaw());
    assertEquals(recorded.pitch(), fitted.pitch());
    assertEquals(recorded.x(), fitted.x());
    // A pane that already shows the subject whole keeps the camera its author chose.
    assertNull(new SceneProjection(recorded, 640, 480, FULL).frameRecorded(recorded, null, 8));
  }

  @Test
  void aRecordedBoxBacksAwayOnlyAsFarAsItsCornersNeed() {
    var box = new Extent(3, 0, 4, 12, 6, 11);
    var recorded =
        Camera.framing(new double[] {3, 0, 4}, new double[] {13, 7, 12}, Math.toRadians(150), 0.45);
    // A pane wide enough for the box's corners keeps the recorded camera, sphere or no sphere.
    assertNull(
        new SceneProjection(recorded, 768, 960, new Rectangle(0, 0, 768, 960))
            .frameRecorded(recorded, box, 8));

    var narrow = new SceneProjection(recorded, 300, 960, new Rectangle(0, 0, 300, 960));
    var fitted = narrow.frameRecorded(recorded, box, 8);
    assertNotNull(fitted);
    var padded = new Rectangle(8, 8, 284, 944);
    var bounds = narrow.withCamera(fitted).screenBounds(box);
    assertTrue(padded.contains(bounds), bounds.toString());
    // The target need not be the box's middle, so the fit is tight on one side only.
    double gap =
        Math.min(
            Math.min(bounds.getMinX() - padded.x, padded.getMaxX() - bounds.getMaxX()),
            Math.min(bounds.getMinY() - padded.y, padded.getMaxY() - bounds.getMaxY()));
    assertTrue(gap < 1, "backs away no farther than needed " + bounds);
    assertEquals(recorded.yaw(), fitted.yaw());
    assertEquals(recorded.x(), fitted.x());

    // A wider pane never shows the subject smaller than a narrower one does.
    double shown = 0;
    for (int width = 160; width <= 900; width += 40) {
      var pane = new SceneProjection(recorded, width, 600, new Rectangle(0, 0, width, 600));
      var camera = pane.frameRecorded(recorded, box, 8);
      double drawn =
          pane.withCamera(camera == null ? recorded : camera).screenBounds(box).getWidth();
      assertTrue(drawn >= shown - 0.5, width + " wide draws " + drawn + " after " + shown);
      shown = drawn;
    }
  }
}
