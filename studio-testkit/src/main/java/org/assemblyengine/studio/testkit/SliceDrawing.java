package org.assemblyengine.studio.testkit;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// The testkit's picture of one Top layer or Side section of an overlay. What shows in it follows
/// the rules of [Viewport]. The framing and the key's place are its own.
final class SliceDrawing {
  private final Graphics2D g;
  private final Tokens tokens;
  private final boolean top;
  private final int at;
  private final Set<String> drawn = new LinkedHashSet<>();
  private double scale;
  private double shiftAcross;
  private double shiftDown;

  SliceDrawing(Graphics2D g, Tokens tokens, boolean top, int at) {
    this.g = g;
    this.tokens = tokens;
    this.top = top;
    this.at = at;
  }

  void paint(Viewport.Overlay overlay, String id, int width, int height) {
    g.setColor(tokens.color("surface-canvas"));
    g.fillRect(0, 0, width, height);
    var parts = DrawingRules.parts(overlay);
    var title = title(id);
    var swatches = DrawingRules.swatches(overlay);
    int key = keyWidth(overlay.caption(), swatches, title, width);
    int margin = 2 * tokens.size("space-24");
    var area =
        new Rectangle(
            margin,
            margin,
            Math.max(1, width - key - 2 * margin),
            Math.max(1, height - 2 * margin));
    fit(parts, area);
    grid(area);
    for (var part : parts) {
      if (!(part.primitive() instanceof Viewport.Label) && geometry(part.primitive()))
        drawn.add(DrawingRules.colorToken(part.primitive()));
    }
    // Labels go over every line, and stay clear of the key.
    for (var part : parts) {
      if (part.primitive() instanceof Viewport.Label label && label(label, width - key, height))
        drawn.add(label.colorToken());
    }
    note();
    key(overlay.caption(), swatches, title, width - key, key);
  }

  // Studio names a layer from its id, so `work-limit` reads Work limit.
  private static String title(String id) {
    var words = id.replaceAll("[-._/]+", " ").strip();
    if (words.isEmpty()) return id;
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  private double across(Workspace.Point point) {
    return point.x();
  }

  // Z runs down the Top view and Y runs up the Side view.
  private double down(Workspace.Point point) {
    return top ? point.z() : -point.y();
  }

  private double depth(Workspace.Point point) {
    return top ? point.y() : point.z();
  }

  private void fit(List<DrawingRules.Part> parts, Rectangle area) {
    var bounds = new Rectangle2D.Double();
    boolean first = true;
    for (var part : parts) {
      for (var point : points(part.primitive())) {
        if (first) bounds.setRect(across(point), down(point), 0, 0);
        else bounds.add(across(point), down(point));
        first = false;
      }
    }
    scale =
        Math.min(area.width / Math.max(1, bounds.width), area.height / Math.max(1, bounds.height));
    shiftAcross = area.getCenterX() - bounds.getCenterX() * scale;
    shiftDown = area.getCenterY() - bounds.getCenterY() * scale;
  }

  private static List<Workspace.Point> points(Viewport.Primitive primitive) {
    return switch (primitive) {
      case Viewport.Line line -> List.of(line.from(), line.to());
      case Viewport.Shape shape -> shape.vertices();
      case Viewport.ShadedColumn column -> List.of(column.minimum(), column.maximum());
      case Viewport.Outline outline -> List.of(outline.minimum(), outline.maximum());
      case Viewport.Label label -> List.of(label.at());
      case Viewport.Pickable pickable ->
          throw new IllegalArgumentException("A pickable is drawn as its parts.");
    };
  }

  private Point2D.Double screen(Workspace.Point point) {
    return new Point2D.Double(shiftAcross + across(point) * scale, shiftDown + down(point) * scale);
  }

  // Block lines, while a block is wide enough to tell from the next.
  private void grid(Rectangle area) {
    if (scale < tokens.size("space-8")) return;
    g.setColor(tokens.color("cad-grid-minor"));
    g.setStroke(new BasicStroke(tokens.size("stroke-hairline")));
    for (double x : gridLines(area.x, area.width, shiftAcross))
      g.draw(new Line2D.Double(x, area.y, x, area.getMaxY()));
    for (double y : gridLines(area.y, area.height, shiftDown))
      g.draw(new Line2D.Double(area.x, y, area.getMaxX(), y));
  }

  // Where the block lines fall across a span of the image. Counted, since adding one to a
  // coordinate of 1e17 leaves it as it was.
  private List<Double> gridLines(int from, int length, double shift) {
    double first = Math.ceil((from - shift) / scale);
    var lines = new ArrayList<Double>();
    for (int i = 0; i <= length / scale; i++) {
      double line = (first + i) * scale + shift;
      if (line <= from + length) lines.add(line);
    }
    return lines;
  }

  // What has some thickness shows where it overlaps the block, and what is flat in the block that
  // holds it.
  private boolean crosses(double low, double high) {
    double last = low == high ? Math.floor(low) : Math.ceil(high) - 1;
    return Math.floor(low) <= at && at <= last;
  }

  private boolean geometry(Viewport.Primitive primitive) {
    return switch (primitive) {
      case Viewport.Line line -> line(line);
      case Viewport.Shape shape -> shape(shape);
      case Viewport.ShadedColumn column -> column(column);
      case Viewport.Outline outline -> outline(outline);
      case Viewport.Label label -> throw new IllegalArgumentException("Labels are drawn last.");
      case Viewport.Pickable pickable ->
          throw new IllegalArgumentException("A pickable is drawn as its parts.");
    };
  }

  private boolean line(Viewport.Line line) {
    double start = depth(line.from());
    double end = depth(line.to());
    if (!crosses(Math.min(start, end), Math.max(start, end))) return false;
    var from = line.from();
    var to = line.to();
    if (start != end) {
      double lower = (at - start) / (end - start);
      double upper = (at + 1.0 - start) / (end - start);
      from = between(line.from(), line.to(), Math.max(0, Math.min(lower, upper)));
      to = between(line.from(), line.to(), Math.min(1, Math.max(lower, upper)));
    }
    g.setColor(tokens.color(line.colorToken()));
    segment(screen(from), screen(to), tokens.size(line.sizeToken()), line.style());
    return true;
  }

  private void segment(Point2D.Double a, Point2D.Double b, int width, Viewport.LineStyle style) {
    if (a.distance(b) < 0.5) {
      // A line seen end on shows as a dot of twice its width.
      g.fill(new Rectangle2D.Double(a.x - width, a.y - width, 2 * width, 2 * width));
      return;
    }
    g.setStroke(
        style == Viewport.LineStyle.SOLID
            ? new BasicStroke(width)
            : new BasicStroke(
                width,
                BasicStroke.CAP_BUTT,
                BasicStroke.JOIN_MITER,
                10,
                new float[] {tokens.size("space-6"), tokens.size("space-4")},
                0));
    g.draw(new Line2D.Double(a, b));
  }

  private static Workspace.Point between(
      Workspace.Point from, Workspace.Point to, double fraction) {
    return new Workspace.Point(
        from.x() + fraction * (to.x() - from.x()),
        from.y() + fraction * (to.y() - from.y()),
        from.z() + fraction * (to.z() - from.z()));
  }

  private boolean shape(Viewport.Shape shape) {
    var depths = shape.vertices().stream().mapToDouble(this::depth).summaryStatistics();
    if (!crosses(depths.getMin(), depths.getMax())) return false;
    var vertices = clip(clip(shape.vertices(), at, 1), at + 1.0, -1);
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
    g.setColor(tokens.color(shape.colorToken()));
    // A wall seen from above, or a floor from the side, would fill nothing.
    if (Math.abs(twiceArea) >= 1) g.fill(path);
    else {
      g.setStroke(new BasicStroke(tokens.size("stroke-selection")));
      g.draw(path);
    }
    return true;
  }

  // The part of a polygon at or past a depth for `side` 1, or up to it for -1.
  private List<Workspace.Point> clip(List<Workspace.Point> vertices, double bound, int side) {
    var kept = new ArrayList<Workspace.Point>();
    for (int i = 0; i < vertices.size(); i++) {
      var previous = vertices.get((i + vertices.size() - 1) % vertices.size());
      var current = vertices.get(i);
      double before = side * (depth(previous) - bound);
      double here = side * (depth(current) - bound);
      if ((before < 0) != (here < 0))
        kept.add(between(previous, current, before / (before - here)));
      if (here >= 0) kept.add(current);
    }
    return kept;
  }

  // A column shows when it covers the middle of the block, as the cells do.
  private boolean column(Viewport.ShadedColumn column) {
    double plane = at + 0.5;
    if (depth(column.minimum()) > plane || plane >= depth(column.maximum())) return false;
    var area = new Rectangle2D.Double();
    area.setFrameFromDiagonal(screen(column.minimum()), screen(column.maximum()));
    var shaded = (Graphics2D) g.create();
    shaded.setComposite(
        AlphaComposite.SrcOver.derive(tokens.color("dock-overlay").getAlpha() / 255f));
    shaded.setColor(tokens.color(column.colorToken()));
    shaded.fill(area);
    shaded.dispose();
    return true;
  }

  private boolean outline(Viewport.Outline outline) {
    if (!crosses(depth(outline.minimum()), depth(outline.maximum()))) return false;
    var a = screen(outline.minimum());
    var b = screen(outline.maximum());
    var corners = List.of(a, new Point2D.Double(b.x, a.y), b, new Point2D.Double(a.x, b.y));
    g.setColor(tokens.color(outline.colorToken()));
    for (int i = 0; i < corners.size(); i++)
      segment(
          corners.get(i),
          corners.get((i + 1) % corners.size()),
          tokens.size(outline.sizeToken()),
          outline.style());
    return true;
  }

  // A pill on the raised surface with a dot of the label's color, centered on its point and kept
  // inside the drawing's column.
  private boolean label(Viewport.Label label, int column, int height) {
    double depth = depth(label.at());
    if (depth < at || depth >= at + 1.0) return false;
    var point = screen(label.at());
    g.setFont(tokens.type(label.sizeToken()));
    var metrics = g.getFontMetrics();
    int side = tokens.size("space-8");
    int dot = tokens.size("space-6");
    var text = fitted(metrics, label.text(), column - 2 * side - 2 * dot);
    int across = 2 * side + 2 * dot + metrics.stringWidth(text);
    int down = metrics.getHeight() + 2 * tokens.size("space-4");
    int x = Math.clamp(Math.round(point.x - across / 2.0), 0, Math.max(0, column - across));
    int y = Math.clamp(Math.round(point.y - down / 2.0), 0, Math.max(0, height - down));
    int arc = 2 * tokens.size("radius-md");
    g.setColor(tokens.color("surface-raised"));
    g.fillRoundRect(x, y, across, down, arc, arc);
    g.setColor(tokens.color("border-subtle"));
    g.setStroke(new BasicStroke(tokens.size("stroke-hairline")));
    g.drawRoundRect(x, y, across - 1, down - 1, arc, arc);
    g.setColor(tokens.color(label.colorToken()));
    g.fillOval(x + side, y + (down - dot) / 2, dot, dot);
    g.setColor(tokens.color("text-primary"));
    g.drawString(text, x + side + 2 * dot, y + tokens.size("space-4") + metrics.getAscent());
    return true;
  }

  // Which layer or section this is, in the corner.
  private void note() {
    g.setFont(tokens.type("ui-caption"));
    g.setColor(tokens.color("text-muted"));
    var text = (top ? "Top, Y " : "Side, Z ") + at;
    if (drawn.isEmpty()) text += ". Nothing shows here.";
    g.drawString(text, tokens.size("space-8"), g.getFontMetrics().getHeight());
  }

  // The key's column: as wide as its longest line, up to two fifths of the image.
  private int keyWidth(
      String caption, List<Viewport.LegendEntry> entries, String title, int width) {
    g.setFont(tokens.type("ui-caption"));
    FontMetrics metrics = g.getFontMetrics();
    int widest = metrics.stringWidth(title);
    for (var line : caption.split("\\R")) widest = Math.max(widest, metrics.stringWidth(line));
    for (var entry : entries)
      widest =
          Math.max(
              widest,
              tokens.size("space-8") + tokens.size("space-6") + metrics.stringWidth(entry.label()));
    int padding = 2 * tokens.size("space-12");
    return Math.min(widest + padding, Math.max(padding + 1, width * 2 / 5));
  }

  // The layer's name, then its caption and the swatches of the colors that reached the view.
  private void key(
      String caption, List<Viewport.LegendEntry> entries, String title, int x, int width) {
    g.setFont(tokens.type("ui-caption"));
    var metrics = g.getFontMetrics();
    int row = metrics.getHeight() + tokens.size("space-4");
    int across = width - 2 * tokens.size("space-12");
    var swatches = entries.stream().filter(entry -> drawn.contains(entry.colorToken())).toList();
    var lines = drawn.isEmpty() ? List.<String>of() : wrapped(caption, across);
    int padding = tokens.size("space-8");
    int y = padding;
    int tall = 2 * padding + row * (1 + lines.size() + swatches.size());
    g.setColor(tokens.color("surface-raised"));
    g.fillRect(x, y, width - padding, tall);
    int left = x + padding;
    int line = y + padding + metrics.getAscent();
    g.setColor(tokens.color("text-primary"));
    g.drawString(fitted(metrics, title, across), left, line);
    g.setColor(tokens.color("text-secondary"));
    for (var text : lines) g.drawString(text, left, line += row);
    int swatch = tokens.size("space-8");
    int indent = swatch + tokens.size("space-6");
    for (var entry : swatches) {
      line += row;
      g.setColor(tokens.color(entry.colorToken()));
      g.fillRect(left, line - swatch, swatch, swatch);
      g.setColor(tokens.color("text-primary"));
      g.drawString(fitted(metrics, entry.label(), across - indent), left + indent, line);
    }
  }

  // Each paragraph of the caption broken between words to fit, as Studio breaks it.
  private List<String> wrapped(String caption, int across) {
    var lines = new ArrayList<String>();
    for (var paragraph : caption.split("\\R")) {
      if (paragraph.isBlank()) continue;
      var text = new AttributedString(paragraph);
      text.addAttribute(TextAttribute.FONT, g.getFont());
      var breaker = new LineBreakMeasurer(text.getIterator(), g.getFontRenderContext());
      while (breaker.getPosition() < paragraph.length()) {
        int from = breaker.getPosition();
        breaker.nextLayout(Math.max(1, across));
        lines.add(paragraph.substring(from, breaker.getPosition()).strip());
      }
    }
    return lines;
  }

  // Cut at the end with an ellipsis, where there is no room for all of it.
  private static String fitted(FontMetrics metrics, String text, int across) {
    if (metrics.stringWidth(text) <= across) return text;
    int end = text.length();
    while (end > 0 && metrics.stringWidth(text.substring(0, end) + "…") > across) end--;
    return text.substring(0, end) + "…";
  }
}
