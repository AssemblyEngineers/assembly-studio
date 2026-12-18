package org.assemblyengine.studio.view3d;

/// What the 3D view is doing at the moment a click, hover or pick command asks it, as far as the
/// picks care. The pane builds one on the event thread for each question, so the picks read the
/// view's state without holding the view.
///
/// @param mode the view's mode
/// @param closed whether the view has closed
/// @param comparing whether a review's comparison shows in place of the scene
/// @param renderFailed whether graphics failed, so no frame answers a pick
/// @param picksMeshes whether the opening lets drawn cells answer picks
/// @param drawsLayers whether the opening lets the outlines and grips draw
/// @param shownMesh whether a drawn frame is on screen
/// @param frameMatches whether that frame was drawn with the live pick inputs
/// @param toolSession whether a drawing tool owns the pointer
record PickContext(
    ViewMode mode,
    boolean closed,
    boolean comparing,
    boolean renderFailed,
    boolean picksMeshes,
    boolean drawsLayers,
    boolean shownMesh,
    boolean frameMatches,
    boolean toolSession) {

  /// Whether the 3D scene is what the view shows and can take input at all.
  boolean sceneInput() {
    return mode == ViewMode.SCENE && !closed && !comparing && !renderFailed;
  }

  /// Whether mesh-backed input can read the cells in the current view. It needs a published frame
  /// drawn with the same scene, projection and visibility options as the live cell queries.
  boolean picksCells() {
    return sceneInput() && picksMeshes && frameMatches;
  }

  /// Whether what the view draws over the scene can be picked: the overlays draw, and any frame on
  /// screen matches the inputs they are projected with.
  boolean overlayPicks() {
    return sceneInput() && drawsLayers && (!shownMesh || frameMatches);
  }
}
