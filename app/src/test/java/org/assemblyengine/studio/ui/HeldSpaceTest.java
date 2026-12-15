package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.event.AWTEventListenerProxy;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.Arrays;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HeldSpaceTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void keyUpInAnEditorEndsTheHoldAndLeavesTheEditorsSpaceEventsAlone() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var control = new StopControl();
      var editor = new JTextField();
      control.root.getContentPane().add(editor);
      editor.addKeyListener(
          new KeyAdapter() {
            @Override
            public void keyReleased(KeyEvent event) {
              assertFalse(event.isConsumed());
              event.consume();
            }
          });

      control.transferHeldSpaceTo(editor);
      key(editor, KeyEvent.KEY_PRESSED, 0);
      key(editor, KeyEvent.KEY_TYPED, 0);
      assertEquals(" ", editor.getText());
      assertActiveHold(control.root, true);
      assertTrue(key(editor, KeyEvent.KEY_RELEASED, InputEvent.SHIFT_DOWN_MASK).isConsumed());
      assertActiveHold(control.root, false);

      focus(control.stop, editor, FocusEvent.FOCUS_GAINED);
      control.assertFreshPressWorks();
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void inputInAnotherRootEndsTheHoldWhenKeyUpWasMissed(boolean focusArrives) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var control = new StopControl();
      var editor = new JTextField();
      control.root.getContentPane().add(editor);
      control.transferHeldSpaceTo(editor);

      var otherRoot = new JRootPane();
      var other = new JTextField();
      otherRoot.getContentPane().add(other);
      if (focusArrives) focus(other, editor, FocusEvent.FOCUS_GAINED);
      else key(other, KeyEvent.KEY_PRESSED, 0);

      assertActiveHold(control.root, false);
      focus(control.stop, other, FocusEvent.FOCUS_GAINED);
      control.assertFreshPressWorks();
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void hidingOrDisposingTheRootEndsTheHoldWithoutKeyUp(boolean hide) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var control = new StopControl();
      var editor = new JTextField();
      control.root.getContentPane().add(editor);
      var host = new JPanel();
      host.add(control.root);
      host.addNotify();
      try {
        assertTrue(control.root.isShowing());
        control.transferHeldSpaceTo(editor);
        if (hide) control.root.setVisible(false);
        else host.removeNotify();
        assertActiveHold(control.root, false);
      } finally {
        if (host.isDisplayable()) host.removeNotify();
      }
    });
  }

  @Test
  void focusLossAfterRemovingThePressedButtonStillGuardsItsOriginalRoot() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var control = new StopControl();
      var next = Buttons.quiet("Details");
      control.root.getContentPane().add(next);
      key(control.stop, KeyEvent.KEY_PRESSED, 0);
      assertTrue(control.stop.getModel().isArmed());
      control.root.getContentPane().remove(control.stop);
      focus(control.stop, next, FocusEvent.FOCUS_LOST);
      focus(next, control.stop, FocusEvent.FOCUS_GAINED);
      assertActiveHold(control.root, true);

      key(next, KeyEvent.KEY_PRESSED, 0);
      assertFalse(next.getModel().isArmed());
      key(next, KeyEvent.KEY_RELEASED, 0);
      assertActiveHold(control.root, false);
    });
  }

  @Test
  void focusLossWithoutAWindowOrOppositeOwnerEndsTheGesture() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var control = new StopControl();
      key(control.stop, KeyEvent.KEY_PRESSED, 0);
      assertTrue(control.stop.getModel().isArmed());
      focus(control.stop, null, FocusEvent.FOCUS_LOST);
      assertFalse(control.stop.getModel().isArmed());
      assertActiveHold(control.root, false);
      control.assertFreshPressWorks();
    });
  }

  private static void assertActiveHold(JRootPane root, boolean active) {
    assertEquals(active, HeldSpace.awaitingRelease(root));
    assertEquals(
        active, Arrays.stream(root.getHierarchyListeners()).anyMatch(HeldSpace.class::isInstance));
    long observers =
        Arrays.stream(Toolkit.getDefaultToolkit().getAWTEventListeners())
            .map(AWTEventListenerProxy.class::cast)
            .filter(proxy -> proxy.getListener() instanceof HeldSpace)
            .count();
    assertEquals(active ? 1 : 0, observers);
  }

  private static void focus(Component target, Component opposite, int id) {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .redispatchEvent(target, new FocusEvent(target, id, false, opposite));
  }

  private static KeyEvent key(Component target, int id, int modifiers) {
    int code = id == KeyEvent.KEY_TYPED ? KeyEvent.VK_UNDEFINED : KeyEvent.VK_SPACE;
    var event = new KeyEvent(target, id, 0, modifiers, code, ' ');
    KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(target, event);
    return event;
  }

  private static final class StopControl {
    final JRootPane root = new JRootPane();
    final JButton stop = Buttons.quiet("Stop");
    int calls;

    StopControl() {
      root.setContentPane(new JPanel());
      root.getContentPane().add(stop);
      stop.addActionListener(event -> calls++);
    }

    void transferHeldSpaceTo(Component next) {
      key(stop, KeyEvent.KEY_PRESSED, 0);
      assertTrue(stop.getModel().isArmed());
      focus(stop, next, FocusEvent.FOCUS_LOST);
      focus(next, stop, FocusEvent.FOCUS_GAINED);
      assertFalse(stop.getModel().isArmed());
      assertEquals(0, calls);
      assertActiveHold(root, true);
    }

    void assertFreshPressWorks() {
      key(stop, KeyEvent.KEY_PRESSED, 0);
      assertTrue(stop.getModel().isArmed());
      key(stop, KeyEvent.KEY_RELEASED, 0);
      assertEquals(1, calls);
    }
  }
}
