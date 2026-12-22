package org.assemblyengine.studio.view3d;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// A vertical section whose lines share the same distance and height axes. With no lines, the empty
/// state takes the place of the chart. Everything runs on the event thread.
final class ProfileView extends StudioPanel {
  private static final float LABEL_SIZE = Tokens.get().type("ui-caption").size();

  // Space for the height labels, the distance labels and the legend, in pixels.
  private static final int LEFT = 52;
  private static final int RIGHT = StudioTheme.px("space-24");
  private static final int TOP = 36;
  private static final int BOTTOM = 28;
  private static final int MARK = StudioTheme.px("space-4");
  private static final int TARGET_TICKS = 6;
  private static final BasicStroke LINE_STROKE = new BasicStroke(2);

  // The colors of the lines in turn, from the design system's drawing tokens.
  private static final List<String> LINE_TOKENS =
      List.of(
          "accent-text",
          "cad-plan-write",
          "cad-plan-adopt",
          "cad-conflict",
          "cad-dimension",
          "cad-selection");

  private static final String CHART = "chart";
  private static final String EMPTY = "empty";

  private final Chart chart = new Chart();
  private final JPanel cards = new StudioPanel(new CardLayout());
  private List<Series> series = List.of();
  private final javax.swing.JButton emptyAction = Buttons.secondary("Show 3D view");
  private Runnable fix;

  ProfileView() {
    super(new BorderLayout());
    StudioTheme.bg(this, "surface-canvas");
    var empty = new StudioPanel(new GridBagLayout());
    empty.setOpaque(false);
    var stack = new StudioPanel();
    stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
    stack.setOpaque(false);
    var title = Ui.title("No profile lines");
    var text = Ui.small("This design has no profile lines to show.", "text-secondary");
    title.setAlignmentX(CENTER_ALIGNMENT);
    text.setAlignmentX(CENTER_ALIGNMENT);
    stack.add(title);
    stack.add(javax.swing.Box.createVerticalStrut(StudioTheme.px("space-4")));
    stack.add(text);
    emptyAction.setAlignmentX(CENTER_ALIGNMENT);
    emptyAction.putClientProperty("studio.actionId", "scene.mode-3d");
    emptyAction.setVisible(false);
    emptyAction.addActionListener(event -> fix.run());
    stack.add(javax.swing.Box.createVerticalStrut(StudioTheme.px("space-8")));
    stack.add(emptyAction);
    empty.add(stack);
    cards.add(chart, CHART);
    cards.add(empty, EMPTY);
    add(cards, BorderLayout.CENTER);
    getAccessibleContext().setAccessibleName(ViewMode.PROFILE.label());
    // The view takes the focus in the normal traversal so its menu has a keyboard path: the pane
    // opens it on Shift+F10 and the Context Menu key while the view has the focus.
    setFocusable(true);
    addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            repaint();
          }

          @Override
          public void focusLost(FocusEvent event) {
            repaint();
          }
        });
    setSeries(List.of());
  }

  /// Draws the focus ring over the chart, which fills the whole view, while the view has the focus.
  @Override
  protected void paintChildren(Graphics graphics) {
    super.paintChildren(graphics);
    if (isFocusOwner()) paintFocusRing(graphics, getWidth(), getHeight());
  }

  /// The ring the view draws inside its edge while it has the focus.
  static void paintFocusRing(Graphics graphics, int width, int height) {
    int stroke = UIScale.scale(StudioTheme.px("stroke-focus"));
    graphics.setColor(StudioTheme.color("focus-ring"));
    graphics.fillRect(0, 0, width, stroke);
    graphics.fillRect(0, height - stroke, width, stroke);
    graphics.fillRect(0, 0, stroke, height);
    graphics.fillRect(width - stroke, 0, stroke, height);
  }

  void onEmptyAction(Runnable action) {
    fix = action;
    emptyAction.setVisible(true);
  }

  /// One legend entry. `sideOn` says its source asked to be drawn at one scale on both axes.
  record Series(String label, List<ProfileSource.Line> runs, boolean sideOn) {
    Series(String label, List<ProfileSource.Line> runs) {
      this(label, runs, false);
    }

    static List<Series> group(List<ProfileSource.Line> runs) {
      return group(runs, false);
    }

    static List<Series> group(List<ProfileSource.Line> runs, boolean sideOn) {
      var groups = new LinkedHashMap<String, List<ProfileSource.Line>>();
      for (var run : runs)
        groups.computeIfAbsent(run.label(), ignored -> new ArrayList<>()).add(run);
      return groups.entrySet().stream()
          .map(group -> new Series(group.getKey(), List.copyOf(group.getValue()), sideOn))
          .toList();
    }
  }

  /// Whether the chart is drawn side on: every series asked for it, so a block along is as long as
  /// a block up and a structure keeps its shape.
  boolean sideOn() {
    return !series.isEmpty() && series.stream().allMatch(Series::sideOn);
  }

  /// Draws the pane's aggregate snapshot without merging series from separate sources.
  void setSeries(List<Series> next) {
    series = next;
    var legend = new StringJoiner(", ");
    for (var entry : next) legend.add(entry.label());
    getAccessibleContext().setAccessibleDescription(next.isEmpty() ? null : legend.toString());
    ((CardLayout) cards.getLayout()).show(cards, next.isEmpty() ? EMPTY : CHART);
    chart.repaint();
  }

  List<Series> series() {
    return series;
  }

  private double[] paintedScales = new double[2];

  /// Pixels per block along and up, as last painted, for tests.
  double[] paintedScales() {
    return paintedScales.clone();
  }

  /// Whether the empty state shows in place of the chart, for tests.
  boolean showsEmpty() {
    return series.isEmpty();
  }

  /// A step between ticks that is 1, 2 or 5 times a power of ten and gives about `target` ticks
  /// over `span`.
  static double niceStep(double span, int target) {
    double raw = Math.max(span, 1e-9) / target;
    double power = Math.pow(10, Math.floor(Math.log10(raw)));
    double fraction = raw / power;
    return (fraction <= 1 ? 1 : fraction <= 2 ? 2 : fraction <= 5 ? 5 : 10) * power;
  }

  private final class Chart extends JComponent {
    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setColor(StudioTheme.color("surface-canvas"));
      g.fillRect(0, 0, getWidth(), getHeight());
      var drawn = series;
      if (!drawn.isEmpty() && getWidth() > LEFT + RIGHT && getHeight() > TOP + BOTTOM) {
        g.setFont(StudioTheme.mono(LABEL_SIZE));
        int top = paintLegend(g, drawn);
        if (getHeight() > top + BOTTOM) paintLines(g, drawn, top);
      }
      g.dispose();
    }

    private void paintLines(Graphics2D g, List<Series> drawn, int top) {
      var plot = Plot.fit(drawn, getWidth() - LEFT - RIGHT, getHeight() - top - BOTTOM, top);
      paintedScales = new double[] {plot.width() / plot.longest(), plot.scaleY()};
      var grid = StudioTheme.color("cad-grid-minor");
      var tickColor = StudioTheme.color("text-muted");
      paintDistanceGrid(g, plot, grid, tickColor);
      paintHeightGrid(g, plot, grid, tickColor);
      g.setColor(StudioTheme.color("cad-grid-major"));
      g.drawRect(LEFT, plot.top(), plot.width(), plot.height());
      paintRuns(g, drawn, plot);
    }

    private void paintDistanceGrid(Graphics2D g, Plot plot, Color grid, Color tickColor) {
      var metrics = g.getFontMetrics();
      double step = niceStep(plot.longest(), TARGET_TICKS);
      for (int i = 0; i <= TARGET_TICKS; i++) {
        double distance = i * step;
        if (distance > plot.longest()) break;
        int x = LEFT + (int) Math.round(plot.distanceOffset(distance));
        g.setColor(grid);
        g.drawLine(x, plot.top(), x, plot.bottom());
        g.setColor(tickColor);
        var text = tick(distance);
        g.drawString(
            text, x - metrics.stringWidth(text) / 2, plot.bottom() + metrics.getAscent() + MARK);
      }
    }

    private void paintHeightGrid(Graphics2D g, Plot plot, Color grid, Color tickColor) {
      var metrics = g.getFontMetrics();
      double step = niceStep(plot.high() - plot.low(), TARGET_TICKS);
      double first = Math.ceil(plot.low() / step) * step;
      for (int i = 0; i <= TARGET_TICKS; i++) {
        double normalized = first + i * step;
        if (normalized > plot.high()) break;
        double actual = normalized * plot.heightUnit();
        if (!Double.isFinite(actual)) continue;
        int y = plot.bottom() - (int) Math.round(plot.heightOffset(normalized));
        g.setColor(grid);
        g.drawLine(LEFT, y, LEFT + plot.width(), y);
        g.setColor(tickColor);
        var text = tick(actual);
        g.drawString(
            text, LEFT - 2 * MARK - metrics.stringWidth(text), y + metrics.getAscent() / 2 - 1);
      }
    }

    private void paintRuns(Graphics2D g, List<Series> drawn, Plot plot) {
      var path = new Path2D.Double();
      g.setStroke(LINE_STROKE);
      for (int i = 0; i < drawn.size(); i++) {
        var entry = drawn.get(i);
        g.setColor(lineColor(entry, i));
        path.reset();
        for (var line : entry.runs()) {
          boolean first = true;
          for (var point : line.points()) {
            double x = LEFT + plot.distanceOffset(point.distance());
            double y = plot.bottom() - plot.heightOffset(point.height() / plot.heightUnit());
            // A side on drawing is an outline, where a mark on every corner would read as a part.
            if (!plot.sideOn())
              g.fillRect(
                  (int) Math.round(x) - MARK / 2, (int) Math.round(y) - MARK / 2, MARK, MARK);
            if (first) path.moveTo(x, y);
            else path.lineTo(x, y);
            first = false;
          }
        }
        g.draw(path);
      }
    }

    private int paintLegend(Graphics2D g, List<Series> drawn) {
      var metrics = g.getFontMetrics();
      var foreground = StudioTheme.color("text-secondary");
      int legendX = LEFT;
      int end = getWidth() - RIGHT;
      int top = TOP;
      for (int i = 0; i < drawn.size(); i++) {
        var label = drawn.get(i).label();
        int labelWidth = metrics.stringWidth(label);
        if (legendX != LEFT && legendX + 3 * MARK + labelWidth > end) {
          legendX = LEFT;
          top += metrics.getHeight() + MARK;
        }
        int swatchY = top - metrics.getHeight() - MARK;
        int textX = legendX + 3 * MARK;
        g.setColor(lineColor(drawn.get(i), i));
        g.fillRect(legendX, swatchY, 2 * MARK, 2 * MARK);
        g.setColor(foreground);
        if (labelWidth > end - textX) {
          label =
              SwingUtilities.layoutCompoundLabel(
                  metrics,
                  label,
                  null,
                  SwingConstants.CENTER,
                  SwingConstants.LEFT,
                  SwingConstants.CENTER,
                  SwingConstants.LEFT,
                  new Rectangle(Math.max(0, end - textX), metrics.getHeight()),
                  new Rectangle(),
                  new Rectangle(),
                  0);
        }
        g.drawString(label, textX, swatchY + 2 * MARK);
        legendX = textX + labelWidth + 3 * MARK;
      }
      g.setColor(StudioTheme.color("text-muted"));
      g.drawString("Y ↑", MARK, top - MARK);
      return top;
    }
  }

  /// Shared plot coordinates keep ticks and data on the same axes, even with normalized heights.
  private record Plot(
      int width,
      int height,
      int top,
      double longest,
      double low,
      double high,
      double heightUnit,
      double scaleY,
      boolean sideOn) {
    static Plot fit(List<Series> drawn, int width, int height, int top) {
      double longest = 0;
      double low = Double.MAX_VALUE;
      double high = -Double.MAX_VALUE;
      for (var entry : drawn) {
        for (var line : entry.runs()) {
          longest = Math.max(longest, line.points().getLast().distance());
          for (var point : line.points()) {
            low = Math.min(low, point.height());
            high = Math.max(high, point.height());
          }
        }
      }
      longest = Math.max(longest, 1);
      // Keep even distant outliers finite and leave room for padding without rounding it away.
      double heightUnit = Math.max(1, Math.max(Math.abs(low), Math.abs(high)) / 1e12);
      low /= heightUnit;
      high /= heightUnit;
      if (high - low < 1) {
        // A flat set of lines still needs a span.
        low -= 1;
        high += 1;
      }
      double pad = (high - low) * 0.05;
      low -= pad;
      high += pad;
      double scaleY = height / (high - low);
      boolean sideOn = drawn.stream().allMatch(Series::sideOn) && heightUnit == 1;
      if (sideOn) {
        // Use one scale on both axes and give any spare room to the shorter span.
        double scale = Math.min(width / longest, height / (high - low));
        longest = width / scale;
        double spare = height / scale - (high - low);
        low -= spare / 2;
        high += spare / 2;
        scaleY = scale;
      }
      return new Plot(width, height, top, longest, low, high, heightUnit, scaleY, sideOn);
    }

    int bottom() {
      return top + height;
    }

    double distanceOffset(double distance) {
      return distance / longest * width;
    }

    double heightOffset(double normalizedHeight) {
      return (normalizedHeight - low) * scaleY;
    }
  }

  private static Color lineColor(Series series, int index) {
    var color = series.runs().getFirst().colorToken();
    return StudioTheme.color(color.isEmpty() ? LINE_TOKENS.get(index % LINE_TOKENS.size()) : color);
  }

  private static String tick(double value) {
    if (Math.abs(value) >= 1e9) return String.format(Locale.ROOT, "%.1e", value);
    return value == Math.rint(value)
        ? Long.toString((long) value)
        : String.format(Locale.ROOT, "%.1f", value);
  }
}
