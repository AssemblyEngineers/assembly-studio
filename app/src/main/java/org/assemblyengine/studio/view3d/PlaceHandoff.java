package org.assemblyengine.studio.view3d;

/// The place the 3D camera looks at, handed to a slice when the builder switches to Top or Side.
///
/// The hand-off runs one way. Returning to 3D never moves the camera, because only the builder
/// moves the 3D view. A slice opens on the camera's place only after the builder navigated the
/// camera since the last switch, so a slice left on purpose comes back as it was left.
final class PlaceHandoff {
  /// A cell the builder is looking at.
  record Place(int x, int y, int z) {
    static Place at(Camera camera) {
      return new Place(
          (int) Math.floor(camera.x()), (int) Math.floor(camera.y()), (int) Math.floor(camera.z()));
    }

    /// The cell the camera's eye is in, for a walking camera.
    static Place atEye(Camera camera) {
      var eye = camera.eye();
      return new Place(
          (int) Math.floor(eye[0]), (int) Math.floor(eye[1]), (int) Math.floor(eye[2]));
    }
  }

  private static final int MIN_HALF_EXTENT = 8;
  private static final int MAX_HALF_EXTENT = 300;

  private PlaceHandoff() {}

  /// How far a slice shows on each side of the place, so it covers what the camera showed.
  static int halfExtent(Camera camera) {
    return Math.clamp(Math.round(camera.visibleRadius()), MIN_HALF_EXTENT, MAX_HALF_EXTENT);
  }
}
