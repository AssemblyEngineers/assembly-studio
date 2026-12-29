package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.OptionalLong;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.view3d.SliceSource.Plane;
import org.jspecify.annotations.Nullable;

/// The wire for a point list. A horizontal path has an X/Z extent even before its saved-world plane
/// is available. The source points are shared with the declaration and never re-elevated.
final class OutlinePath {
  interface Wire {
    void edge(double ax, double ay, double az, double bx, double by, double bz);

    void vertex(double x, double y, double z);
  }

  private final List<Point> points;
  private final boolean closed;
  private final boolean horizontal;
  private final OptionalLong ground;
  private final Point min;
  private final Point max;
  private final @Nullable Extent scene;

  OutlinePath(List<Point> points, boolean closed, boolean horizontal, OptionalLong ground) {
    this.points = points;
    this.closed = closed && points.size() > 2;
    this.horizontal = horizontal;
    this.ground = ground;
    long x0 = Long.MAX_VALUE, y0 = Long.MAX_VALUE, z0 = Long.MAX_VALUE;
    long x1 = Long.MIN_VALUE, y1 = Long.MIN_VALUE, z1 = Long.MIN_VALUE;
    for (var point : points) {
      x0 = Math.min(x0, point.x());
      y0 = Math.min(y0, point.y());
      z0 = Math.min(z0, point.z());
      x1 = Math.max(x1, point.x());
      y1 = Math.max(y1, point.y());
      z1 = Math.max(z1, point.z());
    }
    min = new Point(x0, y0, z0);
    max = new Point(x1, y1, z1);
    scene =
        points.isEmpty() || (horizontal && ground.isEmpty())
            ? null
            : extent(height(min), height(max));
  }

  @Nullable Extent sceneExtent() {
    return scene;
  }

  OptionalLong ground() {
    return ground;
  }

  boolean hasFootprint() {
    return horizontal && !points.isEmpty();
  }

  @Nullable Extent horizontalExtent(int layer) {
    return hasFootprint() ? extent(layer, layer) : null;
  }

  private Extent extent(long low, long high) {
    return new Extent(
        OutlineBounds.clamp(min.x()),
        OutlineBounds.clamp(low),
        OutlineBounds.clamp(min.z()),
        OutlineBounds.clamp(max.x()),
        OutlineBounds.clamp(high),
        OutlineBounds.clamp(max.z()));
  }

  boolean visibleAtCut(@Nullable CutRegion cut) {
    if (scene == null) return false;
    if (!horizontal || cut == null) return true;
    return !cut.hidesFace(ground.getAsLong(), min.x(), min.z(), max.x(), max.z(), hasFootprint());
  }

  @Nullable Integer nearest(Plane plane, int at) {
    if (points.isEmpty()) return null;
    if (plane == Plane.LAYER && horizontal) return at;
    return OutlineBounds.clamp(Math.clamp((long) at, axis(min, plane), axis(max, plane)));
  }

  void scene(@Nullable CutRegion cut, Wire wire) {
    if (visibleAtCut(cut)) emit(null, 0, wire);
  }

  void slice(Plane plane, int at, Wire wire) {
    if (plane == Plane.SECTION && scene == null) return;
    emit(plane, at, wire);
  }

  private void emit(@Nullable Plane plane, int at, Wire wire) {
    boolean topFootprint = horizontal && plane == Plane.LAYER;
    // The plane the path is cut by, or null when it is drawn whole.
    var across = topFootprint ? null : plane;
    double center = plane == null ? 0 : 0.5;
    Point previous = closed ? points.getLast() : null;
    for (int i = 0; i < points.size(); i++) {
      var point = points.get(i);
      if (previous != null) {
        if (across != null) sliceEdge(previous, point, across, at, wire);
        else edge(previous, point, topFootprint, at, center, wire);
      }
      if (across == null || axis(point, across) == at) {
        double y = topFootprint ? at : height(point) + (horizontal ? 0 : center);
        wire.vertex(point.x() + center, y, point.z() + center);
      }
      previous = point;
    }
  }

  private void edge(Point from, Point to, boolean topFootprint, int at, double center, Wire wire) {
    wire.edge(
        from.x() + center,
        topFootprint ? at : height(from),
        from.z() + center,
        to.x() + center,
        topFootprint ? at : height(to),
        to.z() + center);
  }

  /// Slices are one cell thick, and the points sit at the centers of cells in Top and Side. A
  /// horizontal path's Side Y is already a face coordinate, so it receives no center offset.
  private void sliceEdge(Point from, Point to, Plane plane, int at, Wire wire) {
    long a = axis(from, plane), b = axis(to, plane);
    if (at < Math.min(a, b) || at > Math.max(a, b)) return;
    double start = a == b ? 0 : crossing(a, b, a < b ? at : at + 1.0);
    double end = a == b ? 1 : crossing(a, b, a < b ? at + 1.0 : at);
    double x0 = along(from.x(), to.x(), start);
    double x1 = along(from.x(), to.x(), end);
    if (horizontal && x0 == x1) {
      // Crossing the section squarely collapses the wire to a visible point in Side.
      wire.vertex(x0, ground.getAsLong(), at + 0.5);
      return;
    }
    wire.edge(
        x0,
        sliceHeight(from, to, start),
        along(from.z(), to.z(), start),
        x1,
        sliceHeight(from, to, end),
        along(from.z(), to.z(), end));
  }

  private double sliceHeight(Point from, Point to, double fraction) {
    return horizontal ? ground.getAsLong() : along(from.y(), to.y(), fraction);
  }

  private long height(Point point) {
    return horizontal ? ground.getAsLong() : point.y();
  }

  static long axis(Point point, Plane plane) {
    return plane == Plane.LAYER ? point.y() : point.z();
  }

  private static double crossing(long from, long to, double face) {
    return Math.clamp((face - (from + 0.5)) / (to - (double) from), 0.0, 1.0);
  }

  private static double along(long from, long to, double fraction) {
    return from + 0.5 + fraction * (to - (double) from);
  }
}
