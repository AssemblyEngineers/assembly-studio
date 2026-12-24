package org.assemblyengine.studio.testkit;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.Tokens;

/// The testkit's picture of the profile chart. Colors, marker heads and the order of what lies over
/// what follow the design system. Its layout is its own.
final class ChartDrawing {
  private static final List<String> PALETTE =
      List.of(
          "accent-text",
          "cad-plan-write",
          "cad-plan-adopt",
          "cad-conflict",
          "cad-dimension",
          "cad-selection");
  private static final int TICKS = 6;

  private final Graphics2D g;
  private final Tokens tokens;
  private final FontMetrics metrics;
  private final int width;
  private final int height;

  private ChartDrawing(Graphics2D g, Tokens tokens, int width, int height) {
    this.g = g;
    this.tokens = tokens;
    this.width = width;
    this.height = height;
    g.setFont(tokens.type("ui-caption"));
    metrics = g.getFontMetrics();
  }

  /// One legend entry: the runs or fills that share a label in one source, and their color.
  private record Lines(String label, String token, List<ProfileSource.Line> runs) {}

  private record Bands(String label, String token, List<ProfileSource.Band> fills) {}

  /// Where distances and heights fall.
  private record Plot(
      int left, int top, int width, int height, double span, double low, double scaleY) {
    double x(double distance) {
      return left + distance / span * width;
    }

    double y(double value) {
      return top + height - (value - low) * scaleY;
    }
  }

  static void paint(
      Graphics2D g,
      Tokens tokens,
      int width,
      int height,
      Collection<ProfileSnapshot> shown,
      boolean awaitsSelection) {
    var drawing = new ChartDrawing(g, tokens, width, height);
    g.setColor(tokens.color("surface-canvas"));
    g.fillRect(0, 0, width, height);
    if (shown.isEmpty()) {
      drawing.centered(
          awaitsSelection
              ? "Select an element that has a profile."
              : "This design has no profile lines to show.");
    } else drawing.chart(shown);
  }

  private void centered(String text) {
    g.setColor(tokens.color("text-muted"));
    g.drawString(text, (width - metrics.stringWidth(text)) / 2, height / 2);
  }

  private void chart(Collection<ProfileSnapshot> shown) {
    var lines = lines(shown);
    var bands = bands(shown, lines.size());
    int top = legend(lines, bands);
    var plot = fit(shown, top);
    if (plot.width() <= 0 || plot.height() <= 0) return;
    grid(plot);
    for (var entry : bands) fill(plot, entry);
    for (var entry : lines) stroke(plot, entry);
    selection(plot, shown);
    markers(plot, shown.stream().flatMap(data -> data.markers().stream()).toList());
  }

  private static List<Lines> lines(Collection<ProfileSnapshot> shown) {
    var entries = new ArrayList<Lines>();
    for (var data : shown) {
      var groups = new LinkedHashMap<String, List<ProfileSource.Line>>();
      for (var line : data.lines())
        groups.computeIfAbsent(line.label(), label -> new ArrayList<>()).add(line);
      for (var runs : groups.values()) {
        var token = runs.getFirst().colorToken();
        entries.add(
            new Lines(runs.getFirst().label(), palette(token, entries.size()), List.copyOf(runs)));
      }
    }
    return entries;
  }

  private static List<Bands> bands(Collection<ProfileSnapshot> shown, int lines) {
    var entries = new ArrayList<Bands>();
    for (var data : shown) {
      var groups = new LinkedHashMap<String, List<ProfileSource.Band>>();
      for (var band : data.bands())
        groups.computeIfAbsent(band.label(), label -> new ArrayList<>()).add(band);
      for (var fills : groups.values()) {
        var token = fills.getFirst().colorToken();
        entries.add(
            new Bands(
                fills.getFirst().label(),
                palette(token, lines + entries.size()),
                List.copyOf(fills)));
      }
    }
    return entries;
  }

  private static String palette(String token, int index) {
    return token.isEmpty() ? PALETTE.get(index % PALETTE.size()) : token;
  }

  // Lines first, then bands, wrapping at the right edge. Returns where the plot may start.
  private int legend(List<Lines> lines, List<Bands> bands) {
    var entries = new ArrayList<String[]>();
    for (var entry : lines) entries.add(new String[] {entry.label(), entry.token()});
    for (var entry : bands) entries.add(new String[] {entry.label(), entry.token()});
    int gap = tokens.size("space-12");
    int swatch = tokens.size("space-8");
    int row = metrics.getHeight() + tokens.size("space-4");
    int x = gap;
    int y = tokens.size("space-8");
    for (var entry : entries) {
      int across = swatch + tokens.size("space-4") + metrics.stringWidth(entry[0]);
      if (x > gap && x + across > width - gap) {
        x = gap;
        y += row;
      }
      g.setColor(tokens.color(entry[1]));
      g.fillRect(x, y + (metrics.getHeight() - swatch) / 2, swatch, swatch);
      g.setColor(tokens.color("text-secondary"));
      g.drawString(entry[0], x + swatch + tokens.size("space-4"), y + metrics.getAscent());
      x += across + gap;
    }
    return entries.isEmpty() ? y : y + row;
  }

  private Plot fit(Collection<ProfileSnapshot> shown, int legendEnd) {
    var heights = new ArrayList<Double>();
    for (var data : shown) {
      for (var line : data.lines()) line.points().forEach(point -> heights.add(point.height()));
      for (var band : data.bands()) {
        band.upper().forEach(point -> heights.add(point.height()));
        band.lower().forEach(point -> heights.add(point.height()));
      }
      for (var marker : data.markers()) {
        heights.add(marker.low());
        heights.add(marker.high());
      }
    }
    double low = heights.stream().mapToDouble(Double::doubleValue).min().orElse(0);
    double high = heights.stream().mapToDouble(Double::doubleValue).max().orElse(0);
    if (high - low < 1) {
      low -= 1;
      high += 1;
    }
    double pad = (high - low) * 0.05;
    low -= pad;
    high += pad;
    int left = tokens.size("space-32") + tokens.size("space-24");
    int top = legendEnd + tokens.size("space-8");
    int across = width - left - tokens.size("space-24");
    int down = height - top - tokens.size("space-32");
    double span = Math.max(1, shown.stream().mapToDouble(ProfileSnapshot::length).max().orElse(1));
    // The highest value stays this far under the frame, so a marker's head and label fit inside.
    int room = Math.max(1, down - metrics.getHeight() - tokens.size("space-12"));
    double scaleY = room / (high - low);
    if (across > 0 && shown.stream().allMatch(ProfileSnapshot::sideOn)) {
      // One scale on both axes. Spare width lies past the end, spare height above and below.
      scaleY = Math.min(across / span, scaleY);
      span = across / scaleY;
      low -= (room / scaleY - (high - low)) / 2;
    }
    return new Plot(left, top, across, down, span, low, scaleY);
  }

  private void grid(Plot plot) {
    var grid = tokens.color("cad-grid-minor");
    var text = tokens.color("text-muted");
    int bottom = plot.top() + plot.height();
    g.setStroke(new BasicStroke(tokens.size("stroke-hairline")));
    double step = step(plot.span());
    for (int i = 0; i * step <= plot.span(); i++) {
      int x = (int) Math.round(plot.x(i * step));
      g.setColor(grid);
      g.drawLine(x, plot.top(), x, bottom);
      g.setColor(text);
      var label = tick(i * step);
      g.drawString(label, x - metrics.stringWidth(label) / 2, bottom + metrics.getHeight());
    }
    double high = plot.low() + plot.height() / plot.scaleY();
    double rise = step(high - plot.low());
    double first = Math.ceil(plot.low() / rise) * rise;
    for (int i = 0; i <= 2 * TICKS && first + i * rise <= high; i++) {
      int y = (int) Math.round(plot.y(first + i * rise));
      g.setColor(grid);
      g.drawLine(plot.left(), y, plot.left() + plot.width(), y);
      g.setColor(text);
      var label = tick(first + i * rise);
      g.drawString(
          label,
          plot.left() - tokens.size("space-8") - metrics.stringWidth(label),
          y + metrics.getAscent() / 2);
    }
    g.setColor(tokens.color("cad-grid-major"));
    g.drawRect(plot.left(), plot.top(), plot.width(), plot.height());
  }

  // A step of 1, 2 or 5 times a power of ten that gives about six ticks.
  private static double step(double span) {
    double raw = Math.max(span, 1e-9) / TICKS;
    double power = Math.pow(10, Math.floor(Math.log10(raw)));
    double fraction = raw / power;
    return (fraction <= 1 ? 1 : fraction <= 2 ? 2 : fraction <= 5 ? 5 : 10) * power;
  }

  private static String tick(double value) {
    return value == Math.rint(value)
        ? Long.toString((long) value)
        : String.format(Locale.ROOT, "%.1f", value);
  }

  private void fill(Plot plot, Bands entry) {
    var shaded = (Graphics2D) g.create();
    shaded.setComposite(
        AlphaComposite.SrcOver.derive(tokens.color("dock-overlay").getAlpha() / 255f));
    shaded.setColor(tokens.color(entry.token()));
    for (var band : entry.fills()) {
      double from =
          Math.max(band.upper().getFirst().distance(), band.lower().getFirst().distance());
      double to = Math.min(band.upper().getLast().distance(), band.lower().getLast().distance());
      if (to <= from) continue;
      var outline = new ArrayList<>(clip(band.upper(), from, to));
      outline.addAll(clip(band.lower(), from, to).reversed());
      shaded.fill(path(plot, outline, true));
    }
    shaded.dispose();
  }

  // The run between two distances, with a point where it crosses either one.
  private static List<ProfileSource.Point> clip(
      List<ProfileSource.Point> run, double from, double to) {
    var kept = new ArrayList<ProfileSource.Point>();
    ProfileSource.Point before = null;
    for (var point : run) {
      if (before != null && before.distance() < from && point.distance() > from)
        kept.add(between(before, point, from));
      if (before != null && before.distance() < to && point.distance() > to)
        kept.add(between(before, point, to));
      if (point.distance() >= from && point.distance() <= to) kept.add(point);
      before = point;
    }
    return kept;
  }

  private static ProfileSource.Point between(
      ProfileSource.Point a, ProfileSource.Point b, double distance) {
    double part = (distance - a.distance()) / (b.distance() - a.distance());
    return new ProfileSource.Point(distance, a.height() * (1 - part) + b.height() * part);
  }

  private static Path2D path(Plot plot, List<ProfileSource.Point> points, boolean closed) {
    var path = new Path2D.Double();
    for (var point : points) {
      double x = plot.x(point.distance());
      double y = plot.y(point.height());
      if (path.getCurrentPoint() == null) path.moveTo(x, y);
      else path.lineTo(x, y);
    }
    if (closed && path.getCurrentPoint() != null) path.closePath();
    return path;
  }

  private void stroke(Plot plot, Lines entry) {
    g.setColor(tokens.color(entry.token()));
    g.setStroke(new BasicStroke(tokens.size("stroke-selection")));
    for (var run : entry.runs()) g.draw(path(plot, run.points(), false));
  }

  private void selection(Plot plot, Collection<ProfileSnapshot> shown) {
    g.setColor(tokens.color("cad-selection"));
    g.setStroke(new BasicStroke(tokens.size("stroke-selection")));
    double length = shown.stream().mapToDouble(ProfileSnapshot::length).max().orElse(0);
    for (var data : shown) {
      var at = data.selectedAt();
      if (at.isEmpty() || at.getAsDouble() > length) continue;
      int x = (int) Math.round(plot.x(at.getAsDouble()));
      g.drawLine(x, plot.top(), x, plot.top() + plot.height());
    }
  }

  private void markers(Plot plot, List<ProfileSource.Marker> markers) {
    for (var marker : markers) stem(plot, marker);
    // Heads go over every stem, and labels over every head.
    for (var marker : markers) head(plot, marker);
    for (var marker : markers) {
      var text = marker.label();
      int across = metrics.stringWidth(text);
      int x = (int) Math.round(plot.x(marker.distance())) - across / 2;
      int y = (int) Math.round(plot.y(marker.high())) - tokens.size("space-8");
      g.setColor(tokens.color(color(marker.state())));
      g.drawString(text, Math.clamp(x, 0, Math.max(0, width - across)), y);
    }
  }

  private static String color(MarkerState state) {
    return switch (state) {
      case NORMAL -> "cad-dimension";
      case MOVED -> "cad-role-2";
      case SKIPPED -> "text-muted";
      case WARNING -> "warning-text";
    };
  }

  private void stem(Plot plot, ProfileSource.Marker marker) {
    int x = (int) Math.round(plot.x(marker.distance()));
    int top = (int) Math.round(plot.y(marker.high()));
    int foot = (int) Math.round(plot.y(marker.low()));
    int half = tokens.size("space-12") / 2;
    float width = tokens.size("stroke-focus");
    g.setColor(tokens.color(color(marker.state())));
    g.setStroke(
        marker.state() == MarkerState.SKIPPED
            ? new BasicStroke(
                width,
                BasicStroke.CAP_BUTT,
                BasicStroke.JOIN_MITER,
                10,
                new float[] {tokens.size("space-6"), tokens.size("space-4")},
                0)
            : new BasicStroke(width));
    g.drawLine(x, top, x, foot);
    g.setStroke(new BasicStroke(width));
    g.drawLine(x - half, foot, x + half, foot);
  }

  // A square for a mark in place, a diamond for one that moved, a cross for one left out and a
  // triangle for a warning.
  private void head(Plot plot, ProfileSource.Marker marker) {
    int x = (int) Math.round(plot.x(marker.distance()));
    int y = (int) Math.round(plot.y(marker.high()));
    int half = (tokens.size("space-12") - tokens.size("space-2")) / 2;
    int point = half + tokens.size("space-2");
    g.setColor(tokens.color(color(marker.state())));
    var path = new Path2D.Double();
    switch (marker.state()) {
      case NORMAL -> g.fillRect(x - half, y - half, 2 * half, 2 * half);
      case MOVED -> {
        path.moveTo(x, y - point);
        path.lineTo(x + point, y);
        path.lineTo(x, y + point);
        path.lineTo(x - point, y);
        path.closePath();
        g.fill(path);
      }
      case SKIPPED -> {
        g.setStroke(new BasicStroke(tokens.size("stroke-focus")));
        g.drawLine(x - half, y - half, x + half, y + half);
        g.drawLine(x - half, y + half, x + half, y - half);
      }
      case WARNING -> {
        path.moveTo(x, y - point);
        path.lineTo(x + point, y + half);
        path.lineTo(x - point, y + half);
        path.closePath();
        g.fill(path);
      }
    }
  }
}
