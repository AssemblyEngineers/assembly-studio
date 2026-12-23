package org.assemblyengine.studio.view3d;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.HashSet;

/// Lets the workspace captures ask whether the 3D view's pixels belong to the state being captured.
public final class PreviewReadiness {
  // Terrain, outlines and shading give a drawn scene hundreds of colors. A clear color with an
  // overlay on top of it stays well below this.
  private static final int DRAWN_SCENE_COLORS = 40;
  private static final int SAMPLE_STEP = 3;

  private PreviewReadiness() {}

  /// Whether the frame on screen was drawn for the pane's present camera, size and scene, or, in
  /// the Top and Side views, whether the terrain images belong to the present cut. Call on the
  /// event thread, in the same turn that paints.
  ///
  /// @throws IllegalStateException if graphics failed, since no later frame can arrive
  public static boolean current(View3dPane view) {
    if (view.failure() != null)
      throw new IllegalStateException("The 3D view failed: " + view.failure());
    // The Top and Side views paint the terrain from images a worker projects, so they are current
    // only once those have arrived for the layer or section on screen.
    if (!drawsScene(view)) return view.worldSliceSettled();
    return view.hasCurrentSceneFrame();
  }

  /// Whether the pane should be showing a drawn scene. A site with nothing to draw says so on a
  /// card instead, and the slices, profile and images are painted without the renderer. An opening
  /// that has not finished still counts as a scene, so a capture waits for it.
  public static boolean drawsScene(View3dPane view) {
    return view.mode() == ViewMode.SCENE && !view.showsEmptyState();
  }

  /// Whether the cells of an element seen through to have arrived, so a capture does not take the
  /// frame before them, which would show the ground whole. Call on the event thread.
  public static boolean seesElement(View3dPane view) {
    return !view.params().element().isEmpty();
  }

  /// Why `area` of a finished capture cannot be a drawn scene, or null when it can.
  public static String blank(BufferedImage capture, Rectangle area) {
    var visible = area.intersection(new Rectangle(capture.getWidth(), capture.getHeight()));
    if (visible.isEmpty()) return "The 3D view has no area in the capture.";
    var colors = new HashSet<Integer>();
    for (int y = visible.y; y < visible.y + visible.height; y += SAMPLE_STEP)
      for (int x = visible.x; x < visible.x + visible.width; x += SAMPLE_STEP) {
        colors.add(capture.getRGB(x, y));
        if (colors.size() >= DRAWN_SCENE_COLORS) return null;
      }
    return "The 3D view is blank: it has only " + colors.size() + " colors.";
  }
}
