package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.artifacts.RenderCameraMoves.Pan;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.artifacts.RenderInspection.Frame;
import org.assemblyengine.studio.artifacts.RenderInspection.Position;
import org.junit.jupiter.api.Test;

class RenderCameraMovesTest {
  private static final Camera START = Camera.DEFAULT;

  private static Camera camera(int orbit, int tilt, int distance, long x, long y, long z) {
    return new Camera(orbit, tilt, distance, new Position(x, y, z));
  }

  @Test
  void orbitWrapsIntoTheEngineRange() {
    assertEquals(345, RenderCameraMoves.orbit(START, -RenderCameraMoves.ORBIT_STEP).orbit());
    assertEquals(0, RenderCameraMoves.orbit(camera(345, 0, 100, 0, 0, 0), 15).orbit());
    assertEquals(5, RenderCameraMoves.orbit(camera(350, 0, 100, 0, 0, 0), 15).orbit());
    assertEquals(359, RenderCameraMoves.orbit(START, -1).orbit());
  }

  @Test
  void orbitKeepsEveryOtherValue() {
    var moved = RenderCameraMoves.orbit(camera(10, 20, 30, 1, 2, 3), 15);
    assertEquals(camera(25, 20, 30, 1, 2, 3), moved);
  }

  @Test
  void tiltStopsAtTheZenithAndNadir() {
    assertEquals(-90, RenderCameraMoves.tilt(camera(0, -85, 100, 0, 0, 0), -10, "iso").tilt());
    assertEquals(-90, RenderCameraMoves.tilt(camera(0, -85, 100, 0, 0, 0), -10, "top").tilt());
    assertEquals(10, RenderCameraMoves.tilt(START, 10, "iso").tilt());
  }

  @Test
  void tiltStopsWhereThePictureStopsChanging() {
    // The engine stops the eye at the zenith. The iso pose starts at about 35.26 degrees, so a tilt
    // of 55 already reaches 90, and the top pose is at 90 to begin with.
    assertEquals(55, RenderCameraMoves.tilt(camera(0, 50, 100, 0, 0, 0), 10, "iso").tilt());
    assertEquals(55, RenderCameraMoves.tilt(camera(0, 55, 100, 0, 0, 0), 10, "iso").tilt());
    assertEquals(0, RenderCameraMoves.tilt(START, 10, "top").tilt());
    assertEquals(-10, RenderCameraMoves.tilt(START, -10, "top").tilt());
    // A recorded tilt past the limit counts as the limit.
    assertEquals(-10, RenderCameraMoves.tilt(camera(0, 90, 100, 0, 0, 0), -10, "top").tilt());
  }

  @Test
  void closerAlwaysMovesAndStopsAtOne() {
    assertEquals(80, RenderCameraMoves.closer(START).distance());
    // 4 / 5 of 3 is 2, 4 / 5 of 2 is 1, 4 / 5 of 1 is 0: at least one less, never below one.
    assertEquals(2, RenderCameraMoves.closer(camera(0, 0, 3, 0, 0, 0)).distance());
    assertEquals(1, RenderCameraMoves.closer(camera(0, 0, 2, 0, 0, 0)).distance());
    assertEquals(1, RenderCameraMoves.closer(camera(0, 0, 1, 0, 0, 0)).distance());
    // 4 / 5 of 4 is 3 and of 5 is 4, which is one less each time.
    assertEquals(3, RenderCameraMoves.closer(camera(0, 0, 4, 0, 0, 0)).distance());
  }

  @Test
  void fartherAlwaysMovesAndStopsAtFourHundred() {
    assertEquals(125, RenderCameraMoves.farther(START).distance());
    assertEquals(2, RenderCameraMoves.farther(camera(0, 0, 1, 0, 0, 0)).distance());
    assertEquals(400, RenderCameraMoves.farther(camera(0, 0, 399, 0, 0, 0)).distance());
    assertEquals(400, RenderCameraMoves.farther(camera(0, 0, 400, 0, 0, 0)).distance());
  }

  @Test
  void repeatedMovesNeverLeaveTheEngineRanges() {
    var camera = START;
    for (int i = 0; i < 100; i++) camera = RenderCameraMoves.closer(camera);
    assertEquals(1, camera.distance());
    for (int i = 0; i < 100; i++) camera = RenderCameraMoves.farther(camera);
    assertEquals(400, camera.distance());
    for (int i = 0; i < 100; i++) camera = RenderCameraMoves.tilt(camera, 10, "iso");
    assertEquals(55, camera.tilt());
  }

  @Test
  void panOnTopFollowsTheCompass() {
    // The top view has north up and east to the right.
    assertEquals(new Position(8, 0, 0), RenderCameraMoves.pan(START, "top", 8, Pan.RIGHT).shift());
    assertEquals(new Position(-8, 0, 0), RenderCameraMoves.pan(START, "top", 8, Pan.LEFT).shift());
    assertEquals(
        new Position(0, 0, -8), RenderCameraMoves.pan(START, "top", 8, Pan.FORWARD).shift());
    assertEquals(new Position(0, 0, 8), RenderCameraMoves.pan(START, "top", 8, Pan.BACK).shift());
  }

  @Test
  void panOnIsoGoesTowardTheFarCornerAndFollowsTheOrbit() {
    // The iso eye is south-east of the target, so forward is north-west and right is north-east.
    assertEquals(
        new Position(-6, 0, -6), RenderCameraMoves.pan(START, "iso", 8, Pan.FORWARD).shift());
    assertEquals(new Position(6, 0, -6), RenderCameraMoves.pan(START, "iso", 8, Pan.RIGHT).shift());
    var orbited = camera(180, 0, 100, 0, 0, 0);
    assertEquals(
        new Position(6, 0, 6), RenderCameraMoves.pan(orbited, "iso", 8, Pan.FORWARD).shift());
  }

  @Test
  void panAndRaiseStopAtTheWorldLimit() {
    long limit = Camera.SHIFT_LIMIT;
    var edge = camera(0, 0, 100, limit - 2, limit, -limit);
    var moved = RenderCameraMoves.pan(edge, "top", 100, Pan.RIGHT);
    assertEquals(limit, moved.shift().x());
    assertEquals(limit, RenderCameraMoves.raise(edge, 5).shift().y());
    assertEquals(-limit, RenderCameraMoves.pan(edge, "top", 100, Pan.FORWARD).shift().z());
    assertEquals(-limit, RenderCameraMoves.raise(camera(0, 0, 100, 0, -limit, 0), -5).shift().y());
  }

  @Test
  void raiseMovesOnlyTheHeight() {
    assertEquals(new Position(0, 4, 0), RenderCameraMoves.raise(START, 4).shift());
    assertEquals(new Position(0, -4, 0), RenderCameraMoves.raise(START, -4).shift());
  }

  @Test
  void aStepIsAnEighthOfTheLongestSideAndAtLeastOneCell() {
    var wide = new Frame(new Position(0, 0, 0), new Position(63, 9, 15));
    assertEquals(8, RenderCameraMoves.step(wide));
    var tall = new Frame(new Position(0, 0, 0), new Position(2, 79, 2));
    assertEquals(10, RenderCameraMoves.step(tall));
    var one = new Frame(new Position(5, 5, 5), new Position(5, 5, 5));
    assertEquals(1, RenderCameraMoves.step(one));
  }

  @Test
  void everyMoveFromAnyCameraStaysConstructible() {
    var camera = START;
    for (int i = 0; i < 400; i++) {
      camera = RenderCameraMoves.orbit(camera, 15);
      camera = RenderCameraMoves.tilt(camera, i % 2 == 0 ? 10 : -30, "iso");
      camera = RenderCameraMoves.pan(camera, "iso", 1_000_000, Pan.values()[i % 4]);
      camera = RenderCameraMoves.raise(camera, i % 2 == 0 ? 1_000_000 : -3_000_000);
      assertTrue(camera.orbit() >= 0 && camera.orbit() < 360);
    }
  }
}
