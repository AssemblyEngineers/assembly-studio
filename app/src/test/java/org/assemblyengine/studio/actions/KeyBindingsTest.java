package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;

class KeyBindingsTest {
  @Test
  void escapeWithNothingToCancelSaysNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var said = new ArrayList<String>();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {
              fail("nothing is cancelled");
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {
              said.add(text);
            }

            public String unavailableReason(String id) {
              return "There is no drag to cancel.";
            }
          };
      var panel = new JPanel();
      KeyBindings.install(panel, JComponent.WHEN_IN_FOCUSED_WINDOW, context, () -> panel, false);
      var key = javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
      var id = panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key);
      assertEquals("handles.cancel", id);
      panel
          .getActionMap()
          .get(id)
          .actionPerformed(new ActionEvent(panel, ActionEvent.ACTION_PERFORMED, ""));
      assertEquals(java.util.List.of(), said);
    });
  }

  @Test
  void handledShortcutConsumesItsTypedCharacterButUnavailableShortcutDoesNot() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var unavailable = new boolean[] {false};
      var invoked = new ArrayList<String>();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {
              invoked.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}

            public String unavailableReason(String id) {
              return unavailable[0] ? "Unavailable" : null;
            }
          };
      var editor = new TestEditor();
      KeyBindings.install(editor, JComponent.WHEN_FOCUSED, context, () -> editor, false);
      int modifiers = InputEvent.ALT_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK;
      var pressed = new KeyEvent(editor, KeyEvent.KEY_PRESSED, 1, modifiers, KeyEvent.VK_F, 'F');
      var typed =
          new KeyEvent(editor, KeyEvent.KEY_TYPED, 2, modifiers, KeyEvent.VK_UNDEFINED, 'Ï');
      editor.send(pressed);
      editor.send(typed);
      assertTrue(typed.isConsumed());
      assertEquals(java.util.List.of("edit.format"), invoked);
      assertEquals("", editor.getText());
      editor.send(new KeyEvent(editor, KeyEvent.KEY_RELEASED, 3, modifiers, KeyEvent.VK_F, 'F'));
      editor.send(new KeyEvent(editor, KeyEvent.KEY_PRESSED, 4, modifiers, KeyEvent.VK_F, 'F'));
      editor.send(
          new KeyEvent(editor, KeyEvent.KEY_TYPED, 5, modifiers, KeyEvent.VK_UNDEFINED, 'Ï'));
      assertEquals(java.util.List.of("edit.format", "edit.format"), invoked);
      assertEquals("", editor.getText());
      editor.send(new KeyEvent(editor, KeyEvent.KEY_RELEASED, 6, modifiers, KeyEvent.VK_F, 'F'));

      unavailable[0] = true;
      var unavailableTyped =
          new KeyEvent(editor, KeyEvent.KEY_TYPED, 4, modifiers, KeyEvent.VK_UNDEFINED, 'Ï');
      editor.send(new KeyEvent(editor, KeyEvent.KEY_PRESSED, 3, modifiers, KeyEvent.VK_F, 'F'));
      editor.send(unavailableTyped);
      assertEquals("Ï", editor.getText());

      unavailable[0] = false;
      var ordinaryPress =
          new KeyEvent(
              editor, KeyEvent.KEY_PRESSED, 5, InputEvent.ALT_DOWN_MASK, KeyEvent.VK_F, 'ƒ');
      var ordinaryTyped =
          new KeyEvent(
              editor, KeyEvent.KEY_TYPED, 6, InputEvent.ALT_DOWN_MASK, KeyEvent.VK_UNDEFINED, 'ƒ');
      editor.send(ordinaryPress);
      editor.send(ordinaryTyped);
      assertEquals("Ïƒ", editor.getText());

      editor.send(new KeyEvent(editor, KeyEvent.KEY_PRESSED, 7, modifiers, KeyEvent.VK_F, 'F'));
      editor.send(new KeyEvent(editor, KeyEvent.KEY_RELEASED, 8, modifiers, KeyEvent.VK_F, 'F'));
      editor.send(
          new KeyEvent(editor, KeyEvent.KEY_TYPED, 9, modifiers, KeyEvent.VK_UNDEFINED, 'Ï'));
      assertEquals("ÏƒÏ", editor.getText());
    });
  }

  @Test
  void bothFindActionChordsReachTheSameActionButCommandPStillGoesToFile() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var invoked = new ArrayList<String>();
      var editor = new TestEditor();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {
              invoked.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      KeyBindings.install(editor, JComponent.WHEN_FOCUSED, context, () -> editor, false);
      int command = StudioAction.MAC ? InputEvent.META_DOWN_MASK : InputEvent.CTRL_DOWN_MASK;
      int findAction = command | InputEvent.SHIFT_DOWN_MASK;
      editor.send(new KeyEvent(editor, KeyEvent.KEY_PRESSED, 1, findAction, KeyEvent.VK_A, 'A'));
      editor.send(new KeyEvent(editor, KeyEvent.KEY_PRESSED, 2, findAction, KeyEvent.VK_P, 'P'));
      editor.send(new KeyEvent(editor, KeyEvent.KEY_PRESSED, 3, command, KeyEvent.VK_P, 'p'));
      assertEquals(java.util.List.of("app.palette", "app.palette", "go.file"), invoked);
      assertEquals("", editor.getText());
    });
  }

  private static final class TestEditor extends RSyntaxTextArea {
    @Override
    public boolean isFocusOwner() {
      return true;
    }

    void send(KeyEvent event) {
      processKeyEvent(event);
    }
  }

  @Test
  void registeredKeysRecheckAvailabilityAndNeverBindWorldActions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var invoked = new ArrayList<String>();
      var messages = new ArrayList<String>();
      var refused = new boolean[] {false};
      var context =
          new ActionContext() {
            @Override
            public void run(String id) {
              invoked.add(id);
            }

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {
              messages.add(text);
            }

            @Override
            public String unavailableReason(String id) {
              return refused[0] ? "Wait for the current file operation." : null;
            }
          };
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      var keys = target.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      for (var registered : Actions.all()) {
        if (KeyBindings.previewShortcut(registered.id())
            || KeyBindings.renderShortcut(registered.id())
            || KeyBindings.kitShortcut(registered.id())) {
          assertNull(target.getActionMap().get(registered.id()));
          assertNull(keys.get(registered.keyStroke()));
          continue;
        }
        if (registered.worldEffect() == StudioAction.WorldEffect.MUTATES_WORLD) {
          assertNull(target.getActionMap().get(registered.id()));
        }
        if (Actions.visible(registered.id(), context.demo())
            && registered.keyStroke() != null
            && !(KeyBindings.nativeSettingsAvailable() && registered.id().equals("app.settings"))) {
          assertEquals(registered.id(), keys.get(registered.keyStroke()));
        }
      }
      var action = target.getActionMap().get("file.next-tab");
      action.actionPerformed(new ActionEvent(target, ActionEvent.ACTION_PERFORMED, ""));
      assertEquals(java.util.List.of("file.next-tab"), invoked);
      refused[0] = true;
      action.actionPerformed(new ActionEvent(target, ActionEvent.ACTION_PERFORMED, ""));
      assertEquals(java.util.List.of("file.next-tab"), invoked);
      assertEquals(java.util.List.of("Wait for the current file operation."), messages);
    });
  }

  @Test
  void theKitPreviewsKeysAreNeverTheWindows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context =
          new ActionContext() {
            @Override
            public void run(String id) {}

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}

            @Override
            public String unavailableReason(String id) {
              return null;
            }
          };
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_IN_FOCUSED_WINDOW, context);
      var keys = target.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
      // Named here rather than asked of KeyBindings, which is what could forget one.
      for (var id :
          List.of("kit.orbit-left", "kit.orbit-right", "kit.orbit-up", "kit.orbit-down")) {
        assertNull(keys.get(Actions.get(id).keyStroke()), id);
        assertNull(MenuBars.contextItem(id, context, target).getAccelerator(), id);
      }
    });
  }

  @Test
  void enterBelongsToTheFocusedControlNotAWorkspaceDrawingShortcut() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var invoked = new ArrayList<String>();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {
              invoked.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {
              invoked.add(text);
            }
          };
      var previous = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
      class Focus extends java.awt.DefaultKeyboardFocusManager {
        void give(java.awt.Component component) {
          setGlobalFocusOwner(component);
        }
      }
      var focus = new Focus();
      java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        var root = new javax.swing.JRootPane();
        var window = new JPanel();
        var field = new javax.swing.JButton("Control");
        root.setContentPane(window);
        window.add(field);
        KeyBindings.install(window, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
        KeyBindings.install(window, JComponent.WHEN_IN_FOCUSED_WINDOW, context);
        var enter = javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
        assertNull(window.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(enter));
        assertNull(window.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(enter));
        field.getInputMap().put(enter, "activate");
        field
            .getActionMap()
            .put(
                "activate",
                new javax.swing.AbstractAction() {
                  public void actionPerformed(ActionEvent event) {
                    invoked.add("field");
                  }
                });
        focus.give(field);
        assertTrue(
            SwingUtilities.processKeyBindings(
                new KeyEvent(field, KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_ENTER, '\n')));
        assertEquals(java.util.List.of("field"), invoked);
      } finally {
        java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void nativeSettingsRouteDoesNotInstallADuplicateShortcutAndFallbackStillWorks() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var invoked = new ArrayList<String>();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {
              invoked.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      var nativeTarget = new JPanel();
      var fallbackTarget = new JPanel();
      var key = Actions.get("app.settings").keyStroke();
      KeyBindings.install(nativeTarget, JComponent.WHEN_FOCUSED, context, () -> null, true);
      KeyBindings.install(fallbackTarget, JComponent.WHEN_FOCUSED, context, () -> null, false);
      assertNull(nativeTarget.getInputMap(JComponent.WHEN_FOCUSED).get(key));
      assertEquals("app.settings", fallbackTarget.getInputMap(JComponent.WHEN_FOCUSED).get(key));
      fallbackTarget
          .getActionMap()
          .get("app.settings")
          .actionPerformed(new ActionEvent(fallbackTarget, 0, "app.settings"));
      assertEquals(java.util.List.of("app.settings"), invoked);
      MenuBars.dispatch(context, "app.settings");
      assertEquals(java.util.List.of("app.settings", "app.settings"), invoked);
    });
  }

  @Test
  void textFieldFocusDoesNotSendEditingShortcutsToAnotherDocument() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var dispatched = new ArrayList<String>();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {
              dispatched.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      var workspace = new JPanel();
      var field = new JTextField();
      KeyBindings.install(
          workspace, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context, () -> field);
      for (var id : new String[] {"edit.undo", "edit.redo", "edit.toggle-comment", "go.file"}) {
        workspace.getActionMap().get(id).actionPerformed(new ActionEvent(workspace, 0, id));
      }
      assertEquals(java.util.List.of("go.file"), dispatched);

      var editor = new RSyntaxTextArea("design");
      editor.discardAllEdits();
      editor.append(" text");
      KeyBindings.install(editor, JComponent.WHEN_FOCUSED, context, () -> editor);
      editor
          .getActionMap()
          .get("edit.undo")
          .actionPerformed(new ActionEvent(editor, 0, "edit.undo"));
      assertEquals("design", editor.getText());
      assertEquals(java.util.List.of("go.file"), dispatched);
      for (var id : new String[] {"edit.undo", "edit.redo", "edit.toggle-comment"}) {
        MenuBars.dispatchMenu(context, id, field);
      }
      assertEquals(java.util.List.of("go.file"), dispatched);
      MenuBars.dispatchMenu(context, "edit.redo", editor);
      assertEquals("design text", editor.getText());
      assertEquals(java.util.List.of("go.file"), dispatched);
    });
  }

  @Test
  void cameraKeysThatAreTextEditingChordsStayWithFocusedText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      ActionContext context =
          new ActionContext() {
            public void run(String id) {}

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      var editor = new RSyntaxTextArea("text");
      var panel = new JPanel();
      KeyBindings.install(editor, JComponent.WHEN_FOCUSED, context, () -> editor);
      KeyBindings.install(panel, JComponent.WHEN_FOCUSED, context, () -> panel);
      var keys = editor.getInputMap(JComponent.WHEN_FOCUSED);
      for (var id :
          new String[] {
            "camera.orbit-left", "camera.orbit-right", "camera.orbit-up", "camera.orbit-down"
          }) {
        var key = Actions.get(id).keyStroke();
        assertNotEquals(id, keys.get(key), id + " must leave " + key + " to the editor");
        assertEquals(id, panel.getInputMap(JComponent.WHEN_FOCUSED).get(key));
      }
      for (var id : new String[] {"camera.pan-left", "camera.fly-forward", "camera.reset"}) {
        assertEquals(id, keys.get(Actions.get(id).keyStroke()), id);
      }
      assertEquals("go.line", keys.get(javax.swing.KeyStroke.getKeyStroke("ctrl G")));
    });
  }

  @Test
  void focusedTextKeepsItsTypingAndCaretKeys() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var layer = new SiteActions();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {}

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}

            public SiteActions siteActions() {
              return layer;
            }
          };
      var editor = new RSyntaxTextArea("text");
      var panel = new JPanel();
      KeyBindings.install(editor, JComponent.WHEN_FOCUSED, context, () -> editor);
      KeyBindings.install(panel, JComponent.WHEN_FOCUSED, context, () -> panel);
      layer.register(SiteActions.SiteAction.of("ext.end", "End", () -> {}).withKeys("END", "END"));
      layer.register(
          SiteActions.SiteAction.of("ext.jump", "Jump", () -> {})
              .withKeys("alt shift J", "alt shift J"));
      var keys = editor.getInputMap(JComponent.WHEN_FOCUSED);
      for (var id :
          new String[] {
            "handles.next",
            "handles.left",
            "handles.right",
            "handles.forward",
            "handles.back",
            "handles.up",
            "handles.cancel"
          }) {
        var key = Actions.get(id).keyStroke();
        assertNotEquals(id, keys.get(key), id + " must leave " + key + " to the editor");
        assertEquals(id, panel.getInputMap(JComponent.WHEN_FOCUSED).get(key));
      }
      assertNotEquals("ext.end", keys.get(javax.swing.KeyStroke.getKeyStroke("END")));
      assertEquals("ext.jump", keys.get(javax.swing.KeyStroke.getKeyStroke("alt shift J")));
      for (var id :
          new String[] {"edit.undo", "edit.toggle-comment", "go.next-finding", "file.next-tab"})
        assertEquals(id, keys.get(Actions.get(id).keyStroke()));
    });
  }
}
