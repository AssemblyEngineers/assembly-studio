package org.assemblyengine.studio.shell;

import static org.assemblyengine.studio.shell.WelcomePanelTest.button;
import static org.assemblyengine.studio.shell.WelcomePanelTest.layout;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.accessibility.AccessibleRole;
import javax.swing.JComponent;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The welcome routes are reached by a click where they are drawn and have accessible names.
class WelcomeStartButtonTest {

  private static void click(Component target) {
    var at = new java.awt.Point(target.getWidth() / 2, target.getHeight() / 2);
    var when = System.currentTimeMillis();
    for (var id :
        new int[] {MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED}) {
      target.dispatchEvent(
          new MouseEvent(
              target,
              id,
              when,
              id == MouseEvent.MOUSE_ENTERED ? 0 : MouseEvent.BUTTON1_DOWN_MASK,
              at.x,
              at.y,
              1,
              false,
              MouseEvent.BUTTON1));
    }
  }

  @Test
  void aClickWhereTheButtonIsDrawnStartsTheFlowAtEveryWindowSize() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      for (var size : new Dimension[] {new Dimension(1440, 900), new Dimension(960, 640)}) {
        var actions = new WelcomePanelTest.Recording();
        var panel = new WelcomePanel(List.of(), actions);
        panel.setSize(size);
        layout(panel);
        var server = button(panel, "startFromServer");
        var centre =
            SwingUtilities.convertPoint(
                server, server.getWidth() / 2, server.getHeight() / 2, panel);
        assertSame(
            server,
            SwingUtilities.getDeepestComponentAt(panel, centre.x, centre.y),
            "the button is what is under its own centre at " + size);
        click(server);
        assertEquals(List.of("file.start-from-server"), actions.ran, "the click starts the flow");
      }
    });
  }

  @Test
  void enterActivatesTheFocusedWelcomeButtonInsteadOfTheDrawingShortcut() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      class Focus extends DefaultKeyboardFocusManager {
        void give(Component component) {
          setGlobalFocusOwner(component);
        }
      }
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        var actions = new WelcomePanelTest.Recording();
        var panel = new WelcomePanel(List.of(), actions);
        var root = new JRootPane();
        root.setContentPane(panel);
        KeyBindings.install(root, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, actions);
        for (var name : List.of("startFromServer", "openPlanDirectory", "openSiteFolder")) {
          var target = button(panel, name);
          focus.give(target);
          assertTrue(
              SwingUtilities.processKeyBindings(
                  new KeyEvent(target, KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_ENTER, '\n')));
        }
        assertEquals(
            List.of("file.start-from-server", "file.open-plan", "file.open-site"), actions.ran);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void routeButtonsHaveAccessibleNamesWithoutTheirShortcutText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel = new WelcomePanel(List.of(), new WelcomePanelTest.Recording());
      var start = button(panel, "startFromServer");
      assertEquals("New world from a server", start.getAccessibleContext().getAccessibleName());
      assertEquals(AccessibleRole.PUSH_BUTTON, start.getAccessibleContext().getAccessibleRole());
      var plan = button(panel, "openPlanDirectory");
      assertEquals("Open plan folder", plan.getAccessibleContext().getAccessibleName());
      var site = button(panel, "openSiteFolder");
      assertEquals("Open site", site.getAccessibleContext().getAccessibleName());
    });
  }
}
