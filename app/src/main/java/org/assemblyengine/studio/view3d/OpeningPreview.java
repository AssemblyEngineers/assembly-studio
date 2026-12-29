package org.assemblyengine.studio.view3d;

import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.jspecify.annotations.Nullable;

/// Owns the first published drawing. The render worker may prepare meshes before a usable camera
/// exists. Only a readback for the current placement can take over the empty view.
final class OpeningPreview {
  private enum Stage {
    ORDINARY,
    PREPARING,
    SETTLED
  }

  enum Readback {
    DISCARD,
    FIRST,
    CONTINUING
  }

  record Presentation(boolean empty, boolean preparing) {}

  private final SceneFraming framing;
  private Stage stage = Stage.ORDINARY;
  private @Nullable PreviewProgress progress;
  private @Nullable String explicitProgress;
  private boolean endAfterOutlines;
  private boolean waitingForWorld;
  private Camera camera;
  private boolean placed;
  private boolean builderPlaced;
  private long placement;

  OpeningPreview(SceneFraming framing, Camera camera) {
    this.framing = framing;
    this.camera = camera;
    placed = framing.readyToDraw();
    builderPlaced = framing.moved();
  }

  /// Admission is attached to where a frame came from. Consecutive builder moves belong to one
  /// placement so a drag can use completed frames while newer ones are still in flight.
  void cameraPlaced(Camera next) {
    boolean nowPlaced = framing.readyToDraw();
    boolean nowBuilder = framing.moved();
    if (guarded()
        && (placed != nowPlaced
            || builderPlaced != nowBuilder
            || nowPlaced && !nowBuilder && !camera.equals(next))) placement++;
    camera = next;
    placed = nowPlaced;
    builderPlaced = nowBuilder;
  }

  long placement() {
    return placement;
  }

  boolean guarded() {
    return stage != Stage.ORDINARY;
  }

  boolean needsPlacement() {
    return guarded() && !placed;
  }

  boolean progress(@Nullable PreviewProgress next, boolean hasMesh) {
    progress = next != null && next.stop() != null ? next : null;
    // A retryable outcome ends the progress surface even when no mesh will arrive. A cleared
    // notice can mean the source finished loading before its first readback is published.
    if (next != null && next.retry() != null && progress == null) {
      if (!finish()) return false;
      // The outcome can replace the scene. Give any remaining drawing its own readback.
      placement++;
      return true;
    }
    return progress != null && begin(hasMesh);
  }

  boolean siteOpening(
      @Nullable String site, boolean drawing, int completed, int total, boolean hasMesh) {
    if (site != null) {
      endAfterOutlines = false;
      explicitProgress = siteStage(site, drawing, completed, total);
      return begin(hasMesh);
    }
    endAfterOutlines = framing.waitingForOutlines() && explicitProgress != null;
    if (!endAfterOutlines) finish();
    return false;
  }

  private static String siteStage(String site, boolean drawing, int completed, int total) {
    if (drawing) return "Drawing the design";
    return total > 0
        ? "Loading the world: " + completed + " of " + total + " tiles"
        : "Opening " + site;
  }

  private boolean begin(boolean hasMesh) {
    if (hasMesh || stage == Stage.PREPARING) return false;
    stage = Stage.PREPARING;
    placement++;
    return true;
  }

  void outlinesSettled() {
    if (endAfterOutlines) finish();
  }

  /// A terminal or empty result retires the progress surface. A later partial draw still needs
  /// authority, so settling cannot let provisional pixels through.
  boolean finish() {
    boolean changed = stage == Stage.PREPARING;
    if (changed) stage = Stage.SETTLED;
    explicitProgress = null;
    endAfterOutlines = false;
    return changed;
  }

  boolean explicitOpening() {
    return explicitProgress != null;
  }

  void waitingForWorld(boolean waiting, boolean hasMesh) {
    waitingForWorld = waiting && !hasMesh;
  }

  Presentation presentation(boolean mesh, boolean outlines, boolean drawing, boolean retaining) {
    boolean showsOutlines = outlines && drawsLayers(drawing);
    boolean empty = !showsOutlines && !drawing && (!mesh || waitingForWorld && !retaining);
    boolean waiting = stage == Stage.PREPARING && !showsOutlines && !drawing && !mesh;
    return new Presentation(empty, waiting);
  }

  String caption(boolean footerShowsProgress) {
    if (!footerShowsProgress) {
      if (progress != null) return progress.message();
      if (explicitProgress != null) return explicitProgress;
    }
    return "Preparing the 3D view";
  }

  boolean canStop() {
    return progress != null;
  }

  boolean drawsLayers(boolean drawing) {
    return !guarded() || placed || drawing;
  }

  boolean picksMeshes() {
    // Moving the camera establishes a placement. The cells become pickable on publication.
    return !guarded();
  }

  boolean showsPose(boolean engineStarting, boolean drawing) {
    return !guarded() && !engineStarting || placed || drawing;
  }

  Readback readback(long drawnPlacement, boolean empty, boolean sameSize) {
    if (!guarded()) return Readback.CONTINUING;
    if (!placed || empty || !sameSize || drawnPlacement != placement) return Readback.DISCARD;
    stage = Stage.ORDINARY;
    return Readback.FIRST;
  }
}
