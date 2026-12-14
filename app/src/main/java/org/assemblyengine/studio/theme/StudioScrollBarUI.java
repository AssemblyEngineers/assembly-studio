package org.assemblyengine.studio.theme;

import com.formdev.flatlaf.ui.FlatScrollBarUI;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingConstants;
import javax.swing.plaf.ComponentUI;

/// The scroll bar look with a name on each arrow button.
///
/// The arrows take no room while the look hides them, but they stay in the accessibility tree as
/// buttons, and a button with no name is an unnamed control to a screen reader. Every scroll pane
/// of the interface makes its bars through the look and feel, so the name is given here once.
public final class StudioScrollBarUI extends FlatScrollBarUI {
  /// The key the look and feel registers its scroll bar look under.
  public static final String UI_KEY = "ScrollBarUI";

  @SuppressWarnings("unused")
  public static ComponentUI createUI(JComponent component) {
    return new StudioScrollBarUI();
  }

  @Override
  protected JButton createDecreaseButton(int orientation) {
    return named(super.createDecreaseButton(orientation), orientation);
  }

  @Override
  protected JButton createIncreaseButton(int orientation) {
    return named(super.createIncreaseButton(orientation), orientation);
  }

  private static JButton named(JButton button, int orientation) {
    button
        .getAccessibleContext()
        .setAccessibleName(
            switch (orientation) {
              case SwingConstants.NORTH -> "Scroll up";
              case SwingConstants.SOUTH -> "Scroll down";
              case SwingConstants.WEST -> "Scroll left";
              default -> "Scroll right";
            });
    return button;
  }
}
