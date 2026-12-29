package org.assemblyengine.studio.view3d;

import java.awt.Rectangle;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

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
    leaveWalk();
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
    leaveWalk();
    place(framing.reset());
  }

  /// Walks with the eye [Camera#EYE_HEIGHT] above the top of a cell, looking level along the
  /// heading the camera had. The orbit camera from before is kept for [#leaveWalk]. Already
  /// walking, this moves the eye without losing that camera.
  ///
  /// @param x the x of the cell, whose middle the eye is above
  /// @param y the y of the cell, whose top face the builder stands on
  /// @param z the z of the cell, whose middle the eye is above
  void walkFromCell(long x, long y, long z) {
    walkWithEyeAt(x + 0.5, y + 1 + Camera.EYE_HEIGHT, z + 0.5);
  }

  /// Walks from inside a box, at its middle and on its floor, or at its height's middle where the
  /// box is lower than a standing eye. The eye starts within the box either way.
  void walkInside(SliceSource.Extent box) {
    double top = box.maxY() + 1.0;
    double eyeY = box.minY() + 1 + Camera.EYE_HEIGHT;
    if (eyeY > top - 0.1) eyeY = (box.minY() + top) / 2;
    walkWithEyeAt((box.minX() + box.maxX() + 1) / 2.0, eyeY, (box.minZ() + box.maxZ() + 1) / 2.0);
  }

  private void walkWithEyeAt(double x, double y, double z) {
    var from = pose.camera();
    pose.beginWalk();
    builderMove(Camera.walking(x, y, z, from.yaw(), 0), null);
  }

  /// Returns to the orbit camera from before walking, or does nothing when not walking. Framing
  /// moves call this first, so they fit from the orbit view they always have.
  void leaveWalk() {
    var back = pose.leaveWalk();
    if (back != null) builderMove(back, null);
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
    if (pose.walking() || width <= 0 || height <= 0) {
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

  /// Moves the view by a scroll in pixels, sideways for Shift and up or down for Option. Orbiting
  /// it pans, and walking it looks about the eye, horizontally and vertically: the same turn as a
  /// drag, chosen here and not left to the pan path.
  void scrollByPixels(double dx, double dy) {
    if (pose.walking()) builderMove(pose.lookedByPixels(dx, dy), null);
    else panByPixels(dx, dy);
  }

  /// Turns around the target by a pointer drag, in radians.
  void orbit(double yaw, double pitch) {
    builderMove(pose.turned(yaw, pitch), null);
  }

  /// Looks at a place, keeping the height for two numbers.
  void goTo(Coordinates place) {
    leaveWalk();
    builderMove(pose.lookingAt(place), null);
  }

  /// Brings `box` into the visible scene.
  ///
  /// @param evenInside whether to bring an element closer even if it fits in the current frame
  void frameSelection(SliceSource.Extent box, boolean evenInside) {
    leaveWalk();
    var fitted =
        viewport.sceneProjection().frameClipped(box, StudioTheme.px("space-8"), evenInside);
    if (fitted != null) goToPlace(fitted);
  }

  /// Frames a finding with the same surrounding context as a selected shape.
  void frameFinding(SliceSource.Extent bounds) {
    frameBox(ViewSelection.withContext(bounds));
  }

  /// Goes to a group of changes, with a quarter of its longest side around it and no less than two
  /// blocks, so a single cell still shows what it touches.
  void frameChange(SliceSource.Extent bounds) {
    int longest =
        Math.max(
            bounds.maxX() - bounds.minX(),
            Math.max(bounds.maxY() - bounds.minY(), bounds.maxZ() - bounds.minZ()));
    int margin = Math.max(2, longest / 4);
    frameBox(
        new SliceSource.Extent(
            bounds.minX() - margin,
            bounds.minY() - margin,
            bounds.minZ() - margin,
            bounds.maxX() + margin,
            bounds.maxY() + margin,
            bounds.maxZ() + margin));
  }

  private void frameBox(SliceSource.Extent box) {
    int w = viewport.width(), h = viewport.height();
    if (w <= 0 || h <= 0) return;
    leaveWalk();
    var area = viewport.editBounds();
    if (area.isEmpty()) area = new Rectangle(0, 0, w, h);
    var fitted =
        new SceneProjection(pose.camera(), w, h, area, false, viewport.paletteClearEdge())
            .frameCentered(box, StudioTheme.px("space-8"));
    if (fitted != null) goToPlace(fitted);
  }

  /// Top or Side opens on the place the camera looks at, but only when the builder navigated the
  /// camera since the last switch, so a slice the builder left is not replaced by an unchanged one.
  void carryPlaceIntoSlice(ViewMode from) {
    boolean carry = navigated && from == ViewMode.SCENE && !slices.isPlanShowing();
    navigated = false;
    // A walking builder is at the eye, not at the target two blocks ahead of it.
    var camera = pose.camera();
    var place = pose.walking() ? PlaceHandoff.Place.atEye(camera) : PlaceHandoff.Place.at(camera);
    if (carry) slices.showPlaceWhenSized(place, PlaceHandoff.halfExtent(camera));
  }

  /// A move the builder made by orbiting, panning, zooming, flying or going to a place. Fitting and
  /// framing go through [#moveTo], which is not a choice of place.
  private void builderMove(Camera next, PreviewPointer.@Nullable ZoomAnchor anchor) {
    navigated = true;
    framing.builderMoved();
    place(next, anchor);
  }

  private void place(Camera next, PreviewPointer.@Nullable ZoomAnchor anchor) {
    boolean changed = !next.equals(pose.camera());
    if (mode.get() == ViewMode.SCENE && changed) picker.clearTarget();
    pose.place(next);
    opening.cameraPlaced(next);
    if (changed) pointer.cameraMoved(anchor);
    placed.run();
    for (var listener : cameraListeners) listener.accept(next);
  }
}
