package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.math.BigInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// Dimensions count occupied blocks: the two endpoint cells are both part of an engine box.
final class DrawingMeasurements {
  private DrawingMeasurements() {}

  static String blocks(long a, long b) {
    long difference = Math.max(a, b) - Math.min(a, b);
    if (difference >= 0 && difference < Long.MAX_VALUE) return Long.toString(difference + 1);
    return BigInteger.valueOf(a)
        .subtract(BigInteger.valueOf(b))
        .abs()
        .add(BigInteger.ONE)
        .toString();
  }

  static Rectangle size(
      Graphics2D g, Point a, Point b, double[] from, double[] to, boolean footprint) {
    String text =
        footprint
            ? blocks(a.x(), b.x()) + " × " + blocks(a.z(), b.z())
            : blocks(a.x(), b.x()) + " × " + blocks(a.y(), b.y()) + " × " + blocks(a.z(), b.z());
    g.setFont(StudioTheme.font("numeric"));
    var fm = g.getFontMetrics();
    int pad = StudioTheme.px("space-4");
    int width = fm.stringWidth(text) + 2 * pad;
    int height = fm.getHeight() + pad;
    var label =
        new Rectangle(
            (int) ((from[0] + to[0] - width) / 2),
            (int) ((from[1] + to[1] - height) / 2),
            width,
            height);
    var clip = g.getClipBounds();
    // A docked footprint may be smaller than its dimensions. Hang the label from the edge
    // rather than painting over both of the corners a builder is trying to see.
    if (Math.abs(to[0] - from[0]) < width + 2 * pad
        || Math.abs(to[1] - from[1]) < height + 2 * pad) {
      int above = (int) Math.min(from[1], to[1]) - height - pad;
      label.y = clip == null || above >= clip.y ? above : (int) Math.max(from[1], to[1]) + pad;
    }
    fit(label, clip);
    background(g, label);
    g.setColor(StudioTheme.color("cad-snap"));
    g.drawString(text, label.x + pad, label.y + pad / 2 + fm.getAscent());
    return label;
  }

  static final class HeightInset extends StudioPanel {
    private final ToolSession session;
    private final Runnable focusCanvas;
    private @Nullable Point ground;
    private @Nullable Drag drag;
    private static final String NO_GROUND = "Ground not loaded";
    private static final String HEIGHT_KEYS =
        "Drag either edge. Up and Down move the top; hold Shift for the bottom. Tab opens the height field.";

    private record Scale(long low, double foot, double pixelsPerBlock) {
      int y(long level) {
        return (int) Math.round(foot - difference(level, low) * pixelsPerBlock);
      }
    }

    private record Drag(boolean bottom, int y, long level, Scale scale) {}

    HeightInset(ToolSession session, Runnable focusCanvas) {
      this.session = session;
      this.focusCanvas = focusCanvas;
      StudioTheme.bg(this, "surface-raised");
      getAccessibleContext().setAccessibleName("Box height");
      setVisible(false);
      var mouse =
          new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
              if (!SwingUtilities.isLeftMouseButton(event)
                  || drag != null
                  || !session.adjustableHeight()) return;
              var scale = scale();
              var edge = edge(event, scale);
              if (edge == null) return;
              focusCanvas.run();
              drag = new Drag(edge, event.getY(), level(edge), scale);
              cursor(true);
            }

            @Override
            public void mouseDragged(MouseEvent event) {
              var current = drag;
              if (current == null) return;
              long blocks =
                  Math.round(
                      (current.y() - (double) event.getY()) / current.scale().pixelsPerBlock());
              long value;
              try {
                value = Math.addExact(current.level(), blocks);
              } catch (ArithmeticException outsideRange) {
                value = blocks < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
              }
              session.adjustBoxEdge(current.bottom(), value);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
              if (!SwingUtilities.isLeftMouseButton(event)) return;
              endDrag();
              mouseMoved(event);
            }

            @Override
            public void mouseMoved(MouseEvent event) {
              cursor(drag != null || session.adjustableHeight() && edge(event, scale()) != null);
            }

            @Override
            public void mouseExited(MouseEvent event) {
              if (drag == null) cursor(false);
            }
          };
      addMouseListener(mouse);
      addMouseMotionListener(mouse);
    }

    void update(@Nullable Point surface) {
      ground = surface;
      var description =
          "Box top Y "
              + level(false)
              + ". Box bottom Y "
              + level(true)
              + ". "
              + (surface == null ? NO_GROUND : "Ground Y " + surface.y())
              + ". "
              + HEIGHT_KEYS;
      setToolTipText(description);
      getAccessibleContext().setAccessibleDescription(description);
      if (!session.adjustableHeight()) endDrag();
      repaint();
    }

    boolean dragging() {
      return drag != null;
    }

    void endDrag() {
      if (drag == null) return;
      drag = null;
      cursor(false);
      repaint();
    }

    private void cursor(boolean resize) {
      setCursor(
          Cursor.getPredefinedCursor(resize ? Cursor.N_RESIZE_CURSOR : Cursor.DEFAULT_CURSOR));
    }

    @Override
    public Dimension getPreferredSize() {
      return new Dimension(3 * StudioTheme.px("space-32"), StudioTheme.px("toolbar-height"));
    }

    private long level(boolean bottom) {
      var points = session.drawing();
      long a = points.getFirst().y(), b = points.getLast().y();
      return bottom ? Math.min(a, b) : Math.max(a, b);
    }

    private Scale scale() {
      int pad = StudioTheme.px("space-4");
      int labelHeight = getFontMetrics(StudioTheme.font("ui-caption")).getHeight();
      double center = getHeight() * 0.5;
      double chartHeight = Math.max(1.0, getHeight() - 2.0 * pad - labelHeight);
      long low = ground == null ? level(true) : Math.min(level(true), ground.y());
      long high = ground == null ? level(false) : Math.max(level(false), ground.y());
      double span = difference(high, low);
      double scale = Math.min(StudioTheme.px("space-4"), chartHeight / Math.max(1.0, span + 2));
      return new Scale(low, center + span * scale * 0.5, scale);
    }

    private static double difference(long high, long low) {
      long distance = high - low;
      return (high >= low) == (distance >= 0) ? distance : (double) high - low;
    }

    private int edgeY(Scale scale, boolean bottom) {
      int pad = StudioTheme.px("space-2");
      int y = scale.y(level(bottom));
      return bottom ? y + pad : y - pad;
    }

    private @Nullable Boolean edge(MouseEvent at, Scale scale) {
      int pad = StudioTheme.px("space-4");
      if (at.getX() < pad || at.getX() > chartRight() + pad) return null;
      int top = Math.abs(at.getY() - edgeY(scale, false));
      int bottom = Math.abs(at.getY() - edgeY(scale, true));
      return Math.min(top, bottom) > pad ? null : bottom < top;
    }

    private int chartRight() {
      return Math.min(StudioTheme.px("space-24"), getWidth() / 3);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (!session.heightStep()) return;
      var g = (Graphics2D) graphics.create();
      try {
        g.setFont(StudioTheme.font("ui-caption"));
        int pad = StudioTheme.px("space-4"), handle = StudioTheme.px("space-4");
        var font = g.getFontMetrics();
        var scale = drag == null ? scale() : drag.scale();
        if (edgeY(scale, false) < pad || edgeY(scale, true) > getHeight() - pad) scale = scale();
        int x = 2 * pad, right = chartRight();
        if (right <= x) return;
        if (ground != null) {
          g.setColor(StudioTheme.color("cad-dimension"));
          g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
          int y = scale.y(ground.y());
          g.drawLine(pad, y, right + pad, y);
        }
        int top = edgeY(scale, false), bottom = edgeY(scale, true);
        g.setColor(StudioTheme.color("cad-snap"));
        g.setStroke(new BasicStroke(StudioTheme.px("stroke-selection")));
        g.drawRect(x, top, right - x, bottom - top);
        int gripX = (x + right - handle) / 2;
        g.fillRect(gripX, top - handle / 2, handle, handle);
        g.fillRect(gripX, bottom - handle / 2, handle, handle);
        int lastBaseline = Math.max(2 * font.getHeight(), getHeight()) - font.getDescent();
        int topLabel =
            Math.clamp(
                top + font.getAscent() / 2, font.getAscent(), lastBaseline - font.getHeight());
        int bottomLabel =
            Math.clamp(bottom + font.getAscent() / 2, topLabel + font.getHeight(), lastBaseline);
        g.setColor(StudioTheme.color("text-primary"));
        g.drawString("Top " + level(false), right + 2 * pad, topLabel);
        g.drawString("Bottom " + level(true), right + 2 * pad, bottomLabel);
      } finally {
        g.dispose();
      }
    }
  }

  static void elevation(
      Graphics2D g,
      Rectangle label,
      int px,
      int py,
      Point a,
      Point b,
      @Nullable Point ground,
      @Nullable Point firstPick) {
    int pad = StudioTheme.px("space-4"), gap = StudioTheme.px("space-8");
    long bottom = Math.min(a.y(), b.y()), top = Math.max(a.y(), b.y());
    var baseline = ground == null ? firstPick : ground;
    long reference = baseline == null ? bottom : baseline.y();
    String heightText = "Height " + blocks(bottom, top) + (bottom == top ? " block" : " blocks");
    String levels = "Box bottom Y " + bottom + " · Box top Y " + top;
    String datum =
        baseline == null
            ? "Ground not loaded"
            : (ground == null ? "Picked Y " : "Ground Y ") + reference;
    var fm = g.getFontMetrics();
    int textWidth =
        Math.max(
            fm.stringWidth(datum), Math.max(fm.stringWidth(heightText), fm.stringWidth(levels)));
    int width = 4 * gap + textWidth, height = 2 * pad + 3 * fm.getHeight();
    var inset =
        new Rectangle(
            Math.max(px + gap, label.x + label.width + gap), py - height / 2, width, height);
    var clip = g.getClipBounds();
    if (clip != null && inset.x + width > clip.x + clip.width)
      inset.x = Math.min(px, label.x) - gap - width;
    fit(inset, clip);
    if (inset.intersects(label) && clip != null) {
      inset.y =
          label.y + label.height + gap + height <= clip.y + clip.height
              ? label.y + label.height + gap
              : label.y - height - gap;
      fit(inset, clip);
    }
    background(g, inset);
    int x = inset.x + 3 * gap, y = inset.y + pad + fm.getAscent();
    g.setColor(StudioTheme.color("text-primary"));
    g.drawString(heightText, x, y);
    g.setColor(StudioTheme.color("text-secondary"));
    g.drawString(levels, x, y + fm.getHeight());
    g.drawString(datum, x, y + 2 * fm.getHeight());

    long low = Math.min(bottom, reference), high = Math.max(top, reference);
    int span = height - 2 * gap, scaleX = inset.x + gap + pad, foot = inset.y + height - gap;
    int topY = foot - tick(top, low, high, span), bottomY = foot - tick(bottom, low, high, span);
    int referenceY = foot - tick(reference, low, high, span);
    g.setColor(StudioTheme.color("cad-snap"));
    g.drawLine(scaleX, topY, scaleX, bottomY);
    g.drawLine(scaleX - pad, topY, scaleX + pad, topY);
    g.drawLine(scaleX - pad, bottomY, scaleX + pad, bottomY);
    if (baseline != null) {
      g.setColor(StudioTheme.color("cad-dimension"));
      g.drawLine(scaleX - gap, referenceY, scaleX + gap, referenceY);
    }
  }

  private static int tick(long y, long low, long high, int span) {
    if (low == high) return 0;
    // Subtract as longs while possible, so a one-block span near Long.MAX_VALUE stays visible.
    long h = high - low;
    double fraction = h > 0 ? (double) (y - low) / h : ((double) y - low) / ((double) high - low);
    return (int) Math.round(fraction * span);
  }

  private static void fit(Rectangle r, @Nullable Rectangle clip) {
    if (clip == null) return;
    r.x = Math.max(clip.x, Math.min(clip.x + clip.width - r.width, r.x));
    r.y = Math.max(clip.y, Math.min(clip.y + clip.height - r.height, r.y));
  }

  private static void background(Graphics2D g, Rectangle rect) {
    g.setColor(StudioTheme.color("surface-raised"));
    g.fillRect(rect.x, rect.y, rect.width, rect.height);
  }
}
