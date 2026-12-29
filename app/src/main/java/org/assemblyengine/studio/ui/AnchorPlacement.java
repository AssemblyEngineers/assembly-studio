package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.MouseEvent;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Where a popup goes so that it does not cover the component it belongs to: past the anchor's far
/// edge when the screen has room there, otherwise before its near edge.
///
/// Swing puts a tooltip just under the pointer, so help for a field lands on the field, and a menu
/// that does not fit is slid back over its row. Both hide the thing the person is reading about.
/// Row menus and tooltips share this arithmetic so they flip at the same point.
public final class AnchorPlacement {
  /// Which side of its component a tooltip opens on, kept as a client property under [#TIP].
  public enum Side {
    /// Under the component, or above it when the screen has no room below.
    BELOW,
    /// After the component on its row, or before it when the screen has no room after.
    BESIDE
  }

  /// The client property that asks for a tooltip clear of its component. Only components that
  /// answer `getToolTipLocation` with [#tip] read it.
  public static final String TIP = "studio.tipSide";

  private AnchorPlacement() {}

  /// The popup's start along one axis, in the anchor's coordinates: the anchor's far edge when the
  /// popup fits between it and the end of the screen, otherwise a popup's length before the
  /// anchor's near edge when it fits there. When it fits on neither side it goes after, and Swing
  /// moves it back as far as the screen needs: a popup that the screen cuts off would hide its own
  /// text rather than the anchor.
  ///
  /// @param anchorStart the anchor's near edge in its own coordinates
  /// @param anchorLength the anchor's length on this axis
  /// @param length the popup's length on this axis
  /// @param anchorScreenStart the screen position of the anchor's near edge
  /// @param screenStart the start of the usable screen on this axis
  /// @param screenLength the usable screen's length on this axis
  public static int after(
      int anchorStart,
      int anchorLength,
      int length,
      int anchorScreenStart,
      int screenStart,
      int screenLength) {
    int after = anchorStart + anchorLength;
    if (anchorScreenStart + anchorLength + length <= screenStart + screenLength) return after;
    if (anchorScreenStart - length >= screenStart) return anchorStart - length;
    return after;
  }

  /// Marks `component` so its tooltip opens on `side` of it. The component must answer
  /// `getToolTipLocation` with [#tip].
  public static void tipOn(JComponent component, Side side) {
    component.putClientProperty(TIP, side);
  }

  /// The tooltip's top left corner in `owner`'s coordinates, or null to leave it under the pointer
  /// when `owner` did not ask for a side or has no tooltip for this event.
  public static @Nullable Point tip(JComponent owner, MouseEvent event) {
    if (!(owner.getClientProperty(TIP) instanceof Side side)) return null;
    String text = owner.getToolTipText(event);
    if (text == null || text.isEmpty()) return null;
    var tip = owner.createToolTip();
    tip.setTipText(text);
    var size = tip.getPreferredSize();
    var screen = usableScreen(owner);
    var origin = new Point();
    if (screen != null) SwingUtilities.convertPointToScreen(origin, owner);
    return tip(side, owner.getSize(), size, origin, screen, StudioTheme.px("space-4"));
  }

  /// [#tip] without a component, for tests. A null `screen` places the tip as if it fits.
  ///
  /// @param anchor the size of the component the tip belongs to
  /// @param size the tip's preferred size
  /// @param origin the screen position of the component's top left corner
  /// @param gap the space kept between the component and the tip
  static Point tip(
      Side side,
      Dimension anchor,
      Dimension size,
      Point origin,
      @Nullable Rectangle screen,
      int gap) {
    var bounds =
        screen == null ? new Rectangle(0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE) : screen;
    if (side == Side.BELOW) {
      // The gap widens the anchor, so the tip stays clear of it on whichever side it opens.
      int y =
          after(
              -gap, anchor.height + 2 * gap, size.height, origin.y - gap, bounds.y, bounds.height);
      return new Point(0, y);
    }
    int x = after(-gap, anchor.width + 2 * gap, size.width, origin.x - gap, bounds.x, bounds.width);
    return new Point(x, (anchor.height - size.height) / 2);
  }

  /// The screen of `component` less its task bar and menu bar, or null when the component is not on
  /// a screen. Swing keeps popups off those bars too, so a popup that fits here stays put.
  public static @Nullable Rectangle usableScreen(Component component) {
    if (component == null || !component.isShowing()) return null;
    GraphicsConfiguration config = component.getGraphicsConfiguration();
    if (config == null) return null;
    var screen = new Rectangle(config.getBounds());
    var insets = Toolkit.getDefaultToolkit().getScreenInsets(config);
    screen.x += insets.left;
    screen.y += insets.top;
    screen.width -= insets.left + insets.right;
    screen.height -= insets.top + insets.bottom;
    return screen;
  }
}
