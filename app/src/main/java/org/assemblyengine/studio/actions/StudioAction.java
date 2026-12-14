package org.assemblyengine.studio.actions;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.Objects;
import javax.swing.KeyStroke;

/// A command Studio offers, by its action id.
///
/// Menus, the command palette and the keymap all name commands by id. An action that runs an `ae`
/// command carries the command line as a template whose `{placeholders}` the window fills in.
///
/// @param id the action id, such as `plan.again`
/// @param name the label, in sentence case
/// @param mac the keystroke on macOS in [KeyStroke#getKeyStroke(String)] form, or null
/// @param other the keystroke on Windows and Linux, or null
/// @param command the `ae` command line template the action runs, or null for one that runs none
/// @param worldEffect whether the action can change the engine's world
/// @param searchKeywords optional alternate command palette search terms, never displayed
public record StudioAction(
    String id,
    String name,
    String mac,
    String other,
    String command,
    WorldEffect worldEffect,
    String searchKeywords) {
  public StudioAction {
    Objects.requireNonNull(worldEffect, "world effect");
    searchKeywords = Objects.requireNonNull(searchKeywords);
  }

  public StudioAction(
      String id, String name, String mac, String other, String command, WorldEffect worldEffect) {
    this(id, name, mac, other, command, worldEffect, "");
  }

  public String searchAlias() {
    return searchKeywords.isEmpty() ? id : id + " " + searchKeywords;
  }

  /// Whether the action changes the engine's world.
  public enum WorldEffect {
    NONE,
    MUTATES_WORLD
  }

  /// Whether Studio runs on macOS, which picks the keystrokes, the menu layout and how keys are
  /// written.
  public static final boolean MAC = System.getProperty("os.name", "").startsWith("Mac");

  /// The keystroke for the platform Studio runs on, or null when the action has none there.
  ///
  /// @throws IllegalStateException if the platform's keystroke text does not parse
  public KeyStroke keyStroke() {
    var spec = MAC ? mac : other;
    if (spec == null) {
      return null;
    }

    var keyStroke = KeyStroke.getKeyStroke(spec);
    if (keyStroke == null) {
      throw new IllegalStateException("bad keystroke " + spec + " for " + id);
    }
    return keyStroke;
  }

  /// The keystroke as menus and the palette show it: modifier symbols on macOS and `Ctrl+` style
  /// prefixes elsewhere. Empty when the action has no keystroke.
  public String keyText() {
    var keyStroke = keyStroke();
    if (keyStroke == null) {
      return "";
    }
    return keyText(keyStroke);
  }

  static String keyText(KeyStroke keyStroke) {
    var modifiers = keyStroke.getModifiers();
    var text = new StringBuilder();
    if (MAC) {
      appendMacModifiers(text, modifiers);
    } else {
      appendModifiers(text, modifiers);
    }
    text.append(KeyEvent.getKeyText(keyStroke.getKeyCode()));
    return text.toString();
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
