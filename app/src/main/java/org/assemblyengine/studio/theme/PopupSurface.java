package org.assemblyengine.studio.theme;

import com.formdev.flatlaf.util.ColorFunctions;
import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsDevice;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Window;
import javax.swing.JComponent;
import javax.swing.JPopupMenu;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.border.AbstractBorder;
import javax.swing.plaf.UIResource;

/// The rounded surface of a menu, a context menu and a combo box list: `surface-raised` with
/// `radius-lg` corners, a hairline edge and `space-4` of room inside it, so a row's rounded
/// highlight sits clear of the edge.
///
/// Studio draws the surface itself rather than leaving it to the native popup border FlatLaf sets
/// up on macOS. That border has no edge of its own, and high contrast, which paints no shadow, gets
/// no native border at all. Where FlatLaf does round the window natively, its corner radius is the
/// same `radius-lg`, so the two shapes agree.
final class PopupSurface extends AbstractBorder implements UIResource {
  @Override
  public Insets getBorderInsets(Component component, Insets insets) {
    int room = UIScale.scale(StudioTheme.px("stroke-hairline") + StudioTheme.px("space-4"));
    insets.set(room, room, room, room);
    return insets;
  }

  @Override
  public void paintBorder(Component component, Graphics graphics, int x, int y, int w, int h) {
    var shadow = Tokens.get().shadow("shadow-popup", StudioTheme.current());
    // High contrast replaces the shadow with an outline as wide as its spread.
    boolean outlined = shadow.blur() == 0;
    int edge = UIScale.scale(outlined ? shadow.spread() : StudioTheme.px("stroke-hairline"));
    int arc = UIScale.scale(StudioTheme.px("radius-lg")) * 2;
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setColor(outlined ? shadow.color() : StudioTheme.color("border-subtle"));
      g.fillRoundRect(x, y, w, h, arc, arc);
      // The fill is painted here because the popup is not opaque: a rectangular fill would show
      // past the rounded corners. Children paint after the border, so they stay on top of it.
      g.setColor(component.getBackground());
      g.fillRoundRect(
          x + edge, y + edge, w - 2 * edge, h - 2 * edge, arc - 2 * edge, arc - 2 * edge);
    } finally {
      g.dispose();
    }
  }

  /// Lets the corners outside the rounded surface show what is behind the popup. The popup, the
  /// panel a light popup sits in and the window a heavy popup sits in each fill their bounds
  /// otherwise. Runs each time a popup is shown, since Swing reuses popup windows for tooltips,
  /// which are square and fill their own bounds.
  static void prepare(Component contents) {
    if (!(contents instanceof JPopupMenu popup) || !(popup.getBorder() instanceof PopupSurface)) {
      return;
    }
    popup.setOpaque(false);
    var window = SwingUtilities.getWindowAncestor(popup);
    if (window instanceof JWindow heavy
        && onlyChild(heavy.getContentPane(), popup)
        && translucent(heavy)) {
      heavy.setBackground(ColorFunctions.fade(popup.getBackground(), 0f));
      heavy.getRootPane().setOpaque(false);
      if (heavy.getContentPane() instanceof JComponent content) content.setOpaque(false);
    } else if (popup.getParent() instanceof JComponent holder && holder != popup.getRootPane()) {
      // A light popup sits in a panel of its own size inside the window's layered pane.
      if (onlyChild(holder, popup)) holder.setOpaque(false);
    }
  }

  private static boolean onlyChild(Container holder, Component popup) {
    return holder.getComponentCount() == 1 && holder.getComponent(0) == popup;
  }

  private static boolean translucent(Window window) {
    var screen = window.getGraphicsConfiguration();
    return screen != null
        && screen
            .getDevice()
            .isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT);
  }
}
