package org.assemblyengine.studio.workspace.preview;

import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.jspecify.annotations.Nullable;

/// Reads and restores the preview settings shared by site memory and named layouts.
public record PreviewPresentation(
    View3dPane pane, @Nullable LocalScene localScene, SceneMarks marks, LayeredScene layers) {

  public void observe(Runnable changed) {
    pane.onCameraChange(camera -> changed.run());
    pane.onModeChange(changed);
    pane.onOptionChange(changed);
    pane.sliceView().onViewChange(changed);
    pane.sliceView().onPan(changed);
  }

  public SiteState snapshot(SiteState base, SiteState.@Nullable Selection selection) {
    // A default camera while terrain is loading does not establish the new framing generation.
    var now = pane.framingCamera();
    var eye =
        pane.rememberCamera()
            ? new SiteState.Camera(
                now.x(), now.y(), now.z(), now.yaw(), now.pitch(), now.distance())
            : null;
    var view =
        new SiteState.View(
            eye,
            eye == null ? null : SiteState.View.FRAMING_GENERATION,
            pane.mode().name(),
            pane.nearbySeeThroughChosen(),
            savedHeight(pane.cutRegion()),
            pane.rememberSlice(SchematicView.Mode.PLAN),
            pane.rememberSlice(SchematicView.Mode.ELEVATION),
            selection,
            savedBox(pane.cutRegion()),
            pane.seeThroughElementChosen());
    var shown =
        new SiteState.Layers(
            localScene == null || localScene.worldShown(),
            localScene == null || localScene.designShown(),
            marks.planRemembered(),
            marks.findingsVisible(),
            layers.review().isVisible());
    return base.withView(view).withLayers(shown);
  }

  public void restore(SiteState saved) {
    var view = saved.view();
    if (view != null) restoreView(view);
    var shown = saved.layers();
    if (localScene != null) localScene.showLayers(shown.world(), shown.design());
    marks.restoreLayers(shown.plan(), shown.findings());
    layers.review().setVisible(shown.review());
  }

  // A cut that is only a height is saved as the height it always was, so a site opened in an
  // earlier version keeps it and one saved there opens here with the same picture.
  static @Nullable Integer savedHeight(@Nullable CutRegion cut) {
    if (cut == null || cut.aboveLevel().isEmpty()) return null;
    return cut.aboveLevel().getAsInt();
  }

  static SiteState.@Nullable CutBox savedBox(@Nullable CutRegion cut) {
    if (cut == null || cut.aboveLevel().isPresent()) return null;
    return new SiteState.CutBox(
        bound(cut.minX(), CutRegion.OPEN_LOW),
        bound(cut.maxX(), CutRegion.OPEN_HIGH),
        bound(cut.minY(), CutRegion.OPEN_LOW),
        bound(cut.maxY(), CutRegion.OPEN_HIGH),
        bound(cut.minZ(), CutRegion.OPEN_LOW),
        bound(cut.maxZ(), CutRegion.OPEN_HIGH),
        cut.active().name());
  }

  private static @Nullable Integer bound(int value, int open) {
    return value == open ? null : value;
  }

  /// The cut a saved view holds: its region if it has one that still makes sense, otherwise the old
  /// height, otherwise none.
  static @Nullable CutRegion savedCut(SiteState.View view) {
    var box = view.cutRegion();
    if (box != null) {
      var face = CutRegion.Face.named(box.active());
      try {
        if (face != null)
          return new CutRegion(
              open(box.minX(), CutRegion.OPEN_LOW),
              open(box.maxX(), CutRegion.OPEN_HIGH),
              open(box.minY(), CutRegion.OPEN_LOW),
              open(box.maxY(), CutRegion.OPEN_HIGH),
              open(box.minZ(), CutRegion.OPEN_LOW),
              open(box.maxZ(), CutRegion.OPEN_HIGH),
              face);
      } catch (IllegalArgumentException unusable) {
        // A region that no longer holds together leaves the view uncut, as no saved cut does.
      }
      return null;
    }
    return view.cutHeight() == null ? null : CutRegion.above(view.cutHeight());
  }

  private static int open(@Nullable Integer bound, int open) {
    return bound == null ? open : bound;
  }

  private void restoreView(SiteState.View view) {
    pane.restoreSlices(view.top(), view.side());
    var eye = view.camera();
    if (eye != null
        && Integer.valueOf(SiteState.View.FRAMING_GENERATION).equals(view.framingGeneration())) {
      pane.moveTo(new Camera(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance()));
    }
    // See-through returns to 3D. Profile data is supplied anew each session.
    pane.restoreSeeThrough(view.seeThrough(), view.seeThroughElement());
    pane.cutRegion(savedCut(view));
    try {
      var mode = ViewMode.valueOf(view.mode());
      if (mode != ViewMode.PROFILE) pane.setMode(mode);
    } catch (IllegalArgumentException unknownMode) {
      // A mode from another version leaves the current mode in place.
    }
  }
}
