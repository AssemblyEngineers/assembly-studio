package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.event.HierarchyEvent;
import java.util.Objects;
import java.util.OptionalLong;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.Timer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// A progress rail with a count only when the work has a known total. The activity names the
/// indicator for assistive technology; the surrounding surface places the visible activity label.
public final class Progress extends StudioPanel {
  private final Indicator indicator;
  private final JLabel count = Ui.small("", "text-primary");

  private Progress(String activity, Shape shape) {
    super(new BorderLayout(StudioTheme.px("space-8"), 0));
    setOpaque(false);
    indicator = new Indicator(activity, shape);
    add(indicator, BorderLayout.CENTER);
    count.setFont(StudioTheme.font("numeric"));
    count.setVisible(false);
    add(count, BorderLayout.LINE_END);
  }

  public static Progress bar(String activity) {
    return new Progress(activity, Shape.BAR);
  }

  public static Progress strip(String activity) {
    return new Progress(activity, Shape.STRIP);
  }

  public static JComponent spinner(String activity) {
    return new Indicator(activity, Shape.SPINNER);
  }

  /// The unit is how the caller names the total, for example `tiles`. An unknown or empty total
  /// stays indeterminate, even when some work has already finished.
  public void setCount(long completed, OptionalLong total, String unit) {
    setCount(completed, total, unit, true);
  }

  /// Lets an enclosing stage row show the count above a full-width rail.
  public void setCount(long completed, OptionalLong total, String unit, boolean showCount) {
    long size = total.orElse(0);
    boolean known = size > 0;
    String text = null;
    if (known) {
      if (unit == null || unit.isBlank() || completed < 0 || completed > size) {
        throw new IllegalArgumentException("Progress needs a unit and a count within its total.");
      }
      text = completed + " of " + size + " " + unit;
    }
    count.setText(text);
    count.setVisible(known && showCount);
    indicator.getAccessibleContext().setAccessibleDescription(text);
    indicator.setFraction(known ? (double) completed / size : -1);
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  private enum Shape {
    BAR("progress-height"),
    STRIP("progress-compact-height"),
    SPINNER("icon-sm");

    private final String size;

    Shape(String size) {
      this.size = size;
    }
  }

  private static final class Indicator extends JComponent implements Accessible {
    private static final int FRAMES = 30;
    private final Shape shape;
    private final @Nullable BasicStroke spinnerStroke;
    private double fraction = -1;
    private int frame;
    private @Nullable Timer timer;

    Indicator(String activity, Shape shape) {
      this.shape = shape;
      spinnerStroke =
          shape == Shape.SPINNER
              ? new BasicStroke(
                  UIScale.scale(StudioTheme.px("stroke-focus")),
                  BasicStroke.CAP_ROUND,
                  BasicStroke.JOIN_ROUND)
              : null;
      getAccessibleContext().setAccessibleName(activity);
      addHierarchyListener(event -> {
        if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
          refreshAnimation();
        }
      });
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null) {
        accessibleContext =
            new AccessibleJComponent() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return AccessibleRole.PROGRESS_BAR;
              }
            };
      }
      return accessibleContext;
    }

    void setFraction(double fraction) {
      this.fraction = fraction;
      refreshAnimation();
      repaint();
    }

    private void refreshAnimation() {
      if (fraction < 0 && isShowing() && !GraphicsEnvironment.isHeadless()) {
        if (timer == null) {
          timer =
              new Timer(
                  Tokens.get().millis("motion-loop") / FRAMES,
                  event -> {
                    frame = (frame + 1) % FRAMES;
                    repaint();
                  });
        }
        timer.start();
      } else if (timer != null) {
        timer.stop();
        frame = 0;
      }
    }

    @Override
    public Dimension getPreferredSize() {
      int size = UIScale.scale(StudioTheme.px(shape.size));
      return new Dimension(shape == Shape.SPINNER ? size : 0, size);
    }

    @Override
    public Dimension getMinimumSize() {
      return getPreferredSize();
    }

    @Override
    public Dimension getMaximumSize() {
      var size = getPreferredSize();
      if (shape != Shape.SPINNER) {
        size.width = Integer.MAX_VALUE;
      }
      return size;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (shape == Shape.SPINNER) {
          paintSpinner(g);
        } else {
          paintRail(g);
        }
      } finally {
        g.dispose();
      }
    }

    private void paintRail(Graphics2D g) {
      int width = getWidth();
      int height = Math.min(getHeight(), UIScale.scale(StudioTheme.px(shape.size)));
      int y = (getHeight() - height) / 2;
      int arc = Math.min(height, UIScale.scale(StudioTheme.px("radius-sm")) * 2);
      // The light border token in High contrast is too close to the blue fill to show the measure.
      boolean highContrast = StudioTheme.current() == Theme.HIGH_CONTRAST;
      g.setColor(StudioTheme.color(highContrast ? "surface-pressed" : "border-subtle"));
      g.fillRoundRect(0, y, width, height, arc, arc);
      g.setColor(StudioTheme.color("accent"));
      if (fraction >= 0) {
        g.fillRoundRect(0, y, (int) Math.round(width * fraction), height, arc, arc);
      } else {
        int segment = Math.min(width, Math.max(height, (int) Math.round(width * 0.30)));
        double position =
            timer != null && timer.isRunning() ? 1 - Math.abs(1 - 2.0 * frame / FRAMES) : 0.38;
        int x = (int) Math.round((width - segment) * position);
        g.fillRoundRect(x, y, segment, height, arc, arc);
      }
    }

    private void paintSpinner(Graphics2D g) {
      int size =
          Math.min(Math.min(getWidth(), getHeight()), UIScale.scale(StudioTheme.px(shape.size)));
      // Only a spinner paints one, and the constructor gives each spinner its stroke.
      var line = Objects.requireNonNull(spinnerStroke);
      int stroke = (int) line.getLineWidth();
      if (size <= stroke) return;
      g.setStroke(line);
      g.setColor(StudioTheme.color("accent"));
      int x = (getWidth() - size + stroke) / 2;
      int y = (getHeight() - size + stroke) / 2;
      g.drawArc(x, y, size - stroke, size - stroke, 35 - 360 * frame / FRAMES, 290);
    }
  }
}
