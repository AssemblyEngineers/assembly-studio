package org.assemblyengine.studio.view3d;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// Draws the parts of the profile chart that stay put under the pointer: the legend, the axes, the
/// bands, the lines, the selected distance and the markers.
final class ProfilePainter {
  private static final float LABEL_SIZE = Tokens.get().type("ui-caption").size();

  // Space for the height labels, the distance labels and the legend, in pixels.
  private static final int LEFT = 52;
  private static final int RIGHT = StudioTheme.px("space-24");
  private static final int TOP = 36;
  private static final int BOTTOM = 28;
  private static final int MARK = StudioTheme.px("space-4");
  private static final int TARGET_TICKS = 6;
  private static final BasicStroke LINE_STROKE = new BasicStroke(2);

  // The colors of the lines and then the bands in turn, from the design system's drawing tokens.
  private static final List<String> PALETTE =
      List.of(
          "accent-text",
          "cad-plan-write",
          "cad-plan-adopt",
          "cad-conflict",
          "cad-dimension",
          "cad-selection");

  private ProfilePainter() {}

  /// Where the last paint put things, for the pointer.
  ///
  /// @param plot the chart's coordinates, or null when the view is too small to draw it
  record Layout(@Nullable ProfilePlot plot, List<ProfileMarkers.Hit> markers) {
    static final Layout NONE = new Layout(null, List.of());
  }

  /// One legend entry's band fills and their color.
  private record Fill(String token, List<ProfileSource.Band> bands) {}

  static Layout paint(Graphics2D g, int width, int height, List<ProfileData> drawn) {
    g.setColor(StudioTheme.color("surface-canvas"));
    g.fillRect(0, 0, width, height);
    if (drawn.isEmpty() || width <= LEFT + RIGHT || height <= TOP + BOTTOM) return Layout.NONE;
    g.setFont(StudioTheme.mono(LABEL_SIZE));
    var lines = drawn.stream().flatMap(data -> data.series().stream()).toList();
    var fills = fills(drawn, lines.size());
    int top = paintLegend(g, width, lines, fills);
    if (height <= top + BOTTOM) return Layout.NONE;
    int headroom =
        drawn.stream().allMatch(data -> data.markers().isEmpty())
            ? 0
            : ProfileMarkers.headroom(g.getFontMetrics());
    var plot =
        ProfilePlot.fit(drawn, LEFT, top, width - LEFT - RIGHT, height - top - BOTTOM, headroom);
    var grid = StudioTheme.color("cad-grid-minor");
    var tickColor = StudioTheme.color("text-muted");
    paintDistanceGrid(g, plot, grid, tickColor);
    paintHeightGrid(g, plot, grid, tickColor);
    g.setColor(StudioTheme.color("cad-grid-major"));
    g.drawRect(plot.left(), plot.top(), plot.width(), plot.height());
    paintFills(g, plot, fills);
    paintRuns(g, plot, lines);
    var selected = paintSelection(g, plot, drawn);
    return new Layout(plot, ProfileMarkers.paint(g, plot, width, drawn, selected));
  }

  /// The bands of each source, one entry per label, in the order given. A label's color is its
  /// first band's, or the next color of the palette after the lines'.
  private static List<Fill> fills(List<ProfileData> drawn, int lines) {
    var fills = new ArrayList<Fill>();
    for (var data : drawn) {
      var groups = new LinkedHashMap<String, List<ProfileSource.Band>>();
      for (var band : data.bands())
        groups.computeIfAbsent(band.label(), label -> new ArrayList<>()).add(band);
      for (var bands : groups.values()) {
        var token = bands.getFirst().colorToken();
        fills.add(new Fill(token.isEmpty() ? palette(lines + fills.size()) : token, bands));
      }
    }
    return fills;
  }

  private static void paintFills(Graphics2D graphics, ProfilePlot plot, List<Fill> fills) {
    if (fills.isEmpty()) return;
    var g = (Graphics2D) graphics.create();
    g.setComposite(shading());
    var path = new Path2D.Double();
    for (var fill : fills) {
      g.setColor(StudioTheme.color(fill.token()));
      // One path for each band, so that two bands of a label overlap as two fills do.
      for (var band : fill.bands()) {
        path.reset();
        if (outline(path, plot, band)) g.fill(path);
      }
    }
    g.dispose();
  }

  /// How translucent a band is: enough that a band under another still shows through it.
  private static AlphaComposite shading() {
    return AlphaComposite.SrcOver.derive(StudioTheme.color("dock-overlay").getAlpha() / 255f);
  }

  /// Traces the band over the distances both of its runs cover, and says whether there are any.
  private static boolean outline(Path2D.Double path, ProfilePlot plot, ProfileSource.Band band) {
    double from = Math.max(band.upper().getFirst().distance(), band.lower().getFirst().distance());
    double to = Math.min(band.upper().getLast().distance(), band.lower().getLast().distance());
    if (to <= from) return false;
    for (var point : clip(band.upper(), from, to)) {
      double x = plot.x(point.distance());
      double y = plot.y(point.height());
      if (path.getCurrentPoint() == null) path.moveTo(x, y);
      else path.lineTo(x, y);
    }
    var lower = clip(band.lower(), from, to);
    for (int i = lower.size() - 1; i >= 0; i--)
      path.lineTo(plot.x(lower.get(i).distance()), plot.y(lower.get(i).height()));
    path.closePath();
    return true;
  }

  /// The run between two distances, with a point where it crosses either one.
  static List<ProfileSource.Point> clip(List<ProfileSource.Point> run, double from, double to) {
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

  /// A line where each source says the current selection is, up to the end of the section.
  ///
  /// @return the columns of the lines drawn
  private static List<Integer> paintSelection(
      Graphics2D g, ProfilePlot plot, List<ProfileData> drawn) {
    var columns = new ArrayList<Integer>();
    g.setColor(StudioTheme.color("cad-selection"));
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-selection")));
    for (var data : drawn) {
      var at = data.selectedAt();
      if (at.isEmpty() || at.getAsDouble() > plot.length()) continue;
      int x = (int) Math.round(plot.x(at.getAsDouble()));
      g.drawLine(x, plot.top(), x, plot.bottom());
      columns.add(x);
    }
    return columns;
  }

  private static void paintDistanceGrid(
      Graphics2D g, ProfilePlot plot, Color grid, Color tickColor) {
    var metrics = g.getFontMetrics();
    double step = ProfileView.niceStep(plot.span(), TARGET_TICKS);
    for (int i = 0; i <= TARGET_TICKS; i++) {
      double distance = i * step;
      if (distance > plot.span()) break;
      int x = (int) Math.round(plot.x(distance));
      g.setColor(grid);
      g.drawLine(x, plot.top(), x, plot.bottom());
      g.setColor(tickColor);
      var text = tick(distance);
      g.drawString(
          text, x - metrics.stringWidth(text) / 2, plot.bottom() + metrics.getAscent() + MARK);
    }
  }

  private static void paintHeightGrid(Graphics2D g, ProfilePlot plot, Color grid, Color tickColor) {
    var metrics = g.getFontMetrics();
    double step = ProfileView.niceStep(plot.high() - plot.low(), TARGET_TICKS);
    double first = Math.ceil(plot.low() / step) * step;
    for (int i = 0; i <= TARGET_TICKS; i++) {
      double normalized = first + i * step;
      if (normalized > plot.high()) break;
      double actual = normalized * plot.heightUnit();
      if (!Double.isFinite(actual)) continue;
      int y = (int) Math.round(plot.y(actual));
      g.setColor(grid);
      g.drawLine(plot.left(), y, plot.right(), y);
      g.setColor(tickColor);
      var text = tick(actual);
      g.drawString(
          text,
          plot.left() - 2 * MARK - metrics.stringWidth(text),
          y + metrics.getAscent() / 2 - 1);
    }
  }

  private static void paintRuns(Graphics2D g, ProfilePlot plot, List<ProfileView.Series> lines) {
    var path = new Path2D.Double();
    g.setStroke(LINE_STROKE);
    for (int i = 0; i < lines.size(); i++) {
      var entry = lines.get(i);
      g.setColor(lineColor(entry, i));
      path.reset();
      for (var line : entry.runs()) {
        boolean first = true;
        for (var point : line.points()) {
          double x = plot.x(point.distance());
          double y = plot.y(point.height());
          // A side on drawing is an outline, where a mark on every corner would read as a part.
          if (!plot.sideOn())
            g.fillRect((int) Math.round(x) - MARK / 2, (int) Math.round(y) - MARK / 2, MARK, MARK);
          if (first) path.moveTo(x, y);
          else path.lineTo(x, y);
          first = false;
        }
      }
      g.draw(path);
    }
  }

  /// Where the next legend entry goes.
  private static final class Legend {
    private final Graphics2D g;
    private final FontMetrics metrics;
    private final int end;
    private int x = LEFT;
    private int top = TOP;

    Legend(Graphics2D g, int width) {
      this.g = g;
      metrics = g.getFontMetrics();
      end = width - RIGHT;
    }

    /// Draws one entry and leaves its swatch to `swatch`, which gets the top left corner.
    void entry(String label, BiConsumer<Integer, Integer> swatch) {
      int labelWidth = metrics.stringWidth(label);
      if (x != LEFT && x + 3 * MARK + labelWidth > end) {
        x = LEFT;
        top += metrics.getHeight() + MARK;
      }
      int swatchY = top - metrics.getHeight() - MARK;
      int textX = x + 3 * MARK;
      swatch.accept(x, swatchY);
      g.setColor(StudioTheme.color("text-secondary"));
      g.drawString(fitted(label, labelWidth, end - textX), textX, swatchY + 2 * MARK);
      x = textX + labelWidth + 3 * MARK;
    }

    private String fitted(String label, int labelWidth, int room) {
      if (labelWidth <= room) return label;
      return SwingUtilities.layoutCompoundLabel(
          metrics,
          label,
          null,
          SwingConstants.CENTER,
          SwingConstants.LEFT,
          SwingConstants.CENTER,
          SwingConstants.LEFT,
          new Rectangle(Math.max(0, room), metrics.getHeight()),
          new Rectangle(),
          new Rectangle(),
          0);
    }
  }

  /// Draws the lines' entries and then the bands', and returns where the plot starts.
  private static int paintLegend(
      Graphics2D g, int width, List<ProfileView.Series> lines, List<Fill> fills) {
    var legend = new Legend(g, width);
    for (int i = 0; i < lines.size(); i++) {
      var color = lineColor(lines.get(i), i);
      legend.entry(
          lines.get(i).label(),
          (x, y) -> {
            g.setColor(color);
            g.fillRect(x, y, 2 * MARK, 2 * MARK);
          });
    }
    for (var fill : fills) {
      var color = StudioTheme.color(fill.token());
      // Filled as the band is, and edged in its full color so that a faint fill still has a key.
      legend.entry(
          fill.bands().getFirst().label(),
          (x, y) -> {
            g.setColor(color);
            g.drawRect(x, y, 2 * MARK - 1, 2 * MARK - 1);
            var shaded = (Graphics2D) g.create();
            shaded.setComposite(shading());
            shaded.fillRect(x, y, 2 * MARK, 2 * MARK);
            shaded.dispose();
          });
    }
    g.setColor(StudioTheme.color("text-muted"));
    g.drawString("Y ↑", MARK, legend.top - MARK);
    return legend.top;
  }

  private static Color lineColor(ProfileView.Series series, int index) {
    var token = series.runs().getFirst().colorToken();
    return StudioTheme.color(token.isEmpty() ? palette(index) : token);
  }

  private static String palette(int index) {
    return PALETTE.get(index % PALETTE.size());
  }

  static String tick(double value) {
    if (Math.abs(value) >= 1e9) return String.format(Locale.ROOT, "%.1e", value);
    return value == Math.rint(value)
        ? Long.toString((long) value)
        : String.format(Locale.ROOT, "%.1f", value);
  }
}
