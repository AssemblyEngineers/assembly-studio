package org.assemblyengine.studio.theme;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import javax.swing.KeyStroke;

/// A keystroke as Studio writes it everywhere a shortcut is shown: menus, context menus, the
/// command palette, tooltips and the Keyboard shortcuts dialog. Modifier symbols on macOS and
/// `Ctrl+` style prefixes elsewhere, then the key's name.
///
/// Menus draw their accelerators through [MenuKeysUI], which calls this, so a menu and the
/// shortcuts dialog cannot disagree about a key.
public final class KeyText {
  static final boolean MAC = System.getProperty("os.name", "").startsWith("Mac");

  private KeyText() {}

  /// The keystroke as this platform shows it.
  public static String of(KeyStroke keyStroke) {
    return of(keyStroke, MAC);
  }

  static String of(KeyStroke keyStroke, boolean mac) {
    var modifiers = keyStroke.getModifiers();
    var text = new StringBuilder();
    if (mac) {
      appendMacModifiers(text, modifiers);
    } else {
      appendModifiers(text, modifiers);
    }
    text.append(keyName(keyStroke.getKeyCode()));
    return text.toString();
  }

  /// The key's name. On macOS Java names Page Up, Page Down, Home and End with the small stacked
  /// arrow glyphs of an extended keyboard (⇞ ⇟ ↖ ↘), which read as smudges at menu size and say
  /// nothing to someone whose keyboard has no such glyphs printed on it. Those four are spelled as
  /// Windows and Linux spell them, on every platform, since [KeyEvent#getKeyText] answers for the
  /// platform Studio runs on. The arrow keys keep their glyphs, which read well.
  static String keyName(int keyCode) {
    return switch (keyCode) {
      case KeyEvent.VK_PAGE_UP -> "Page Up";
      case KeyEvent.VK_PAGE_DOWN -> "Page Down";
      case KeyEvent.VK_HOME -> "Home";
      case KeyEvent.VK_END -> "End";
      default -> KeyEvent.getKeyText(keyCode);
    };
  }

  /// Writes the modifiers in the order macOS menus do: control, option, shift, command.
  private static void appendMacModifiers(StringBuilder text, int modifiers) {
    if ((modifiers & InputEvent.CTRL_DOWN_MASK) != 0) {
      text.append('⌃');
    }
    if ((modifiers & InputEvent.ALT_DOWN_MASK) != 0) {
      text.append('⌥');
    }
    if ((modifiers & InputEvent.SHIFT_DOWN_MASK) != 0) {
      text.append('⇧');
    }
    if ((modifiers & InputEvent.META_DOWN_MASK) != 0) {
      text.append('⌘');
    }
  }

  private static void appendModifiers(StringBuilder text, int modifiers) {
    if ((modifiers & InputEvent.CTRL_DOWN_MASK) != 0) {
      text.append("Ctrl+");
    }
    if ((modifiers & InputEvent.ALT_DOWN_MASK) != 0) {
      text.append("Alt+");
    }
    if ((modifiers & InputEvent.SHIFT_DOWN_MASK) != 0) {
      text.append("Shift+");
    }
  }
}
