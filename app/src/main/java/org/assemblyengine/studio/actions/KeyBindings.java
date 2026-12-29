package org.assemblyengine.studio.actions;

import java.awt.Component;
import java.awt.Desktop;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.Set;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.text.JTextComponent;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.jspecify.annotations.Nullable;

/// Routes registered shortcuts through the same availability check as menus and the palette.
public final class KeyBindings {
  private static final Set<String> EDITOR_MUTATIONS =
      Set.of("edit.toggle-comment", "edit.format-document");
  private static final int COMMAND_MODIFIERS =
      InputEvent.CTRL_DOWN_MASK
          | InputEvent.META_DOWN_MASK
          | InputEvent.ALT_DOWN_MASK
          | InputEvent.ALT_GRAPH_DOWN_MASK;

  private KeyBindings() {}

  static boolean conflictsWithTextFocus(String id, @Nullable Component focusOwner) {
    return EDITOR_MUTATIONS.contains(id)
        && focusOwner instanceof JTextComponent
        && !(focusOwner instanceof RSyntaxTextArea);
  }

  static @Nullable String textFocusUnavailableReason(String id, @Nullable Component focusOwner) {
    return conflictsWithTextFocus(id, focusOwner) ? "Focus the editor to use this action." : null;
  }

  /// Whether a focused text component keeps this key for typing, caret movement and selection.
  /// Those keys have no command modifier. The 3D view's handle keys use bare arrows, Tab, Enter and
  /// Escape, and its canvas binds them itself, so binding them on an editor only takes them away
  /// from it. Function keys type nothing, so shortcuts such as Next finding still reach the editor
  /// before an ancestor split pane takes them.
  ///
  /// A camera key also stays with the text when it is a standard editing chord: an arrow, Home, End
  /// or a page key with Shift, Control or Command and no Alt. Control+Shift+Left and Right select
  /// by word on Windows and Linux, so binding them on an editor would move the camera instead. The
  /// camera keys keep working from every other focus.
  private static boolean leftToText(
      JComponent target, int condition, StudioAction action, KeyStroke key) {
    int code = key.getKeyCode();
    boolean functionKey =
        (code >= KeyEvent.VK_F1 && code <= KeyEvent.VK_F12)
            || (code >= KeyEvent.VK_F13 && code <= KeyEvent.VK_F24);
    if (condition != JComponent.WHEN_FOCUSED || !(target instanceof JTextComponent)) return false;
    if (action.id().startsWith("camera.") && isTextEditingChord(key)) return true;
    return (key.getModifiers() & COMMAND_MODIFIERS) == 0 && !functionKey;
  }

  private static boolean isTextEditingChord(KeyStroke key) {
    boolean navigation =
        switch (key.getKeyCode()) {
          case KeyEvent.VK_LEFT,
              KeyEvent.VK_RIGHT,
              KeyEvent.VK_UP,
              KeyEvent.VK_DOWN,
              KeyEvent.VK_HOME,
              KeyEvent.VK_END,
              KeyEvent.VK_PAGE_UP,
              KeyEvent.VK_PAGE_DOWN ->
              true;
          default -> false;
        };
    int modifiers = key.getModifiers();
    int alt = InputEvent.ALT_DOWN_MASK | InputEvent.ALT_GRAPH_DOWN_MASK;
    boolean extendsOrJumps =
        (modifiers
                & (InputEvent.SHIFT_DOWN_MASK
                    | InputEvent.CTRL_DOWN_MASK
                    | InputEvent.META_DOWN_MASK))
            != 0;
    return navigation && (modifiers & alt) == 0 && extendsOrJumps;
  }

  /// Binds every shortcut of the built-ins and of the window's layer on `target`.
  ///
  /// @return what removes the bindings that follow the layer, for a target that goes away before
  ///   the window does
  public static Runnable install(JComponent target, int condition, ActionContext context) {
    return install(target, condition, context, MenuBars::focusedComponent);
  }

  static Runnable install(
      JComponent target, int condition, ActionContext context, Supplier<Component> focusOwner) {
    return install(target, condition, context, focusOwner, nativeSettingsAvailable());
  }

  static boolean nativeSettingsAvailable() {
    return StudioAction.MAC
        && Desktop.isDesktopSupported()
        && Desktop.getDesktop().isSupported(Desktop.Action.APP_PREFERENCES);
  }

  static Runnable install(
      JComponent target,
      int condition,
      ActionContext context,
      Supplier<Component> focusOwner,
      boolean nativeSettings) {
    // A consumed shortcut press can still be followed by a typed Option character on macOS.
    if (condition == JComponent.WHEN_FOCUSED && target instanceof JTextComponent) {
      target.addKeyListener(
          new KeyAdapter() {
            private int pendingKey = KeyEvent.VK_UNDEFINED;
            private int pendingModifiers;

            @Override
            public void keyPressed(KeyEvent event) {
              pendingKey = KeyEvent.VK_UNDEFINED;
              var id = target.getInputMap(condition).get(KeyStroke.getKeyStrokeForEvent(event));
              if (id instanceof String actionId
                  && Availability.of(context, actionId) instanceof Availability.Ready) {
                pendingKey = event.getKeyCode();
                pendingModifiers = event.getModifiersEx();
              }
            }

            @Override
            public void keyTyped(KeyEvent event) {
              if (pendingKey != KeyEvent.VK_UNDEFINED
                  && pendingModifiers == event.getModifiersEx()) {
                event.consume();
                pendingKey = KeyEvent.VK_UNDEFINED;
              }
            }

            @Override
            public void keyReleased(KeyEvent event) {
              if (event.getKeyCode() == pendingKey) pendingKey = KeyEvent.VK_UNDEFINED;
            }
          });
    }
    for (var action : Actions.all()) {
      if (Availability.hidden(context, action.id()) != null) continue;
      if (previewShortcut(action.id()) || renderShortcut(action.id()) || kitShortcut(action.id()))
        continue;
      // The native Preferences handler already handles Command-comma.
      if (nativeSettings && action.id().equals("app.settings")) continue;
      bind(target, condition, context, focusOwner, action);
    }
    // The layer changes while the window lives. It drops this listener when the window closes.
    return context
        .siteActions()
        .subscribe(
            new SiteActions.Listener() {
              @Override
              public void added(StudioAction action) {
                bind(target, condition, context, focusOwner, action);
              }

              @Override
              public void removed(StudioAction action) {
                unbind(target, condition, action);
              }
            });
  }

  /// Whether the key moves the camera of a saved render. These are plain keys, so the render image
  /// binds them on itself when it has focus. A window-wide binding would take them from the editor
  /// and from every other pane.
  public static boolean renderShortcut(String id) {
    return id.startsWith("render.");
  }

  /// Whether the key orbits a kit's bay preview. These are letters, so the preview binds them on
  /// itself when it has focus. A window-wide binding would take them from the editor.
  public static boolean kitShortcut(String id) {
    return id.startsWith("kit.orbit-");
  }

  public static boolean previewShortcut(String id) {
    return switch (id) {
      case "inspector.redraw",
          "inspector.changeHeight",
          "inspector.pickLevel",
          "inspector.editWithKeys",
          "inspector.addPoint",
          "tools.commit" ->
          true;
      default -> false;
    };
  }

  private static void bind(
      JComponent target,
      int condition,
      ActionContext context,
      Supplier<Component> focusOwner,
      StudioAction action) {
    var keys = target.getInputMap(condition);
    boolean bound = false;
    for (var key : Actions.shortcuts(action)) {
      if (leftToText(target, condition, action, key)) continue;
      keys.put(key, action.id());
      bound = true;
    }
    if (!bound) return;
    var id = action.id();
    target
        .getActionMap()
        .put(
            id,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (condition != JComponent.WHEN_FOCUSED
                    && conflictsWithTextFocus(id, focusOwner.get())) return;
                // Escape with nothing to cancel is a reflex, not a request to explain why.
                if (id.equals("handles.cancel") && context.unavailableReason(id) != null) return;
                if (id.equals("file.close-tab")) {
                  MenuBars.dispatchCloseShortcut(context);
                } else if (MenuBars.isFocusedTextAction(id)) {
                  MenuBars.dispatchMenu(context, id, focusOwner.get());
                } else {
                  MenuBars.dispatch(context, id);
                }
              }
            });
  }

  private static void unbind(JComponent target, int condition, StudioAction action) {
    // Leave any keys another binding has since taken, such as a component default.
    var keys = target.getInputMap(condition);
    for (var key : Actions.shortcuts(action)) {
      if (action.id().equals(keys.get(key))) keys.remove(key);
    }
    target.getActionMap().remove(action.id());
  }
}
