package org.assemblyengine.studio.view3d;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Where the 3D view looks from and what it cuts away, and the moves that command each.
///
/// Only the pane's event thread reads or changes a pose. A move here returns the camera it would
/// make and changes nothing, so the pane can place it, tell everything that depends on the camera,
/// and only then call [#place]. The cut and the see-through setting are state the renderer draws
/// with, so each of their setters reports whether it changed anything.
final class ViewPose {
  // One orbit key press turns the view by this much.
  private static final double ORBIT_STEP = Math.toRadians(10);

  // One pan key press slides the view by this fraction of its height.
  private static final double PAN_STEP = 0.1;

  // One zoom key press changes the distance by this factor.
  static final double ZOOM_STEP = 1.25;

  private static final double GO_TO_MIN_DISTANCE = 24;
  private static final double GO_TO_MIN_PITCH = Math.toRadians(30);

  // A walking builder moves a block for each notch of scroll.
  private static final double WALK_BLOCKS_PER_NOTCH = 1;
  private static final double SCROLL_NOTCH_BASE = 1.1;

  // A drag of this many pixels looks by one radian, as it orbits by one.
  private static final double LOOK_PIXELS_PER_RADIAN = 200;

  private Camera camera;
  private NavigationStyle style = NavigationStyle.ORBIT;
  // The orbit camera from before walking began, which leaving walk restores.
  private @Nullable Camera orbitBeforeWalk;
  private @Nullable CutRegion cut;
  private boolean seeThrough;
  private String lastGoToCoordinates = "";
  private String lastCutHeight = "";

  ViewPose(Camera home) {
    camera = home;
  }

  Camera camera() {
    return camera;
  }

  void place(Camera next) {
    camera = next;
  }

  /// The navigation style in force. This is where it is read, and [#beginWalk] and [#leaveWalk] are
  /// where it is set.
  NavigationStyle style() {
    return style;
  }

  boolean walking() {
    return style == NavigationStyle.WALK;
  }

  /// The camera that framing, saved state and restore points should read: the orbit camera that
  /// leaving walk would give back while walking, and the camera itself otherwise. A framing move
  /// leaves walk first, so one built from the walking pose would fit from the wrong view.
  Camera framingCamera() {
    // Walking began from a camera, which is kept until it ends.
    return walking() ? Objects.requireNonNull(orbitBeforeWalk) : camera;
  }

  /// The walking camera's eye, or null while the camera orbits. A reader that streams terrain near
  /// the eye asks this and [#walking] together.
  double @Nullable [] walkingEye() {
    return walking() ? camera.eye() : null;
  }

  /// Switches to walking and remembers the camera to return to. Already walking, it keeps the orbit
  /// camera it has, so walking from one place to another still returns to the first view.
  void beginWalk() {
    if (walking()) return;
    orbitBeforeWalk = camera;
    style = NavigationStyle.WALK;
  }

  /// Switches back to orbiting and returns the orbit camera to restore, or null when not walking.
  /// It does not place that camera: the caller does, so the move is announced like any other.
  @Nullable Camera leaveWalk() {
    if (!walking()) return null;
    var back = orbitBeforeWalk;
    orbitBeforeWalk = null;
    style = NavigationStyle.ORBIT;
    return back;
  }

  /// The region that is not drawn, or null for none.
  @Nullable CutRegion cut() {
    return cut;
  }

  boolean isCut() {
    return cut != null;
  }

  /// Sets the cut, and returns whether it differs from the one in force.
  boolean cutRegion(@Nullable CutRegion next) {
    boolean changed = !java.util.Objects.equals(next, cut);
    cut = next;
    // The height prompt offers a height, so only a cut that has a low edge in y gives it one.
    if (next != null && next.active() == CutRegion.Face.MIN_Y)
      lastCutHeight = Integer.toString(next.minY() - 1);
    return changed;
  }

  /// The region a step of `blocks` makes. With no cut yet it starts from the camera's height as the
  /// old cutaway did, or is null when the step leaves no cells.
  @Nullable CutRegion cutSteppedBy(int blocks) {
    if (cut != null) return cut.stepped(blocks);
    return CutRegion.above((int) Math.floor(camera.y()) + blocks);
  }

  /// The section that cuts away the side of the site nearest the view, from a vertical plane
  /// through the point looked at. It reads the live camera, so a walker gets the side they look
  /// from and not the orbit view they left. Walking or orbiting, the plane runs through the point
  /// looked at, so what lies between the viewer and that point is what goes. A plane through the
  /// eye would hide only what is behind a walker, which changes nothing on screen.
  CutRegion sectionSeenFromHere() {
    double[] eye = camera.eye();
    double dx = eye[0] - camera.x();
    double dz = eye[2] - camera.z();
    double atX = camera.x();
    double atZ = camera.z();
    if (Math.abs(dx) >= Math.abs(dz)) {
      int plane = (int) Math.floor(atX);
      return dx >= 0
          ? CutRegion.section(CutRegion.Face.MIN_X, plane + 1)
          : CutRegion.section(CutRegion.Face.MAX_X, plane - 1);
    }
    int plane = (int) Math.floor(atZ);
    return dz >= 0
        ? CutRegion.section(CutRegion.Face.MIN_Z, plane + 1)
        : CutRegion.section(CutRegion.Face.MAX_Z, plane - 1);
  }

  /// Sets see-through, and returns whether it differs from the setting in force.
  boolean seeThrough(boolean on) {
    boolean changed = seeThrough != on;
    seeThrough = on;
    return changed;
  }

  /// The last text accepted by Go to coordinates, which the prompt offers again.
  String lastGoToCoordinates() {
    return lastGoToCoordinates;
  }

  void rememberGoTo(String text) {
    lastGoToCoordinates = text;
  }

  String lastCutHeight() {
    return lastCutHeight;
  }

  Camera orbitedBySteps(double yaw, double pitch) {
    return turned(yaw * ORBIT_STEP, pitch * ORBIT_STEP);
  }

  /// Turns by angles: around the target while orbiting, about the eye while walking.
  Camera turned(double yaw, double pitch) {
    return walking() ? camera.look(yaw, pitch) : camera.orbit(yaw, pitch);
  }

  /// A pointer drag in pixels as a look about the eye, at the same rate a drag orbits.
  Camera lookedByPixels(double dx, double dy) {
    return camera.look(dx / LOOK_PIXELS_PER_RADIAN, dy / LOOK_PIXELS_PER_RADIAN);
  }

  Camera pannedBySteps(double right, double up) {
    return camera.pan(right * PAN_STEP, up * PAN_STEP);
  }

  /// The world follows the pointer, so the target slides the other way on x.
  Camera pannedByPixels(double dx, double dy, double viewHeight) {
    // The drag that pans while orbiting looks while walking.
    if (walking()) return lookedByPixels(dx, dy);
    double height = Math.max(1, viewHeight);
    return camera.pan(-dx / height, dy / height);
  }

  Camera zoomed(double factor) {
    return walking() ? walkedBy(factor) : camera.zoom(factor);
  }

  /// Moves along the view for a zoom factor: forward above 1 and back below, a block for a scroll
  /// notch, which is a factor of [#SCROLL_NOTCH_BASE]. The eye goes where it points, without
  /// stopping short of anything, since walking has no collision.
  Camera walkedBy(double factor) {
    double notches = Math.log(factor) / Math.log(SCROLL_NOTCH_BASE);
    return camera.fly(notches * WALK_BLOCKS_PER_NOTCH, 0, 0);
  }

  /// Zooms toward the spot at pixel (`x`, `y`) of a view `width` by `height`, at `depth` from the
  /// camera, or at the target's depth for NaN.
  Camera zoomedToward(double factor, int x, int y, int width, int height, double depth) {
    if (walking()) return walkedBy(factor);
    double ndcX = 2 * (x + 0.5) / width - 1;
    double ndcY = 1 - 2 * (y + 0.5) / height;
    return camera.zoomToward(factor, ndcX, ndcY, (double) width / height, depth);
  }

  Camera flownBySteps(double forward, double right, double up) {
    double step = camera.flyStep();
    return camera.fly(forward * step, right * step, up * step);
  }

  /// Looks at a place, keeping the height for two numbers. Navigation backs out of a cell-scale
  /// view and looks down at the destination so the camera does not land inside its terrain.
  Camera lookingAt(Coordinates place) {
    return new Camera(
        place.x(),
        place.y() == null ? camera.y() : place.y(),
        place.z(),
        camera.yaw(),
        Math.max(GO_TO_MIN_PITCH, camera.pitch()),
        Math.max(GO_TO_MIN_DISTANCE, camera.distance()));
  }
}
