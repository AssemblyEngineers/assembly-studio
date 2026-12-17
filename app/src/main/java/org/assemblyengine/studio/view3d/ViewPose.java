package org.assemblyengine.studio.view3d;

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

  private Camera camera;
  private int cutLevel = RenderThread.NO_CUT;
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

  /// The highest block level drawn, or [RenderThread#NO_CUT].
  int cutLevel() {
    return cutLevel;
  }

  boolean isCut() {
    return cutLevel != RenderThread.NO_CUT;
  }

  /// Sets the cut, and returns whether it differs from the one in force.
  boolean cutAbove(int next) {
    boolean changed = next != cutLevel;
    cutLevel = next;
    if (next != RenderThread.NO_CUT) lastCutHeight = Integer.toString(next);
    return changed;
  }

  /// The level a cut of `blocks` more would make. With no cut yet it starts from the camera's
  /// height.
  int cutSteppedBy(int blocks) {
    int base = isCut() ? cutLevel : (int) Math.floor(camera.y());
    return base + blocks;
  }

  boolean seeThrough() {
    return seeThrough;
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
    return camera.orbit(yaw * ORBIT_STEP, pitch * ORBIT_STEP);
  }

  Camera pannedBySteps(double right, double up) {
    return camera.pan(right * PAN_STEP, up * PAN_STEP);
  }

  /// The world follows the pointer, so the target slides the other way on x.
  Camera pannedByPixels(double dx, double dy, double viewHeight) {
    double height = Math.max(1, viewHeight);
    return camera.pan(-dx / height, dy / height);
  }

  Camera zoomed(double factor) {
    return camera.zoom(factor);
  }

  /// Zooms toward the spot at pixel (`x`, `y`) of a view `width` by `height`, at `depth` from the
  /// camera, or at the target's depth for NaN.
  Camera zoomedToward(double factor, int x, int y, int width, int height, double depth) {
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
