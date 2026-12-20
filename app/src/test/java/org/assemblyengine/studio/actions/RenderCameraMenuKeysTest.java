package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JInternalFrame;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;

/// The camera keys of a saved render are plain keys. The window menu bar is offered every key press
/// that a text component does not bind, so a menu accelerator would run them while typing.
class RenderCameraMenuKeysTest {
  @Test
  void typingInATextFieldOrTheEditorNeverRunsACameraAction() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var run = new ArrayList<String>();
      var context =
          new ActionContext() {
            @Override
            public void run(String id) {
              run.add(id);
            }

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}

            @Override
            public String unavailableReason(String id) {
              return id.startsWith("render.") ? null : "not in this test";
            }
          };
      var field = new JTextField(20);
      var editor = new RSyntaxTextArea(5, 20);
      Component[] focus = {field};
      var bar = MenuBars.build(context, () -> focus[0], false);
      var frame = new JInternalFrame("test");
      frame.setJMenuBar(bar);
      var panel = new JPanel(new BorderLayout());
      panel.add(field, BorderLayout.NORTH);
      panel.add(editor, BorderLayout.CENTER);
      frame.getContentPane().add(panel);
      frame.setVisible(true);
      frame.addNotify();

      var items = renderItems(bar);
      assertEquals(13, items.size());
      for (var item : items) {
        assertTrue(item.isEnabled(), item.getText());
        assertNull(item.getAccelerator(), item.getText());
        assertTrue(item.getToolTipText().startsWith("Key "), item.getText());
      }
      for (var target : List.<Component>of(field, editor)) {
        focus[0] = target;
        for (var action : Actions.all()) {
          if (!KeyBindings.renderShortcut(action.id())) continue;
          var key = action.keyStroke();
          var event =
              new KeyEvent(
                  target,
                  KeyEvent.KEY_PRESSED,
                  System.currentTimeMillis(),
                  key.getModifiers(),
                  key.getKeyCode(),
                  KeyEvent.CHAR_UNDEFINED);
          try {
            SwingUtilities.processKeyBindings(event);
          } catch (NullPointerException headless) {
            // The editor handles its own Home and Page keys, which need a laid out view. That is
            // the editor keeping the key, so nothing reached the menu bar.
          }
        }
        assertEquals(List.of(), run, target.getClass().getSimpleName());
      }
      assertFalse(run.contains("render.tilt-up"));
    });
  }

  private static List<JMenuItem> renderItems(javax.swing.JMenuBar bar) {
    var found = new ArrayList<JMenuItem>();
    for (int i = 0; i < bar.getMenuCount(); i++) collect(bar.getMenu(i), found);
    return found;
  }

  private static void collect(JMenu menu, List<JMenuItem> found) {
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JMenu inner) collect(inner, found);
      else if (part instanceof JMenuItem item
          && item.getClientProperty("studio.actionId") instanceof String id
          && id.startsWith("render.")) found.add(item);
    }
  }
}
