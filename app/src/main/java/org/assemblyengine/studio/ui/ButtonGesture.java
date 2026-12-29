package org.assemblyengine.studio.ui;

import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.io.Serializable;
import java.lang.ref.WeakReference;
import javax.swing.AbstractButton;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import org.jspecify.annotations.Nullable;

/// Owns the button's Space activation while it has focus.
final class ButtonGesture implements Serializable {
  private enum Space {
    HELD,
    CANCELLED
  }

  private transient @Nullable Space space;
  private transient @Nullable WeakReference<JRootPane> spaceRoot;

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
      var root = HeldSpace.rootOf(button);
      if (space != null || HeldSpace.awaitingRelease(root)) return true;
      space = Space.HELD;
      if (root != null) spaceRoot = new WeakReference<>(root);
      return false;
    }
    var released = space;
    clearSpace();
    boolean swingRelease = "released".equals(binding) && button.isEnabled();
    // Modifiers can change before key-up, leaving no matching Swing release binding.
    if (released == Space.HELD && !swingRelease) disarm(button);
    // A stale key-up must leave any subsequent mouse press alone.
    return swingRelease && released != Space.HELD;
  }

  void beforeFocusEvent(AbstractButton button, FocusEvent event) {
    if (event.getID() != FocusEvent.FOCUS_LOST) return;
    // The button can be detached before focus loss arrives. Use the root of the original press.
    if (spaceRoot != null) HeldSpace.followFocus(spaceRoot.get(), event.getOppositeComponent());
    clearSpace();
    disarm(button);
  }

  private void clearSpace() {
    space = null;
    spaceRoot = null;
  }
}
