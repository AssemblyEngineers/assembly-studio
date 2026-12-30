package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JFormattedTextField;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPasswordField;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;

final class MenuBarsTest {
  @Test
  void builtMenusKeepRegistryIdentityLabelsKeysAndDemoScope() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      // The Gradle test task is headless, so the macOS builder cannot install Desktop handlers.
      assertTrue(GraphicsEnvironment.isHeadless());
      var realContext = new RecordingContext(false);
      var demoContext = new RecordingContext(true);
      var realBar = MenuBars.build(realContext);
      var demoBar = MenuBars.build(demoContext);
      var realItems = actionItems(realBar);
      var demoItems = actionItems(demoBar);

      assertMenuOrder(realBar, realItems);
      assertActionPaths(realContext, realBar, realItems);
      assertMenuScope(demoBar, realItems, demoItems);
      verifyRegistryItems(realItems);
      verifyRegistryItems(demoItems);
      assertEditMenu(realBar, realItems);
      assertDemoDispatch(demoContext, demoItems);
      assertMenuHoverKeepsStatus(realContext, realItems);
    });
  }

  private static void assertMenuOrder(JMenuBar realBar, List<JMenuItem> realItems) {
    assertEquals(
        List.of("File", "Edit", "View", "Go", "Plan", "Server", "Agent", "Window", "Help"),
        IntStream.range(0, realBar.getMenuCount())
            .mapToObj(i -> realBar.getMenu(i).getText())
            .toList());
    assertEquals(
        List.of(
            "server.fetch-world",
            "server.settle",
            "server.apply-dry-run",
            "server.apply",
            "server.rollback",
            "server.check",
            "operation.verify",
            "server.servers",
            // A builder looks under Server to restart the engine every command runs with.
            "engine.settings",
            "language.restart",
            "language.disconnect",
            "engine.output",
            "engine.connection",
            "language.trust",
            "language.forget-trust"),
        realItems.stream()
            .filter(i -> ownerOf(realBar, i).getText().equals("Server"))
            .map(MenuBarsTest::id)
            .toList());
  }

  private static void assertActionPaths(
      ActionContext realContext, JMenuBar realBar, List<JMenuItem> realItems) {
    var paths = MenuBars.actionPaths(realContext);
    assertEquals("Help", paths.get("app.palette"));
    // The pointer's controls have no keys, so Help is where a builder looks for them.
    assertEquals("Help", paths.get("help.view-controls"));
    // The notes of the agent pane's options menu have no chord, so the Agent menu is their way.
    assertEquals("Agent", paths.get("agent.about-turns"));
    assertEquals("Agent", paths.get("agent.show-sent"));
    // The pointer leaves the view to reach the menu, so Copy position works from there too.
    assertEquals("View › Preview", paths.get("view.copy-position"));
    assertEquals("Go", paths.get("finding.open-element"));
    assertEquals("Go", paths.get("go.newest-plan"));
    assertEquals("Go", paths.get("go.newest-receipt"));
    assertEquals("Go", paths.get("go.source-change"));
    assertEquals("View", paths.get("view.soft-wrap-source"));
    // The Inspector's commands act on the pane, so they live with the panes and not in Edit.
    for (var id :
        List.of(
            "inspector.addShape",
            "inspector.addSiteSetting",
            "inspector.removeSiteSetting",
            "inspector.saveRequiredSiteSettings",
            "inspector.cancelRequiredSiteSettings")) {
      assertEquals("View › Inspector", paths.get(id), id);
    }
    assertTrue(
        realItems.stream()
            .filter(i -> ownerOf(realBar, i).getText().equals("View"))
            .noneMatch(i -> id(i).startsWith("language.") || id(i).startsWith("engine.")),
        "the engine’s commands are not views");
    assertEquals("Window", paths.get("window.bring-all-to-front"));
    assertEquals("Window", paths.get("window.next"));
    assertEquals("Window", paths.get("window.welcome"));
    assertEquals(StudioAction.MAC ? "Assembly Studio" : "File", paths.get("app.settings"));
    assertEquals(StudioAction.MAC ? "Assembly Studio" : "Help", paths.get("help.about"));
    assertEquals(StudioAction.MAC ? "Assembly Studio" : "File", paths.get("app.quit"));
  }

  private static void assertMenuScope(
      JMenuBar demoBar, List<JMenuItem> realItems, List<JMenuItem> demoItems) {
    assertTrue(realItems.stream().noneMatch(item -> id(item).startsWith("demo.")));
    assertEquals(
        Actions.all().stream().filter(action -> action.id().startsWith("demo.")).count(),
        demoItems.stream().filter(item -> id(item).startsWith("demo.")).count());
    assertFalse(demoItems.stream().anyMatch(item -> id(item).equals("server.apply")));
    assertFalse(demoItems.stream().anyMatch(item -> id(item).equals("plan.again")));
    assertEquals("Window", demoBar.getMenu(demoBar.getMenuCount() - 2).getText());
    assertFalse(
        realItems.stream()
            .anyMatch(item -> Set.of("plan.show", "agent.review").contains(id(item))));
    assertFalse(
        demoItems.stream()
            .anyMatch(item -> Set.of("plan.show", "agent.review").contains(id(item))));
  }

  private static void assertEditMenu(JMenuBar realBar, List<JMenuItem> realItems) {
    var edit =
        ownerOf(
            realBar,
            realItems.stream()
                .filter(item -> id(item).equals("edit.undo"))
                .findFirst()
                .orElseThrow());
    assertEquals("Edit", edit.getText());
    assertEquals(1, realItems.stream().filter(item -> id(item).equals("edit.undo")).count());
    assertEquals(1, realItems.stream().filter(item -> id(item).equals("edit.redo")).count());
    assertFalse(
        realItems.stream()
            .anyMatch(item ->
                Set.of(
                        "edit.undo-workspace-edit",
                        "edit.redo-workspace-edit",
                        "proposal.undo-accept")
                    .contains(id(item))));
    var rename =
        realItems.stream()
            .filter(item -> id(item).equals("edit.rename-element"))
            .findFirst()
            .orElseThrow();
    assertEquals("Edit", ownerOf(realBar, rename).getText());
    assertEquals("Rename element…", rename.getText());
    assertEquals(Actions.get("edit.rename-element").keyStroke(), rename.getAccelerator());
  }

  private static void assertDemoDispatch(RecordingContext demoContext, List<JMenuItem> demoItems) {
    var expected = demoItems.stream().filter(JMenuItem::isEnabled).map(MenuBarsTest::id).toList();
    demoItems.forEach(JMenuItem::doClick);
    assertEquals(expected, demoContext.ran);
  }

  private static void assertMenuHoverKeepsStatus(
      RecordingContext realContext, List<JMenuItem> realItems) {
    var commandItem =
        realItems.stream()
            .filter(item -> Actions.get(id(item)).command() != null)
            .findFirst()
            .orElseThrow();
    realContext.status("Existing status.");
    commandItem.getModel().setArmed(true);
    assertEquals(
        "Existing status.",
        realContext.status,
        "Moving through menus must not overwrite the last outcome with a command template.");
    commandItem.getModel().setArmed(false);
  }

  @Test
  void undoAndRedoKeepTheirRegistryNamesWhileAvailabilityChanges() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      var editor = new RSyntaxTextArea("before");
      editor.discardAllEdits();
      var bar = MenuBars.build(context, () -> editor);
      for (var entry : Map.of("edit.undo", "Undo", "edit.redo", "Redo").entrySet()) {
        var item =
            actionItems(bar).stream()
                .filter(candidate -> entry.getKey().equals(id(candidate)))
                .findFirst()
                .orElseThrow();
        var menu = ownerOf(bar, item);
        assertEquals("Edit", menu.getText());
        assertFalse(item.isEnabled());
        assertEquals(entry.getValue(), item.getText());
        assertEquals(
            "Nothing to " + entry.getValue().toLowerCase(Locale.ROOT) + ".", item.getToolTipText());
      }
      editor.append(" after");
      var undo = find(bar, "edit.undo");
      var redo = find(bar, "edit.redo");
      var edit = ownerOf(bar, undo);
      for (var item : List.of(undo, redo)) {
        select(edit);
        assertTrue(item.isEnabled());
        assertEquals(Actions.get(id(item)).name(), item.getText());
        assertEquals(Actions.get(id(item)).keyStroke(), item.getAccelerator());
        item.doClick();
      }
      assertEquals("before after", editor.getText());
      assertTrue(context.ran.isEmpty());
    });
  }

  @Test
  void viewListsThePreviewModesAndProfileInBothKindsOfSite() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (boolean demo : new boolean[] {false, true}) {
        var bar = MenuBars.build(new RecordingContext(demo));
        var modeItems =
            actionItems(bar).stream().filter(item -> id(item).startsWith("scene.mode-")).toList();
        var viewModes =
            modeItems.stream()
                .filter(item -> ownerOf(bar, item).getText().equals("Preview"))
                .toList();
        assertEquals(
            List.of(
                "scene.mode-3d",
                "scene.mode-plan",
                "scene.mode-elevation",
                "scene.mode-render",
                "scene.mode-profile"),
            viewModes.stream().map(MenuBarsTest::id).toList());
        assertEquals(
            List.of("3D", "Top", "Side", "Render", "Profile"),
            viewModes.stream().map(JMenuItem::getText).toList());
      }
    });
  }

  @Test
  void openingMenuRefreshesAvailabilityAndDisabledItemsDoNotDispatch() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      var bar = MenuBars.build(context);
      var item = actionItems(bar).stream().findFirst().orElseThrow();
      var owner = ownerOf(bar, item);
      var actionId = id(item);
      context.unavailable.put(actionId, "Unavailable for this workspace.");
      select(owner);
      assertFalse(item.isEnabled());
      assertEquals("Unavailable for this workspace.", item.getToolTipText());
      item.doClick();
      assertTrue(context.ran.isEmpty());

      context.unavailable.remove(actionId);
      select(owner);
      assertTrue(item.isEnabled());
      assertNull(item.getToolTipText());
      item.doClick();
      assertEquals(List.of(actionId), context.ran);
    });
  }

  @Test
  void aChangeOfAvailabilityReachesItemsWhileNoMenuIsOpen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      var bar = MenuBars.build(context);
      bar.addNotify();
      try {
        var item = actionItems(bar).stream().findFirst().orElseThrow();
        assertTrue(item.isEnabled());
        context.unavailable.put(id(item), "Not now.");
        // No menu has opened, so nothing has read the new reason yet.
        assertTrue(item.isEnabled());
        context.changed();
        assertFalse(item.isEnabled());
        assertEquals("Not now.", item.getToolTipText());

        context.unavailable.remove(id(item));
        context.changed();
        assertTrue(item.isEnabled());
      } finally {
        bar.removeNotify();
      }
      assertEquals(0, context.listeners.size(), "a bar that leaves its window stops listening");
    });
  }

  @Test
  void reinstallingAppMenuKeepsOneUndoHookPerFocusManager() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var first = new MenuKeyboard();
      try {
        verifyAppMenuUndo(first);
        verifyAppMenuUndo(new MenuKeyboard());
        KeyboardFocusManager.setCurrentKeyboardFocusManager(first);
        MenuBars.installNativeAppMenu();
        first.assertHooks();
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  private static void verifyAppMenuUndo(MenuKeyboard keyboard) {
    KeyboardFocusManager.setCurrentKeyboardFocusManager(keyboard);
    MenuBars.installNativeAppMenu();
    MenuBars.installNativeAppMenu();
    keyboard.assertHooks();

    var field = new JTextField();
    keyboard.focus(field);
    field.replaceSelection("platform");
    var undo = Actions.get("edit.undo").keyStroke();
    assertEquals("edit.undo", field.getInputMap(JComponent.WHEN_FOCUSED).get(undo));
    assertTrue(
        SwingUtilities.processKeyBindings(
            new KeyEvent(
                field, KeyEvent.KEY_PRESSED, 0, undo.getModifiers(), undo.getKeyCode(), 'z')));
    assertEquals("", field.getText());
  }

  private static final class MenuKeyboard extends DefaultKeyboardFocusManager {
    void focus(JTextField field) {
      firePropertyChange("focusOwner", null, field);
    }

    void assertHooks() {
      assertEquals(1, getPropertyChangeListeners("focusOwner").length);
      var dispatchers = getKeyEventDispatchers();
      assertEquals(StudioAction.MAC ? 1 : 0, dispatchers == null ? 0 : dispatchers.size());
    }
  }

  @Test
  void editMenuUsesTheFocusedWindowAndNeverFallsBackToTheWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      var editor = new RSyntaxTextArea("design text");
      var field = new JTextField("old");
      MenuBars.installFieldUndo(field);
      field.setCaretPosition(3);
      field.replaceSelection("_road");
      var focused = new Component[] {editor};
      var bar =
          MenuBars.build(
              context,
              () -> MenuBars.focusedComponent(focused[0], editor, component -> component == field),
              true);
      var selectAll = find(bar, "edit.select-all");
      var undo = find(bar, "edit.undo");
      var redo = find(bar, "edit.redo");
      var edit = ownerOf(bar, undo);
      select(edit);
      assertFalse(selectAll.isEnabled(), "the old focus owner is outside the active dialog");
      assertNull(selectAll.getAccelerator());
      assertFalse(undo.isEnabled());
      assertNull(redo.getAccelerator());

      focused[0] = field;
      select(edit);
      selectAll.doClick();
      assertEquals("old_road", field.getSelectedText());
      assertNull(editor.getSelectedText());
      undo.doClick();
      assertEquals("old", field.getText());
      select(edit);
      redo.doClick();
      assertEquals("old_road", field.getText());
      assertEquals("design text", editor.getText());
      assertTrue(context.ran.isEmpty());
    });
  }

  @Test
  void editMenuKeepsTheOpeningFieldsDraftRedoAfterKeyboardUndo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      var field = new JFormattedTextField();
      field.setText("6");
      FieldHistory.install(field, () -> "6", context::run);
      MenuBars.installFieldUndo(field);
      var other = new JTextField("other");
      MenuBars.installFieldUndo(other);
      var focus = new JTextField[] {field};
      var bar = MenuBars.build(context, () -> focus[0], true);
      var undo = find(bar, "edit.undo");
      var redo = find(bar, "edit.redo");
      var menu = ownerOf(bar, undo);

      select(menu);
      assertTrue(undo.isEnabled());
      assertTrue(redo.isEnabled());
      redo.doClick(0);
      assertEquals(List.of("edit.redo-workspace-edit"), context.ran);
      context.ran.clear();
      context.unavailable.put("edit.redo-workspace-edit", "Nothing to redo in the design.");
      select(menu);
      assertFalse(redo.isEnabled());

      field.setCaretPosition(1);
      field.replaceSelection("0");
      var stroke = Actions.get("edit.undo").keyStroke();
      assertTrue(
          SwingUtilities.processKeyBindings(
              new KeyEvent(
                  field,
                  KeyEvent.KEY_PRESSED,
                  0,
                  stroke.getModifiers(),
                  stroke.getKeyCode(),
                  'z')));
      assertEquals("6", field.getText());

      select(menu);
      assertTrue(undo.isEnabled(), "Undo at the accepted spelling still uses design history");
      assertTrue(redo.isEnabled());
      focus[0] = other;
      redo.doClick(0);
      assertEquals("60", field.getText());
      assertEquals("other", other.getText());
      assertTrue(context.ran.isEmpty());

      select(menu);
      assertFalse(undo.isEnabled());
      assertFalse(redo.isEnabled());
    });
  }

  @Test
  void editTargetsTheFocusedTextFieldInsteadOfTheDesignTab() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      var field = new JTextField("before after");
      var another = new JTextField("leave this alone");
      var focus = new JTextField[] {field};
      var bar = MenuBars.build(context, () -> focus[0]);
      var delete = find(bar, "edit.delete");
      var selectAll = find(bar, "edit.select-all");
      var edit = ownerOf(bar, delete);
      field.select(0, 7);
      another.selectAll();
      select(edit);
      assertTrue(delete.isEnabled());
      delete.doClick();
      assertEquals("after", field.getText());
      assertEquals("leave this alone", another.getText());
      assertFalse(delete.isEnabled(), "no text remains selected");

      focus[0] = another;
      another.setEditable(false);
      select(edit);
      assertFalse(delete.isEnabled());
      assertFalse(find(bar, "edit.cut").isEnabled());
      assertTrue(find(bar, "edit.copy").isEnabled());
      assertTrue(selectAll.isEnabled());
      another.select(0, 0);
      selectAll.doClick();
      assertEquals("leave this alone", another.getSelectedText());

      var password = new JPasswordField("secret");
      password.selectAll();
      focus[0] = password;
      select(edit);
      assertFalse(find(bar, "edit.cut").isEnabled());
      assertFalse(find(bar, "edit.copy").isEnabled());
      assertTrue(delete.isEnabled());
      assertTrue(context.ran.isEmpty());
    });
  }

  @Test
  void themeRadioAndLayerChecksReadTheLatestStateWhenReopened() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = StudioTheme.current();
      try {
        StudioTheme.install(Theme.DARK);
        var context = new RecordingContext(false);
        context.selected.addAll(List.of("scene.toggle-plan", "scene.mode-3d"));
        var bar = MenuBars.build(context);
        var dark = find(bar, "view.theme-dark");
        var light = find(bar, "view.theme-light");
        var hc = find(bar, "view.theme-hc");
        var theme = ownerOf(bar, dark);
        assertTrue(dark instanceof JRadioButtonMenuItem && dark.isSelected());
        assertFalse(light.isSelected());

        StudioTheme.switchTo(Theme.LIGHT);
        select(theme);
        assertFalse(dark.isSelected());
        assertTrue(light.isSelected());
        assertFalse(hc.isSelected());

        var layers = ownerOf(bar, find(bar, "scene.toggle-plan"));
        assertEquals("Show", layers.getText());
        assertEquals(
            List.of("World", "Design", "Plan changes", "Finding markers", "Outlines"),
            Arrays.stream(layers.getMenuComponents())
                .filter(JCheckBoxMenuItem.class::isInstance)
                .map(part -> ((JCheckBoxMenuItem) part).getText())
                .toList());
        var plan = find(bar, "scene.toggle-plan");
        var findings = find(bar, "scene.toggle-findings");
        assertTrue(plan.isSelected());
        assertFalse(findings.isSelected());
        findings.doClick();
        assertTrue(findings.isSelected());
        context.selected.remove("scene.toggle-plan");
        select(layers);
        assertFalse(plan.isSelected());
        assertTrue(findings.isSelected());

        var scene = find(bar, "scene.mode-3d");
        var top = find(bar, "scene.mode-plan");
        assertTrue(scene instanceof JRadioButtonMenuItem && scene.isSelected());
        top.doClick();
        assertFalse(scene.isSelected());
        assertTrue(top.isSelected());
      } finally {
        StudioTheme.install(previous);
      }
    });
  }

  @Test
  void viewGroupsPanesPreviewAndLayoutInAFixedOrder() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      registerOutOfMenuOrder(context);
      var view = topMenu(MenuBars.build(context), "View");
      assertViewStructure(view);
      assertEquals(List.of("run.cancel", "run.clear-finished"), structure(submenu(view, "Run")));
      assertPreviewStructure(submenu(view, "Preview"));
      var layout = submenu(view, "Layout");
      assertTrue(layout.isVisible());
      assertLayoutStructure(layout);

      // A dock action registered after the bar was built joins its group when View opens.
      context.layer.register(
          SiteActions.SiteAction.of("pane.dock", "Dock", () -> {}).inMenu("Layout"));
      select(view);
      assertEquals(List.of("pane.float", "pane.dock"), structure(layout).subList(5, 7));

      var paths = MenuBars.actionPaths(context);
      assertEquals("View", paths.get("studio.explore"));
      assertEquals("View › Run", paths.get("run.cancel"));
      assertEquals("View › Layout", paths.get("pane.float"));
      assertEquals("View › Preview › Show", paths.get("scene.toggle-annotations"));
      assertEquals("View › Preview › 3D camera", paths.get("camera.reset"));
      assertEquals("View › Preview › Render camera", paths.get("render.reset-camera"));
    });
  }

  /// Registers layer actions out of menu order, as the dock and the desk do, so the menu has to
  /// order them.
  private static void registerOutOfMenuOrder(RecordingContext context) {
    for (var id :
        List.of(
            "window.save-layout",
            "pane.float",
            "studio.layouts",
            "view.workspace-labels",
            "studio.source",
            "extension.arrange")) {
      context.layer.register(
          SiteActions.SiteAction.of(id, "Layout " + id, () -> {}).inMenu("Layout"));
    }
    for (var id : List.of("studio.explore", "studio.outline")) {
      context.layer.register(SiteActions.SiteAction.of(id, "View " + id, () -> {}).inMenu("View"));
    }
  }

  /// The View menu's own rows: panes, then pane options, the preview and layout submenus, and the
  /// window's display choices, with extension rows last.
  private static void assertViewStructure(JMenu view) {
    assertEquals(
        List.of(
            "view.site",
            "view.inspector",
            "view.review",
            "view.plan",
            "view.agent",
            "view.annotations",
            "studio.explore",
            "view.runs",
            "view.findings",
            "view.profile-panel",
            "view.3d",
            "view.editor",
            "› Run",
            "view.material",
            "-",
            "view.pin-inspector",
            "view.inspector-follow",
            "› Inspector",
            "-",
            "› Preview",
            "› Layout",
            "-",
            "kit.switch-view",
            "view.soft-wrap-source",
            "view.show-commands",
            "› Theme",
            "window.full-screen",
            "-",
            "studio.outline"),
        structure(view));
  }

  private static void assertLayoutStructure(JMenu layout) {
    assertEquals(
        List.of(
            "studio.layouts",
            "studio.source",
            "-",
            "window.save-layout",
            "-",
            "pane.float",
            "-",
            "view.workspace-labels",
            "-",
            "extension.arrange"),
        structure(layout));
  }

  /// The order the lead asked for in View › Preview and its Show submenu.
  private static void assertPreviewStructure(JMenu preview) {
    assertEquals(
        List.of(
            "scene.mode-3d",
            "scene.mode-plan",
            "scene.mode-elevation",
            "scene.mode-render",
            "scene.mode-profile",
            "› Show",
            "› Plan changes",
            "view.overlay-layers",
            "view.pick-overlay-item",
            "view.pick-profile-marker",
            "-",
            "view.zoom-in",
            "view.zoom-out",
            "view.zoom-reset",
            "view.show-selection",
            "view.reveal-selection",
            "view.restore-reveal",
            "-",
            "scene.toggle-see-through",
            "scene.see-through-selection",
            "view.nearest-design-layer",
            "view.nearest-changed-layer",
            "-",
            "scene.show-finding",
            "scene.select-at-target",
            "scene.next-shape",
            "scene.previous-shape",
            "view.copy-position",
            "-",
            "› 3D camera",
            "› Render camera",
            "-",
            "scene.choose-assets",
            "view.show-new-elements",
            "view.dismiss-new-elements"),
        structure(preview));
    assertEquals(
        List.of(
            "scene.toggle-world",
            "scene.toggle-design",
            "scene.toggle-plan",
            "scene.toggle-findings",
            "scene.toggle-outlines",
            "-",
            "scene.toggle-annotations",
            "annotations.toggle-through-terrain"),
        structure(submenu(preview, "Show")));
    assertEquals(
        List.of(
            "scene.show-before",
            "scene.show-after",
            "scene.show-split",
            "scene.flip-plan",
            "-",
            "scene.next-change",
            "scene.previous-change",
            "-",
            "scene.toggle-highlight"),
        structure(submenu(preview, "Plan changes")));
  }

  @Test
  void layoutHidesUntilTheLayerPlacesAnActionInIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new RecordingContext(false);
      var view = topMenu(MenuBars.build(context), "View");
      var layout = submenu(view, "Layout");
      assertFalse(layout.isVisible());
      context.layer.register(
          SiteActions.SiteAction.of("pane.close", "Close", () -> {}).inMenu("Layout"));
      select(view);
      assertTrue(layout.isVisible());
      assertEquals(List.of("pane.close"), structure(layout));
    });
  }

  @Test
  void agentHoldsOnlyAgentWorkAndTheMovedCommandsHaveGroupsOfTheirOwn() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var bar = MenuBars.build(new RecordingContext(false));
      assertTrue(
          structure(topMenu(bar, "Agent")).stream()
              .allMatch(id ->
                  id.equals("-")
                      || id.startsWith("agent.")
                      || id.startsWith("proposal.")
                      || id.startsWith("review.")));
      assertGroup(
          topMenu(bar, "File"), "file.reload", List.of("checkpoint.save", "checkpoint.recover"));
      assertGroup(
          topMenu(bar, "Plan"), "plan.render", List.of("solve.out-of-date", "job.preview-result"));
      assertGroup(
          topMenu(bar, "Edit"),
          "edit.rename-element",
          List.of("annotations.add-by-click", "annotations.add-box", "annotations.add-at"));

      // A demo window hides every agent command, so it has no Agent menu, and keeps the moved
      // commands it could use before.
      var demo = MenuBars.build(new RecordingContext(true));
      assertFalse(
          IntStream.range(0, demo.getMenuCount())
              .anyMatch(i -> demo.getMenu(i).getText().equals("Agent")));
      assertTrue(structure(topMenu(demo, "File")).contains("checkpoint.recover"));
      // A demo has no kit of its own to make or change, so neither menu offers to.
      assertFalse(structure(topMenu(demo, "File")).contains("kit.new"));
      assertFalse(structure(topMenu(demo, "Edit")).contains("› Kit"));
      assertEquals(
          List.of(
              "plan.repeat",
              "-",
              "solve.out-of-date",
              "-",
              "plan.show-history",
              "plan.show-in-preview"),
          structure(topMenu(demo, "Plan")));
    });
  }

  /// The group that follows `after` in a menu is exactly `group`, with separators on both sides.
  private static void assertGroup(JMenu menu, String after, List<String> group) {
    var parts = structure(menu);
    int start = parts.indexOf(after) + 1;
    var expected = new ArrayList<String>();
    expected.add("-");
    expected.addAll(group);
    expected.add("-");
    assertEquals(expected, parts.subList(start, start + group.size() + 2), menu.getText());
  }

  /// A menu's direct children: action ids, `-` for a separator and `› title` for a submenu.
  private static List<String> structure(JMenu menu) {
    var parts = new ArrayList<String>();
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JMenu submenu) parts.add("› " + submenu.getText());
      else if (part instanceof JMenuItem item) parts.add(id(item));
      else parts.add("-");
    }
    return parts;
  }

  private static JMenu topMenu(JMenuBar bar, String title) {
    return IntStream.range(0, bar.getMenuCount())
        .mapToObj(bar::getMenu)
        .filter(menu -> menu.getText().equals(title))
        .findFirst()
        .orElseThrow();
  }

  private static JMenu submenu(JMenu parent, String title) {
    for (var part : parent.getMenuComponents()) {
      if (part instanceof JMenu menu && menu.getText().equals(title)) return menu;
    }
    throw new AssertionError("Missing submenu " + title);
  }

  private static JMenuItem find(JMenuBar bar, String actionId) {
    return actionItems(bar).stream()
        .filter(item -> actionId.equals(id(item)))
        .findFirst()
        .orElseThrow();
  }

  private static void verifyRegistryItems(List<JMenuItem> items) {
    Set<String> seen = new HashSet<>();
    for (var item : items) {
      var id = id(item);
      assertNotNull(id);
      assertTrue(seen.add(id), "duplicate menu action " + id);
      var action = Actions.get(id);
      assertEquals(id, item.getClientProperty("studio.actionId"));
      if (!(item instanceof JCheckBoxMenuItem)) {
        assertEquals(
            id.equals("app.quit") && !StudioAction.MAC ? "Exit" : action.name(), item.getText());
      }
      // A render camera key acts only on the focused render image, so its item shows the key in
      // the tooltip and carries no accelerator.
      assertEquals(
          KeyBindings.renderShortcut(id) ? null : action.keyStroke(), item.getAccelerator());
    }
  }

  private static List<JMenuItem> actionItems(JMenuBar bar) {
    var items = new ArrayList<JMenuItem>();
    for (int index = 0; index < bar.getMenuCount(); index++) {
      collect(bar.getMenu(index), items);
    }
    return items;
  }

  private static void collect(JMenu menu, List<JMenuItem> items) {
    if (menu == null) {
      return;
    }
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item == null) {
        continue;
      }
      if (id(item) != null) {
        items.add(item);
      }
      if (item instanceof JMenu submenu) {
        collect(submenu, items);
      }
    }
  }

  private static JMenu ownerOf(JMenuBar bar, JMenuItem target) {
    for (int index = 0; index < bar.getMenuCount(); index++) {
      var owner = ownerOf(bar.getMenu(index), target);
      if (owner != null) {
        return owner;
      }
    }
    throw new AssertionError("Menu item has no owner");
  }

  private static JMenu ownerOf(JMenu menu, JMenuItem target) {
    if (menu == null) {
      return null;
    }
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item == target) {
        return menu;
      }
      if (item instanceof JMenu submenu) {
        var owner = ownerOf(submenu, target);
        if (owner != null) {
          return owner;
        }
      }
    }
    return null;
  }

  private static void select(JMenu menu) {
    for (var listener : menu.getMenuListeners()) {
      listener.menuSelected(new MenuEvent(menu));
    }
  }

  private static String id(JMenuItem item) {
    return item == null ? null : (String) item.getClientProperty("studio.actionId");
  }

  private static final class RecordingContext implements ActionContext {
    private final boolean demo;
    private final Map<String, String> unavailable = new HashMap<>();
    private final List<String> ran = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private final SiteActions layer = new SiteActions();
    private String status;

    private RecordingContext(boolean demo) {
      this.demo = demo;
    }

    @Override
    public void run(String id) {
      ran.add(id);
      if (id.startsWith("scene.mode-")) {
        selected.removeIf(candidate -> candidate.startsWith("scene.mode-"));
        selected.add(id);
      } else if (id.startsWith("scene.toggle-") && !selected.add(id)) {
        selected.remove(id);
      }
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
    public boolean isActionSelected(String id) {
      return selected.contains(id);
    }

    @Override
    public boolean hasOpenTab() {
      return true;
    }

    @Override
    public String unavailableReason(String id) {
      return unavailable.get(id);
    }

    @Override
    public boolean demo() {
      return demo;
    }

    @Override
    public SiteActions siteActions() {
      return layer;
    }

    @Override
    public List<String> viewPaneActions() {
      return List.of(
          "view.site",
          "view.inspector",
          "view.review",
          "view.plan",
          "view.agent",
          "view.annotations",
          "view.3d",
          "studio.explore",
          "view.runs",
          "view.editor");
    }

    private final List<Runnable> listeners = new ArrayList<>();

    @Override
    public Runnable onAvailabilityChanged(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    private void changed() {
      for (var listener : List.copyOf(listeners)) listener.run();
    }
  }
}
