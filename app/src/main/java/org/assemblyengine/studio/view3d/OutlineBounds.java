package org.assemblyengine.studio.view3d;

import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.jspecify.annotations.Nullable;

/// Accumulates the cells touched by the same slice wire that is painted and picked.
final class OutlineBounds implements OutlinePath.Wire {
  private long minX = Long.MAX_VALUE, minY = Long.MAX_VALUE, minZ = Long.MAX_VALUE;
  private long maxX = Long.MIN_VALUE, maxY = Long.MIN_VALUE, maxZ = Long.MIN_VALUE;

  void include(Point point) {
    include(point.x(), point.y(), point.z());
  }

  void include(@Nullable Extent extent) {
    if (extent == null) return;
    include(extent.minX(), extent.minY(), extent.minZ());
    include(extent.maxX(), extent.maxY(), extent.maxZ());
  }

  void include(long x, long y, long z) {
    minX = Math.min(minX, x);
    minY = Math.min(minY, y);
    minZ = Math.min(minZ, z);
    maxX = Math.max(maxX, x);
    maxY = Math.max(maxY, y);
    maxZ = Math.max(maxZ, z);
  }

  @Override
  public void edge(double ax, double ay, double az, double bx, double by, double bz) {
    vertex(ax, ay, az);
    vertex(bx, by, bz);
  }

  @Override
  public void vertex(double x, double y, double z) {
    include((long) Math.floor(x), (long) Math.floor(y), (long) Math.floor(z));
  }

  @Nullable Extent extent() {
    return minX > maxX
        ? null
        : new Extent(clamp(minX), clamp(minY), clamp(minZ), clamp(maxX), clamp(maxY), clamp(maxZ));
  }

  static int clamp(long coordinate) {
    return Math.clamp(coordinate, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }
}
