package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import javax.swing.border.AbstractBorder;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;

/// The rounded shadow that lifts a Studio surface off the window below it, drawn by Studio inside a
/// see-through window. A native window shadow follows the window's rectangular bounds, so it would
/// outline the transparent margin as a second frame around a rounded surface.
///
/// A shadow token whose blur is zero has no shadow: high contrast draws its outline instead, in the
/// token's color and as wide as its spread.
public final class Elevation {
  private Elevation() {}

  /// The shadow a token names in the installed theme.
  public static Tokens.Shadow of(String token) {
    return Tokens.get().shadow(token, StudioTheme.current());
  }

  /// Whether the token draws an outline rather than a shadow, as it does in high contrast.
  public static boolean outlined(Tokens.Shadow shadow) {
    return shadow.blur() == 0;
  }

  /// The room around a surface its shadow needs, scaled. The offset moves room from one side to the
  /// other, so the shadow is not cut where it falls furthest.
  public static Insets reach(Tokens.Shadow shadow) {
    if (outlined(shadow)) return new Insets(0, 0, 0, 0);
    int reach = shadow.blur() + shadow.spread();
    return new Insets(
        UIScale.scale(reach - shadow.y()),
        UIScale.scale(reach - shadow.x()),
        UIScale.scale(reach + shadow.y()),
        UIScale.scale(reach + shadow.x()));
  }

  /// Approximates a blurred shadow with rings that grow one pixel at a time. Each ring adds a
  /// little opacity, so the stack is darkest at the surface's edge and fades to nothing at the
  /// blur's reach, and every ring keeps the surface's corner radius.
  ///
  /// @param arc the surface's corner diameter, scaled
  public static void paintShadow(
      Graphics2D g, Tokens.Shadow shadow, int x, int y, int width, int height, int arc) {
    int reach = UIScale.scale(shadow.blur() + shadow.spread());
    if (outlined(shadow) || reach <= 0) return;
    var color = shadow.color();
    int ring = Math.max(1, Math.round(color.getAlpha() * 0.6f / reach));
    g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), Math.min(255, ring)));
    int left = x + UIScale.scale(shadow.x());
    int top = y + UIScale.scale(shadow.y());
    for (int grow = reach; grow > 0; grow--)
      g.fillRoundRect(
          left - grow,
          top - grow,
          width + 2 * grow,
          height + 2 * grow,
          arc + 2 * grow,
          arc + 2 * grow);
  }

  /// A border for the root pane of a see-through window: it keeps the room the shadow needs and
  /// paints the shadow there, around the content it surrounds. It reads the token as it paints, so
  /// it follows a theme switch without being installed again.
  ///
  /// @param shadowToken the shadow token, such as `shadow-dialog`
  /// @param radiusToken the corner radius token of the surface inside
  public static AbstractBorder frame(String shadowToken, String radiusToken) {
    return new AbstractBorder() {
      @Override
      public Insets getBorderInsets(Component component, Insets insets) {
        var room = reach(of(shadowToken));
        insets.set(room.top, room.left, room.bottom, room.right);
        return insets;
      }

      @Override
      public void paintBorder(
          Component component, Graphics graphics, int x, int y, int width, int height) {
        var shadow = of(shadowToken);
        var room = reach(shadow);
        int arc = UIScale.scale(StudioTheme.px(radiusToken)) * 2;
        var g = (Graphics2D) graphics.create();
        try {
          g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
          paintShadow(
              g,
              shadow,
              x + room.left,
              y + room.top,
              width - room.left - room.right,
              height - room.top - room.bottom,
              arc);
        } finally {
          g.dispose();
        }
      }
    };
  }
}
