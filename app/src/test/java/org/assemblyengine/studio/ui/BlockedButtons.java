package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionListener;
import java.awt.event.KeyEvent;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/// Checks for a button blocked by [Buttons#block], as a person meets it.
public final class BlockedButtons {
  private BlockedButtons() {}

  /// Asserts that `button` is blocked, that a keyboard user still reaches it, and that a click,
  /// Space, Enter or any of `shortcuts` pressed on it runs nothing.
  ///
  /// A shortcut is pressed with the button as its source, so it reaches the bindings of every
  /// ancestor, as it does when the button has focus.
  public static void assertInert(AbstractButton button, KeyStroke... shortcuts) {
    if (!SwingUtilities.isEventDispatchThread()) {
      try {
        SwingUtilities.invokeAndWait(() -> assertInert(button, shortcuts));
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      } catch (InvocationTargetException failed) {
        if (failed.getCause() instanceof Error error) throw error;
        throw new AssertionError(failed.getCause());
      }
      return;
    }
    String name = button.getName() != null ? button.getName() : button.getText();
    assertTrue(Buttons.isBlocked(button), name + " is blocked");
    assertTrue(button.isEnabled() && button.isFocusable(), name + " stays reachable");
    var fired = new AtomicInteger();
    ActionListener count = event -> fired.incrementAndGet();
    button.addActionListener(count);
    try {
      button.doClick(0);
      key(button, KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE, 0, ' ');
      key(button, KeyEvent.KEY_RELEASED, KeyEvent.VK_SPACE, 0, ' ');
      key(button, KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER, 0, '\n');
      key(button, KeyEvent.KEY_RELEASED, KeyEvent.VK_ENTER, 0, '\n');
      for (var shortcut : shortcuts) {
        key(
            button,
            KeyEvent.KEY_PRESSED,
            shortcut.getKeyCode(),
            shortcut.getModifiers(),
            KeyEvent.CHAR_UNDEFINED);
      }
    } finally {
      button.removeActionListener(count);
    }
    assertEquals(0, fired.get(), name + " does nothing");
  }

  private static void key(AbstractButton button, int id, int code, int modifiers, char typed) {
    SwingUtilities.processKeyBindings(new KeyEvent(button, id, 0, modifiers, code, typed));
  }
}
