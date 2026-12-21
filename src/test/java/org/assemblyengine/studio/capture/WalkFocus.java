package org.assemblyengine.studio.capture;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ui.FocusReturn;

/// Keyboard focus for a walkthrough, held by the run instead of the desktop.
///
/// A walkthrough window never asks the desktop for focus, so the person at the machine keeps typing
/// in their own windows. This manager records which component a click or a focus request chose and
/// delivers key events to it, through the same dispatch path a real key press takes, so key
/// bindings, the text components' own keys and availability checks that read the focus owner all
/// see an ordinary keyboard.
final class WalkFocus extends DefaultKeyboardFocusManager
    implements FocusReturn.Grants, AutoCloseable {
  private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

  WalkFocus() {
    setCurrentKeyboardFocusManager(this);
  }

  /// Gives focus to `target`, as a click on it would.
  void moveTo(Component target) {
    if (target == null || !target.isFocusable()) return;
    var window = target instanceof Window own ? own : SwingUtilities.getWindowAncestor(target);
    if (window == null) return;
    setGlobalFocusedWindow(window);
    setGlobalActiveWindow(window);
    setGlobalFocusOwner(target);
    setGlobalPermanentFocusOwner(target);
  }

  @Override
  public void grant(Component target) {
    moveTo(target);
  }

  /// The classes of the key event dispatchers installed now, for a note when a key goes missing.
  String dispatchers() {
    var names = new StringBuilder();
    var installed = getKeyEventDispatchers();
    if (installed != null)
      for (var dispatcher : installed) names.append(dispatcher.getClass().getName()).append(' ');
    return names.toString().strip();
  }

  /// Presses and releases a key on the focus owner. Call on the event dispatch thread.
  void press(KeyStroke key) {
    var owner = getFocusOwner();
    if (owner == null) throw new IllegalStateException("Nothing has keyboard focus.");
    long when = System.currentTimeMillis();
    int modifiers = key.getModifiers();
    dispatchEvent(
        new KeyEvent(
            owner,
            KeyEvent.KEY_PRESSED,
            when,
            modifiers,
            key.getKeyCode(),
            KeyEvent.CHAR_UNDEFINED));
    char typed = typedCharacter(key);
    if (typed != KeyEvent.CHAR_UNDEFINED)
      dispatchEvent(
          new KeyEvent(owner, KeyEvent.KEY_TYPED, when, modifiers, KeyEvent.VK_UNDEFINED, typed));
    dispatchEvent(
        new KeyEvent(
            owner,
            KeyEvent.KEY_RELEASED,
            when,
            modifiers,
            key.getKeyCode(),
            KeyEvent.CHAR_UNDEFINED));
  }

  /// Types text into the focus owner one character at a time. Call on the event dispatch thread.
  void type(String text) {
    var owner = getFocusOwner();
    if (owner == null) throw new IllegalStateException("Nothing has keyboard focus.");
    for (char character : text.toCharArray())
      dispatchEvent(
          new KeyEvent(
              owner,
              KeyEvent.KEY_TYPED,
              System.currentTimeMillis(),
              0,
              KeyEvent.VK_UNDEFINED,
              character));
  }

  // Keys with no command modifier that type a character in a text component.
  private static char typedCharacter(KeyStroke key) {
    int command = KeyEvent.CTRL_DOWN_MASK | KeyEvent.META_DOWN_MASK | KeyEvent.ALT_DOWN_MASK;
    if ((key.getModifiers() & command) != 0) return KeyEvent.CHAR_UNDEFINED;
    return switch (key.getKeyCode()) {
      case KeyEvent.VK_ENTER -> '\n';
      case KeyEvent.VK_ESCAPE -> (char) 27;
      case KeyEvent.VK_BACK_SPACE -> '\b';
      default -> KeyEvent.CHAR_UNDEFINED;
    };
  }

  @Override
  public void close() {
    setGlobalFocusOwner(null);
    setGlobalPermanentFocusOwner(null);
    setGlobalFocusedWindow(null);
    setCurrentKeyboardFocusManager(previous);
  }
}
