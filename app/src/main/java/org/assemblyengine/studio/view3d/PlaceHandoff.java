package org.assemblyengine.studio.view3d;

/// Remembers where the 3D camera and the slices last agreed the builder was looking, so a switch
/// between them can carry the place without overwriting a view the builder left on purpose.
///
/// A view moves the other only when it has moved since the last handoff. A slice left untouched
/// returns the camera exactly as it was, and a camera left where it was returns a slice as the
/// builder left it. Event thread only.
final class PlaceHandoff {
  /// A cell the builder is looking at.
  record Place(int x, int y, int z) {
    static Place at(Camera camera) {
      return new Place(
          (int) Math.floor(camera.x()), (int) Math.floor(camera.y()), (int) Math.floor(camera.z()));
    }
  }

  private static final int MIN_HALF_EXTENT = 8;
  private static final int MAX_HALF_EXTENT = 300;

  private Place sceneHeld;
  private Place sliceHeld;

  /// The place a slice entered from 3D should show, or null when the camera is where it was at the
  /// last handoff or is not yet the builder's.
  Place toSlice(Camera camera, boolean cameraIsTheBuilders) {
    if (!cameraIsTheBuilders) return null;
    var place = Place.at(camera);
    if (place.equals(sceneHeld)) return null;
    sceneHeld = place;
    return place;
  }

  /// Records what the slice shows once it has been entered, whether or not it was moved.
  void sliceShows(Place measured) {
    sliceHeld = measured;
  }

  /// The camera that looks where the slice now does, or null when the slice still shows what it
  /// showed on entry. An axis the slice did not change keeps the camera's exact value.
  Camera fromSlice(Place now, Camera camera) {
    if (now == null || sliceHeld == null || now.equals(sliceHeld)) return null;
    var next =
        new Camera(
            now.x() == sliceHeld.x() ? camera.x() : now.x() + 0.5,
            now.y() == sliceHeld.y() ? camera.y() : now.y() + 0.5,
            now.z() == sliceHeld.z() ? camera.z() : now.z() + 0.5,
            camera.yaw(),
            camera.pitch(),
            camera.distance());
    sceneHeld = Place.at(next);
    return next;
  }

  /// How far a slice shows on each side of the place, so it covers what the camera showed.
  static int halfExtent(Camera camera) {
    return Math.clamp(Math.round(camera.visibleRadius()), MIN_HALF_EXTENT, MAX_HALF_EXTENT);
  }
}
