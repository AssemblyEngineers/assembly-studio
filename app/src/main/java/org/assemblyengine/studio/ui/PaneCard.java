package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BasicStroke;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// A pane of the workspace drawn as a rounded card on the window's base surface.
///
/// The card's children stay square and opaque. The card paints the base surface over its own
/// corners after them, which keeps the curve smooth where a clip would leave it jagged. It is the
/// painting origin of everything inside it, so a child that repaints alone cannot draw its square
/// corner back.
public final class PaneCard extends StudioPanel {
  public PaneCard(@Nullable LayoutManager layout) {
    super(layout);
  }

  @Override
  protected boolean isPaintingOrigin() {
    return true;
  }

  @Override
  public void paint(Graphics graphics) {
    super.paint(graphics);
    paintCorners(this, graphics);
  }

  /// Rounds a component that has just painted itself and its children square.
  static void paintCorners(JComponent pane, Graphics graphics) {
    float arc = UIScale.scale((float) StudioTheme.px("radius-pane")) * 2f;
    var g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    var card = new RoundRectangle2D.Float(0, 0, pane.getWidth(), pane.getHeight(), arc, arc);
    var corners = new Area(new Rectangle2D.Float(0, 0, pane.getWidth(), pane.getHeight()));
    corners.subtract(new Area(card));
    g.setColor(StudioTheme.color("surface-base"));
    g.fill(corners);
    var outline = StudioTheme.color("pane-outline");
    if (outline.getAlpha() > 0) {
      // Themes whose cards share the base color, such as high contrast, mark the edge instead.
      float stroke = UIScale.scale((float) StudioTheme.px("stroke-hairline"));
      g.setColor(outline);
      g.setStroke(new BasicStroke(stroke));
      g.draw(
          new RoundRectangle2D.Float(
              stroke / 2,
              stroke / 2,
              pane.getWidth() - stroke,
              pane.getHeight() - stroke,
              arc - stroke,
              arc - stroke));
    }
    g.dispose();
  }
}
