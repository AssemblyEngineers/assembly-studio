package org.assemblyengine.studio.view3d;

import java.awt.Point;

/// Finds where a world position is drawn in the 3D view, so a capture can point at an element
/// wherever the camera has put it.
public final class PreviewPoints {
  // Coarse enough to be quick, fine enough to land inside an element a few blocks wide.
  private static final int STEP = 4;

  private PreviewPoints() {}

  /// The point of the pane whose view ray passes nearest the world position. Call on the event
  /// thread. The pane's toolbar and status row are a few rows of the area searched, so the answer
  /// is good to about a block at the opening distance, not to the pixel.
  public static Point over(View3dPane view, double x, double y, double z) {
    var camera = view.camera();
    var best = new Point(view.getWidth() / 2, view.getHeight() / 2);
    double nearest = Double.MAX_VALUE;
    for (int py = 0; py < view.getHeight(); py += STEP)
      for (int px = 0; px < view.getWidth(); px += STEP) {
        double miss =
            miss(SceneProjection.rayAt(camera, view.getWidth(), view.getHeight(), px, py), x, y, z);
        if (miss < nearest) {
          nearest = miss;
          best = new Point(px, py);
        }
      }
    return best;
  }

  /// The squared distance from the position to the ray's line, or the largest value behind it.
  private static double miss(Ray ray, double x, double y, double z) {
    double[] o = ray.origin();
    double[] d = ray.direction();
    double[] to = {x - o[0], y - o[1], z - o[2]};
    double along =
        (to[0] * d[0] + to[1] * d[1] + to[2] * d[2]) / (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
    if (along <= 0) return Double.MAX_VALUE;
    double dx = to[0] - along * d[0];
    double dy = to[1] - along * d[1];
    double dz = to[2] - along * d[2];
    return dx * dx + dy * dy + dz * dz;
  }
}
