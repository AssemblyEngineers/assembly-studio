package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.view3d.OpeningPreview.Readback;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.junit.jupiter.api.Test;

class OpeningPreviewTest {
  private final Camera initial = Camera.initial();
  private final SceneFraming framing = new SceneFraming(initial, false, ignored -> {}, () -> {});
  private final OpeningPreview opening = new OpeningPreview(framing, initial);

  @Test
  void emptyAndMismatchedReadbacksCannotTakeTheFirstDraw() {
    begin();
    long unplaced = opening.placement();
    framing.offer(initial);
    opening.cameraPlaced(initial);
    long fitted = opening.placement();
    assertNotEquals(unplaced, fitted, "placement may change authority without changing values");
    assertEquals(Readback.DISCARD, opening.readback(unplaced, false, true));
    assertEquals(Readback.DISCARD, opening.readback(fitted, true, true));
    assertEquals(Readback.DISCARD, opening.readback(fitted, false, false));
    assertTrue(opening.presentation(false, false, false, false).preparing());
    assertEquals("Loading the world: 25%", opening.caption(false));
    assertEquals("Preparing the 3D view", opening.caption(true));
    assertEquals(Readback.FIRST, opening.readback(fitted, false, true));
    assertFalse(opening.presentation(true, false, false, false).preparing());
  }

  @Test
  void builderMotionCanPresentReadbacksWhileNewerMovesAreInFlight() {
    begin();
    var fitted = initial.zoom(2);
    framing.offer(fitted);
    opening.cameraPlaced(fitted);
    long automatic = opening.placement();

    framing.builderMoved();
    var restored = initial.lookingAt(60, 10, 90);
    opening.cameraPlaced(restored);
    long builder = opening.placement();
    opening.cameraPlaced(restored.pan(0.2, 0));
    opening.cameraPlaced(restored.pan(0.4, 0));
    assertEquals(builder, opening.placement());
    assertFalse(opening.picksMeshes(), "a builder pose still waits for its first readback");
    assertEquals(Readback.DISCARD, opening.readback(automatic, false, true));
    assertEquals(Readback.FIRST, opening.readback(builder, false, true));
    assertTrue(opening.picksMeshes());
  }

  @Test
  void settledOpeningRetiresProgressWithoutGivingThePlaceholderAuthority() {
    begin();
    assertTrue(opening.canStop());
    assertFalse(opening.picksMeshes());
    assertFalse(opening.presentation(false, false, true, false).preparing());
    assertFalse(opening.presentation(true, false, false, false).preparing());
    opening.progress(null, false);
    opening.finish();
    assertFalse(opening.canStop());
    assertFalse(opening.presentation(false, false, false, false).preparing());
    assertEquals(Readback.DISCARD, opening.readback(opening.placement(), false, true));
  }

  @Test
  void retryableOutcomeEndsTheProgressSurfaceAndRetryNeedsItsOwnFrame() {
    begin();
    framing.offer(initial);
    opening.cameraPlaced(initial);
    long interrupted = opening.placement();
    opening.progress(new PreviewProgress("Loading failed", 0, 0, null, null, () -> {}), false);
    assertFalse(opening.presentation(false, false, false, false).preparing());
    assertFalse(opening.picksMeshes());
    assertEquals(Readback.DISCARD, opening.readback(interrupted, false, true));

    begin();
    assertTrue(opening.presentation(false, false, false, false).preparing());
    assertEquals(Readback.DISCARD, opening.readback(interrupted, false, true));
    assertEquals(Readback.FIRST, opening.readback(opening.placement(), false, true));
  }

  private void begin() {
    opening.progress(
        new PreviewProgress("Loading the world: 25%", 1, 4, null, () -> {}, null), false);
  }
}
