package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.assemblyengine.studio.workspace.run.RunLog.Run;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunCancelTargetsTest {
  private static final String STOP = "run.cancel";

  @TempDir Path temporary;
  private WorkspaceView view;
  private Run first;
  private Run second;

  @BeforeEach
  void openWorkspace() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site"));
    Files.writeString(root.resolve("site.ae"), "site station {\n  language = 1\n}\n");
    var site = DemoSite.openLocal(root);
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site.root(), false);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = WorkspaceView.of(site).preferences(preferences).build();
    });
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> {
      first = view.runLog().start("Check platform", "Check", () -> {});
      second = view.runLog().start("Check approach", "Check", () -> {});
      view.runLog().select(first);
    });
  }

  @Test
  void theViewMenuCannotStopTheRunSelectedAfterItOpened() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var menu = stopMenu(false);
      var root = new JRootPane();
      root.setJMenuBar(menu.bar());
      menu.open();
      view.runLog().select(second);
      menu.click(Actions.get(STOP).keyStroke().getModifiers());

      assertNeitherStopped();
      assertEquals("The selected run changed. Reopen the View menu.", status());

      menu.open();
      view.runLog().select(first);
      view.status(null);
      menu.pressEnter(root);
      assertNeitherStopped();
      assertEquals("The selected run changed. Reopen the View menu.", status());

      view.runLog().select(second);
      menu.open();
      menu.pressEnter(root);
      assertTrue(second.cancelRequested());
      assertFalse(first.cancelRequested());
    });
  }

  @Test
  void findActionCannotStopTheRunSelectedAfterItOpened() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var picker = stopPicker();
      view.runLog().select(second);
      choose(picker);

      assertNeitherStopped();
      assertEquals("The selected run changed. Reopen Find action.", status());

      choose(stopPicker());
      assertTrue(second.cancelRequested());
      assertFalse(first.cancelRequested());
    });
  }

  @Test
  void aDismissedScreenMenuKeepsItsChoiceAndReleasesTheShortcut() throws Exception {
    var displayed = new JMenuItem[1];
    SwingUtilities.invokeAndWait(() -> {
      var menu = stopMenu(true);
      assertNull(menu.item().getAccelerator());
      var item = menu.open();
      displayed[0] = item;
      assertEquals(Actions.get(STOP).keyStroke(), item.getAccelerator());
      MenuSelectionManager.defaultManager().clearSelectedPath();
      assertSame(item, menu.open());
      view.runLog().select(second);
      MenuSelectionManager.defaultManager().clearSelectedPath();
      assertNull(item.getAccelerator());
    });
    SwingUtilities.invokeAndWait(() -> {
      // The native bridge can deliver the choice in an event after deselection.
      displayed[0].doClick(0);
      assertNeitherStopped();
      assertEquals("The selected run changed. Reopen the View menu.", status());

      var key = Actions.get(STOP).keyStroke();
      var binding = view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key);
      assertEquals(STOP, binding);
      var press =
          new KeyEvent(view, KeyEvent.KEY_PRESSED, 0, key.getModifiers(), key.getKeyCode(), '.');
      assertTrue(
          SwingUtilities.notifyAction(
              view.getActionMap().get(binding), key, press, view, press.getModifiersEx()));
      assertTrue(second.cancelRequested());
      assertFalse(first.cancelRequested());
    });
  }

  @Test
  void reopeningTheScreenMenuCannotRetargetAQueuedChoice() throws Exception {
    var original = new JMenuItem[1];
    var displayed = new StopMenu[1];
    SwingUtilities.invokeAndWait(() -> {
      var menu = stopMenu(true);
      displayed[0] = menu;
      menu.menu().setSelected(true);
      original[0] = menu.item();
      view.runLog().select(second);
      menu.menu().setSelected(false);
      // Aqua changes the selection on the EDT before its queued item action can arrive.
      SwingUtilities.invokeLater(() -> menu.menu().setSelected(true));
    });
    SwingUtilities.invokeAndWait(() -> {
      var menu = displayed[0];
      original[0].doClick(0);
      assertNeitherStopped();
      assertEquals("The selected run changed. Reopen the View menu.", status());

      var reopened = menu.item();
      assertNotSame(original[0], reopened);
      assertEquals(Actions.get(STOP).keyStroke(), reopened.getAccelerator());
      menu.menu().setSelected(false);
      reopened.doClick(0);
      assertTrue(second.cancelRequested());
      assertFalse(first.cancelRequested());
    });
  }

  private void assertNeitherStopped() {
    assertFalse(first.cancelRequested());
    assertFalse(second.cancelRequested());
  }

  private StopMenu stopMenu(boolean screenMenu) {
    var bar = MenuBars.build(view, () -> null, screenMenu);
    var view =
        Arrays.stream(bar.getSubElements())
            .map(JMenu.class::cast)
            .filter(candidate -> candidate.getText().equals("View"))
            .findFirst()
            .orElseThrow();
    var run =
        Arrays.stream(view.getMenuComponents())
            .filter(JMenu.class::isInstance)
            .map(JMenu.class::cast)
            .filter(candidate -> candidate.getText().equals("Run"))
            .findFirst()
            .orElseThrow();
    return new StopMenu(bar, view, run);
  }

  /// View › Run, where Stop run lives. A choice there is still refused with a pointer to View.
  private record StopMenu(JMenuBar bar, JMenu view, JMenu menu) {
    JMenuItem item() {
      return Arrays.stream(menu.getMenuComponents())
          .filter(JMenuItem.class::isInstance)
          .map(JMenuItem.class::cast)
          .filter(item -> STOP.equals(item.getClientProperty("studio.actionId")))
          .findFirst()
          .orElseThrow();
    }

    JMenuItem open() {
      MenuSelectionManager.defaultManager()
          .setSelectedPath(new MenuElement[] {bar, view, view.getPopupMenu(), menu});
      var displayed = item();
      assertTrue(Buttons.acts(displayed));
      return displayed;
    }

    void click(int modifiers) {
      var item = item();
      item.setSize(item.getPreferredSize());
      item.dispatchEvent(
          new MouseEvent(
              item,
              MouseEvent.MOUSE_RELEASED,
              0,
              modifiers,
              1,
              1,
              1,
              1,
              1,
              false,
              MouseEvent.BUTTON1));
      assertEquals(0, MenuSelectionManager.defaultManager().getSelectedPath().length);
    }

    void pressEnter(JRootPane root) {
      var selection = MenuSelectionManager.defaultManager();
      var popup = menu.getPopupMenu();
      selection.setSelectedPath(
          new MenuElement[] {bar, view, view.getPopupMenu(), menu, popup, item()});
      var enter = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
      var binding = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(enter);
      assertNotNull(binding);
      var activate = root.getActionMap().get(binding);
      assertNotNull(activate);
      var press = new KeyEvent(root, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      // The menu normally transfers focus to its root pane before the navigation binding runs.
      KeyboardFocusManager.setCurrentKeyboardFocusManager(
          new DefaultKeyboardFocusManager() {
            @Override
            public Component getFocusOwner() {
              return root;
            }
          });
      try {
        assertTrue(SwingUtilities.notifyAction(activate, enter, press, root, 0));
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
      assertEquals(0, selection.getSelectedPath().length);
    }
  }

  private QuickPicker<StudioAction> stopPicker() {
    var picker = CommandPalette.createPicker(view, new QuickPicker.Recents(5));
    picker.search().setText(Actions.get(STOP).name());
    assertEquals(STOP, picker.results().getSelectedValue().id());
    return picker;
  }

  private static void choose(QuickPicker<StudioAction> picker) {
    var search = picker.search();
    var enter = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
    var binding = search.getInputMap().get(enter);
    assertNotNull(binding);
    var press = new KeyEvent(search, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
    assertTrue(
        SwingUtilities.notifyAction(search.getActionMap().get(binding), enter, press, search, 0));
  }

  private String status() {
    var status = statusLabel(view);
    assertNotNull(status);
    return status.getText();
  }

  private static JLabel statusLabel(Container container) {
    for (var component : container.getComponents()) {
      if (component instanceof JLabel label && "statusMessage".equals(label.getName()))
        return label;
      if (component instanceof Container child) {
        var label = statusLabel(child);
        if (label != null) return label;
      }
    }
    return null;
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      MenuSelectionManager.defaultManager().clearSelectedPath();
      if (view != null) view.dispose();
    });
  }
}
