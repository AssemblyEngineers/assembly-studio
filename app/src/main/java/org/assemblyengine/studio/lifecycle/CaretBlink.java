package org.assemblyengine.studio.lifecycle;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Toolkit;
import java.awt.event.WindowEvent;
import javax.swing.text.JTextComponent;

/// Stops the blink timer of every text caret in a window once that window is closed.
///
/// A visible caret runs a repeating Swing timer, which posts an event to the event thread every
/// half second until the text component loses focus. Disposing a window does not deliver that focus
/// loss reliably: the component's pending events are dropped as it leaves the window, and the timer
/// queue keeps the caret alive. The Java runtime ends itself once every window is gone and the
/// event thread has been idle for a second, so one caret left blinking after a dialog such as the
/// one that asks for coordinates keeps Studio running after its last window has closed.
public final class CaretBlink {
  private static boolean installed;

  private CaretBlink() {}

  /// Quiets the carets of each window as it closes. Safe to call more than once. Call it on the
  /// event dispatch thread.
  public static void install() {
    if (installed) return;
    installed = true;
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            event -> {
              if (event.getID() == WindowEvent.WINDOW_CLOSED
                  && event.getSource() instanceof Component window) {
                quiet(window);
              }
            },
            AWTEvent.WINDOW_EVENT_MASK);
  }

  /// Hides every caret in the tree, which stops its blink timer. A caret shows again by itself when
  /// its component next gains focus.
  public static void quiet(Component root) {
    if (root instanceof JTextComponent text && text.getCaret() != null) {
      text.getCaret().setVisible(false);
    }
    if (root instanceof Container container) {
      for (var child : container.getComponents()) quiet(child);
    }
  }
}
