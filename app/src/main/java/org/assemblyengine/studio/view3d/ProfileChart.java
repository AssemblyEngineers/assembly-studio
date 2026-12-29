package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// The drawing of a [ProfileView] and what the pointer does in it.
///
/// Everything that stays put is drawn once into an image and drawn again only when the data, the
/// size, the scale or the theme changes. Moving the pointer copies the image and draws the readout
/// on it, so its cost does not grow with the number of points.
final class ProfileChart extends JComponent {
  private static final float LABEL_SIZE = Tokens.get().type("ui-caption").size();

  private final ProfileView view;
  private List<ProfileData> data = List.of();
  private ProfilePainter.Layout layout = ProfilePainter.Layout.NONE;
  private @Nullable BufferedImage image;
  private @Nullable Theme theme;
  private double scale;
  private int renders;
  private @Nullable Point pointer;
  private @Nullable Point pressed;

  ProfileChart(ProfileView view) {
    this.view = view;
    setName("profileChart");
    var mouse = new Pointer();
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
  }

  void setData(List<ProfileData> next) {
    data = next;
    image = null;
    layout = ProfilePainter.Layout.NONE;
    repaint();
  }

  /// How often the still parts have been drawn, for tests.
  int renders() {
    return renders;
  }

  /// Where the last paint put the chart's parts, for tests.
  ProfilePainter.Layout layoutPainted() {
    return layout;
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    if (getWidth() <= 0 || getHeight() <= 0) return;
    var g = (Graphics2D) graphics.create();
    double wanted = g.getTransform().getScaleX() > 0 ? g.getTransform().getScaleX() : 1;
    if (stale(wanted)) render(wanted);
    g.drawImage(image, AffineTransform.getScaleInstance(1 / scale, 1 / scale), null);
    paintPointer(g);
    g.dispose();
  }

  private boolean stale(double wanted) {
    return image == null
        || scale != wanted
        || theme != StudioTheme.current()
        || image.getWidth() != (int) Math.ceil(getWidth() * wanted)
        || image.getHeight() != (int) Math.ceil(getHeight() * wanted);
  }

  private void render(double wanted) {
    scale = wanted;
    theme = StudioTheme.current();
    image =
        new BufferedImage(
            (int) Math.ceil(getWidth() * scale),
            (int) Math.ceil(getHeight() * scale),
            BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      g.scale(scale, scale);
      smooth(g);
      layout = ProfilePainter.paint(g, getWidth(), getHeight(), data);
      renders++;
    } finally {
      g.dispose();
    }
  }

  private static void smooth(Graphics2D g) {
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
  }

  /// The marker under a pixel: the head drawn on top there, or else the nearest stem or label.
  private Optional<ProfileMarkers.Hit> markerAt(int x, int y) {
    for (var hit : layout.markers().reversed()) if (hit.onHead(x, y)) return Optional.of(hit);
    return layout.markers().stream()
        .filter(hit -> hit.contains(x, y))
        .min(
            Comparator.<ProfileMarkers.Hit>comparingInt(hit -> Math.abs(hit.x() - x))
                .thenComparingInt(hit -> Math.abs(hit.y() - y)));
  }

  /// The distance as a station: kilometers, then meters, one block to a meter.
  static String station(double distance) {
    double rounded = Math.round(distance * 10) / 10.0;
    long kilometers = (long) (rounded / 1000);
    return String.format(Locale.ROOT, "%d+%05.1f", kilometers, rounded - kilometers * 1000);
  }

  /// What the readout says with the pointer at a place: the marker there, or else the distance and
  /// height. Empty outside the plot.
  List<String> readout(int x, int y) {
    var plot = layout.plot();
    if (plot == null) return List.of();
    var hit = markerAt(x, y);
    if (hit.isPresent()) {
      var marker = hit.get().marker();
      var title =
          marker.state() == MarkerState.NORMAL
              ? marker.label()
              : marker.label() + " · " + stateName(marker.state());
      return List.of(
          title,
          station(marker.distance())
              + " · Y "
              + ProfilePainter.tick(marker.low())
              + " to "
              + ProfilePainter.tick(marker.high()));
    }
    if (!plot.contains(x, y)) return List.of();
    return List.of(
        station(plot.distanceAt(x))
            + " · Y "
            + String.format(Locale.ROOT, "%.1f", plot.heightAt(y)));
  }

  static String stateName(MarkerState state) {
    return switch (state) {
      case NORMAL -> "Normal";
      case MOVED -> "Moved";
      case SKIPPED -> "Skipped";
      case WARNING -> "Warning";
    };
  }

  /// The crosshair, the ring around the marker under the pointer and the readout beside it.
  private void paintPointer(Graphics2D g) {
    if (pointer == null || layout.plot() == null) return;
    var text = readout(pointer.x, pointer.y);
    if (text.isEmpty()) return;
    smooth(g);
    var plot = layout.plot();
    var hit = markerAt(pointer.x, pointer.y);
    if (hit.isPresent()) {
      int ring = StudioTheme.px("space-16");
      g.setColor(StudioTheme.color("cad-hover"));
      g.setStroke(new BasicStroke(StudioTheme.px("stroke-focus")));
      g.drawOval(hit.get().x() - ring / 2, hit.get().y() - ring / 2, ring, ring);
    } else {
      g.setColor(StudioTheme.color("text-muted"));
      g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
      g.drawLine(pointer.x, plot.top(), pointer.x, plot.bottom());
    }
    paintReadout(g, text, pointer);
  }

  private void paintReadout(Graphics2D g, List<String> text, Point pointer) {
    g.setFont(StudioTheme.mono(LABEL_SIZE));
    var metrics = g.getFontMetrics();
    int across = StudioTheme.px("space-6");
    int down = StudioTheme.px("space-4");
    int width = 2 * across + text.stream().mapToInt(metrics::stringWidth).max().orElse(0);
    int height = 2 * down + text.size() * metrics.getHeight();
    int away = StudioTheme.px("space-12");
    // Right of the pointer and above it, or on the other side where that would leave the view.
    int x = pointer.x + away + width <= getWidth() ? pointer.x + away : pointer.x - away - width;
    int y = pointer.y - away - height >= 0 ? pointer.y - away - height : pointer.y + away;
    x = Math.max(0, x);
    y = Math.clamp(y, 0, Math.max(0, getHeight() - height));
    int arc = 2 * StudioTheme.px("radius-sm");
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRoundRect(x, y, width, height, arc, arc);
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.setColor(StudioTheme.color("border-subtle"));
    g.drawRoundRect(x, y, width - 1, height - 1, arc, arc);
    g.setColor(StudioTheme.color("text-primary"));
    for (int i = 0; i < text.size(); i++)
      g.drawString(
          text.get(i), x + across, y + down + i * metrics.getHeight() + metrics.getAscent());
  }

  private void point(@Nullable Point at) {
    pointer = at;
    setCursor(
        at != null && markerAt(at.x, at.y).isPresent()
            ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            : Cursor.getDefaultCursor());
    repaint();
  }

  /// A click picks the marker under it, or else the distance under it in the plot.
  private void click(int x, int y) {
    var hit = markerAt(x, y);
    if (hit.isPresent()) {
      view.pickMarker(hit.get().source(), hit.get().marker());
    } else if (layout.plot() != null && layout.plot().contains(x, y)) {
      view.pickDistance(layout.plot().distanceAt(x));
    }
  }

  private final class Pointer extends MouseAdapter {
    @Override
    public void mouseMoved(MouseEvent event) {
      point(event.getPoint());
    }

    @Override
    public void mouseDragged(MouseEvent event) {
      point(event.getPoint());
    }

    @Override
    public void mouseExited(MouseEvent event) {
      point(null);
    }

    @Override
    public void mousePressed(MouseEvent event) {
      view.requestFocusInWindow();
      // A click that asks for the menu, such as Control with the button on macOS, picks nothing.
      pressed =
          SwingUtilities.isLeftMouseButton(event) && !event.isPopupTrigger()
              ? event.getPoint()
              : null;
    }

    @Override
    public void mouseReleased(MouseEvent event) {
      var from = pressed;
      pressed = null;
      // A press that wandered off is not a click on what it ended over.
      if (from != null && from.distance(event.getPoint()) <= StudioTheme.px("space-4"))
        click(event.getX(), event.getY());
    }
  }
}
