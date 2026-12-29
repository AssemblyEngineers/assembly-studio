package org.assemblyengine.studio.view3d;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Draws the part of an overlay inside one layer or section, seen along the slice's axis. The slice
/// covers one block, from `at` up to but not including `at + 1`. What has some thickness along the
/// axis shows where it overlaps that block, and what is flat shows in the block that holds it. A
/// shaded column is the exception: it shows when it covers the middle of the block, as the cells
/// do.
///
/// @param transform from the slice's two axes to the screen
/// @param mode Top, whose axis is Y, or Side, whose axis is Z
/// @param at the block shown
record OverlaySlicePainter(AffineTransform transform, Mode mode, int at) {
  // Shorter than this on screen, a line is seen end on.
  private static final double END_ON = 0.5;

  private double depth(Workspace.Point point) {
    return depth(mode, point);
  }

  /// A position along the slice's axis.
  static double depth(Mode mode, Workspace.Point point) {
    return mode == Mode.PLAN ? point.y() : point.z();
  }

  private Point2D.Double screen(Workspace.Point point) {
    var flat = new Point2D.Double(point.x(), mode == Mode.PLAN ? point.z() : point.y());
    transform.transform(flat, flat);
    if (!Double.isFinite(flat.x) || !Double.isFinite(flat.y)) {
      throw new IllegalArgumentException("Overlay projection is not finite.");
    }
    return flat;
  }

  /// The first block along the axis that shows something spanning `low` to `high`.
  static double firstBlock(double low) {
    return Math.floor(low);
  }

  /// The last such block. A range that only reaches into a block's lower bound does not show there,
  /// and a flat one belongs to the block it lies in.
  static double lastBlock(double low, double high) {
    return low == high ? Math.floor(low) : Math.ceil(high) - 1;
  }

  private boolean crosses(double low, double high) {
    return firstBlock(low) <= at && at <= lastBlock(low, high);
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

  /// Where a label's point falls on screen, or null when it is outside the slice.
  Point2D.@Nullable Double anchor(Workspace.Point point) {
    OverlayMarks.finite(point);
    double depth = depth(point);
    return depth >= at && depth < at + 1.0 ? screen(point) : null;
  }

  private boolean line(Graphics2D g, Viewport.Line line, Rectangle scene, OverlayTargets targets) {
    var from = line.from();
    var to = line.to();
    OverlayMarks.finite(from);
    OverlayMarks.finite(to);
    g.setColor(StudioTheme.color(line.colorToken()));
    int width = OverlayMarks.strokeWidth(line.sizeToken());
    double start = depth(from);
    double end = depth(to);
    if (!crosses(Math.min(start, end), Math.max(start, end))) return false;
    var inside = span(mode, from, to, at);
    var a = screen(inside.getFirst());
    var b = screen(inside.getLast());
    return segment(g, new Line2D.Double(a, b), width, line.style(), scene, targets);
  }

  /// The two ends of the part of a line between the bounds of one block that it crosses.
  static List<Workspace.Point> span(
      Mode mode, Workspace.Point from, Workspace.Point to, double at) {
    double start = depth(mode, from);
    double end = depth(mode, to);
    if (start == end) return List.of(from, to);
    double lower = (at - start) / (end - start);
    double upper = (at + 1.0 - start) / (end - start);
    return List.of(
        between(from, to, Math.max(0, Math.min(lower, upper))),
        between(from, to, Math.min(1, Math.max(lower, upper))));
  }

  private boolean segment(
      Graphics2D g,
      Line2D.Double line,
      int width,
      Viewport.LineStyle style,
      Rectangle scene,
      OverlayTargets targets) {
    if (line.getP1().distance(line.getP2()) >= END_ON) {
      return OverlayMarks.segment(g, line, width, style, scene, targets);
    }
    // A line seen end on has no length to stroke, so it shows as a dot of twice its width.
    var dot = new Rectangle2D.Double(line.x1 - width, line.y1 - width, 2 * width, 2 * width);
    if (!dot.intersects(scene)) return false;
    g.fill(dot);
    targets.area(dot, true);
    return true;
  }

  private boolean shape(
      Graphics2D g, Viewport.Shape shape, Rectangle scene, OverlayTargets targets) {
    OverlayScenePainter.planar(shape.vertices());
    g.setColor(StudioTheme.color(shape.colorToken()));
    if (!crosses(
        shape.vertices().stream().mapToDouble(this::depth).min().orElseThrow(),
        shape.vertices().stream().mapToDouble(this::depth).max().orElseThrow())) return false;
    var vertices = slab(mode, shape.vertices(), at);
    if (vertices.isEmpty()) return false;
    var points = vertices.stream().map(this::screen).toList();
    var path = new Path2D.Double();
    double twiceArea = 0;
    for (int i = 0; i < points.size(); i++) {
      var point = points.get(i);
      var next = points.get((i + 1) % points.size());
      twiceArea += point.x * next.y - next.x * point.y;
      if (i == 0) path.moveTo(point.x, point.y);
      else path.lineTo(point.x, point.y);
    }
    path.closePath();
    // A wall seen from above, or a floor seen from the side, would fill nothing.
    if (Math.abs(twiceArea) < 1) return edgeOn(g, points, scene, targets);
    if (!path.intersects(scene)) return false;
    g.fill(path);
    targets.area(path, true);
    return true;
  }

  private boolean edgeOn(
      Graphics2D g, List<Point2D.Double> points, Rectangle scene, OverlayTargets targets) {
    int width = OverlayMarks.strokeWidth("stroke-selection");
    boolean drawn = false;
    for (int i = 0; i < points.size(); i++) {
      var line = new Line2D.Double(points.get(i), points.get((i + 1) % points.size()));
      if (line.getP1().distance(line.getP2()) < END_ON) continue;
      drawn |= OverlayMarks.segment(g, line, width, Viewport.LineStyle.SOLID, scene, targets);
    }
    return drawn;
  }

  /// The part of a polygon between the bounds of one block along the axis.
  static List<Workspace.Point> slab(Mode mode, List<Workspace.Point> vertices, double at) {
    return clip(mode, clip(mode, vertices, at, 1), at + 1.0, -1);
  }

  // The part of the polygon on one side of a depth: at or past it for `side` 1, up to it for -1.
  private static List<Workspace.Point> clip(
      Mode mode, List<Workspace.Point> vertices, double bound, int side) {
    var kept = new ArrayList<Workspace.Point>(vertices.size() + 2);
    for (int i = 0; i < vertices.size(); i++) {
      var previous = vertices.get((i + vertices.size() - 1) % vertices.size());
      var current = vertices.get(i);
      double before = side * (depth(mode, previous) - bound);
      double here = side * (depth(mode, current) - bound);
      if ((before < 0) != (here < 0))
        kept.add(between(previous, current, before / (before - here)));
      if (here >= 0) kept.add(current);
    }
    return kept;
  }

  static Workspace.Point between(Workspace.Point from, Workspace.Point to, double fraction) {
    return new Workspace.Point(
        from.x() + fraction * (to.x() - from.x()),
        from.y() + fraction * (to.y() - from.y()),
        from.z() + fraction * (to.z() - from.z()));
  }

  private boolean column(
      Graphics2D g,
      Viewport.ShadedColumn column,
      AlphaComposite shading,
      Rectangle scene,
      OverlayTargets targets) {
    var min = column.minimum();
    var max = column.maximum();
    double plane = at + .5;
    if (depth(min) > plane || plane >= depth(max)) return false;
    var area = across(min, max);
    if (!area.intersects(scene)) return false;
    g.setColor(StudioTheme.color(column.colorToken()));
    var composite = g.getComposite();
    g.setComposite(shading);
    g.fill(area);
    g.setComposite(composite);
    targets.area(area, false);
    return true;
  }

  // Side draws Y upward, so the corners are ordered again on screen.
  private Rectangle2D.Double across(Workspace.Point minimum, Workspace.Point maximum) {
    var area = new Rectangle2D.Double();
    area.setFrameFromDiagonal(screen(minimum), screen(maximum));
    return area;
  }

  // A box the slice crosses shows as its rectangle: the four sides, without the middle.
  private boolean outline(
      Graphics2D g, Viewport.Outline outline, Rectangle scene, OverlayTargets targets) {
    var min = outline.minimum();
    var max = outline.maximum();
    OverlayMarks.box(min, max);
    g.setColor(StudioTheme.color(outline.colorToken()));
    int width = OverlayMarks.strokeWidth(outline.sizeToken());
    if (!crosses(depth(min), depth(max))) return false;
    var area = across(min, max);
    var corners =
        new Point2D.Double[] {
          new Point2D.Double(area.x, area.y),
          new Point2D.Double(area.getMaxX(), area.y),
          new Point2D.Double(area.getMaxX(), area.getMaxY()),
          new Point2D.Double(area.x, area.getMaxY())
        };
    boolean drawn = false;
    for (int i = 0; i < corners.length; i++) {
      var side = new Line2D.Double(corners[i], corners[(i + 1) % corners.length]);
      drawn |= segment(g, side, width, outline.style(), scene, targets);
    }
    return drawn;
  }
}
