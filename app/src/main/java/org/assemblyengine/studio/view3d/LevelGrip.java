package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.shapes.ElementShapes.Level;
import org.assemblyengine.studio.theme.StudioTheme;

/// The level's label is a grip even in Top, where no vertical geometry is projected.
final class LevelGrip {
  @FunctionalInterface
  interface Projection {
    double[] pixel(double x, double y, double z);
  }

  record Footprint(double west, double east, double north, double south) {
    static Footprint of(MemberValue.Geometry value) {
      return switch (value) {
        case MemberValue.BoxValue box -> {
          var min = box.span().min();
          var max = box.span().max();
          yield new Footprint(min.x(), max.x() + 1.0, min.z(), max.z() + 1.0);
        }
        case MemberValue.PositionsValue positions -> aroundPoints(positions.points());
      };
    }

    private static Footprint aroundPoints(List<Point> points) {
      long west = Long.MAX_VALUE, east = Long.MIN_VALUE;
      long north = Long.MAX_VALUE, south = Long.MIN_VALUE;
      for (var point : points) {
        west = Math.min(west, point.x());
        east = Math.max(east, point.x());
        north = Math.min(north, point.z());
        south = Math.max(south, point.z());
      }
      return west > east ? null : new Footprint(west, east + 1.0, north, south + 1.0);
    }
  }

  record Range(long min, long max) {}

  record RangeLabel(String text, Rectangle bounds) {}

  record Mark(
      double x,
      double y,
      Rectangle label,
      Path2D plane,
      Line2D line,
      Path2D bracket,
      List<Line2D.Double> bracketHits,
      List<RangeLabel> rangeLabels) {
    boolean hit(int px, int py) {
      int radius = StudioTheme.px("cad-handle-hit") / 2;
      if (label.contains(px, py)
          || Math.hypot(px - x, py - y) <= radius
          || (line != null && line.ptSegDist(px, py) <= radius)
          || (plane != null && plane.contains(px, py))) return true;
      for (var range : rangeLabels) if (range.bounds().contains(px, py)) return true;
      for (var segment : bracketHits) if (segment.ptSegDist(px, py) <= radius) return true;
      return false;
    }
  }

  final Level level;
  private MemberValue value;
  private double y;
  private String label;

  LevelGrip(Level level) {
    this.level = level;
    set(level.value().orElseThrow());
  }

  MemberValue value() {
    return value;
  }

  void set(MemberValue next) {
    if (next.equals(value)) return;
    value = next;
    y = Level.height(next);
    label = level.name() + " " + next.toJson();
  }

  double[] anchor(Footprint footprint) {
    return new double[] {
      (footprint.west + footprint.east) / 2, y, (footprint.north + footprint.south) / 2
    };
  }

  Mark mark(
      Footprint area,
      ViewMode mode,
      Projection project,
      FontMetrics metrics,
      Rectangle clip,
      int stack,
      Function<Rectangle, Boolean> obstructed) {
    return mark(area, null, mode, project, metrics, clip, stack, obstructed);
  }

  Mark mark(
      Footprint area,
      Range range,
      ViewMode mode,
      Projection project,
      FontMetrics metrics,
      Rectangle clip,
      int stack,
      Function<Rectangle, Boolean> obstructed) {
    if (area == null) return null;
    var world = anchor(area);
    var center = project.pixel(world[0], world[1], world[2]);
    if (center == null || !clip.contains(center[0], center[1])) return null;
    int x = (int) Math.round(center[0]);
    int y = (int) Math.round(center[1]);
    var labels = new GripLabels(metrics, clip, obstructed);
    var caption = labels.caption(label, x, y, stack);
    if (caption == null) return null;

    Line2D line = mode == ViewMode.ELEVATION ? projectLine(area, world, project) : null;
    Path2D plane = mode == ViewMode.SCENE ? projectPlane(area, world[1], project) : null;
    var bracket =
        mode == ViewMode.SCENE
            ? projectBracket(range, world, project, labels, caption)
            : ReachBracket.EMPTY;
    return new Mark(x, y, caption, plane, line, bracket.path(), bracket.hits(), bracket.labels());
  }

  private static Line2D projectLine(Footprint area, double[] world, Projection project) {
    var from = project.pixel(area.west, world[1], world[2]);
    var to = project.pixel(area.east, world[1], world[2]);
    return new Line2D.Double(from[0], from[1], to[0], to[1]);
  }

  private static Path2D projectPlane(Footprint area, double height, Projection project) {
    var a = project.pixel(area.west, height, area.north);
    var b = project.pixel(area.east, height, area.north);
    var c = project.pixel(area.east, height, area.south);
    var d = project.pixel(area.west, height, area.south);
    if (a == null || b == null || c == null || d == null) return null;
    var plane = new Path2D.Double();
    plane.moveTo(a[0], a[1]);
    plane.lineTo(b[0], b[1]);
    plane.lineTo(c[0], c[1]);
    plane.lineTo(d[0], d[1]);
    plane.closePath();
    return plane;
  }

  private record ReachBracket(Path2D path, List<Line2D.Double> hits, List<RangeLabel> labels) {
    private static final ReachBracket EMPTY = new ReachBracket(null, List.of(), List.of());

    void addSegment(double x1, double y1, double x2, double y2) {
      // Each drawn segment must also be hittable, including the end ticks.
      path.moveTo(x1, y1);
      path.lineTo(x2, y2);
      hits.add(new Line2D.Double(x1, y1, x2, y2));
    }
  }

  private static ReachBracket projectBracket(
      Range range, double[] world, Projection project, GripLabels layout, Rectangle caption) {
    if (range == null || range.max() <= range.min()) return ReachBracket.EMPTY;
    var high = project.pixel(world[0], range.max(), world[2]);
    var low = project.pixel(world[0], range.min(), world[2]);
    // A nearly horizontal projection of this vertical range cannot show its extent.
    if (high == null || low == null || !(Math.abs(high[1] - low[1]) > 0.001))
      return ReachBracket.EMPTY;

    var bracket = new ReachBracket(new Path2D.Double(), new ArrayList<>(), new ArrayList<>());
    boolean right =
        Math.max(high[0], low[0]) + layout.gap + layout.width("Reachable") <= layout.clip.getMaxX();
    double x =
        right ? Math.max(high[0], low[0]) + layout.gap : Math.min(high[0], low[0]) - layout.gap;
    bracket.addSegment(high[0], high[1], x, high[1]);
    bracket.addSegment(x, high[1], x, low[1]);
    bracket.addSegment(x, low[1], low[0], low[1]);
    int tick = StudioTheme.px("space-4");
    bracket.addSegment(x - tick, high[1], x + tick, high[1]);
    bracket.addSegment(x - tick, low[1], x + tick, low[1]);

    // The endpoints take precedence over the descriptive chip when room is tight.
    layout.addRangeLabel(bracket.labels(), caption, Long.toString(range.max()), x, high[1], right);
    layout.addRangeLabel(bracket.labels(), caption, Long.toString(range.min()), x, low[1], right);
    if (Math.abs(high[1] - low[1]) > 3 * layout.rangeHeight())
      layout.addRangeLabel(
          bracket.labels(), caption, "Reachable", x, (high[1] + low[1]) / 2, right);
    return bracket;
  }

  private static final class GripLabels {
    private final FontMetrics metrics;
    private final Rectangle clip;
    private final Function<Rectangle, Boolean> obstructed;
    private final int pad = StudioTheme.px("space-4"), gap = StudioTheme.px("space-8");

    GripLabels(FontMetrics metrics, Rectangle clip, Function<Rectangle, Boolean> obstructed) {
      this.metrics = metrics;
      this.clip = clip;
      this.obstructed = obstructed;
    }

    int width(String text) {
      return metrics.stringWidth(text) + 2 * pad;
    }

    int rangeHeight() {
      return metrics.getHeight() + 2 * pad;
    }

    Rectangle caption(String text, int x, int y, int stack) {
      int width = Math.min(clip.width, width(text));
      int height = metrics.getHeight() + pad;
      if (clip.height < height) return null;
      var caption = new Rectangle(0, 0, width, height);
      caption.x = clampX(x - width / 2, width);
      caption.y = clampY(y - (stack + 1) * (height + gap), height);
      if (!obstructed.apply(caption)) return caption;
      // Try alternately above and below the anchor, keeping the last candidate if all are taken.
      for (int offset = 0; offset <= clip.height / (height + pad); offset++) {
        int step = offset % 2 == 0 ? -(offset / 2 + 1) : (offset + 1) / 2;
        caption.y = clampY(y + step * (height + gap) - (step < 0 ? 0 : height), height);
        if (!obstructed.apply(caption)) break;
      }
      return caption;
    }

    void addRangeLabel(
        List<RangeLabel> labels,
        Rectangle caption,
        String text,
        double bracketX,
        double centerY,
        boolean right) {
      int width = width(text);
      int height = rangeHeight();
      if (width > clip.width || height > clip.height) return;
      double x = right ? bracketX + gap : bracketX - gap - width;
      var bounds =
          new Rectangle(
              clampX((int) Math.round(x), width),
              clampY((int) Math.round(centerY - height / 2.0), height),
              width,
              height);
      if (bounds.intersects(caption) || obstructed.apply(bounds)) return;
      for (var label : labels) if (bounds.intersects(label.bounds())) return;
      labels.add(new RangeLabel(text, bounds));
    }

    private int clampX(int x, int width) {
      return Math.clamp(x, clip.x, clip.x + clip.width - width);
    }

    private int clampY(int y, int height) {
      return Math.clamp(y, clip.y, clip.y + clip.height - height);
    }
  }

  void paint(Graphics2D g, Mark mark, boolean focused) {
    paint(g, mark, focused, false, false, false, false);
  }

  void paint(
      Graphics2D g,
      Mark mark,
      boolean focused,
      boolean hovered,
      boolean dragging,
      boolean unavailable,
      boolean refused) {
    String ink = outlineInk(focused, hovered, unavailable, refused);
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.setColor(StudioTheme.color(ink));
    if (mark.plane != null) g.draw(mark.plane);
    if (mark.line != null) g.draw(mark.line);
    if (mark.bracket != null) {
      g.setColor(StudioTheme.color("cad-dimension"));
      g.draw(mark.bracket);
    }
    for (var range : mark.rangeLabels) paintChip(g, range.text(), range.bounds(), false, false);

    boolean muted = unavailable || refused;
    paintAnchor(g, mark, ink, fillInk(focused, hovered, dragging, muted), focused);
    paintChip(g, label, mark.label, focused, muted);
  }

  private static String outlineInk(
      boolean focused, boolean hovered, boolean unavailable, boolean refused) {
    if (refused) return "danger-text";
    if (unavailable) return "cad-plan-adopt";
    return hovered && !focused ? "cad-hover" : "cad-selection";
  }

  private static String fillInk(boolean focused, boolean hovered, boolean dragging, boolean muted) {
    if (muted) return "surface-canvas";
    if (focused || dragging) return "cad-selection";
    return hovered ? "cad-hover" : "surface-canvas";
  }

  private static void paintAnchor(
      Graphics2D g, Mark mark, String ink, String fill, boolean focused) {
    var labelBox = mark.label;
    int x = (int) mark.x, y = (int) mark.y;
    g.setColor(StudioTheme.color("border-subtle"));
    g.drawLine(
        x,
        y,
        Math.clamp(x, labelBox.x, labelBox.x + labelBox.width),
        Math.clamp(y, labelBox.y, labelBox.y + labelBox.height));
    int radius = StudioTheme.px("cad-handle") / 2;
    var diamond = diamond(x, y, radius);
    g.setColor(StudioTheme.color(fill));
    g.fill(diamond);
    g.setColor(StudioTheme.color(ink));
    g.draw(diamond);
    if (focused) {
      int ring = StudioTheme.px("stroke-focus");
      g.setStroke(new BasicStroke(ring));
      g.setColor(StudioTheme.color("focus-ring"));
      g.draw(diamond(x, y, radius + 2 * ring));
    }
  }

  private static Path2D diamond(int x, int y, int radius) {
    var mark = new Path2D.Double();
    mark.moveTo(x, y - radius);
    mark.lineTo(x + radius, y);
    mark.lineTo(x, y + radius);
    mark.lineTo(x - radius, y);
    mark.closePath();
    return mark;
  }

  private static void paintChip(
      Graphics2D g, String text, Rectangle bounds, boolean focused, boolean unavailable) {
    int radius = StudioTheme.px("radius-sm");
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, radius, radius);
    g.setColor(
        StudioTheme.color(
            focused ? "focus-ring" : unavailable ? "cad-plan-adopt" : "border-subtle"));
    g.setStroke(new BasicStroke(StudioTheme.px(focused ? "stroke-focus" : "stroke-hairline")));
    g.drawRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, radius, radius);
    var clip = g.getClip();
    g.clip(bounds);
    g.setFont(
        StudioTheme.font(
            text.equals("Reachable") || text.contains(" ") ? "ui-caption" : "numeric"));
    g.setColor(StudioTheme.color("text-secondary"));
    g.drawString(
        text,
        bounds.x + StudioTheme.px("space-4"),
        bounds.y + StudioTheme.px("space-2") + g.getFontMetrics().getAscent());
    g.setClip(clip);
  }
}
