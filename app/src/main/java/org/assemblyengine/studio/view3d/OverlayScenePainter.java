package org.assemblyengine.studio.view3d;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Projects overlay geometry into the 3D view. Labels are not drawn here: they go over the whole
/// overlay, from the screen position [#anchor] gives.
final class OverlayScenePainter {
  private static final int[][] FACES = {
    {0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1},
    {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}
  };
  private @Nullable Camera camera;
  private boolean walking;
  // All zero until prepare, which runs before anything is drawn.
  private float[] matrix = new float[16];
  private int width;
  private int height;
  private final Path2D.Double path = new Path2D.Double();
  private final double[] corners = new double[32];
  private double[] a = new double[128];
  private double[] b = new double[128];

  void prepare(Camera next, boolean nextWalking, int nextWidth, int nextHeight) {
    if (camera != next || walking != nextWalking || width != nextWidth || height != nextHeight) {
      camera = next;
      walking = nextWalking;
      width = nextWidth;
      height = nextHeight;
      matrix = next.viewProjection((double) width / height, walking);
    }
  }

  /// Draws a line, shape, column or outline, and returns whether any of it reached `scene`.
  boolean paint(
      Graphics2D g,
      Viewport.Primitive primitive,
      AlphaComposite shading,
      Rectangle scene,
      OverlayTargets targets) {
    return switch (primitive) {
      case Viewport.Line line -> line(g, line, scene, targets);
      case Viewport.Shape shape -> shape(g, shape, scene, targets);
      case Viewport.ShadedColumn column -> column(g, column, shading, scene, targets);
      case Viewport.Outline outline -> outline(g, outline, scene, targets);
      case Viewport.Label label -> throw new IllegalArgumentException("Labels are drawn last.");
      case Viewport.Pickable pickable ->
          throw new IllegalArgumentException("A pickable is drawn as its parts.");
    };
  }

  /// Where a world position falls on screen, or null when it is past either depth plane.
  Point2D.@Nullable Double anchor(Workspace.Point point) {
    OverlayMarks.finite(point);
    transform(point.x(), point.y(), point.z(), a, 0);
    if (depth(a, 0, 0) < 0 || depth(a, 0, 1) < 0 || a[3] <= 0) return null;
    return new Point2D.Double(screenX(a, 0), screenY(a, 0));
  }

  private boolean line(Graphics2D g, Viewport.Line line, Rectangle scene, OverlayTargets targets) {
    OverlayMarks.finite(line.from());
    OverlayMarks.finite(line.to());
    g.setColor(StudioTheme.color(line.colorToken()));
    int width = OverlayMarks.strokeWidth(line.sizeToken());
    transform(line.from().x(), line.from().y(), line.from().z(), a, 0);
    transform(line.to().x(), line.to().y(), line.to().z(), a, 4);
    return clippedSegment(g, width, line.style(), scene, targets);
  }

  // The two ends are in the first eight places of `a`.
  private boolean clippedSegment(
      Graphics2D g, int width, Viewport.LineStyle style, Rectangle scene, OverlayTargets targets) {
    if (!clipLine()) return false;
    var segment = new Line2D.Double(screenX(a, 0), screenY(a, 0), screenX(a, 4), screenY(a, 4));
    return OverlayMarks.segment(g, segment, width, style, scene, targets);
  }

  private boolean shape(
      Graphics2D g, Viewport.Shape shape, Rectangle scene, OverlayTargets targets) {
    planar(shape.vertices());
    g.setColor(StudioTheme.color(shape.colorToken()));
    ensureCapacity(shape.vertices().size());
    int offset = 0;
    for (var vertex : shape.vertices()) {
      transform(vertex.x(), vertex.y(), vertex.z(), a, offset);
      offset += 4;
    }
    return fill(g, shape.vertices().size(), scene, targets, true);
  }

  private boolean column(
      Graphics2D g,
      Viewport.ShadedColumn column,
      AlphaComposite shading,
      Rectangle scene,
      OverlayTargets targets) {
    corners(column.minimum(), column.maximum());
    g.setColor(StudioTheme.color(column.colorToken()));
    // The docking overlay token supplies the shared translucent-overlay opacity.
    var composite = g.getComposite();
    g.setComposite(shading);
    boolean drawn = false;
    try {
      for (var face : FACES) {
        for (int i = 0; i < face.length; i++) {
          System.arraycopy(corners, face[i] * 4, a, i * 4, 4);
        }
        drawn |= fill(g, face.length, scene, targets, false);
      }
    } finally {
      g.setComposite(composite);
    }
    return drawn;
  }

  // Each of the twelve edges joins two corners that differ on one axis.
  private boolean outline(
      Graphics2D g, Viewport.Outline outline, Rectangle scene, OverlayTargets targets) {
    corners(outline.minimum(), outline.maximum());
    g.setColor(StudioTheme.color(outline.colorToken()));
    int width = OverlayMarks.strokeWidth(outline.sizeToken());
    boolean drawn = false;
    for (int corner = 0; corner < 8; corner++) {
      for (int axis = 1; axis < 8; axis <<= 1) {
        if ((corner & axis) != 0) continue;
        System.arraycopy(corners, corner * 4, a, 0, 4);
        System.arraycopy(corners, (corner | axis) * 4, a, 4, 4);
        drawn |= clippedSegment(g, width, outline.style(), scene, targets);
      }
    }
    return drawn;
  }

  private void corners(Workspace.Point min, Workspace.Point max) {
    OverlayMarks.box(min, max);
    for (int corner = 0; corner < 8; corner++) {
      transform(
          (corner & 1) == 0 ? min.x() : max.x(),
          (corner & 2) == 0 ? min.y() : max.y(),
          (corner & 4) == 0 ? min.z() : max.z(),
          corners,
          corner * 4);
    }
  }

  private void ensureCapacity(int count) {
    // Clipping either depth plane can split a concave polygon's edges.
    int needed = Math.multiplyExact(Math.addExact(Math.multiplyExact(count, 4), 8), 4);
    if (a.length >= needed) return;
    a = new double[needed];
    b = new double[needed];
  }

  private void transform(double x, double y, double z, double[] out, int offset) {
    for (int row = 0; row < 4; row++) {
      double value = matrix[row] * x + matrix[row + 4] * y + matrix[row + 8] * z + matrix[row + 12];
      if (!Double.isFinite(value)) {
        throw new IllegalArgumentException("Overlay projection is not finite.");
      }
      out[offset + row] = value;
    }
  }

  private boolean clipLine() {
    for (int plane = 0; plane < 2; plane++) {
      double from = depth(a, 0, plane);
      double to = depth(a, 4, plane);
      if (from < 0 && to < 0) return false;
      if (from < 0 || to < 0) {
        double fraction = from / (from - to);
        int outside = from < 0 ? 0 : 4;
        for (int axis = 0; axis < 4; axis++) {
          a[outside + axis] = a[axis] + fraction * (a[4 + axis] - a[axis]);
        }
      }
    }
    return a[3] > 0 && a[7] > 0;
  }

  private boolean fill(
      Graphics2D g, int count, Rectangle scene, OverlayTargets targets, boolean opaque) {
    // Clip in homogeneous space before dividing by w. Java2D clips the viewport sides.
    for (int plane = 0; plane < 2 && count > 0; plane++) {
      int output = 0;
      int previous = (count - 1) * 4;
      double previousDepth = depth(a, previous, plane);
      for (int i = 0; i < count; i++) {
        int current = i * 4;
        double currentDepth = depth(a, current, plane);
        if ((previousDepth < 0) != (currentDepth < 0)) {
          double fraction = previousDepth / (previousDepth - currentDepth);
          for (int axis = 0; axis < 4; axis++) {
            b[output * 4 + axis] =
                a[previous + axis] + fraction * (a[current + axis] - a[previous + axis]);
          }
          output++;
        }
        if (currentDepth >= 0) {
          System.arraycopy(a, current, b, output * 4, 4);
          output++;
        }
        previous = current;
        previousDepth = currentDepth;
      }
      var swap = a;
      a = b;
      b = swap;
      count = output;
    }
    if (count < 3) return false;
    path.reset();
    for (int i = 0; i < count; i++) {
      if (a[i * 4 + 3] <= 0) return false;
      double x = screenX(a, i * 4);
      double y = screenY(a, i * 4);
      if (i == 0) path.moveTo(x, y);
      else path.lineTo(x, y);
    }
    path.closePath();
    if (!path.intersects(scene)) return false;
    g.fill(path);
    if (targets.recording()) targets.area(new Path2D.Double(path), opaque);
    return true;
  }

  private static double depth(double[] vertices, int offset, int plane) {
    return projected(
        vertices[offset + 3] + (plane == 0 ? vertices[offset + 2] : -vertices[offset + 2]));
  }

  private double screenX(double[] vertices, int offset) {
    return projected((vertices[offset] / vertices[offset + 3] + 1) * width / 2);
  }

  private double screenY(double[] vertices, int offset) {
    return projected((1 - vertices[offset + 1] / vertices[offset + 3]) * height / 2);
  }

  private static double projected(double value) {
    if (!Double.isFinite(value)) {
      throw new IllegalArgumentException("Overlay projection is not finite.");
    }
    return value;
  }

  static void planar(List<Workspace.Point> vertices) {
    if (vertices.size() < 3) throw new IllegalArgumentException("A shape needs three vertices.");
    for (var vertex : vertices) OverlayMarks.finite(vertex);
    var origin = vertices.getFirst();
    double scale = 0;
    for (var vertex : vertices) {
      scale =
          Math.max(
              scale,
              Math.max(
                  Math.abs(vertex.x() - origin.x()),
                  Math.max(Math.abs(vertex.y() - origin.y()), Math.abs(vertex.z() - origin.z()))));
    }
    if (!Double.isFinite(scale) || scale == 0) {
      throw new IllegalArgumentException("Shape extent must be finite and nonzero.");
    }
    double nx = 0;
    double ny = 0;
    double nz = 0;
    double length = 0;
    for (int i = 1; i + 1 < vertices.size(); i++) {
      var p = vertices.get(i);
      var q = vertices.get(i + 1);
      double px = (p.x() - origin.x()) / scale;
      double py = (p.y() - origin.y()) / scale;
      double pz = (p.z() - origin.z()) / scale;
      double qx = (q.x() - origin.x()) / scale;
      double qy = (q.y() - origin.y()) / scale;
      double qz = (q.z() - origin.z()) / scale;
      nx = py * qz - pz * qy;
      ny = pz * qx - px * qz;
      nz = px * qy - py * qx;
      length = Math.hypot(Math.hypot(nx, ny), nz);
      if (length > 1e-12) break;
    }
    if (length <= 1e-12) throw new IllegalArgumentException("Shape vertices are collinear.");
    for (var vertex : vertices) {
      double distance =
          (nx * ((vertex.x() - origin.x()) / scale)
                  + ny * ((vertex.y() - origin.y()) / scale)
                  + nz * ((vertex.z() - origin.z()) / scale))
              / length;
      if (Math.abs(distance) > 1e-8) {
        throw new IllegalArgumentException("Shape vertices must be planar.");
      }
    }
  }
}
