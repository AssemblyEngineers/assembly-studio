package org.assemblyengine.studio.view3d;

import java.awt.AWTEvent;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.beans.PropertyChangeListener;
import org.jspecify.annotations.Nullable;

/// Follows the key that ran a command until it is let go, so one key can be tapped to change
/// something or held to change it for as long as it is down.
///
/// A key held down repeats, and each repeat runs its command again. [#isDown] tells those repeats
/// from a new press. A window that loses focus never hears the key let go, so that ends the hold.
final class HeldKey implements KeyEventDispatcher {
  /// How long a key is down before letting go of it undoes the change, in milliseconds.
  static final int TAP_MILLIS = 300;

  private final PropertyChangeListener focusLeft = event -> end(System.currentTimeMillis());
  private int code = KeyEvent.VK_UNDEFINED;
  private long since;
  private @Nullable Runnable letGo;

  /// Whether `event` is the key being followed, repeating.
  boolean isDown(AWTEvent event) {
    return letGo != null && event instanceof KeyEvent key && key.getKeyCode() == code;
  }

  /// Follows the key of `event`, and runs `letGo` when it is released after more than a tap. Any
  /// other event, such as a click or a menu's, has nothing to hold.
  void follow(AWTEvent event, Runnable letGo) {
    stop();
    if (!(event instanceof KeyEvent key) || key.getID() != KeyEvent.KEY_PRESSED) return;
    code = key.getKeyCode();
    since = key.getWhen();
    this.letGo = letGo;
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    keyboard.addKeyEventDispatcher(this);
    keyboard.addPropertyChangeListener("focusedWindow", focusLeft);
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent event) {
    if (event.getID() == KeyEvent.KEY_RELEASED && event.getKeyCode() == code) end(event.getWhen());
    return false;
  }

  private void end(long now) {
    var held = letGo;
    boolean longer = now - since >= TAP_MILLIS;
    stop();
    if (held != null && longer) held.run();
  }

  void stop() {
    if (letGo == null) return;
    letGo = null;
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    keyboard.removeKeyEventDispatcher(this);
    keyboard.removePropertyChangeListener("focusedWindow", focusLeft);
  }
}
