package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CameraTest {
  private static final double EPSILON = 1e-9;

  @Test
  void orbitKeepsTheTargetAndTheDistance() {
    var camera = Camera.initial().orbit(1.2, -0.3);
    var eye = camera.eye();
    double dx = eye[0] - camera.x();
    double dy = eye[1] - camera.y();
    double dz = eye[2] - camera.z();
    assertEquals(camera.distance(), Math.sqrt(dx * dx + dy * dy + dz * dz), 1e-6);
    assertEquals(Camera.initial().x(), camera.x(), EPSILON);
  }

  @Test
  void theSizeOfABlockInThePaneIsWhatTheProjectionMakesOfOneAtTheTarget() {
    // A camera that looks level at its target from 250 blocks, in a pane 800 pixels high. The
    // target and the point a block above it are drawn this many pixels apart.
    var camera = new Camera(10, 70, -4, Math.toRadians(40), 0, 250);
    float[] m = camera.viewProjection(1.6);
    double[] at = new double[2];
    for (int point = 0; point < 2; point++) {
      double[] world = {camera.x(), camera.y() + point, camera.z(), 1};
      double clipY = 0;
      double clipW = 0;
      for (int k = 0; k < 4; k++) {
        clipY += m[k * 4 + 1] * world[k];
        clipW += m[k * 4 + 3] * world[k];
      }
      at[point] = clipY / clipW * 800 / 2;
    }

    assertEquals(at[1] - at[0], Camera.blockPixels(800, 250), 1e-3);
    // Twice as far, or in a pane half as high, a block is half as large.
    assertEquals(Camera.blockPixels(800, 250) / 2, Camera.blockPixels(800, 500), 1e-9);
    assertEquals(Camera.blockPixels(800, 250) / 2, Camera.blockPixels(400, 250), 1e-9);
  }

  @Test
  void pitchStopsShortOfStraightUpAndDown() {
    assertTrue(Camera.initial().orbit(0, 10).pitch() < Math.PI / 2);
    assertTrue(Camera.initial().orbit(0, -10).pitch() > -Math.PI / 2);
  }

  /// Journey run 6: scroll flew the camera into the ground. It zooms toward what is under the
  /// pointer, which stays under it, and stops short of that point, so a camera above the ground and
  /// zooming at it stays above it.
  @Test
  void zoomTowardThePointerKeepsThePointUnderItAndStopsShortOfIt() {
    var camera = new Camera(30, 120, 30, Math.toRadians(145), Math.toRadians(35), 230);
    double ndcX = 0.4;
    double ndcY = -0.6;
    double aspect = 1.5;
    // Where the ray under the pointer meets the ground at y 64, as the pick finds its face.
    var ray = camera.rayThrough(ndcX, ndcY, aspect);
    double along = (64 - ray.origin()[1]) / ray.direction()[1];
    double[] ground = new double[3];
    for (int i = 0; i < 3; i++) ground[i] = ray.origin()[i] + ray.direction()[i] * along;
    for (int step = 0; step < 500; step++) {
      double[] eye = camera.eye();
      double[] forward = camera.forwardVector();
      double depth = 0;
      for (int i = 0; i < 3; i++) depth += (ground[i] - eye[i]) * forward[i];
      camera = camera.zoomToward(1.1, ndcX, ndcY, aspect, depth);
      var through = camera.rayThrough(ndcX, ndcY, aspect);
      double t = (64 - through.origin()[1]) / through.direction()[1];
      for (int i = 0; i < 3; i++)
        assertEquals(ground[i], through.origin()[i] + through.direction()[i] * t, 1e-6);
      assertTrue(camera.eye()[1] > 64, "the camera stays above the ground: " + camera);
      assertTrue(camera.distance() >= Camera.MIN_DISTANCE - EPSILON);
    }
    // It ends as near as the camera gets, looking at the point's depth.
    assertEquals(Camera.MIN_DISTANCE, camera.distance(), EPSILON);
  }

  /// A point past a limit never moves the camera the wrong way: a zoom out toward a point farther
  /// than the farthest distance leaves the camera where it is, as does a zoom in on one nearer than
  /// the nearest.
  @Test
  void zoomTowardAPointPastALimitNeverMovesTheWrongWay() {
    var camera = new Camera(10, 70, -4, Math.toRadians(40), Math.toRadians(20), 250);
    assertEquals(camera, camera.zoomToward(1 / 1.1, 0.3, 0.2, 1.6, 5000));
    assertEquals(camera, camera.zoomToward(1.1, 0.3, 0.2, 1.6, 1));
    // Inside the limits a zoom out moves the camera back from the point.
    var out = camera.zoomToward(1 / 1.1, 0.3, 0.2, 1.6, 3000);
    assertTrue(out.distance() > 3000, "farther from the point: " + out.distance());
  }

  /// With no surface found under the pointer it zooms toward the spot at the target's depth, and at
  /// the middle of the view that is the zoom toward the target.
  @Test
  void zoomTowardTheMiddleWithNoSurfaceIsTheZoomTowardTheTarget() {
    var camera = new Camera(10, 70, -4, Math.toRadians(40), Math.toRadians(20), 250);
    for (double factor : new double[] {1.1, 1 / 1.1, 1e6, 1e-6}) {
      var toward = camera.zoomToward(factor, 0, 0, 1.6, Double.NaN);
      var zoomed = camera.zoom(factor);
      assertEquals(zoomed.distance(), toward.distance(), 1e-9);
      assertEquals(zoomed.x(), toward.x(), 1e-6);
      assertEquals(zoomed.y(), toward.y(), 1e-6);
      assertEquals(zoomed.z(), toward.z(), 1e-6);
    }
    // Off the middle the target slides toward the spot, and never past the nearest distance.
    var near = camera.zoomToward(1e6, 0.5, 0.5, 1.6, Double.NaN);
    assertEquals(Camera.MIN_DISTANCE, near.distance(), EPSILON);
  }

  @Test
  void zoomClampsDistance() {
    assertEquals(Camera.MIN_DISTANCE, Camera.initial().zoom(1e6).distance(), EPSILON);
    assertEquals(Camera.MAX_DISTANCE, Camera.initial().zoom(1e-6).distance(), EPSILON);
    assertEquals(Camera.initial().distance() / 2, Camera.initial().zoom(2).distance(), EPSILON);
  }

  @Test
  void zoomingAwayCanLeaveTheMinimumDistance() {
    var close = Camera.initial().zoom(1e6);
    for (int step = 0; step < 8; step++) close = close.zoom(1 / 1.25);
    assertEquals(Camera.MIN_DISTANCE * Math.pow(1.25, 8), close.distance(), EPSILON);
  }

  @Test
  void flyMovesCameraAndTargetTogether() {
    var camera = Camera.initial();
    var moved = camera.fly(5, 0, 0);
    var before = camera.eye();
    var after = moved.eye();
    var forward = camera.forwardVector();
    for (int axis = 0; axis < 3; axis++) {
      assertEquals(forward[axis] * 5, after[axis] - before[axis], 1e-9);
    }
    assertEquals(camera.distance(), moved.distance(), EPSILON);
  }

  @Test
  void flyUpIsAlongTheWorldAxis() {
    var moved = Camera.initial().fly(0, 0, 3);
    assertEquals(Camera.initial().y() + 3, moved.y(), EPSILON);
    assertEquals(Camera.initial().x(), moved.x(), EPSILON);
    assertEquals(Camera.initial().z(), moved.z(), EPSILON);
  }

  @Test
  void panSlidesAlongTheViewsOwnAxes() {
    var camera = Camera.initial().orbit(0.4, 0);
    var right = camera.rightVector();
    var moved = camera.pan(0.1, 0);
    var shift =
        new double[] {moved.x() - camera.x(), moved.y() - camera.y(), moved.z() - camera.z()};
    // Sideways pan never changes the height, and moves along the right vector.
    assertEquals(0, shift[1], EPSILON);
    assertEquals(right[0], shift[0] / Math.hypot(shift[0], shift[2]), 1e-9);
    assertEquals(right[2], shift[2] / Math.hypot(shift[0], shift[2]), 1e-9);
  }

  @Test
  void lookingAtKeepsDirectionAndDistance() {
    var camera = Camera.initial().lookingAt(100, 70, -20);
    assertEquals(100, camera.x(), EPSILON);
    assertEquals(70, camera.y(), EPSILON);
    assertEquals(-20, camera.z(), EPSILON);
    assertEquals(Camera.initial().yaw(), camera.yaw(), EPSILON);
    assertEquals(Camera.initial().distance(), camera.distance(), EPSILON);
  }

  @Test
  void theTargetProjectsToTheCenterOfTheScreen() {
    var camera = Camera.initial().orbit(0.7, 0.2);
    var m = camera.viewProjection(1.5);
    double x = m[0] * camera.x() + m[4] * camera.y() + m[8] * camera.z() + m[12];
    double y = m[1] * camera.x() + m[5] * camera.y() + m[9] * camera.z() + m[13];
    double w = m[3] * camera.x() + m[7] * camera.y() + m[11] * camera.z() + m[15];
    assertEquals(0, x / w, 1e-5);
    assertEquals(0, y / w, 1e-5);
    assertTrue(w > 0);
  }

  @Test
  void aPointToTheRightOfTheViewLandsOnTheRightOfTheScreen() {
    var camera = Camera.initial();
    var right = camera.rightVector();
    var m = camera.viewProjection(1);
    double px = camera.x() + right[0] * 3;
    double py = camera.y();
    double pz = camera.z() + right[2] * 3;
    double x = m[0] * px + m[4] * py + m[8] * pz + m[12];
    double w = m[3] * px + m[7] * py + m[11] * pz + m[15];
    assertTrue(x / w > 0);
  }

  @Test
  void fittingUsesTheAvailableProjectionWithoutLeavingTheDesignTiny() {
    var box = new SliceSource.Extent(-30, -62, -20, 45, -50, 25);
    for (double aspect : new double[] {0.7, 1.0, 1.8}) {
      double width = aspect * 0.85;
      double height = 0.8;
      var camera = Camera.initial().frame(box, width, height);
      var m = camera.viewProjection(aspect);
      double fill = 0;
      for (int corner = 0; corner < 8; corner++) {
        double x = (corner & 1) == 0 ? box.minX() : box.maxX() + 1.0;
        double y = (corner & 2) == 0 ? box.minY() : box.maxY() + 1.0;
        double z = (corner & 4) == 0 ? box.minZ() : box.maxZ() + 1.0;
        double w = m[3] * x + m[7] * y + m[11] * z + m[15];
        double px = (m[0] * x + m[4] * y + m[8] * z + m[12]) / w;
        double py = (m[1] * x + m[5] * y + m[9] * z + m[13]) / w;
        assertTrue(w > 0);
        assertTrue(Math.abs(px) <= width / aspect + 1e-5);
        assertTrue(Math.abs(py) <= height + 1e-5);
        fill = Math.max(fill, Math.max(Math.abs(px) * aspect / width, Math.abs(py) / height));
      }
      assertTrue(fill > 0.8, "The fitted design should use the available viewport");
    }
  }

  @Test
  void lookingTurnsAboutTheEyeThroughAFullCircle() {
    var start = Camera.walking(10.5, 65.62, -3.5, Math.toRadians(20), 0);
    var camera = start;
    for (int step = 0; step < 36; step++) {
      camera = camera.look(Math.toRadians(10), step % 2 == 0 ? 0.05 : -0.05);
      assertEye(start, camera);
      assertEquals(Camera.MIN_DISTANCE, camera.distance(), EPSILON);
    }
    assertEquals(start.yaw() + 2 * Math.PI, camera.yaw(), 1e-9);
  }

  @Test
  void lookingKeepsTheEyeWhenThePitchHitsItsClamp() {
    var start = Camera.walking(0, 70, 0, 1, 0);
    var up = start.look(0, -10);
    var down = start.look(0, 10);
    assertEye(start, up);
    assertEye(start, down);
    assertEquals(-Math.toRadians(88), up.pitch(), EPSILON);
    assertEquals(Math.toRadians(88), down.pitch(), EPSILON);
  }

  @Test
  void aNegativePitchLooksUpAndTheTargetIsAheadOfTheEye() {
    var camera = Camera.walking(0, 70, 0, 0, -Math.toRadians(30));
    assertTrue(camera.y() > 70, "the target is above the eye");
    assertEquals(0, camera.x(), EPSILON);
    assertTrue(camera.z() > 0, "yaw zero looks along positive z");
    var turned = camera.look(Math.toRadians(90), 0);
    assertTrue(turned.x() < 0, "positive yaw looks to the right, which is negative x here");
  }

  @Test
  void aWalkingCameraDrawsNearerAndEveryOtherCameraKeepsItsPlanes() {
    var walking = Camera.walking(0, 70, 0, 0, 0);
    var orbit = Camera.initial();
    assertEquals(0.1, Camera.near(true), EPSILON);
    assertEquals(0.5, Camera.near(false), EPSILON);
    assertEquals(8000, walking.far(), EPSILON);
    assertEquals(8000, orbit.far(), EPSILON);
    // A wall 0.3 ahead of the eye, in a corridor one block wide, is in front of the walking near
    // plane and behind the usual one.
    assertTrue(insideClipVolume(walking, true), "a walker sees a surface 0.3 ahead");
    assertFalse(insideClipVolume(walking, false), "the usual plane would clip it");
  }

  /// An orbit view zoomed in to the minimum distance has the same distance as a walker's camera,
  /// and still gets the usual planes: the pose says whether it walks, the distance does not.
  @Test
  void anOrbitViewAtTheMinimumDistanceKeepsTheUsualNearPlane() {
    for (double distance : new double[] {Camera.MIN_DISTANCE, 2.01, 3, 5, 9.9}) {
      var close = new Camera(0, 70, 0, 0.4, 0.3, distance);
      assertFalse(insideClipVolume(close, false), "an orbit view at " + distance);
      assertEquals(
          java.util.Arrays.toString(close.viewProjection(1.6, false)),
          java.util.Arrays.toString(close.viewProjection(1.6)),
          "the orbit matrix is the default");
    }
    var atMinimum = new Camera(0, 70, 0, 0.4, 0.3, Camera.MIN_DISTANCE);
    assertTrue(insideClipVolume(atMinimum, true), "the same camera walking gets the near plane");
  }

  // Whether the point 0.3 blocks ahead of the eye is inside the clip volume, by the planes of an
  // orbit view or of a walking one.
  private static boolean insideClipVolume(Camera camera, boolean walking) {
    float[] m = camera.viewProjection(1.6, walking);
    double[] eye = camera.eye();
    double[] ahead = camera.forwardVector();
    double[] p = {eye[0] + 0.3 * ahead[0], eye[1] + 0.3 * ahead[1], eye[2] + 0.3 * ahead[2]};
    double[] clip = new double[4];
    for (int row = 0; row < 4; row++)
      clip[row] = m[row] * p[0] + m[4 + row] * p[1] + m[8 + row] * p[2] + m[12 + row];
    return clip[3] > 0 && clip[2] / clip[3] > -1;
  }

  private static void assertEye(Camera expected, Camera actual) {
    var a = expected.eye();
    var b = actual.eye();
    for (int i = 0; i < 3; i++) assertEquals(a[i], b[i], 1e-9);
  }

  @Test
  void coordinatesAcceptTwoOrThreeNumbers() {
    assertEquals(new Coordinates(12, null, -4), Coordinates.parse(" 12, -4 "));
    assertEquals(new Coordinates(1.5, 64.0, 2), Coordinates.parse("1.5 64 2"));
    assertThrows(IllegalArgumentException.class, () -> Coordinates.parse("12"));
    assertThrows(IllegalArgumentException.class, () -> Coordinates.parse("a b"));
    assertThrows(IllegalArgumentException.class, () -> Coordinates.parse("1 NaN"));
    assertThrows(IllegalArgumentException.class, () -> Coordinates.parse("1 2 3 4"));
  }
}
