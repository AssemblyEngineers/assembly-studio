package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.JList;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.QuickPicker;
import org.junit.jupiter.api.Test;

class ExtensionActionLifecycleTest {
  private static final String ID = "extension.fixture.action.inspect";

  @Test
  void openPaletteFollowsLayerChangesAndGuardsAlreadyQueuedRemovedActions() throws Exception {
    var context = new Context();
    QuickPicker<StudioAction> palette =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var panel = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
          panel.addNotify();
          context.layer.register(
              SiteActions.SiteAction.of(ID, "Inspect extension data", () -> context.invocations++));
          return panel;
        });
    try {
      edt(() -> {
        var list = list(palette);
        assertTrue(contains(list, ID));
        select(list, ID);
        palette
            .search()
            .getActionMap()
            .get("choose")
            .actionPerformed(new ActionEvent(palette, ActionEvent.ACTION_PERFORMED, "ENTER"));
        assertEquals(1, context.invocations);
        context.layer.remove(ID);
        // Before the queued model refresh, the selected descriptor and renderer are stale.
        assertDoesNotThrow(() ->
            list.getCellRenderer()
                .getListCellRendererComponent(list, list.getSelectedValue(), 0, true, false));
        assertDoesNotThrow(() ->
            palette
                .search()
                .getActionMap()
                .get("choose")
                .actionPerformed(new ActionEvent(palette, ActionEvent.ACTION_PERFORMED, "ENTER")));
        assertEquals(1, context.invocations);
        assertEquals("This action is no longer available.", context.status);
        return null;
      });
      edt(() -> {
        assertFalse(contains(list(palette), ID));
        palette.removeNotify();
        context.layer.register(
            SiteActions.SiteAction.of(ID, "Inspect extension data", () -> context.invocations++));
        return null;
      });
      edt(() -> {
        assertFalse(
            contains(list(palette), ID), "Detached palette must not retain a registry listener");
        palette.addNotify();
        assertTrue(contains(list(palette), ID));
        return null;
      });
    } finally {
      edt(() -> {
        palette.removeNotify();
        context.layer.close();
        return null;
      });
    }
  }

  @Test
  void openMenuDropsClosedModuleItemsAndHeldItemsCannotDispatchRemovedCommands() throws Exception {
    var context = new Context();
    edt(() -> {
      StudioTheme.install(Theme.LIGHT);
      context.layer.register(
          SiteActions.SiteAction.of(ID, "Inspect extension data", () -> context.invocations++)
              .inMenu("View"));
      JMenuBar bar = MenuBars.build(context, () -> null, false);
      bar.addNotify();
      try {
        JMenuItem held = item(bar, ID);
        assertNotNull(held);
        context.layer.remove(ID);
        context.changed();
        assertNull(item(bar, ID));
        assertDoesNotThrow(() -> {
          held.doClick();
        });
        assertEquals(0, context.invocations);
        assertFalse(held.isEnabled());
        assertDoesNotThrow(() -> MenuBars.dispatch(context, ID));
        assertEquals("This action is no longer available.", context.status);
      } finally {
        bar.removeNotify();
        context.layer.close();
      }
      assertTrue(context.availability.isEmpty());
      return null;
    });
  }

  @SuppressWarnings("unchecked")
  private static JList<StudioAction> list(Component component) {
    if (component instanceof JList<?> list) return (JList<StudioAction>) list;
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        var found = list(child);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static boolean contains(JList<StudioAction> list, String id) {
    for (int index = 0; index < list.getModel().getSize(); index++)
      if (list.getModel().getElementAt(index).id().equals(id)) return true;
    return false;
  }

  private static void select(JList<StudioAction> list, String id) {
    for (int index = 0; index < list.getModel().getSize(); index++) {
      if (list.getModel().getElementAt(index).id().equals(id)) {
        list.setSelectedIndex(index);
        return;
      }
    }
    fail("Action absent from palette: " + id);
  }

  private static JMenuItem item(Component component, String id) {
    if (component instanceof JMenuItem item && id.equals(item.getClientProperty("studio.actionId")))
      return item;
    if (component instanceof javax.swing.JMenu menu) {
      for (Component child : menu.getMenuComponents()) {
        var found = item(child, id);
        if (found != null) return found;
      }
    } else if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        var found = item(child, id);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static final class Context implements ActionContext {
    private final SiteActions layer = new SiteActions();
    private final List<Runnable> availability = new ArrayList<>();
    private int invocations;
    private int closedPalettes;
    private String status = "";

    public SiteActions siteActions() {
      return layer;
    }

    public String commandLine(String id) {
      return layer.has(id) ? null : Actions.get(id).command();
    }

    public String unavailableReason(String id) {
      if (layer.has(id)) return layer.unavailableReason(id);
      Actions.get(id);
      return null;
    }

    public void run(String id) {
      layer.run(id);
    }

    public void status(String text) {
      status = text;
    }

    public Runnable onAvailabilityChanged(Runnable listener) {
      availability.add(listener);
      return () -> availability.remove(listener);
    }

    void changed() {
      for (var listener : List.copyOf(availability)) listener.run();
    }
  }
}
