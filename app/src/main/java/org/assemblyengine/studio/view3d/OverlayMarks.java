package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// The marks the 3D view and the slices draw alike: strokes, their dashes and label chips.
final class OverlayMarks {
  private OverlayMarks() {}

  /// One primitive to draw, with the pickable it is a part of, or null.
  record Part(Viewport.Primitive primitive, Viewport.@Nullable Pickable pickable) {}

  /// The primitives of an overlay in drawing order, with each pickable replaced by its parts.
  static List<Part> parts(Viewport.Overlay overlay) {
    var parts = new ArrayList<Part>(overlay.primitives().size());
    for (var primitive : overlay.primitives()) {
      if (primitive instanceof Viewport.Pickable pickable) {
        for (var part : pickable.parts()) parts.add(new Part(part, pickable));
      } else parts.add(new Part(primitive, null));
    }
    return parts;
  }

  /// The color a primitive takes in the key. A pickable has none of its own.
  static String colorToken(Viewport.Primitive primitive) {
    return switch (primitive) {
      case Viewport.Line line -> line.colorToken();
      case Viewport.Shape shape -> shape.colorToken();
      case Viewport.ShadedColumn column -> column.colorToken();
      case Viewport.Outline outline -> outline.colorToken();
      case Viewport.Label label -> label.colorToken();
      case Viewport.Pickable pickable ->
          throw new IllegalArgumentException("A pickable is drawn as its parts.");
    };
  }

  static int strokeWidth(String sizeToken) {
    int width = StudioTheme.px(sizeToken);
    if (width <= 0) throw new IllegalArgumentException("Line stroke must be positive.");
    return width;
  }

  static void finite(Workspace.Point point) {
    java.util.Objects.requireNonNull(point, "Overlay point is null.");
    if (!isPlaced(point)) {
      throw new IllegalArgumentException("Overlay coordinates must be finite.");
    }
  }

  /// Whether a point is there and finite. What reads geometry outside a paint pass asks this and
  /// leaves the rest out, since the pass is what reports it.
  static boolean isPlaced(Workspace.@Nullable Point point) {
    return point != null
        && Double.isFinite(point.x())
        && Double.isFinite(point.y())
        && Double.isFinite(point.z());
  }

  /// The points a primitive is drawn from, or none for a label, a pickable or a primitive with a
  /// point missing.
  static List<Workspace.Point> corners(Viewport.Primitive primitive) {
    var corners =
        switch (primitive) {
          case Viewport.Line line -> java.util.Arrays.asList(line.from(), line.to());
          case Viewport.Shape shape -> shape.vertices();
          case Viewport.ShadedColumn column ->
              java.util.Arrays.asList(column.minimum(), column.maximum());
          case Viewport.Outline outline ->
              java.util.Arrays.asList(outline.minimum(), outline.maximum());
          case Viewport.Label label -> List.<Workspace.Point>of();
          case Viewport.Pickable pickable -> List.<Workspace.Point>of();
        };
    return corners.stream().allMatch(OverlayMarks::isPlaced) ? corners : List.of();
  }

  static void box(Workspace.Point minimum, Workspace.Point maximum) {
    finite(minimum);
    finite(maximum);
    if (minimum.x() > maximum.x() || minimum.y() > maximum.y() || minimum.z() > maximum.z()) {
      throw new IllegalArgumentException("Box minimum must not exceed its maximum.");
    }
  }

  /// Strokes one segment in the current color, and returns whether any of it reached `scene`.
  static boolean segment(
      Graphics2D g,
      Line2D.Double line,
      int width,
      Viewport.LineStyle style,
      Rectangle scene,
      OverlayTargets targets) {
    if (!scene.intersectsLine(line)) return false;
    if (style == Viewport.LineStyle.SOLID) {
      g.setStroke(new BasicStroke(width));
      // Java2D smooths the edges of a path and of a Line2D differently. Solid lines stay paths, so
      // the lines modules drew before dashes existed keep their pixels.
      var path = new Path2D.Double();
      path.moveTo(line.x1, line.y1);
      path.lineTo(line.x2, line.y2);
      g.draw(path);
    } else dashes(g, line, width, scene);
    targets.stroke(line, width);
    return true;
  }

  // A dash has one length on screen. Java2D walks every dash of a line, on screen or not, so a line
  // that runs far past the view is cut to it first, keeping the dashes where they were.
  private static void dashes(Graphics2D g, Line2D.Double line, int width, Rectangle scene) {
    float dash = StudioTheme.px("space-6");
    float gap = StudioTheme.px("space-4");
    var near =
        new Rectangle2D.Double(
            scene.x - dash, scene.y - dash, scene.width + 2 * dash, scene.height + 2 * dash);
    double[] span = within(line, near);
    if (span == null) return;
    double dx = line.x2 - line.x1;
    double dy = line.y2 - line.y1;
    float phase = (float) (span[0] * Math.hypot(dx, dy) % (dash + gap));
    g.setStroke(
        new BasicStroke(
            width,
            BasicStroke.CAP_BUTT,
            BasicStroke.JOIN_MITER,
            10,
            new float[] {dash, gap},
            phase));
    g.draw(
        new Line2D.Double(
            line.x1 + span[0] * dx,
            line.y1 + span[0] * dy,
            line.x1 + span[1] * dx,
            line.y1 + span[1] * dy));
  }

  // The fractions of the segment that lie in `box`, by Liang and Barsky's clip, or null.
  private static double @Nullable [] within(Line2D.Double line, Rectangle2D.Double box) {
    double dx = line.x2 - line.x1;
    double dy = line.y2 - line.y1;
    double[] step = {-dx, dx, -dy, dy};
    double[] room = {
      line.x1 - box.x, box.getMaxX() - line.x1, line.y1 - box.y, box.getMaxY() - line.y1
    };
    double first = 0;
    double last = 1;
    for (int edge = 0; edge < 4; edge++) {
      if (step[edge] == 0) {
        if (room[edge] < 0) return null;
        continue;
      }
      double at = room[edge] / step[edge];
      if (step[edge] < 0) first = Math.max(first, at);
      else last = Math.min(last, at);
    }
    return first > last ? null : new double[] {first, last};
  }

  /// Draws a label's chip centered on a point, in the form of the size labels, and returns whether
  /// any of it reached `scene`. The text is in the primary text color on the raised surface, so it
  /// reads in every theme whatever the label's color, which shows in the dot.
  static boolean label(
      Graphics2D g,
      Viewport.Label label,
      double x,
      double y,
      Rectangle scene,
      OverlayTargets targets) {
    var font = StudioTheme.font(label.sizeToken());
    var metrics = g.getFontMetrics(font);
    var dot = StudioTheme.color(label.colorToken());
    int side = StudioTheme.px("space-8");
    int size = StudioTheme.px("space-6");
    int width = 2 * side + 2 * size + metrics.stringWidth(label.text());
    int height = metrics.getHeight() + 2 * StudioTheme.px("space-4");
    var box =
        new Rectangle(
            (int) Math.round(x - width / 2.0), (int) Math.round(y - height / 2.0), width, height);
    if (!scene.intersects(box)) return false;
    int arc = 2 * StudioTheme.px("radius-md");
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRoundRect(box.x, box.y, box.width, box.height, arc, arc);
    g.setColor(StudioTheme.color("border-subtle"));
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.drawRoundRect(box.x, box.y, box.width - 1, box.height - 1, arc, arc);
    g.setColor(dot);
    g.fillOval(box.x + side, box.y + (box.height - size) / 2, size, size);
    g.setFont(font);
    g.setColor(StudioTheme.color("text-primary"));
    g.drawString(
        label.text(),
        box.x + side + 2 * size,
        box.y + StudioTheme.px("space-4") + metrics.getAscent());
    targets.area(new RoundRectangle2D.Double(box.x, box.y, width, height, arc, arc), true);
    return true;
  }
}
