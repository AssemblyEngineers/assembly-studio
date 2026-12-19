package org.assemblyengine.studio.workspace.agent;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The one raised panel at the foot of the pane, which holds everything the builder answers or
/// writes with: a waiting request, then what Studio sends, then the message field and its footer.
///
/// The panel is drawn here rather than by its children: a rounded `surface-raised` shape with the
/// edge of a control, a shadow, and a focus ring while the message field has the keys. Its children
/// are clipped to the shape, so a request's band reaches the edge of the dock and still follows its
/// corners. In High contrast the shadow token is an outline, and the outline takes the place of the
/// edge.
final class AgentDock extends StudioPanel {
  private final JComponent field;

  /// @param request the place a waiting request shows in, which takes no room while none waits
  /// @param composer what the builder writes with, padded by the dock's own inset
  /// @param field the message field, whose focus is drawn as the dock's ring
  AgentDock(JComponent request, JComponent composer, JComponent field) {
    super(new BorderLayout());
    this.field = field;
    setOpaque(false);
    setName("agentDock");
    // Room for the shadow around the shape, which is also the dock's inset from the pane's edges.
    int margin = StudioTheme.px("space-8");
    setBorder(Ui.pad(margin, margin, margin, margin));
    int inset = StudioTheme.px("space-8");
    composer.setBorder(Ui.pad(inset, inset, inset, inset));
    add(Ui.stack(0, request, composer), BorderLayout.CENTER);
    getAccessibleContext().setAccessibleName("Message to the agent");
    field.addFocusListener(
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
  }

  private RoundRectangle2D.Float shape() {
    var inset = getInsets();
    float arc = UIScale.scale(StudioTheme.px("radius-lg")) * 2f;
    return new RoundRectangle2D.Float(
        inset.left,
        inset.top,
        getWidth() - inset.left - inset.right,
        getHeight() - inset.top - inset.bottom,
        arc,
        arc);
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      var shape = shape();
      var elevation = Tokens.get().shadow("shadow-popup", StudioTheme.current());
      if (elevation.blur() > 0) paintShadow(g, shape, elevation);
      g.setColor(StudioTheme.color("surface-raised"));
      g.fill(shape);
    } finally {
      g.dispose();
    }
  }

  /// A soft shadow made of a few translucent outlines, as wide as the inset leaves room for. The
  /// token's own blur is wider than the dock's inset from the pane, so only what fits is drawn.
  private void paintShadow(Graphics2D g, RoundRectangle2D.Float shape, Tokens.Shadow shadow) {
    int reach = Math.min(getInsets().top, UIScale.scale(shadow.blur()));
    int offset = Math.min(UIScale.scale(shadow.y()), reach / 2);
    Color base = shadow.color();
    for (int step = reach; step >= 1; step--) {
      float falloff = 1f - (float) step / (reach + 1);
      int alpha = Math.round(base.getAlpha() * falloff * falloff / 3f);
      g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha));
      g.fill(
          new RoundRectangle2D.Float(
              shape.x - step,
              shape.y - step + offset,
              shape.width + 2 * step,
              shape.height + 2 * step,
              shape.arcwidth + 2 * step,
              shape.archeight + 2 * step));
    }
  }

  @Override
  protected void paintChildren(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      var shape = shape();
      var clipped = (Graphics2D) g.create();
      try {
        clipped.clip(shape);
        super.paintChildren(clipped);
      } finally {
        clipped.dispose();
      }
      paintEdge(g, shape);
    } finally {
      g.dispose();
    }
  }

  /// The edge is drawn over the children, which fill to it. The focus ring replaces the edge while
  /// the message field has the keys, and the High contrast outline is the shadow token's own.
  private void paintEdge(Graphics2D g, RoundRectangle2D.Float shape) {
    var elevation = Tokens.get().shadow("shadow-popup", StudioTheme.current());
    boolean focused = field.isFocusOwner();
    float width =
        UIScale.scale(
            focused
                ? StudioTheme.px("stroke-focus")
                : elevation.blur() == 0 ? elevation.spread() : StudioTheme.px("stroke-hairline"));
    g.setStroke(new BasicStroke(Math.max(1f, width)));
    g.setColor(
        focused
            ? StudioTheme.color("focus-ring")
            : elevation.blur() == 0 ? elevation.color() : StudioTheme.color("border-control"));
    float half = width / 2f;
    g.draw(
        new RoundRectangle2D.Float(
            shape.x + half,
            shape.y + half,
            shape.width - width,
            shape.height - width,
            shape.arcwidth - width,
            shape.archeight - width));
  }
}
