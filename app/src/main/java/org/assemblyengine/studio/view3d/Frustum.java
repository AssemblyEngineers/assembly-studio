package org.assemblyengine.studio.view3d;

/// The six planes that bound what a camera sees, for leaving out the tiles that lie outside them.
///
/// The planes come from the camera's column-major view and projection matrix (Gribb and Hartmann's
/// method), so they are the ones the GPU clips by, and a box is tested whole: a box that is not
/// beyond any one plane is kept, even where it lies outside the view past a corner, so a tile is
/// never left out that has a pixel on screen.
final class Frustum {
  private final float[][] planes = new float[6][4];

  /// @param m the camera's view and projection, as [Camera#viewProjection] gives it
  Frustum(float[] m) {
    for (int i = 0; i < 4; i++) {
      // Rows of the matrix: clip x, y, z and w of a point are the dot products with these.
      planes[0][i] = m[4 * i + 3] + m[4 * i];
      planes[1][i] = m[4 * i + 3] - m[4 * i];
      planes[2][i] = m[4 * i + 3] + m[4 * i + 1];
      planes[3][i] = m[4 * i + 3] - m[4 * i + 1];
      planes[4][i] = m[4 * i + 3] + m[4 * i + 2];
      planes[5][i] = m[4 * i + 3] - m[4 * i + 2];
    }
  }

  /// Whether any of the box may be in view. A box with its low corner above its high one is empty
  /// and is kept.
  boolean sees(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    if (minX > maxX || minY > maxY || minZ > maxZ) return true;
    for (var plane : planes) {
      double x = plane[0] >= 0 ? maxX : minX;
      double y = plane[1] >= 0 ? maxY : minY;
      double z = plane[2] >= 0 ? maxZ : minZ;
      if (plane[0] * x + plane[1] * y + plane[2] * z + plane[3] < 0) return false;
    }
    return true;
  }

  /// Whether any of a tile's columns may be in view, from the origin and heights in its bounds.
  boolean sees(Bounds bounds) {
    return sees(
        bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
  }
}
