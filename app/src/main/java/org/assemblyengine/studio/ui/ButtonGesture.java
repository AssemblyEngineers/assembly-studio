package org.assemblyengine.studio.ui;

import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.io.Serializable;
import javax.swing.AbstractButton;
import javax.swing.KeyStroke;

/// Owns the focused Space gesture across changes to a button's model or target.
final class ButtonGesture implements Serializable {
  private enum Space {
    UP,
    HELD,
    CANCELLED
  }

  private Space space = Space.UP;

  void cancelSpace() {
    if (space == Space.HELD) space = Space.CANCELLED;
  }

  static void disarm(AbstractButton button) {
    var model = button.getModel();
    // Releasing an armed model fires the action and can change toggle selection.
    model.setArmed(false);
    model.setPressed(false);
  }

  boolean consumeSpaceBinding(
      AbstractButton button, KeyStroke stroke, int condition, boolean pressed) {
    if (condition != AbstractButton.WHEN_FOCUSED || stroke.getKeyCode() != KeyEvent.VK_SPACE)
      return false;
    var binding = button.getInputMap().get(stroke);
    if (pressed) {
      if (!"pressed".equals(binding) || !button.isEnabled()) return false;
      // The model can be disarmed while Space is still down. A repeat cannot start a new gesture.
      if (space != Space.UP) return true;
      space = Space.HELD;
      return false;
    }
    var released = space;
    space = Space.UP;
    boolean swingRelease = "released".equals(binding) && button.isEnabled();
    // Modifiers can change before key-up, leaving no matching Swing release binding.
    if (released == Space.HELD && !swingRelease) disarm(button);
    // A stale key-up must leave any subsequent mouse press alone.
    return swingRelease && released != Space.HELD;
  }

  void beforeFocusEvent(AbstractButton button, FocusEvent event) {
    if (event.getID() != FocusEvent.FOCUS_LOST) return;
    // Key-up can go elsewhere. End local tracking before the UI releases the model.
    space = Space.UP;
    disarm(button);
  }
}
