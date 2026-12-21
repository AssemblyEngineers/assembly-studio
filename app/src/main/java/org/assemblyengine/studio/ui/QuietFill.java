package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.ui.FlatUIUtils;
import com.formdev.flatlaf.util.UIScale;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import javax.swing.AbstractButton;
import javax.swing.UIManager;
import javax.swing.plaf.UIResource;
import org.assemblyengine.studio.theme.StudioTheme;

/// The fill behind a quiet button, drawn by Studio so hover and press can ease in and out.
///
/// FlatLaf draws a toolbar button's fill in one step with its text, and switches it with the
/// pointer. A quiet button turns that fill off and this draws the same colors in the same rounded
/// area, with the hover and press levels of [Motion#pointer]. A caller that sets the content area
/// itself, as a link does, takes the fill back and the button draws none of its own.
final class QuietFill {
  /// A button that can carry a quiet fill.
  interface Owner {
    QuietFill quietFill();
  }

  private final AbstractButton button;
  private final Motion.Value pointer;
  private boolean owning;

  QuietFill(AbstractButton button) {
    this.button = button;
    this.pointer = Motion.pointer(button);
  }

  /// Turns FlatLaf's fill off and draws this one in its place.
  void take() {
    button.setContentAreaFilled(false);
    owning = true;
  }

  /// Leaves the fill to whatever the caller asked for.
  void release() {
    owning = false;
  }

  void paint(Graphics graphics) {
    if (!owning) return;
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      // The same area FlatLaf fills for a toolbar button: inside its spacing, at the border's arc.
      var spacing = UIManager.getInsets("Button.toolbar.spacingInsets");
      var inset = spacing == null ? new Insets(0, 0, 0, 0) : UIScale.scale(spacing);
      float arc = FlatUIUtils.getBorderArc(button);
      var face =
          new RoundRectangle2D.Float(
              inset.left,
              inset.top,
              button.getWidth() - inset.left - inset.right,
              button.getHeight() - inset.top - inset.bottom,
              arc,
              arc);
      // A background a caller set on purpose is the resting fill, as FlatLaf treats it.
      var background = button.getBackground();
      if (button.isEnabled() && background != null && !(background instanceof UIResource)) {
        g.setColor(background);
        g.fill(face);
      }
      if (button.isSelected()) {
        g.setColor(StudioTheme.color("surface-selected"));
        g.fill(face);
        if (button.isEnabled()) Motion.fill(g, pointer.get(), face, true);
      } else if (button.isEnabled()) {
        Motion.fill(g, pointer.get(), face, false);
      }
    } finally {
      g.dispose();
    }
  }
}
