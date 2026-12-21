package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.util.UIScale;
import java.util.ArrayList;
import java.util.List;
import javax.swing.DefaultButtonModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.MenuElement;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Right-click menus never offer a command that changes a world: Apply, Roll back and an agent's
/// permission start from the pane that shows what they will do. The rule lives in
/// [ContextMenus#build], so these tests hold it for every such action in the registry rather than
/// for the menus that exist today.
class ContextMenusTest {
  private static final ActionContext CONTEXT =
      new ActionContext() {
        @Override
        public void run(String id) {}

        @Override
        public String commandLine(String id) {
          return null;
        }

        @Override
        public void status(String text) {}
      };

  @Test
  void theRegistryMarksApplyAndRollBackAsWorldChanges() {
    var changes =
        Actions.all().stream().filter(action -> ContextMenus.changesWorld(CONTEXT, action.id()));
    var ids = changes.map(StudioAction::id).toList();
    assertTrue(ids.containsAll(List.of("server.apply", "server.rollback")), ids.toString());
    assertFalse(ContextMenus.changesWorld(CONTEXT, "server.apply-dry-run"));
  }

  @Test
  void noMenuOrSubmenuTakesACommandThatChangesAWorld() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var target = new JPanel();
      for (var action : Actions.all()) {
        if (!ContextMenus.changesWorld(CONTEXT, action.id())) continue;
        var id = action.id();
        assertThrows(
            IllegalArgumentException.class,
            () ->
                ContextMenus.build(
                    "Row", CONTEXT, target, List.of(List.of("file.open-design", id))),
            id);
        var submenu = new ContextMenus.Submenu("More", List.of("view.zoom-reset", id));
        assertThrows(
            IllegalArgumentException.class,
            () ->
                ContextMenus.build(
                    "Row", CONTEXT, target, null, List.of(List.of()), List.of(submenu)),
            id);
      }
    });
  }

  /// The header once was a disabled menu item, which drew the name in the disabled color like a
  /// command that could not run. It is a title: primary text, quiet detail, and no stop for the
  /// arrow keys.
  @Test
  void theHeaderIsATitleTheKeysPassOver() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var menu =
          ContextMenus.titled(
              "Actions for ridge",
              CONTEXT,
              new JPanel(),
              new ContextMenus.Header("ridge", "Cells 6 × 1 × 2"),
              List.of(List.of("view.zoom-reset")),
              List.of());
      var row = (JComponent) menu.getComponent(0);
      assertTrue(menu.getComponent(1) instanceof JPopupMenu.Separator, "a line sets it apart");
      var labels = new ArrayList<JLabel>();
      for (var part : row.getComponents()) if (part instanceof JLabel label) labels.add(label);
      assertEquals("ridge", labels.get(0).getText());
      assertEquals(StudioTheme.color("text-primary"), labels.get(0).getForeground());
      assertTrue(labels.get(0).getFont().isBold(), "the name has title weight");
      assertEquals("Cells 6 × 1 × 2", labels.get(1).getText());
      assertEquals(StudioTheme.color("text-secondary"), labels.get(1).getForeground());
      assertFalse(row.isFocusable());
      for (var element : menu.getSubElements()) assertNotSame(row, element);
      assertEquals("ridge, Cells 6 × 1 × 2", row.getAccessibleContext().getAccessibleName());
      assertEquals(List.of("view.zoom-reset"), ContextMenus.ids(menu));
    });
  }

  /// A menu of two short rows was a narrow strip beside the others.
  @Test
  void aShortMenuIsAsWideAsTheLeastMenuWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var menu =
          ContextMenus.build("Row", CONTEXT, new JPanel(), List.of(List.of("view.zoom-reset")));
      assertTrue(
          menu.getPreferredSize().width >= UIScale.scale(StudioTheme.px("menu-min-width")),
          String.valueOf(menu.getPreferredSize()));
    });
  }

  @Test
  void aHeaderNamesTheSubjectAndASubmenuFollowsTheGroups() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var menu =
          ContextMenus.build(
              "Actions for platform",
              CONTEXT,
              new JPanel(),
              "platform",
              List.of(List.of("scene.mode-3d", "scene.mode-plan"), List.of("view.zoom-reset")),
              List.of(new ContextMenus.Submenu("Show", MenuBars.SHOW_LAYERS)));
      assertEquals("platform", ContextMenus.header(menu));
      assertFalse(menu.getComponent(0) instanceof MenuElement, "the header is not a command");
      assertEquals(
          List.of("scene.mode-3d", "scene.mode-plan", "-", "view.zoom-reset", "-", "Show:"),
          ContextMenus.ids(menu));
      // The view modes are one choice, as in the menu bar.
      var radio = (JRadioButtonMenuItem) menu.getComponent(2);
      assertTrue(((DefaultButtonModel) radio.getModel()).getGroup() != null);
      assertTrue(
          ContextMenus.allIds(menu)
              .containsAll(List.of("scene.toggle-world", "scene.toggle-annotations")));

      assertNull(
          ContextMenus.build("Nothing", CONTEXT, new JPanel(), "platform", List.of(), List.of()),
          "a header alone is not a menu");
    });
  }
}
