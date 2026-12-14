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
import org.assemblyengine.studio.shapes.ElementShapes.Level;
import org.assemblyengine.studio.theme.StudioTheme;

/// The level's label is a grip even in Top, where no vertical geometry is projected.
final class LevelGrip {
  @FunctionalInterface
  interface Projection {
    double[] pixel(double x, double y, double z);
  }

  record Footprint(double west, double east, double north, double south) {
    static Footprint of(MemberValue value) {
      if (value instanceof MemberValue.BoxValue box) {
        var min = box.span().min();
        var max = box.span().max();
        return new Footprint(min.x(), max.x() + 1.0, min.z(), max.z() + 1.0);
      }
      long west = Long.MAX_VALUE, east = Long.MIN_VALUE;
      long north = Long.MAX_VALUE, south = Long.MIN_VALUE;
      for (var point : ((MemberValue.PositionsValue) value).points()) {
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
      java.util.List<Line2D.Double> bracketHits,
      java.util.List<RangeLabel> rangeLabels) {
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
    int pad = StudioTheme.px("space-4"), gap = StudioTheme.px("space-8");
    int width = Math.min(clip.width, metrics.stringWidth(label) + 2 * pad);
    int height = metrics.getHeight() + pad;
    if (clip.height < height) return null;
    int x = (int) Math.round(center[0]);
    int y = (int) Math.round(center[1]);
    var caption = new Rectangle(0, 0, width, height);
    caption.x = Math.clamp(x - width / 2, clip.x, clip.x + clip.width - width);
    caption.y = Math.clamp(y - (stack + 1) * (height + gap), clip.y, clip.y + clip.height - height);
    if (obstructed.apply(caption)) {
      for (int offset = 0; offset <= clip.height / (height + pad); offset++) {
        int step = offset % 2 == 0 ? -(offset / 2 + 1) : (offset + 1) / 2;
        caption.y =
            Math.clamp(
                y + step * (height + gap) - (step < 0 ? 0 : height),
                clip.y,
                clip.y + clip.height - height);
        if (!obstructed.apply(caption)) break;
      }
    }
    Line2D line = null;
    Path2D plane = null;
    if (mode == ViewMode.ELEVATION) {
      var from = project.pixel(area.west, world[1], world[2]);
      var to = project.pixel(area.east, world[1], world[2]);
      line = new Line2D.Double(from[0], from[1], to[0], to[1]);
    } else if (mode == ViewMode.SCENE) {
      var a = project.pixel(area.west, world[1], area.north);
      var b = project.pixel(area.east, world[1], area.north);
      var c = project.pixel(area.east, world[1], area.south);
      var d = project.pixel(area.west, world[1], area.south);
      if (a != null && b != null && c != null && d != null) {
        plane = new Path2D.Double();
        plane.moveTo(a[0], a[1]);
        plane.lineTo(b[0], b[1]);
        plane.lineTo(c[0], c[1]);
        plane.lineTo(d[0], d[1]);
        plane.closePath();
      }
    }
    Path2D bracket = null;
    var bracketHits = new ArrayList<Line2D.Double>();
    var rangeLabels = new ArrayList<RangeLabel>();
    if (mode == ViewMode.SCENE && range != null && range.max() > range.min()) {
      var high = project.pixel(world[0], range.max(), world[2]);
      var low = project.pixel(world[0], range.min(), world[2]);
      if (high != null && low != null && Math.abs(high[1] - low[1]) > 0.001) {
        int labelWidth = metrics.stringWidth("Reachable") + 2 * pad;
        boolean right = Math.max(high[0], low[0]) + gap + labelWidth <= clip.getMaxX();
        double bx = right ? Math.max(high[0], low[0]) + gap : Math.min(high[0], low[0]) - gap;
        bracket = new Path2D.Double();
        addBracketSegment(bracket, bracketHits, high[0], high[1], bx, high[1]);
        addBracketSegment(bracket, bracketHits, bx, high[1], bx, low[1]);
        addBracketSegment(bracket, bracketHits, bx, low[1], low[0], low[1]);
        int tick = StudioTheme.px("space-4");
        addBracketSegment(bracket, bracketHits, bx - tick, high[1], bx + tick, high[1]);
        addBracketSegment(bracket, bracketHits, bx - tick, low[1], bx + tick, low[1]);
        addRangeLabel(
            rangeLabels,
            Long.toString(range.max()),
            right ? bx + gap : bx - gap - metrics.stringWidth(Long.toString(range.max())) - 2 * pad,
            high[1],
            metrics,
            clip,
            caption,
            obstructed);
        addRangeLabel(
            rangeLabels,
            Long.toString(range.min()),
            right ? bx + gap : bx - gap - metrics.stringWidth(Long.toString(range.min())) - 2 * pad,
            low[1],
            metrics,
            clip,
            caption,
            obstructed);
        if (Math.abs(high[1] - low[1]) > 3 * (metrics.getHeight() + 2 * pad))
          addRangeLabel(
              rangeLabels,
              "Reachable",
              right ? bx + gap : bx - gap - labelWidth,
              (high[1] + low[1]) / 2,
              metrics,
              clip,
              caption,
              obstructed);
      }
    }
    return new Mark(x, y, caption, plane, line, bracket, bracketHits, rangeLabels);
  }

  private static void addBracketSegment(
      Path2D path, List<Line2D.Double> hits, double x1, double y1, double x2, double y2) {
    path.moveTo(x1, y1);
    path.lineTo(x2, y2);
    hits.add(new Line2D.Double(x1, y1, x2, y2));
  }

  private static void addRangeLabel(
      List<RangeLabel> labels,
      String text,
      double x,
      double centerY,
      FontMetrics metrics,
      Rectangle clip,
      Rectangle caption,
      Function<Rectangle, Boolean> obstructed) {
    int pad = StudioTheme.px("space-4");
    int width = metrics.stringWidth(text) + 2 * pad;
    int height = metrics.getHeight() + 2 * pad;
    if (width > clip.width || height > clip.height) return;
    var bounds =
        new Rectangle(
            Math.clamp((int) Math.round(x), clip.x, clip.x + clip.width - width),
            Math.clamp(
                (int) Math.round(centerY - height / 2.0), clip.y, clip.y + clip.height - height),
            width,
            height);
    if (bounds.intersects(caption) || obstructed.apply(bounds)) return;
    for (var label : labels) if (bounds.intersects(label.bounds())) return;
    labels.add(new RangeLabel(text, bounds));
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
    String ink =
        refused
            ? "danger-text"
            : unavailable
                ? "cad-plan-adopt"
                : focused ? "cad-selection" : hovered ? "cad-hover" : "cad-selection";
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.setColor(StudioTheme.color(ink));
    if (mark.plane != null) g.draw(mark.plane);
    if (mark.line != null) g.draw(mark.line);
    if (mark.bracket != null) {
      g.setColor(StudioTheme.color("cad-dimension"));
      g.draw(mark.bracket);
    }
    for (var range : mark.rangeLabels) paintChip(g, range.text(), range.bounds(), false, false);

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
    g.setColor(
        StudioTheme.color(
            unavailable || refused
                ? "surface-canvas"
                : focused || dragging
                    ? "cad-selection"
                    : hovered ? "cad-hover" : "surface-canvas"));
    g.fill(diamond);
    g.setColor(StudioTheme.color(ink));
    g.draw(diamond);
    if (focused) {
      int ring = StudioTheme.px("stroke-focus");
      g.setStroke(new BasicStroke(ring));
      g.setColor(StudioTheme.color("focus-ring"));
      g.draw(diamond(x, y, radius + 2 * ring));
    }
    paintChip(g, label, labelBox, focused, unavailable || refused);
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
