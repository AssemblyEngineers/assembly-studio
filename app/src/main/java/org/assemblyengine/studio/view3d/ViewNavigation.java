package org.assemblyengine.studio.view3d;

import java.awt.Rectangle;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.theme.StudioTheme;

/// Where the 3D camera goes and who hears that it went: the builder's moves by pointer, key or
/// command, moves by code, framing a selection or a finding, and the camera listeners.
///
/// A move places the camera in one order: the hovered pick target is cleared, the pose and the
/// opening take the camera, the pointer learns of a real move, the view reacts, and then the
/// listeners hear of it. The view's reaction touches several of its parts at once, so it stays the
/// pane's and runs as `placed`.
///
/// Threads: the event thread only, like the pose it moves.
final class ViewNavigation {
  private final ViewPose pose;
  private final SceneFraming framing;
  private final ViewportGeometry viewport;
  private final SlicePane slices;
  private final Supplier<ViewMode> mode;
  private final ElementPicker picker;
  private final OpeningPreview opening;
  private final PreviewPointer pointer;
  private final Runnable placed;
  private final List<Consumer<Camera>> cameraListeners = new CopyOnWriteArrayList<>();
  // Whether the builder moved the camera since the view last switched to Top or Side.
  private boolean navigated;

  /// @param pose where the camera is
  /// @param framing whether the builder has taken the camera, and the site's Reset pose
  /// @param viewport the size and bounds a framing fits into
  /// @param slices Top and Side, which can open on the place the camera looks at
  /// @param mode the view's mode now
  /// @param picker the element pick, whose hovered target a move in the 3D view clears
  /// @param opening the opening, which tracks where each frame was placed
  /// @param pointer the pointer readout, which a move invalidates
  /// @param placed the view's own reaction to a placed camera, before the listeners hear of it
  ViewNavigation(
      ViewPose pose,
      SceneFraming framing,
      ViewportGeometry viewport,
      SlicePane slices,
      Supplier<ViewMode> mode,
      ElementPicker picker,
      OpeningPreview opening,
      PreviewPointer pointer,
      Runnable placed) {
    this.pose = Objects.requireNonNull(pose);
    this.framing = Objects.requireNonNull(framing);
    this.viewport = Objects.requireNonNull(viewport);
    this.slices = Objects.requireNonNull(slices);
    this.mode = Objects.requireNonNull(mode);
    this.picker = Objects.requireNonNull(picker);
    this.opening = Objects.requireNonNull(opening);
    this.pointer = Objects.requireNonNull(pointer);
    this.placed = Objects.requireNonNull(placed);
  }

  /// Calls `listener`, on the event thread, with each camera the view takes.
  void onCameraChange(Consumer<Camera> listener) {
    cameraListeners.add(listener);
  }

  void removeCameraListener(Consumer<Camera> listener) {
    cameraListeners.remove(listener);
  }

  /// Sets the camera by code, not by a choice of place: an opening or whole-design fit, a restore,
  /// an extension's camera. The camera is the builder's from now on, but Top and Side do not open
  /// on it. A move whose purpose is a particular place goes through [#goToPlace].
  void moveTo(Camera next) {
    framing.builderMoved();
    place(next, null);
  }

  /// Moves the camera because the builder asked to see a particular place: Show in view, going to a
  /// finding or a changed element. Top and Side open on this place at their next switch.
  void goToPlace(Camera next) {
    navigated = true;
    moveTo(next);
  }

  /// Returns to the site's framed pose, including a frame that is still loading.
  void resetCamera() {
    place(framing.reset());
  }

  /// Places the camera without making it the builder's, as framing does.
  void place(Camera next) {
    place(next, null);
  }

  void orbitSteps(double yaw, double pitch) {
    builderMove(pose.orbitedBySteps(yaw, pitch), null);
  }

  void panSteps(double right, double up) {
    builderMove(pose.pannedBySteps(right, up), null);
  }

  void flySteps(double forward, double right, double up) {
    builderMove(pose.flownBySteps(forward, right, up), null);
  }

  void zoom(double factor) {
    builderMove(pose.zoomed(factor), null);
  }

  /// Zooms toward what is under a spot of the view, which stays under it. Toward a cell found under
  /// the resting pointer the camera stops short of its face, so it never goes into the ground; with
  /// none it zooms toward the spot at the target's depth.
  void zoomAt(double factor, int x, int y) {
    int width = viewport.width(), height = viewport.height();
    if (width <= 0 || height <= 0) {
      zoom(factor);
      return;
    }
    var anchor = pointer.zoomAnchorAt(new PreviewPointer.Pixel(x, y));
    double depth = anchor == null ? Double.NaN : anchor.depth();
    builderMove(pose.zoomedToward(factor, x, y, width, height, depth), anchor);
  }

  /// Slides the view by a pointer drag in pixels.
  void panByPixels(double dx, double dy) {
    builderMove(pose.pannedByPixels(dx, dy, viewport.height()), null);
  }

  /// Turns around the target by a pointer drag, in radians.
  void orbit(double yaw, double pitch) {
    builderMove(pose.camera().orbit(yaw, pitch), null);
  }

  /// Looks at a place, keeping the height for two numbers.
  void goTo(Coordinates place) {
    builderMove(pose.lookingAt(place), null);
  }

  /// Brings `box` into the visible scene.
  ///
  /// @param evenInside whether to bring an element closer even if it fits in the current frame
  void frameSelection(SliceSource.Extent box, boolean evenInside) {
    var fitted =
        viewport.sceneProjection().frameClipped(box, StudioTheme.px("space-8"), evenInside);
    if (fitted != null) goToPlace(fitted);
  }

  /// Frames a finding with the same surrounding context as a selected shape.
  void frameFinding(SliceSource.Extent bounds) {
    int w = viewport.width(), h = viewport.height();
    if (w <= 0 || h <= 0) return;
    var area = viewport.editBounds();
    if (area.isEmpty()) area = new Rectangle(0, 0, w, h);
    var fitted =
        new SceneProjection(pose.camera(), w, h, area)
            .frameCentered(ViewSelection.withContext(bounds), StudioTheme.px("space-8"));
    if (fitted != null) goToPlace(fitted);
  }

  /// Top or Side opens on the place the camera looks at, but only when the builder navigated the
  /// camera since the last switch, so a slice the builder left is not replaced by an unchanged one.
  void carryPlaceIntoSlice(ViewMode from) {
    boolean carry = navigated && from == ViewMode.SCENE && !slices.isPlanShowing();
    navigated = false;
    if (carry)
      slices.showPlaceWhenSized(
          PlaceHandoff.Place.at(pose.camera()), PlaceHandoff.halfExtent(pose.camera()));
  }

  /// A move the builder made by orbiting, panning, zooming, flying or going to a place. Fitting and
  /// framing go through [#moveTo], which is not a choice of place.
  private void builderMove(Camera next, PreviewPointer.ZoomAnchor anchor) {
    navigated = true;
    framing.builderMoved();
    place(next, anchor);
  }

  private void place(Camera next, PreviewPointer.ZoomAnchor anchor) {
    boolean changed = !next.equals(pose.camera());
    if (mode.get() == ViewMode.SCENE && changed) picker.clearTarget();
    pose.place(next);
    opening.cameraPlaced(next);
    if (changed) pointer.cameraMoved(anchor);
    placed.run();
    for (var listener : cameraListeners) listener.accept(next);
  }
}
