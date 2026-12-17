package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.QuickPicker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// A layer action reaches the palette, a menu and its key, and goes with its window.
final class SiteActionsSurfaceTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void paletteListsALayerActionAndRunsItThroughTheContext() throws Exception {
    var context = new LayerContext();
    var ran = new ArrayList<String>();
    var recents = new QuickPicker.Recents(5);
    SwingUtilities.invokeAndWait(() ->
        context.layer.register(
            SiteAction.of("run.start", "Start the run", () -> ran.add("start"))));

    var panel = palette(context, recents);
    var search = find(panel, JTextField.class, "commandPaletteSearch");
    var list = list(panel);
    SwingUtilities.invokeAndWait(() -> {
      search.setText("run.start");
      assertEquals(1, list.getModel().getSize());
      assertEquals("run.start", list.getSelectedValue().id());
      invoke(search, "choose");
    });

    assertEquals(List.of("start"), ran);
    assertEquals(
        List.of("run.start"), recents.keys(), "a run closes the palette and is remembered");
  }

  @Test
  void paletteListsALayerActionWithNoKeyAndNoMenu() throws Exception {
    var context = new LayerContext();
    SwingUtilities.invokeAndWait(
        () -> context.layer.register(SiteAction.of("run.start", "Start the run", () -> {})));

    var list = list(palette(context, new QuickPicker.Recents(5)));

    var ids = new ArrayList<String>();
    for (int index = 0; index < list.getModel().getSize(); index++) {
      ids.add(list.getModel().getElementAt(index).id());
    }
    assertEquals(
        offeredBuiltIns() + 1, ids.size(), "every built-in action plus the layer's, listed once");
    assertEquals(1, ids.stream().filter("run.start"::equals).count());
  }

  @Test
  void paletteShowsWhyALayerActionIsUnavailableAndDoesNotRunIt() throws Exception {
    var context = new LayerContext();
    var ran = new ArrayList<String>();
    var reason = new AtomicReference<>("No run profile.");
    SwingUtilities.invokeAndWait(() ->
        context.layer.register(
            SiteAction.of("run.start", "Start the run", () -> ran.add("start"))
                .availableWhen(reason::get)));

    var recents = new QuickPicker.Recents(5);
    var panel = palette(context, recents);
    var search = find(panel, JTextField.class, "commandPaletteSearch");
    var list = list(panel);
    SwingUtilities.invokeAndWait(() -> {
      search.setText("run.start");
      var rendered =
          list.getCellRenderer()
              .getListCellRendererComponent(list, list.getSelectedValue(), 0, false, false);
      assertTrue(
          labels((java.awt.Container) rendered).stream()
              .anyMatch(label -> "No run profile.".equals(label.getText())));
      invoke(search, "choose");
    });
    assertTrue(ran.isEmpty());
    assertEquals("No run profile.", context.status);
    assertTrue(recents.keys().isEmpty(), "a refused action leaves the palette open");

    reason.set(null);
    SwingUtilities.invokeAndWait(() -> invoke(search, "choose"));
    assertEquals(List.of("start"), ran);
  }

  @Test
  void aPlacedActionAppearsInItsMenuWithItsKeyAndRunsFromThere() throws Exception {
    var context = new LayerContext();
    var ran = new ArrayList<String>();
    var action =
        SiteAction.of("run.start", "Start the run", () -> ran.add("start"))
            .withKeys("meta alt shift K", "ctrl alt shift K")
            .inMenu("Plan");
    SwingUtilities.invokeAndWait(() -> context.layer.register(action));

    var bar = menuBar(context);
    var plan = menu(bar, "Plan");
    SwingUtilities.invokeAndWait(() -> selectMenu(plan));
    var item = menuItem(plan, "run.start");

    assertEquals("Start the run", item.getText());
    assertEquals(action.studioAction().keyStroke(), item.getAccelerator());
    assertTrue(item.isEnabled());
    SwingUtilities.invokeAndWait(item::doClick);
    assertEquals(List.of("start"), ran);
  }

  @Test
  void aMenuPicksUpAnActionRegisteredAfterTheBarWasBuiltAndDropsOneRemoved() throws Exception {
    var context = new LayerContext();
    var bar = menuBar(context);
    var plan = menu(bar, "Plan");
    var before = plan.getMenuComponentCount();

    SwingUtilities.invokeAndWait(() -> {
      context.layer.register(SiteAction.of("run.start", "Start the run", () -> {}).inMenu("Plan"));
      selectMenu(plan);
    });
    assertNotNull(menuItem(plan, "run.start"));
    assertEquals(before + 2, plan.getMenuComponentCount(), "a separator and the item");

    SwingUtilities.invokeAndWait(() -> {
      context.layer.remove("run.start");
      selectMenu(plan);
    });
    assertEquals(before, plan.getMenuComponentCount());
  }

  @Test
  void aMenuItemShowsALayerActionAsUnavailableWithItsReason() throws Exception {
    var context = new LayerContext();
    SwingUtilities.invokeAndWait(() ->
        context.layer.register(
            SiteAction.of("run.start", "Start the run", () -> {})
                .inMenu("Plan")
                .availableWhen(() -> "No run profile.")));

    var plan = menu(menuBar(context), "Plan");
    SwingUtilities.invokeAndWait(() -> selectMenu(plan));
    var item = menuItem(plan, "run.start");

    assertFalse(item.isEnabled());
    assertEquals("No run profile.", item.getToolTipText());
  }

  @Test
  void aLayerKeyRunsTheActionAndFollowsRegistrationAndRemoval() throws Exception {
    var context = new LayerContext();
    var ran = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      var action =
          SiteAction.of("run.start", "Start the run", () -> ran.add("start"))
              .withKeys("meta alt shift K", "ctrl alt shift K");
      // Registered after the keys were installed, as docking and tools will do.
      context.layer.register(action);
      var key = action.studioAction().keyStroke();
      var map = target.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      assertEquals("run.start", map.get(key));

      invoke(target, "run.start");
      assertEquals(List.of("start"), ran);

      context.layer.remove("run.start");
      assertNull(map.get(key));
      assertNull(target.getActionMap().get("run.start"));
    });
  }

  @Test
  void anUnavailableLayerActionIsNotRunByItsKey() throws Exception {
    var context = new LayerContext();
    var ran = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      context.layer.register(
          SiteAction.of("run.start", "Start the run", () -> ran.add("start"))
              .withKeys("meta alt shift K", "ctrl alt shift K")
              .availableWhen(() -> "No run profile."));

      invoke(target, "run.start");

      assertTrue(ran.isEmpty());
      assertEquals("No run profile.", context.status);
    });
  }

  @Test
  void closingTheLayerRemovesItsKeysItsPaletteEntriesAndItsMenuItems() throws Exception {
    var context = new LayerContext();
    var target = new JPanel();
    var action =
        SiteAction.of("run.start", "Start the run", () -> {})
            .withKeys("meta alt shift K", "ctrl alt shift K")
            .inMenu("Plan");
    SwingUtilities.invokeAndWait(() -> {
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      context.layer.register(action);
    });
    var plan = menu(menuBar(context), "Plan");
    var map = target.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
    assertNotNull(map.get(action.studioAction().keyStroke()));

    SwingUtilities.invokeAndWait(() -> {
      context.layer.close();
      selectMenu(plan);
    });

    assertNull(map.get(action.studioAction().keyStroke()));
    assertNull(target.getActionMap().get("run.start"));
    var list = list(palette(context, new QuickPicker.Recents(5)));
    assertEquals(offeredBuiltIns(), list.getModel().getSize());
    for (var component : plan.getMenuComponents()) {
      if (component instanceof JMenuItem item) {
        assertFalse("run.start".equals(item.getClientProperty("studio.actionId")));
      }
    }
  }

  @Test
  void builtInActionsAndMenusAreUnchangedWhenTheLayerIsEmpty() throws Exception {
    var context = new LayerContext();
    var plan = menu(menuBar(context), "Plan");
    var before = plan.getMenuComponentCount();

    SwingUtilities.invokeAndWait(() -> selectMenu(plan));

    assertEquals(before, plan.getMenuComponentCount());
    assertEquals(
        offeredBuiltIns(), list(palette(context, new QuickPicker.Recents(5))).getModel().getSize());
  }

  private static List<JLabel> labels(java.awt.Container root) {
    var found = new ArrayList<JLabel>();
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label) found.add(label);
      if (child instanceof java.awt.Container nested) found.addAll(labels(nested));
    }
    return found;
  }

  private static QuickPicker<StudioAction> palette(
      ActionContext context, QuickPicker.Recents recents) throws Exception {
    var panel = new AtomicReference<QuickPicker<StudioAction>>();
    SwingUtilities.invokeAndWait(() -> panel.set(CommandPalette.createPicker(context, recents)));
    return panel.get();
  }

  private static JMenuBar menuBar(ActionContext context) throws Exception {
    var bar = new AtomicReference<JMenuBar>();
    SwingUtilities.invokeAndWait(() -> bar.set(MenuBars.build(context)));
    return bar.get();
  }

  private static JMenu menu(JMenuBar bar, String title) {
    for (int index = 0; index < bar.getMenuCount(); index++) {
      if (bar.getMenu(index).getText().equals(title)) {
        return bar.getMenu(index);
      }
    }
    throw new AssertionError("Missing menu " + title);
  }

  private static void selectMenu(JMenu menu) {
    for (var listener : menu.getMenuListeners()) {
      listener.menuSelected(new MenuEvent(menu));
    }
  }

  private static JMenuItem menuItem(JMenu menu, String id) {
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item != null && id.equals(item.getClientProperty("studio.actionId"))) {
        return item;
      }
    }
    throw new AssertionError("Missing menu action " + id);
  }

  @SuppressWarnings("unchecked")
  private static JList<StudioAction> list(Container root) {
    return (JList<StudioAction>) find(root, JList.class, "commandPaletteActions");
  }

  private static void invoke(JComponent component, String action) {
    var value = component.getActionMap().get(action);
    assertNotNull(value);
    value.actionPerformed(new ActionEvent(component, ActionEvent.ACTION_PERFORMED, action));
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var component : root.getComponents()) {
      if (type.isInstance(component)
          && component instanceof JComponent child
          && name.equals(child.getName())) {
        return type.cast(component);
      }
      if (component instanceof Container container) {
        var found = find(container, type, name);
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  /// A window stand-in that owns a layer and answers for its ids the way a workspace does.
  private static final class LayerContext implements ActionContext {
    private final SiteActions layer = new SiteActions();
    private String status;

    @Override
    public void run(String id) {
      if (layer.has(id)) {
        layer.run(id);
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
    public String unavailableReason(String id) {
      return layer.has(id) ? layer.unavailableReason(id) : null;
    }

    @Override
    public SiteActions siteActions() {
      return layer;
    }
  }

  /// The built-in actions a local site offers. The Demo menu's actions are left out of it.
  private static int offeredBuiltIns() {
    return (int)
        Actions.all().stream().filter(action -> Actions.visible(action.id(), false)).count();
  }
}
