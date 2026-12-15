package org.assemblyengine.studio.view3d;

import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.view3d.SliceSource.Extent;

/// Decides when site and design inputs may place the 3D camera. The pane owns the live transform
/// and applies placements synchronously on the event thread. A builder placement protects that
/// transform from arrivals. Reset releases that protection and can wait for a usable home.
final class SceneFraming {
  /// The persistent scene area excludes chrome that also has to fit around the reset pose.
  record View(ViewMode mode, SceneProjection projection, int padding) {
    Camera fit(Extent extent) {
      return fitFrom(projection.camera(), extent);
    }

    Camera fitFrom(Camera from, Extent extent) {
      if (mode != ViewMode.SCENE || extent == null) return null;
      return new SceneProjection(from, projection.width(), projection.height(), projection.area())
          .frameCentered(extent, padding);
    }

    boolean fits(Extent extent) {
      return projection.fits(extent, padding);
    }
  }

  private record DesignFrame(Camera pose, Extent extent) {}

  private final Consumer<Camera> place;
  private Camera home;
  private boolean homeReady;
  private boolean resetPending;
  private boolean moved;
  private boolean framed;
  private boolean seenInScene;
  private boolean firstElementExpected;

  // A pending fit keeps the design eligible for the next layout. It cannot revoke a design frame
  // already placed, which protects the live view from a rough suggestion in the meantime.
  // A completed fit always has a designFrame.
  private boolean designFitPending = true;
  private DesignFrame designFrame;
  private Double groundHeight;
  private Extent firstGroundedExtent;
  private Extent groundExtent;
  private Camera groundFrame;
  private boolean groundFitted;
  private Camera heldSuggestion;

  SceneFraming(Camera home, boolean homeReady, Consumer<Camera> place) {
    this.home = home;
    this.homeReady = homeReady;
    this.framed = homeReady;
    this.place = place;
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

  void leftMeasurableScene() {
    if (framed) seenInScene = true;
  }

  boolean remember(ViewMode mode) {
    return moved || framed && (designFrame != null || seenInScene || mode == ViewMode.SCENE);
  }

  void awaitingHome() {
    homeReady = false;
  }

  Camera reset() {
    moved = false;
    resetPending = !homeReady;
    framed = homeReady;
    return home;
  }

  boolean offer(Camera suggestion) {
    return recordHome(suggestion, designFrame == null);
  }

  void offerHome(Camera suggestion, Extent ground, Extent authored, View view) {
    if (ground != null) groundExtent = ground;
    var fitted = view.fitFrom(suggestion, ground != null ? ground : designExtent(authored));
    recordHome(fitted == null ? suggestion : fitted, false);
  }

  private boolean recordHome(Camera pose, boolean placeAutomatically) {
    home = pose;
    homeReady = true;
    if (moved || (!placeAutomatically && !resetPending)) return false;
    resetPending = false;
    framed = true;
    place.accept(pose);
    return true;
  }

  /// Returns whether the pane should start or restart its outline deadline.
  boolean worldArrived(
      Camera suggestion,
      double height,
      boolean outlinesExpected,
      Extent ground,
      Extent authored,
      View view) {
    groundHeight = height;
    if (preferOutlines(authored, view)) {
      cancelWait();
    } else if (outlinesExpected && !moved && !framed) {
      // Reset can use the suggestion while the opening waits for a single, better first view.
      home = suggestion;
      homeReady = true;
      heldSuggestion = suggestion;
      return true;
    } else if (ground == null || outlinesExpected) {
      offer(suggestion);
    } else {
      groundExtent = ground;
      var fitted = view.fit(ground);
      recordGroundFrame(fitted == null ? suggestion : fitted, fitted != null);
    }
    return false;
  }

  boolean waitingForOutlines() {
    return heldSuggestion != null;
  }

  void cancelWait() {
    heldSuggestion = null;
  }

  void finishWaitingForOutlines(Extent authored, View view) {
    var suggestion = heldSuggestion;
    cancelWait();
    if (suggestion != null && !moved && !framed && !preferOutlines(authored, view))
      offer(suggestion);
  }

  void noDesignElements(Extent authored, View view) {
    firstElementExpected = true;
    finishWaitingForOutlines(authored, view);
  }

  void outlinesPublished(Extent authored, Extent grounded, boolean declarationsPresent, View view) {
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

  private boolean preferOutlines(Extent authored, View view) {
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
      offer(roughDesignFrame(extent, view.projection().camera()));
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

  private Extent designExtent(Extent authored) {
    return SlicePane.union(authoredWithGround(authored), firstGroundedExtent);
  }

  private Extent authoredWithGround(Extent authored) {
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

  Camera fitWithCurrentFootprints(Extent authored, Extent grounded, View view) {
    var extent = SlicePane.union(authoredWithGround(authored), grounded);
    return view.fit(extent == null ? groundExtent : extent);
  }

  void layout(Supplier<Extent> authored, View view, boolean allowRefit) {
    if (moved || view.mode() != ViewMode.SCENE) return;
    if (allowRefit) {
      refitDesign(authored, view);
      refitGround(view);
    }
    frameDesignIfPending(authored, view);
  }

  void frameDesignIfPending(Supplier<Extent> authored, View view) {
    if (designFitPending && !moved && view.mode() == ViewMode.SCENE)
      placeDesignFrame(designExtent(authored.get()), view);
  }

  private void placeDesignFrame(Extent extent, View view) {
    var fitted = view.fit(extent);
    if (fitted == null) return;
    designFitPending = false;
    designFrame = new DesignFrame(fitted, extent);
    recordHome(fitted, true);
  }

  private void refitDesign(Supplier<Extent> authored, View view) {
    if (designFitPending || !designFrame.pose().equals(view.projection().camera())) return;
    // A changed design does not chase the builder around the site as the pane lays out.
    var extent = designExtent(authored.get());
    if (designFrame.extent().equals(extent) && !view.fits(extent)) placeDesignFrame(extent, view);
  }

  private void recordGroundFrame(Camera pose, boolean fitted) {
    if (recordHome(pose, designFrame == null)) {
      groundFrame = pose;
      groundFitted = fitted;
    }
  }

  private void refitGround(View view) {
    if (designFrame != null
        || groundFrame == null
        || !groundFrame.equals(view.projection().camera())) return;
    // A rough frame still needs its first fit. An actual fit stays put while it fits the pane.
    if (groundFitted && view.fits(groundExtent)) return;
    var fitted = view.fit(groundExtent);
    if (fitted != null) recordGroundFrame(fitted, true);
  }
}
