package org.assemblyengine.studio.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.FocusEvent;
import javax.swing.JButton;
import org.junit.jupiter.api.Test;

class FocusTipsTest {
  /// Journey 13: when the Create plan and Render forms closed, focus went back to the control that
  /// had it, and its tip showed in a window with no title that flashed up in window lists. A tip
  /// follows focus only when the builder moved it with the keyboard.
  @Test
  void aTipFollowsFocusOnlyWhenTheKeyboardMovedIt() {
    var button = new JButton("Create plan…");
    for (var cause :
        new FocusEvent.Cause[] {
          FocusEvent.Cause.TRAVERSAL_FORWARD,
          FocusEvent.Cause.TRAVERSAL_BACKWARD,
          FocusEvent.Cause.TRAVERSAL
        }) {
      assertTrue(FocusTips.byKeyboard(gained(button, cause), false), cause.toString());
    }
    assertTrue(
        FocusTips.byKeyboard(gained(button, FocusEvent.Cause.UNKNOWN), true),
        "a shortcut that moved focus");
    assertFalse(
        FocusTips.byKeyboard(gained(button, FocusEvent.Cause.UNKNOWN), false),
        "focus given back after a form closed");
    assertFalse(
        FocusTips.byKeyboard(gained(button, FocusEvent.Cause.ACTIVATION), true),
        "a window that was activated");
    assertFalse(
        FocusTips.byKeyboard(gained(button, FocusEvent.Cause.MOUSE_EVENT), true), "a click");
    assertFalse(
        FocusTips.byKeyboard(
            new FocusEvent(
                button, FocusEvent.FOCUS_LOST, false, null, FocusEvent.Cause.TRAVERSAL_FORWARD),
            true),
        "focus that left");
  }

  /// A key pressed before a click, or before a window was activated, does not make the focus change
  /// after it the keyboard's: the tip waits for a key pressed since. Told through the handler the
  /// installed listener calls, with the events it is given.
  @Test
  void aClickOrAWindowActivatedEndsWhatAKeyPressedBeforeItSays() throws Exception {
    javax.swing.SwingUtilities.invokeAndWait(() -> {
      var tips = new FocusTips();
      var button = new JButton("Create plan…");
      button.setToolTipText("Creates a plan from the design.");
      tips.event(key(button));
      tips.event(gained(button, FocusEvent.Cause.UNKNOWN));
      assertEquals(button, tips.scheduled(), "a shortcut that moved focus");

      tips.event(key(button));
      tips.event(
          new java.awt.event.MouseEvent(
              button,
              java.awt.event.MouseEvent.MOUSE_PRESSED,
              0,
              0,
              1,
              1,
              1,
              false,
              java.awt.event.MouseEvent.BUTTON1));
      tips.event(gained(button, FocusEvent.Cause.UNKNOWN));
      assertNull(tips.scheduled(), "focus moved after a click");

      tips.event(key(button));
      // A window event needs a window, which a test with no display can't make; the handler
      // reads the event's id.
      tips.event(new java.awt.AWTEvent(button, java.awt.event.WindowEvent.WINDOW_GAINED_FOCUS) {});
      tips.event(gained(button, FocusEvent.Cause.UNKNOWN));
      assertNull(tips.scheduled(), "focus given back as a window was activated");
    });
  }

  private static java.awt.event.KeyEvent key(JButton button) {
    return new java.awt.event.KeyEvent(
        button, java.awt.event.KeyEvent.KEY_PRESSED, 0, 0, java.awt.event.KeyEvent.VK_A, 'a');
  }

  private static FocusEvent gained(JButton button, FocusEvent.Cause cause) {
    return new FocusEvent(button, FocusEvent.FOCUS_GAINED, false, null, cause);
  }
}
