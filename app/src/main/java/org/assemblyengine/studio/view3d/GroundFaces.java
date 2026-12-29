package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.studio.serve.Point;
import org.jspecify.annotations.Nullable;

/// Shared upward-face detection for resident world meshes. Each caller specifies which meshes and
/// elevations are eligible for its pick.
final class GroundFaces {
  private GroundFaces() {}

  static @Nullable Point pick(Ray ray, @Nullable CutRegion cut, List<TileMesh> meshes) {
    var origin = ray.origin();
    var direction = ray.direction();
    if (direction[1] >= 0) return null;
    double best = Double.POSITIVE_INFINITY;
    int stride = TileMesh.VERTEX_BYTES;
    for (var mesh : meshes) {
      var bounds = mesh.bounds();
      if (!rayCanReachTile(origin, direction, best, bounds)) continue;
      var vertices = mesh.vertices();
      for (int q = 0; q < mesh.quadCount(); q++) {
        int at = vertices.position() + q * 4 * stride;
        if (!couldBeGround(vertices, at, stride)) continue;
        int depth = vertices.getShort(at + 2);
        double y = (double) depth / VertexLayout.UNITS;
        double t = (y - origin[1]) / direction[1];
        if (t < 0 || t >= best) continue;
        if (cut != null
            && cut.hidesSurface(
                origin[0] + t * direction[0], y, origin[2] + t * direction[2], 0, 1, 0)) continue;
        double x = (origin[0] + t * direction[0] - bounds.ox()) * VertexLayout.UNITS;
        double z = (origin[2] + t * direction[2] - bounds.oz()) * VertexLayout.UNITS;
        if (insideUpwardFace(vertices, at, stride, x, z)) best = t;
      }
    }
    return Double.isFinite(best)
        ? new Point(
            (long) Math.floor(origin[0] + best * direction[0]),
            Math.round(origin[1] + best * direction[1]),
            (long) Math.floor(origin[2] + best * direction[2]))
        : null;
  }

  private static boolean rayCanReachTile(
      double[] origin, double[] direction, double best, Bounds bounds) {
    double enter = Math.max(0, (bounds.maxY() + 1.0 - origin[1]) / direction[1]);
    double leave = Math.min(best, (bounds.minY() - origin[1]) / direction[1]);
    if (leave < enter) return false;
    double x0 = origin[0] + enter * direction[0], x1 = origin[0] + leave * direction[0];
    double z0 = origin[2] + enter * direction[2], z1 = origin[2] + leave * direction[2];
    return !(Math.max(x0, x1) < bounds.ox()
        || Math.min(x0, x1) > (long) bounds.ox() + TilePlan.TILE_BLOCKS
        || Math.max(z0, z1) < bounds.oz()
        || Math.min(z0, z1) > (long) bounds.oz() + TilePlan.TILE_BLOCKS);
  }

  /// The artificial floor can face upward through a cave or cutaway, but cannot anchor a drawing.
  static boolean couldBeGround(ByteBuffer vertices, int at, int stride) {
    if (VertexLayout.isBackstop(vertices, at)) return false;
    int y = vertices.getShort(at + 2);
    return vertices.getShort(at + stride + 2) == y
        && vertices.getShort(at + 2 * stride + 2) == y
        && vertices.getShort(at + 3 * stride + 2) == y;
  }

  /// Negative winding is the upward face in the tile's X/Z vertex order.
  static boolean insideUpwardFace(ByteBuffer vertices, int at, int stride, double x, double z) {
    long area = 0;
    for (int k = 0; k < 4; k++) {
      int a = at + k * stride, b = at + ((k + 1) % 4) * stride;
      long ax = vertices.getShort(a), az = vertices.getShort(a + 4);
      long bx = vertices.getShort(b), bz = vertices.getShort(b + 4);
      if ((bx - ax) * (z - az) - (bz - az) * (x - ax) > 0) return false;
      area += ax * bz - bx * az;
    }
    return area < 0;
  }
}
