package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.Timer;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.jspecify.annotations.Nullable;

/// Decides when site and design inputs may place the 3D camera. The pane owns the live transform
/// and applies placements synchronously on the event thread. A builder placement protects that
/// transform from arrivals. Reset releases that protection and can wait for a usable home.
///
/// A first frame held for the design's outlines has a deadline, so a check that never comes cannot
/// hold the scene back. A cancelled wait has no deadline: every way the wait ends stops it.
final class SceneFraming {
  /// The persistent scene area excludes chrome that also has to fit around the reset pose.
  record View(ViewMode mode, SceneProjection projection, int padding) {
    @Nullable Camera fitRecorded(Camera recorded, @Nullable Extent subject) {
      return mode == ViewMode.SCENE ? projection.frameRecorded(recorded, subject, padding) : null;
    }

    @Nullable Camera fit(@Nullable Extent extent) {
      return fitFrom(projection.camera(), extent);
    }

    @Nullable Camera fitFrom(Camera from, @Nullable Extent extent) {
      if (mode != ViewMode.SCENE || extent == null) return null;
      return projection.withCamera(from).frameCentered(extent, padding);
    }

    boolean fits(Extent extent) {
      return projection.fits(extent, padding);
    }
  }

  private record DesignFrame(Camera pose, Extent extent) {}

  // A fit that still holds moves to a nearer one only when it is at least this much nearer, so a
  // pane that settles by a pixel or two does not nudge the camera.
  private static final double NEARER_FIT = 0.98;

  private final Consumer<Camera> place;
  private Camera home;
  private boolean homeReady;
  private boolean homeProvisional;
  private boolean resetPending;
  private boolean moved;
  private boolean framed;
  private boolean provisionalPlacement;
  private boolean seenInScene;
  private boolean firstElementExpected;

  // A pending fit keeps the design eligible for the next layout. It cannot revoke a design frame
  // already placed, which protects the live view from a rough suggestion in the meantime.
  // A completed fit always has a designFrame.
  private boolean designFitPending = true;
  @Nullable private DesignFrame designFrame;
  @Nullable private Double groundHeight;
  @Nullable private Extent firstGroundedExtent;
  @Nullable private Extent terrainOrCells;
  @Nullable private Camera extentFrame;
  private boolean extentFitted;
  @Nullable private Camera heldSuggestion;
  private final Timer outlineDeadline;
  // The camera a recorded sample opened with, framed for no window in particular, while no fitted
  // or suggested home has replaced it. Layout and Fit to site fit its subject to the pane.
  @Nullable private Camera recorded;

  /// @param outlineDeadlinePassed runs on the event thread when a held first frame has waited for
  ///   outlines as long as it may
  SceneFraming(
      Camera home, boolean homeReady, Consumer<Camera> place, Runnable outlineDeadlinePassed) {
    this.home = home;
    this.homeReady = homeReady;
    recorded = homeReady ? home : null;
    this.framed = homeReady;
    this.place = place;
    // Long enough for a check on a busy machine; only a check that never comes waits it out.
    outlineDeadline = new Timer(10_000, event -> outlineDeadlinePassed.run());
    outlineDeadline.setRepeats(false);
  }

  void builderMoved() {
    moved = true;
  }

  boolean moved() {
    return moved;
  }

  boolean framed() {
    return framed;
  }

  /// A fit in another mode or before layout is useful as Reset home. An automatic opening in 3D
  /// still needs its measured fit. A builder or restored pose takes authority immediately.
  boolean readyToDraw() {
    return moved || framed && !provisionalPlacement;
  }

  void leftMeasurableScene() {
    if (readyToDraw()) seenInScene = true;
  }

  boolean remember(ViewMode mode) {
    return moved || readyToDraw() && (designFrame != null || seenInScene || mode == ViewMode.SCENE);
  }

  void awaitingHome() {
    homeReady = false;
  }

  Camera reset() {
    moved = false;
    resetPending = !homeReady;
    framed = homeReady;
    provisionalPlacement = homeProvisional;
    return home;
  }

  boolean offer(Camera suggestion) {
    return recordHome(suggestion, designFrame == null, false);
  }

  void offerHome(Camera suggestion, @Nullable Extent ground, @Nullable Extent authored, View view) {
    if (ground != null) terrainOrCells = ground;
    var fitted = view.fitFrom(suggestion, ground != null ? ground : designExtent(authored));
    recordHome(fitted == null ? suggestion : fitted, false, false);
  }

  private boolean recordHome(Camera pose, boolean placeAutomatically, boolean provisional) {
    recorded = null;
    home = pose;
    homeReady = true;
    homeProvisional = provisional;
    if (moved || (!placeAutomatically && !resetPending)) return false;
    resetPending = false;
    framed = true;
    provisionalPlacement = provisional;
    place.accept(pose);
    return true;
  }

  /// Returns whether the first frame now waits for outlines, with its deadline running.
  boolean worldArrived(
      Camera suggestion,
      double height,
      boolean outlinesExpected,
      @Nullable Extent ground,
      @Nullable Extent authored,
      View view) {
    groundHeight = height;
    if (preferOutlines(authored, view)) {
      cancelWait();
    } else if (outlinesExpected && !readyToDraw()) {
      // Reset can use the suggestion while the opening waits for a single, better first view.
      home = suggestion;
      homeReady = true;
      homeProvisional = false;
      heldSuggestion = suggestion;
      if (!outlineDeadline.isRunning()) outlineDeadline.start();
      return true;
    } else if (ground == null || outlinesExpected) {
      offer(suggestion);
    } else {
      frameExtent(ground, suggestion, view);
    }
    return false;
  }

  boolean waitingForOutlines() {
    return heldSuggestion != null;
  }

  void cancelWait() {
    heldSuggestion = null;
    outlineDeadline.stop();
  }

  /// How long a held first frame waits for outlines, for tests.
  void outlineDeadline(int millis) {
    outlineDeadline.setInitialDelay(millis);
  }

  /// Whether a held first frame's deadline is running, for tests.
  boolean outlineDeadlineRunning() {
    return outlineDeadline.isRunning();
  }

  void finishWaitingForOutlines(@Nullable Extent authored, View view) {
    var suggestion = heldSuggestion;
    cancelWait();
    if (suggestion != null && !readyToDraw() && !preferOutlines(authored, view)) offer(suggestion);
  }

  /// A stopped opening may still have terrain and a home computed from it before the design
  /// finished checking. Show that scene without waiting for declarations that may never arrive.
  void openingInterrupted(@Nullable Extent authored, View view) {
    finishWaitingForOutlines(authored, view);
    if (!readyToDraw() && homeReady && !homeProvisional) offer(home);
  }

  void frameResidentDesign(List<TileMesh> meshes, View view) {
    if (readyToDraw() || waitingForOutlines()) return;
    Extent extent = null;
    for (var mesh : meshes) {
      if (mesh.quadCount() > 0) extent = SlicePane.union(extent, meshExtent(mesh.bounds()));
    }
    if (extent != null)
      frameExtent(extent, roughDesignFrame(extent, view.projection().camera()), view);
  }

  private static Extent meshExtent(Bounds bounds) {
    // Mesh bounds end at faces, while a frame extent includes its last cell.
    return new Extent(
        cellIndex(bounds.minX()),
        bounds.minY(),
        cellIndex(bounds.minZ()),
        cellIndex(Math.max(bounds.minX(), bounds.maxX() - 1)),
        Math.max(bounds.minY(), bounds.maxY() - 1),
        cellIndex(Math.max(bounds.minZ(), bounds.maxZ() - 1)));
  }

  private static int cellIndex(long coordinate) {
    return Math.clamp(coordinate, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  private void frameExtent(Extent extent, Camera suggestion, View view) {
    terrainOrCells = extent;
    var fitted = view.fit(extent);
    recordExtentFrame(fitted == null ? suggestion : fitted, fitted != null);
  }

  void noDesignElements(@Nullable Extent authored, View view) {
    firstElementExpected = true;
    finishWaitingForOutlines(authored, view);
  }

  void outlinesPublished(
      @Nullable Extent authored,
      @Nullable Extent grounded,
      boolean declarationsPresent,
      View view) {
    // The outlines are the first box a recorded sample's fit can measure; until now its sphere
    // stood in, which is larger than the subject it holds.
    if (!moved && view.mode() == ViewMode.SCENE) followRecordedHome(authored, view);
    firstGroundedExtent = grounded;
    var extent = SlicePane.union(authored, firstGroundedExtent);
    if (extent != null) {
      if (!framed && !moved) {
        frameDesignIfPending(() -> authored, view);
        frameUnfittedDesign(extent, view);
      } else if (firstElementExpected && !moved) {
        // The first element after an empty design can be outside the existing site view.
        framed = true;
        place.accept(roughDesignFrame(extent, view.projection().camera()));
      }
      firstElementExpected = false;
    }
    frameDesignIfPending(() -> authored, view);
    if (extent != null) cancelWait();
    else if (declarationsPresent) finishWaitingForOutlines(authored, view);
  }

  void groundedExtentChanged(Supplier<Extent> current) {
    // A resident tile may move a footprint's display plane. Only a declaration publication can
    // put that footprint into the automatic frame again.
    if (firstGroundedExtent != null && !firstGroundedExtent.equals(current.get()))
      firstGroundedExtent = null;
  }

  private boolean preferOutlines(@Nullable Extent authored, View view) {
    var extent = SlicePane.union(authored, firstGroundedExtent);
    if (moved || extent == null) return false;
    designFitPending = true;
    frameDesignIfPending(() -> authored, view);
    frameUnfittedDesign(extent, view);
    return true;
  }

  private void frameUnfittedDesign(Extent extent, View view) {
    // In 3D, layout provides the first fit. Other modes can establish a provisional 3D pose.
    if (designFitPending && !framed && !moved && view.mode() != ViewMode.SCENE)
      recordHome(roughDesignFrame(extent, view.projection().camera()), true, true);
  }

  private static Camera roughDesignFrame(Extent extent, Camera from) {
    double x = (extent.minX() + (double) extent.maxX() + 1) / 2;
    double y = (extent.minY() + (double) extent.maxY() + 1) / 2;
    double z = (extent.minZ() + (double) extent.maxZ() + 1) / 2;
    double span =
        Math.max(
            Math.max(
                (double) extent.maxX() - extent.minX(), (double) extent.maxY() - extent.minY()),
            (double) extent.maxZ() - extent.minZ());
    return new Camera(x, y, z, from.yaw(), from.pitch(), Math.max(12, span * 2));
  }

  private @Nullable Extent designExtent(@Nullable Extent authored) {
    return SlicePane.union(authoredWithGround(authored), firstGroundedExtent);
  }

  private @Nullable Extent authoredWithGround(@Nullable Extent authored) {
    if (authored == null || groundHeight == null) return authored;
    int ground = (int) Math.floor(groundHeight);
    return new Extent(
        authored.minX(),
        Math.min(authored.minY(), ground),
        authored.minZ(),
        authored.maxX(),
        Math.max(authored.maxY(), ground),
        authored.maxZ());
  }

  @Nullable Camera fitWithCurrentFootprints(
      @Nullable Extent authored, @Nullable Extent grounded, View view) {
    var extent = SlicePane.union(authoredWithGround(authored), grounded);
    return view.fit(extent == null ? terrainOrCells : extent);
  }

  /// Fits a recorded sample's home to the pane when its subject would run past the canvas or under
  /// the floating palette, so Reset and Fit to site show it whole, and returns to the recorded
  /// camera once it fits as made. Does nothing once another home replaced the recorded one.
  ///
  /// A recorded camera brings no box, so `authored` (the design's outlines) stands for its subject
  /// once they have arrived.
  void refitRecordedHome(View view, @Nullable Extent authored) {
    if (recorded == null) return;
    var fitted = view.fitRecorded(recorded, authored);
    home = fitted != null ? fitted : recorded;
  }

  /// Refits a recorded home the pane still shows, or an earlier fit of it, and places the result.
  private void followRecordedHome(@Nullable Extent authored, View view) {
    if (recorded == null || !home.equals(view.projection().camera())) return;
    refitRecordedHome(view, authored);
    if (!home.equals(view.projection().camera())) place.accept(home);
  }

  void layout(Supplier<Extent> authored, View view, boolean allowRefit) {
    if (moved || view.mode() != ViewMode.SCENE) return;
    if (allowRefit) {
      followRecordedHome(authored.get(), view);
      refitDesign(authored, view);
      refitExtent(view);
    }
    frameDesignIfPending(authored, view);
  }

  void frameDesignIfPending(Supplier<Extent> authored, View view) {
    if (designFitPending && !moved && view.mode() == ViewMode.SCENE)
      placeDesignFrame(designExtent(authored.get()), view);
  }

  private void placeDesignFrame(@Nullable Extent extent, View view) {
    var fitted = view.fit(extent);
    if (fitted == null || extent == null) return;
    designFitPending = false;
    designFrame = new DesignFrame(fitted, extent);
    recordHome(fitted, true, false);
  }

  private void refitDesign(Supplier<Extent> authored, View view) {
    if (designFitPending) return;
    var made = Objects.requireNonNull(designFrame);
    if (!made.pose().equals(view.projection().camera())) return;
    // A changed design does not chase the builder around the site as the pane lays out.
    var extent = designExtent(authored.get());
    if (made.extent().equals(extent) && !view.fits(made.extent())) placeDesignFrame(extent, view);
  }

  private void recordExtentFrame(Camera pose, boolean fitted) {
    if (recordHome(pose, designFrame == null, !fitted)) {
      extentFrame = pose;
      extentFitted = fitted;
    }
  }

  private void refitExtent(View view) {
    if (designFrame != null
        || extentFrame == null
        || !extentFrame.equals(view.projection().camera())) return;
    // A rough frame still needs its first fit. An actual fit that still fits the pane never backs
    // away, but it comes nearer once the pane has grown since: a pane that was narrow for a moment
    // while it opened would otherwise leave the site small in the wider pane that follows.
    var ground = terrainOrCells;
    if (ground == null) return;
    var fitted = view.fit(ground);
    if (fitted == null) return;
    boolean holds = extentFitted && view.fits(ground);
    if (holds && fitted.distance() >= extentFrame.distance() * NEARER_FIT) return;
    recordExtentFrame(fitted, true);
  }
}
