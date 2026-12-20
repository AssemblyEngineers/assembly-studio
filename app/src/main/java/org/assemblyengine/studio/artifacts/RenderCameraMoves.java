package org.assemblyengine.studio.artifacts;

import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.artifacts.RenderInspection.Frame;
import org.assemblyengine.studio.artifacts.RenderInspection.Position;

/// How each camera move edits the integers that `ae render` takes. Studio does no pose math: the
/// engine draws the picture, and every move here is a clamped edit of orbit, tilt, distance or
/// shift, so the options it builds are always inside the engine's ranges and never refused.
///
/// The one geometric fact is the bearing of the view's own pose (`R-RNDR-78`: 135 degrees for
/// `iso`, 180 for `top`), which a screen-relative pan needs to turn "left" into cells.
public final class RenderCameraMoves {
  public static final int ORBIT_STEP = 15;
  public static final int TILT_STEP = 10;
  public static final int MIN_DISTANCE = 1;
  public static final int MAX_DISTANCE = 400;
  public static final int MAX_TILT = 90;

  /// The bearing, in degrees clockwise from north, that the view's own pose looks from.
  private static final int ISO_BEARING = 135;

  private static final int TOP_BEARING = 180;

  /// Directions of a pan, as seen on the screen.
  public enum Pan {
    LEFT,
    RIGHT,
    FORWARD,
    BACK
  }

  private RenderCameraMoves() {}

  /// Orbit by `degrees`, wrapped into 0 to 359.
  public static Camera orbit(Camera camera, int degrees) {
    int orbit = Math.floorMod(camera.orbit() + degrees, 360);
    return new Camera(orbit, camera.tilt(), camera.distance(), camera.shift());
  }

  /// The largest tilt that still changes the picture. The engine stops the eye at the zenith
  /// (`R-RNDR-78`), so a larger tilt draws the same image: `top` already looks straight down, and
  /// `iso` starts at about 35.26 degrees, so 55 reaches 90.
  public static int maxTilt(String look) {
    return PlanViewLook.TOP.equals(look) ? 0 : 55;
  }

  /// Tilt by `degrees`, stopping where the picture stops changing: at the zenith, which depends on
  /// the look the view is drawn from, and at the nadir.
  public static Camera tilt(Camera camera, int degrees, String look) {
    int top = maxTilt(look);
    int tilt = clamp(Math.min(camera.tilt(), top) + degrees, -MAX_TILT, top);
    return new Camera(camera.orbit(), tilt, camera.distance(), camera.shift());
  }

  /// Four fifths of the distance, and at least one percent nearer, down to 1.
  public static Camera closer(Camera camera) {
    int next = Math.min(camera.distance() * 4 / 5, camera.distance() - 1);
    return withDistance(camera, next);
  }

  /// Five fourths of the distance, and at least one percent farther, up to 400.
  public static Camera farther(Camera camera) {
    int next = Math.max(camera.distance() * 5 / 4, camera.distance() + 1);
    return withDistance(camera, next);
  }

  private static Camera withDistance(Camera camera, int distance) {
    int clamped = clamp(distance, MIN_DISTANCE, MAX_DISTANCE);
    return new Camera(camera.orbit(), camera.tilt(), clamped, camera.shift());
  }

  /// Moves the target `step` cells along the screen's horizontal axes, for a view drawn from `look`
  /// (`top` or `iso`) and the camera as it now looks. Each component is rounded to a whole cell, so
  /// a small step at an oblique bearing is slightly off axis.
  public static Camera pan(Camera camera, String look, int step, Pan direction) {
    double bearing = Math.toRadians(bearing(look) + camera.orbit());
    // Forward is away from the eye. Right is forward turned a quarter clockwise seen from above.
    double forwardX = -Math.sin(bearing);
    double forwardZ = Math.cos(bearing);
    double x =
        switch (direction) {
          case FORWARD -> forwardX;
          case BACK -> -forwardX;
          case RIGHT -> -forwardZ;
          case LEFT -> forwardZ;
        };
    double z =
        switch (direction) {
          case FORWARD -> forwardZ;
          case BACK -> -forwardZ;
          case RIGHT -> forwardX;
          case LEFT -> -forwardX;
        };
    var shift = camera.shift();
    return shifted(
        camera,
        new Position(
            shift.x() + Math.round(step * x), shift.y(), shift.z() + Math.round(step * z)));
  }

  /// Moves the target up by `cells`, or down for a negative number.
  public static Camera raise(Camera camera, int cells) {
    var shift = camera.shift();
    return shifted(camera, new Position(shift.x(), shift.y() + cells, shift.z()));
  }

  private static Camera shifted(Camera camera, Position shift) {
    long limit = Camera.SHIFT_LIMIT;
    var clamped =
        new Position(
            clamp(shift.x(), -limit, limit),
            clamp(shift.y(), -limit, limit),
            clamp(shift.z(), -limit, limit));
    return new Camera(camera.orbit(), camera.tilt(), camera.distance(), clamped);
  }

  /// One pan or raise step: an eighth of the longest side of the frame, and at least one cell.
  public static int step(Frame frame) {
    long longest =
        Math.max(
            frame.max().x() - frame.min().x() + 1,
            Math.max(frame.max().y() - frame.min().y() + 1, frame.max().z() - frame.min().z() + 1));
    return (int) Math.max(1, Math.min(longest / 8, 1_000_000));
  }

  /// The bearing the view's own pose looks from, by its look: `top` or `iso` (see [PlanViewLook]).
  static int bearing(String look) {
    return PlanViewLook.TOP.equals(look) ? TOP_BEARING : ISO_BEARING;
  }

  private static int clamp(int value, int low, int high) {
    return Math.max(low, Math.min(high, value));
  }

  private static long clamp(long value, long low, long high) {
    return Math.max(low, Math.min(high, value));
  }
}
