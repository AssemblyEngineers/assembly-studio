package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ActionSurfaceParityTest {
  @TempDir Path temporaryDirectory;

  private static final String ACTION_ID = "plan.again";
  private static final String UNAVAILABLE = "Creating a plan requires a local site.";

  @Test
  void engineSettingsHasMenuAndPaletteKeyboardPaths() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var id = "engine.settings";
      var action = Actions.get(id);
      assertNull(action.keyStroke());
      assertNull(action.command());
      assertEquals(StudioAction.WorldEffect.NONE, action.worldEffect());
      var context = new RecordingContext(null);
      menuItem(context, id).doClick();
      assertEquals(List.of(id), context.ran);
      context.clear();
      assertNotNull(Actions.get("app.palette").keyStroke());
      var panel = palette(context);
      find(panel, JTextField.class, "commandPaletteSearch").setText(id);
      var list = paletteActions(panel);
      assertEquals(id, list.getSelectedValue().id());
      invoke(find(panel, JTextField.class, "commandPaletteSearch"), "choose");
      assertEquals(List.of(id), context.ran);
    });
  }

  @Test
  void worldReviewActionsShareRegistrySurfacesAndHaveNoShortcut() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new RecordingContext(null);
      for (String id : List.of("server.apply", "server.rollback")) {
        assertNull(Actions.get(id).keyStroke());
        JMenuBar bar = MenuBars.build(context);
        JMenuItem item = null;
        for (int i = 0; i < bar.getMenuCount(); i++) {
          var menu = bar.getMenu(i);
          for (int j = 0; j < menu.getItemCount(); j++) {
            var candidate = menu.getItem(j);
            if (candidate != null && id.equals(candidate.getClientProperty("studio.actionId")))
              item = candidate;
          }
        }
        assertNotNull(item);
        assertNull(item.getAccelerator());
        item.doClick();
        assertEquals(List.of(id), context.ran);
        context.clear();
        var panel = palette(context);
        find(panel, JTextField.class, "commandPaletteSearch").setText(id);
        var list = paletteActions(panel);
        for (int i = 0; i < list.getModel().getSize(); i++) {
          if (id.equals(list.getModel().getElementAt(i).id())) {
            list.setSelectedIndex(i);
            break;
          }
        }
        assertEquals(id, list.getSelectedValue().id());
        invoke(find(panel, JTextField.class, "commandPaletteSearch"), "choose");
        assertEquals(List.of(id), context.ran);
        context.clear();
      }
      find(toolbar(context), JButton.class, "workspaceApply").doClick();
      assertEquals(List.of("server.apply"), context.ran);
    });
  }

  @Test
  void enabledActionRunsExactlyOnceThroughEachSurface() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new RecordingContext(null);

      invokeToolbar(context);
      assertRanOnce(context);
      context.clear();

      invokeMenu(context);
      assertRanOnce(context);
      context.clear();

      invokePalette(context);
      assertRanOnce(context);
      context.clear();

      invokeKeyBinding(context);
      assertRanOnce(context);
      assertNull(context.status);
    });
  }

  @Test
  void disabledActionShowsSameReasonAndNeverRunsThroughEachSurface() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new RecordingContext(UNAVAILABLE);

      var toolbar = toolbar(context);
      var toolbarButton = find(toolbar, JButton.class, "workspacePlanAgain");
      assertFalse(toolbarButton.isVisible());
      assertNotRun(context);

      context.clear();
      var menuItem = menuItem(context);
      assertFalse(menuItem.isEnabled());
      assertEquals(UNAVAILABLE, menuItem.getToolTipText());
      menuItem.doClick();
      assertNotRun(context);

      context.clear();
      var palette = palette(context);
      find(palette, JTextField.class, "commandPaletteSearch").setText(ACTION_ID);
      var list = paletteActions(palette);
      var rendered =
          list.getCellRenderer()
              .getListCellRendererComponent(list, list.getSelectedValue(), 0, false, false);
      assertTrue(
          labels((Container) rendered).stream()
              .anyMatch(label -> label.getText().contains(UNAVAILABLE)));
      invoke(find(palette, JTextField.class, "commandPaletteSearch"), "choose");
      assertNotRun(context);
      assertEquals(UNAVAILABLE, context.status);

      context.clear();
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      invoke(target, ACTION_ID);
      assertNotRun(context);
      assertEquals(UNAVAILABLE, context.status);
    });
  }

  @Test
  void actualWorkspaceRefusalMatchesAcrossApplicableMutationSurfaces() throws Exception {
    Files.writeString(temporaryDirectory.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(temporaryDirectory);
    var runs = new MutationRuns();
    var reviewsOpened = new AtomicInteger();
    var viewRef = new java.util.concurrent.atomic.AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view =
          new WorkspaceView(
              site,
              path -> {},
              theme -> {},
              null,
              new StudioPreferences(temporaryDirectory.resolve("preferences.json")),
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              WorkspaceEngine.none());
      view.configureMutationReview((openedSite, preferences, openedRuns, mode, plan) -> {
        reviewsOpened.incrementAndGet();
        throw new AssertionError("Unavailable mutation opened review: " + mode);
      });
      viewRef.set(view);
    });
    var view = viewRef.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);

      SwingUtilities.invokeAndWait(() -> {
        var reason = view.unavailableReason("server.apply");
        assertNotNull(reason);
        var toolbar = new WorkspaceToolbar("Test site", WorkspaceToolbar.Mode.LOCAL, view);
        var applyButton = find(toolbar, JButton.class, "workspaceApply");
        assertFalse(applyButton.isVisible());
        applyButton.doClick();

        var menuItem = menuItem(view, "server.apply");
        assertFalse(menuItem.isEnabled());
        assertEquals(reason, menuItem.getToolTipText());
        menuItem.doClick();

        var panel = palette(view);
        var search = find(panel, JTextField.class, "commandPaletteSearch");
        search.setText("server.apply");
        var list = paletteActions(panel);
        list.setSelectedValue(Actions.get("server.apply"), true);
        assertEquals("server.apply", list.getSelectedValue().id());
        var rendered =
            list.getCellRenderer()
                .getListCellRendererComponent(list, list.getSelectedValue(), 0, false, false);
        assertTrue(
            labels((Container) rendered).stream()
                .anyMatch(label -> label.getText().contains(reason)));
        invoke(find(panel, JTextField.class, "commandPaletteSearch"), "choose");

        assertEquals(0, reviewsOpened.get());
        assertFalse(runs.active());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void invokeToolbar(RecordingContext context) {
    var toolbar = toolbar(context);
    var button = find(toolbar, JButton.class, "workspacePlanAgain");
    assertTrue(button.isEnabled());
    button.doClick();
  }

  private static WorkspaceToolbar toolbar(RecordingContext context) {
    return new WorkspaceToolbar("Test site", WorkspaceToolbar.Mode.LOCAL, context);
  }

  private static void invokeMenu(RecordingContext context) {
    menuItem(context).doClick();
  }

  private static JMenuItem menuItem(RecordingContext context) {
    return menuItem((ActionContext) context, ACTION_ID);
  }

  private static JMenuItem menuItem(ActionContext context, String actionId) {
    JMenuBar bar = MenuBars.build(context);
    for (int menuIndex = 0; menuIndex < bar.getMenuCount(); menuIndex++) {
      var item = menuItem(bar.getMenu(menuIndex), actionId);
      if (item != null) return item;
    }
    throw new AssertionError("Missing menu action " + actionId);
  }

  private static JMenuItem menuItem(JMenu menu, String actionId) {
    for (int itemIndex = 0; itemIndex < menu.getItemCount(); itemIndex++) {
      var item = menu.getItem(itemIndex);
      if (item == null) continue;
      if (actionId.equals(item.getClientProperty("studio.actionId"))) return item;
      if (item instanceof JMenu submenu) {
        var found = menuItem(submenu, actionId);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void invokePalette(RecordingContext context) {
    var panel = palette(context);
    var search = find(panel, JTextField.class, "commandPaletteSearch");
    search.setText(ACTION_ID);
    var list = paletteActions(panel);
    assertEquals(ACTION_ID, list.getSelectedValue().id());
    invoke(find(panel, JTextField.class, "commandPaletteSearch"), "choose");
  }

  private static List<JLabel> labels(Container root) {
    var found = new java.util.ArrayList<JLabel>();
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label) found.add(label);
      if (child instanceof Container nested) found.addAll(labels(nested));
    }
    return found;
  }

  private static org.assemblyengine.studio.ui.QuickPicker<?> palette(ActionContext context) {
    try {
      // The public show method creates a native window, which cannot run in headless tests.
      Method createPicker =
          CommandPalette.class.getDeclaredMethod(
              "createPicker",
              ActionContext.class,
              org.assemblyengine.studio.ui.QuickPicker.Recents.class);
      createPicker.setAccessible(true);
      return (org.assemblyengine.studio.ui.QuickPicker<?>)
          createPicker.invoke(
              null, context, new org.assemblyengine.studio.ui.QuickPicker.Recents(5));
    } catch (ReflectiveOperationException exception) {
      throw new AssertionError("Could not create command palette panel", exception);
    }
  }

  private static void invokeKeyBinding(RecordingContext context) {
    var target = new JPanel();
    KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
    var action = Actions.get(ACTION_ID);
    assertNotNull(action.keyStroke());
    assertEquals(
        ACTION_ID,
        target.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(action.keyStroke()));
    invoke(target, ACTION_ID);
  }

  private static void invoke(JComponent component, String actionId) {
    var action = component.getActionMap().get(actionId);
    assertNotNull(action, "Missing bound action " + actionId);
    action.actionPerformed(new ActionEvent(component, ActionEvent.ACTION_PERFORMED, actionId));
  }

  @SuppressWarnings("unchecked")
  private static JList<StudioAction> paletteActions(Container root) {
    return (JList<StudioAction>) find(root, JList.class, "commandPaletteActions");
  }

  private static void assertRanOnce(RecordingContext context) {
    assertEquals(List.of(ACTION_ID), context.ran);
  }

  private static void assertNotRun(RecordingContext context) {
    assertTrue(context.ran.isEmpty());
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    T found = findOrNull(root, type, name);
    if (found == null) throw new AssertionError("Missing component " + name);
    return found;
  }

  private static <T extends Component> T findOrNull(Container root, Class<T> type, String name) {
    for (Component child : root.getComponents()) {
      if (type.isInstance(child)
          && child instanceof JComponent component
          && name.equals(component.getName())) {
        return type.cast(child);
      }
      if (child instanceof Container container) {
        var found = findOrNull(container, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static final class RecordingContext implements ActionContext {
    private final String unavailable;
    private final List<String> ran = new ArrayList<>();
    private String status;

    private RecordingContext(String unavailable) {
      this.unavailable = unavailable;
    }

    public List<String> toolbarCommands() {
      return unavailable == null ? List.of(ACTION_ID) : List.of();
    }

    private void clear() {
      ran.clear();
      status = null;
    }

    @Override
    public void run(String id) {
      ran.add(id);
    }

    @Override
    public String commandLine(String id) {
      return "preview for " + id;
    }

    @Override
    public void status(String text) {
      status = text;
    }

    @Override
    public String unavailableReason(String id) {
      return ACTION_ID.equals(id) ? unavailable : null;
    }
  }
}
