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
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.QuickPicker;
import org.junit.jupiter.api.Test;

/// New design file is one registered action, and the File menu, Find action and the keys all run it
/// by its id.
class NewDesignFileActionTest {
  private static final String ID = "file.new-design";

  private static final class Context implements ActionContext {
    final List<String> ran = new ArrayList<>();
    final boolean demo;
    String reason;
    String status;

    Context(boolean demo) {
      this.demo = demo;
    }

    @Override
    public void run(String id) {
      ran.add(id);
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
      return reason;
    }

    @Override
    public boolean demo() {
      return demo;
    }
  }

  @Test
  void theRegistryNamesTheCommandWithAKeyAndNoEngineCommand() {
    var action = Actions.get(ID);
    assertEquals("New design file…", action.name());
    assertEquals(KeyStroke.getKeyStroke("meta N"), KeyStroke.getKeyStroke(action.mac()));
    assertEquals(KeyStroke.getKeyStroke("ctrl N"), KeyStroke.getKeyStroke(action.other()));
    assertNull(action.command(), "creating a local file runs no ae command");
    assertEquals(StudioAction.WorldEffect.NONE, action.worldEffect());
    assertTrue(Actions.visible(ID, false));
    assertFalse(Actions.visible(ID, true), "the recorded demo has no site folder to add to");
  }

  @Test
  void theFileMenuListsItFirstAndRunsIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new Context(false);
      assertEquals("File", MenuBars.actionPaths(context).get(ID));
      var file = MenuBars.build(context).getMenu(0);
      assertEquals("File", file.getText());
      var item = file.getItem(0);
      assertEquals(ID, item.getClientProperty("studio.actionId"));
      assertEquals("New design file…", item.getText());
      assertEquals(Actions.get(ID).keyStroke(), item.getAccelerator());
      item.doClick();
      assertEquals(List.of(ID), context.ran);

      var demo = MenuBars.build(new Context(true)).getMenu(0);
      for (int i = 0; i < demo.getItemCount(); i++) {
        JMenuItem other = demo.getItem(i);
        if (other != null) assertFalse(ID.equals(other.getClientProperty("studio.actionId")));
      }
    });
  }

  @Test
  void findActionFindsItByNameAndRunsIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new Context(false);
      var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
      var search = named(picker, "commandPaletteSearch");
      search.setText("new design file");
      var list = picker.results();
      assertEquals(ID, list.getModel().getElementAt(0).id());
      list.setSelectedIndex(0);
      var choose = search.getActionMap().get("choose");
      choose.actionPerformed(new ActionEvent(search, ActionEvent.ACTION_PERFORMED, "choose"));
      assertEquals(List.of(ID), context.ran);

      // A blocked command says why and does not run.
      context.ran.clear();
      context.reason = "Wait for the agent to finish before creating a design file.";
      var blocked = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
      var blockedSearch = named(blocked, "commandPaletteSearch");
      blockedSearch.setText("new design file");
      blocked.results().setSelectedIndex(0);
      assertEquals(ID, blocked.results().getSelectedValue().id());
      blockedSearch
          .getActionMap()
          .get("choose")
          .actionPerformed(new ActionEvent(blockedSearch, ActionEvent.ACTION_PERFORMED, ""));
      assertTrue(context.ran.isEmpty());
      assertEquals(context.reason, context.status);
    });
  }

  @Test
  void theKeymapBindsItsKeyAndTheShortcutListShowsIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new Context(false);
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      var keys = target.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      assertEquals(ID, keys.get(Actions.get(ID).keyStroke()));
      var bound = target.getActionMap().get(ID);
      assertNotNull(bound);
      bound.actionPerformed(new ActionEvent(target, ActionEvent.ACTION_PERFORMED, ""));
      assertEquals(List.of(ID), context.ran);

      var table = table(HelpDialogs.createShortcutsPanel(context));
      boolean listed = false;
      for (int row = 0; row < table.getRowCount(); row++) {
        if (!"New design file…".equals(table.getValueAt(row, 0))) continue;
        listed = true;
        assertEquals(Actions.get(ID).keyText(), table.getValueAt(row, 1));
      }
      assertTrue(listed, "Keyboard shortcuts lists New design file");

      var demoTarget = new JPanel();
      KeyBindings.install(
          demoTarget, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, new Context(true));
      assertNull(demoTarget.getActionMap().get(ID));
    });
  }

  private static JTextField named(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (child instanceof JTextField field && name.equals(field.getName())) return field;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JTable table(Container root) {
    for (Component child : root.getComponents()) {
      if (child instanceof JTable table) return table;
      if (child instanceof Container nested) {
        var found = table(nested);
        if (found != null) return found;
      }
    }
    return null;
  }
}
