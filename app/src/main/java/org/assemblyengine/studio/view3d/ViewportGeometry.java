package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.Rectangle;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.lsp.LanguageServer;

/// Where the 3D view's camera looks through: the camera, the surface's size and pixel scale, and
/// the part of the surface the scene is visible in.
///
/// Rays, projections and the frame checks read these together, so they come from one place. The
/// class keeps no copy of any of them: each answer reads the pose and the Swing components as they
/// are now.
///
/// Threads: the event thread only. The camera is changed there through [ViewPose], and the size and
/// bounds are Swing's. The render thread never reads this class; it gets the immutable
/// [RenderThread.Params] the pane builds from it on the event thread.
final class ViewportGeometry {
  private final ViewPose pose;
  private final Component surface;
  private final PreviewCanvas canvas;
  private final Component header;

  /// @param pose the camera, the cut level and see-through
  /// @param surface the component the scene is drawn across, whose size and screen set the
  ///   projection and the render size
  /// @param canvas the layered canvas, in `surface`'s coordinates, and the drawing prompt over it
  /// @param header the row over the scene, whose preferred height the scene starts below
  ViewportGeometry(ViewPose pose, Component surface, PreviewCanvas canvas, Component header) {
    this.pose = Objects.requireNonNull(pose);
    this.surface = Objects.requireNonNull(surface);
    this.canvas = Objects.requireNonNull(canvas);
    this.header = Objects.requireNonNull(header);
  }

  Camera camera() {
    return pose.camera();
  }

  /// The view and projection as drawn now, with the near plane the pose gives it.
  float[] viewProjection() {
    return pose.camera().viewProjection((double) width() / Math.max(1, height()), pose.walking());
  }

  int width() {
    return surface.getWidth();
  }

  int height() {
    return surface.getHeight();
  }

  /// The visible 3D scene in surface coordinates. The projection and rays still use the whole
  /// surface, so the drawing prompt can change height without shifting the world under the pointer.
  Rectangle editBounds() {
    var bounds = sceneBounds();
    if (canvas.promptInset() > 0) {
      int promptTop = canvas.promptTop();
      bounds.height = Math.clamp(promptTop - bounds.y, 0, bounds.height);
    }
    return bounds;
  }

  /// The scene below the header, ignoring the drawing prompt.
  Rectangle sceneBounds() {
    var bounds = canvas.component().getBounds();
    bounds.width = Math.max(0, Math.min(bounds.width, width() - bounds.x));
    bounds.height = Math.max(0, Math.min(bounds.height, height() - bounds.y));
    // BorderLayout reserves the header's preferred height. Its children may still have bounds
    // from the previous size while the pane lays out.
    int top = Math.min(bounds.height, header.getPreferredSize().height);
    bounds.y += top;
    bounds.height -= top;
    return bounds;
  }

  /// The projection over the visible scene, with the floating palette's edge for framing to clear.
  SceneProjection sceneProjection() {
    return new SceneProjection(
        pose.camera(), width(), height(), editBounds(), pose.walking(), paletteClearEdge());
  }

  /// The projection over the scene below the header, which framing fits into clear of the palette.
  SceneProjection framingProjection() {
    return new SceneProjection(
        pose.framingCamera(), width(), height(), sceneBounds(), false, paletteClearEdge());
  }

  /// The x in surface coordinates from which the scene is clear of the floating tool palette, or
  /// [Integer#MIN_VALUE] while there is none, which leaves framing as it was without one.
  int paletteClearEdge() {
    int edge = canvas.paletteClearEdge();
    return edge <= 0 ? Integer.MIN_VALUE : canvas.component().getX() + edge;
  }

  Ray rayAt(int x, int y) {
    return SceneProjection.rayAt(pose.camera(), width(), height(), x, y);
  }

  /// Device pixels per surface pixel on the screen the surface is on, or 1 before it has one.
  double renderScale() {
    var configuration = surface.getGraphicsConfiguration();
    return configuration == null ? 1 : configuration.getDefaultTransform().getScaleX();
  }

  /// Whether a frame drawn with `drawn` has the surface's current pixel size, scale and cut.
  boolean frameMatchesViewport(RenderThread.Params drawn) {
    int width = width();
    int height = height();
    if (width <= 0 || height <= 0) return false;
    double scale = renderScale();
    return drawn.matchesViewport(
        (int) Math.round(width * scale),
        (int) Math.round(height * scale),
        (float) scale,
        pose.cut());
  }

  /// Whether the frame `rendering` shows was drawn with the camera, size, scale and options that
  /// live cell queries use now, so a pick against it finds what is on screen.
  boolean frameMatchesPickInputs(
      SceneRendering rendering, float seeThrough, List<LanguageServer.Box> element) {
    double scale = renderScale();
    return width() > 0
        && height() > 0
        && rendering.answersInput(
            pose.camera(),
            seeThrough,
            element,
            (int) Math.round(width() * scale),
            (int) Math.round(height() * scale),
            (float) scale,
            pose.cut());
  }
}
