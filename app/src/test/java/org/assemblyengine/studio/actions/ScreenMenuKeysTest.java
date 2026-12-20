package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.junit.jupiter.api.Test;

/// A disabled macOS screen menu item swallows its key equivalent before Swing bindings see it.
/// Disabled items must release that key, while enabled items expose real native accelerators.
/// Availability changes must reach both top-level and nested items without opening a menu.
final class ScreenMenuKeysTest {
  private static final String ID = "file.save";

  @Test
  void keyReachesActionThatBecameAvailableWhileNoMenuWasOpen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new Context();
      context.unavailable.put(ID, "Open a design file first.");
      var bar = MenuBars.build(context, () -> null, true);
      var panel = bound(context);

      // The item was built while the action was unavailable and no menu has been opened since.
      var item = find(bar, ID);
      assertFalse(item.isEnabled());
      assertNull(item.getAccelerator(), "a disabled item must have no key to swallow");

      context.unavailable.remove(ID);
      assertFalse(item.isEnabled(), "the item is stale, as the native menu bar's would be");
      press(panel, ID);
      assertEquals(List.of(ID), context.ran);
    });
  }

  @Test
  void keyOfUnavailableActionDoesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new Context();
      context.unavailable.put(ID, "Open a design file first.");
      var panel = bound(context);

      press(panel, ID);

      assertTrue(context.ran.isEmpty());
      assertEquals("Open a design file first.", context.status);
    });
  }

  @Test
  void screenMenuItemsKeepPlainTitlesAndNativeAccelerators() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var bar = MenuBars.build(new Context(), () -> null, true);
      var keyed = 0;
      for (var item : items(bar)) {
        var action = Actions.get((String) item.getClientProperty("studio.actionId"));
        assertEquals(item.getText(), item.getAccessibleContext().getAccessibleName());
        var shortcut =
            String.join(
                " / ", Actions.shortcuts(action).stream().map(StudioAction::keyText).toList());
        // A disabled item's reason comes first, since a screen reader reads no tooltip.
        var renderKey = KeyBindings.renderShortcut(action.id());
        // A render camera item shows its key as a tooltip hint and has no accelerator.
        var reason = renderKey && item.isEnabled() ? null : item.getToolTipText();
        assertEquals(
            reason == null ? shortcut : shortcut.isEmpty() ? reason : reason + " " + shortcut,
            item.getAccessibleContext().getAccessibleDescription());
        if (!(item instanceof JCheckBoxMenuItem)) assertEquals(action.name(), item.getText());
        assertEquals(
            item.isEnabled() && !renderKey ? action.keyStroke() : null,
            item.getAccelerator(),
            action.id());
        if (action.keyStroke() != null) keyed++;
      }
      assertTrue(keyed > 0);
    });
  }

  @Test
  void availabilityUpdatesNativeAcceleratorsWithoutOpeningMenus() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new Context();
      var bar = MenuBars.build(context, () -> null, true);
      bar.addNotify();
      try {
        // The camera action is nested inside View, unlike the other two actions.
        for (var id : List.of(ID, "view.zoom-in", "camera.reset")) {
          var item = find(bar, id);
          var key = Actions.get(id).keyStroke();
          assertNotNull(key);
          assertTrue(item.isEnabled());
          assertEquals(key, item.getAccelerator());

          context.unavailable.put(id, "Not now.");
          context.changed();
          assertFalse(item.isEnabled());
          assertNull(item.getAccelerator(), "a disabled native item must release its key");
          assertEquals("Not now.", item.getToolTipText());

          context.unavailable.remove(id);
          context.changed();
          assertTrue(item.isEnabled());
          assertEquals(key, item.getAccelerator());
          assertNull(item.getToolTipText());
          assertEquals(Actions.get(id).name(), item.getText());
        }
      } finally {
        bar.removeNotify();
      }
      assertTrue(context.listeners.isEmpty(), "a detached bar must stop listening");
    });
  }

  @Test
  void previouslyEnabledNativeItemCannotSwallowANewlyAvailableKey() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new Context();
      var bar = MenuBars.build(context, () -> null, true);
      var panel = bound(context);
      bar.addNotify();
      try {
        var item = find(bar, ID);
        assertNotNull(item.getAccelerator());
        context.unavailable.put(ID, "Open a design file first.");
        context.changed();
        assertFalse(item.isEnabled());
        assertNull(item.getAccelerator());

        context.unavailable.remove(ID);
        assertFalse(item.isEnabled(), "availability has changed without a menu refresh");
        press(panel, ID);
        assertEquals(List.of(ID), context.ran);
      } finally {
        bar.removeNotify();
      }
    });
  }

  @Test
  void staleEnabledNativeItemChecksCurrentAvailabilityBeforeDispatch() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new Context();
      var bar = MenuBars.build(context, () -> null, true);
      var item = find(bar, ID);
      context.unavailable.put(ID, "Open a design file first.");
      assertTrue(item.isEnabled(), "the native item's state has not refreshed");

      item.doClick();

      assertTrue(context.ran.isEmpty());
      assertEquals("Open a design file first.", context.status);
      assertFalse(item.isEnabled());
      assertNull(item.getAccelerator());
    });
  }

  @Test
  void openingScreenMenuRestoresTheKeyOfAnActionThatBecameAvailable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new Context();
      context.unavailable.put(ID, "Open a design file first.");
      var bar = MenuBars.build(context, () -> null, true);
      var item = find(bar, ID);
      assertNull(item.getAccelerator());
      context.unavailable.remove(ID);
      var file = bar.getMenu(0);
      for (var listener : file.getMenuListeners()) {
        listener.menuSelected(new MenuEvent(file));
      }

      assertTrue(item.isEnabled());
      assertEquals(Actions.get(ID).keyStroke(), item.getAccelerator());
    });
  }

  @Test
  void ordinaryMenusKeepTheirAccelerators() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var item = find(MenuBars.build(new Context(), () -> null, false), ID);
      assertEquals(Actions.get(ID).keyStroke(), item.getAccelerator());
      assertEquals(Actions.get(ID).name(), item.getText());
    });
  }

  @Test
  void worldChangingActionsHaveNoKeyInAnyMenu() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var bar = MenuBars.build(new Context(), () -> null, true);
      for (var item : items(bar)) {
        var action = Actions.get((String) item.getClientProperty("studio.actionId"));
        if (action.worldEffect() == StudioAction.WorldEffect.MUTATES_WORLD) {
          assertNull(action.keyStroke(), action.id());
          assertEquals(action.name(), item.getText());
          assertNull(item.getAccelerator(), action.id());
        }
      }
    });
  }

  @Test
  void windowShortcutMovesBetweenCloseTabAndCloseWindowAsTabsOpenAndClose() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new Context();
      var bar = MenuBars.build(context, () -> null, true);
      var panel = bound(context);
      var tab = find(bar, "file.close-tab");
      var window = find(bar, "window.close");
      var primaryW = Actions.get("file.close-tab").keyStroke();
      bar.addNotify();
      try {
        assertEquals(primaryW, tab.getAccelerator());
        assertEquals(Actions.get("window.close").keyStroke(), window.getAccelerator());

        press(panel, "window.close");
        assertEquals(List.of("window.close"), context.ran, "shift-primary-W closes the window");
        context.ran.clear();

        context.unavailable.put("file.close-tab", "Wait for the current file operation.");
        context.changed();
        assertNull(tab.getAccelerator());
        press(panel, "file.close-tab");
        assertTrue(context.ran.isEmpty(), "a busy tab must not close the window instead");
        context.unavailable.remove("file.close-tab");

        press(panel, "file.close-tab");
        assertEquals(List.of("file.close-tab"), context.ran);
        assertFalse(context.tabOpen, "the first primary-W closed the tab");
        assertNull(tab.getAccelerator());
        assertFalse(tab.isEnabled());
        assertEquals(primaryW, window.getAccelerator());

        press(panel, "file.close-tab");
        assertEquals(List.of("file.close-tab", "window.close"), context.ran);
      } finally {
        bar.removeNotify();
      }
    });
  }

  private static JPanel bound(Context context) {
    var panel = new JPanel();
    KeyBindings.install(
        panel, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context, () -> null, false);
    return panel;
  }

  /// Delivers the action's key the way Swing does: through the input map to the action map.
  private static void press(JPanel panel, String id) {
    var key = Actions.get(id).keyStroke();
    assertNotNull(key);
    var name = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
    assertEquals(id, name);
    panel
        .getActionMap()
        .get(name)
        .actionPerformed(new ActionEvent(panel, ActionEvent.ACTION_PERFORMED, id));
  }

  private static JMenuItem find(JMenuBar bar, String id) {
    return items(bar).stream()
        .filter(item -> id.equals(item.getClientProperty("studio.actionId")))
        .findFirst()
        .orElseThrow();
  }

  private static List<JMenuItem> items(JMenuBar bar) {
    var items = new ArrayList<JMenuItem>();
    for (int index = 0; index < bar.getMenuCount(); index++) {
      collect(bar.getMenu(index), items);
    }
    return items;
  }

  private static void collect(JMenu menu, List<JMenuItem> items) {
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item instanceof JMenu submenu) {
        collect(submenu, items);
      } else if (item != null && item.getClientProperty("studio.actionId") != null) {
        items.add(item);
      }
    }
  }

  private static final class Context implements ActionContext {
    final List<String> ran = new ArrayList<>();
    final Map<String, String> unavailable = new HashMap<>();
    final List<Runnable> listeners = new ArrayList<>();
    String status;
    boolean tabOpen = true;

    @Override
    public void run(String id) {
      ran.add(id);
      if (id.equals("file.close-tab")) {
        tabOpen = false;
        changed();
      }
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {
      status = text;
    }

    @Override
    public boolean hasOpenTab() {
      return tabOpen;
    }

    @Override
    public String unavailableReason(String id) {
      if (id.equals("file.close-tab") && !tabOpen) return "Open a design file first.";
      return unavailable.get(id);
    }

    @Override
    public Runnable onAvailabilityChanged(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    void changed() {
      for (var listener : List.copyOf(listeners)) listener.run();
    }
  }
}
