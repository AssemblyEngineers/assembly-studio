package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shell.WelcomePanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The entry points of the way from a server to a site: the action id, its menu item, its key and
/// the welcome screen's button, which are the same command.
class StartFromServerActionsTest {
  private static final String ID = "file.start-from-server";

  @TempDir Path temp;

  private static final class Recording implements ActionContext {
    final List<String> ran = new ArrayList<>();
    String startUnavailable;

    @Override
    public String unavailableReason(String id) {
      return ID.equals(id) ? startUnavailable : null;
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
    public void status(String text) {}
  }

  @Test
  void theActionIsRegisteredWithAKeyAndRunsNoCommandItself() {
    var action = Actions.get(ID);
    assertEquals("New site from a server…", action.name());
    assertNotNull(action.keyStroke(), "a command with no keyboard path is unfinished");
    assertNotNull(action.mac());
    assertNotNull(action.other());
    assertNull(action.command(), "the commands it runs are shown by the dialog, one at a time");
    assertEquals(StudioAction.WorldEffect.NONE, action.worldEffect());
    assertTrue(
        Actions.all().stream()
            .filter(other -> !other.id().equals(ID) && other.keyStroke() != null)
            .noneMatch(other -> other.keyStroke().equals(action.keyStroke())),
        "no other action has its key");
    // The fetch it leads to has no key of its own beyond the dialog's buttons.
    assertNull(Actions.get("server.fetch-world").keyStroke());
  }

  @Test
  void theMenuItemAndTheKeyRunTheAction() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new Recording();
      JMenuItem item = null;
      var bar = MenuBars.build(context);
      for (int i = 0; i < bar.getMenuCount(); i++) {
        JMenu menu = bar.getMenu(i);
        for (int j = 0; j < menu.getItemCount(); j++) {
          var candidate = menu.getItem(j);
          if (candidate != null && ID.equals(candidate.getClientProperty("studio.actionId"))) {
            item = candidate;
            assertEquals("File", menu.getText());
          }
        }
      }
      assertNotNull(item, "the File menu offers it");
      assertEquals("New site from a server…", item.getText());
      item.doClick();
      assertEquals(List.of(ID), context.ran);

      context.ran.clear();
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
      KeyStroke key = Actions.get(ID).keyStroke();
      var binding = target.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
      assertNotNull(binding, "the key is bound");
      target
          .getActionMap()
          .get(binding)
          .actionPerformed(new ActionEvent(target, ActionEvent.ACTION_PERFORMED, ""));
      assertEquals(List.of(ID), context.ran);
    });
  }

  @Test
  void theWelcomeScreenOffersItAsAButtonOfTheSameAction() throws Exception {
    var actions = new Recording();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel = new WelcomePanel(List.of(), actions);
      var button = find(panel, "startFromServer");
      assertNotNull(button);
      assertTrue(Buttons.acts(button));
      assertEquals(ID, button.getClientProperty("studio.actionId"));
      assertTrue(button.getText().startsWith("New site from a server…"));
      button.doClick();
      assertEquals(List.of(ID), actions.ran);

      actions.startUnavailable = "Choose an engine before fetching a region from a server.";
      panel.refreshActions(true);
      var without = find(panel, "startFromServer");
      assertTrue(
          Buttons.isBlocked((AbstractButton) without),
          "a window without an engine has no live server button");
      assertEquals(actions.startUnavailable, without.getToolTipText());
    });
  }

  private static JButton find(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (child instanceof JButton button && name.equals(button.getName())) return button;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void aWorkspaceWithSettingsOffersItAndOneWithoutSaysWhyNot() throws Exception {
    var folder = Files.createDirectory(temp.resolve("site"));
    Files.writeString(folder.resolve("site.ae"), "site = {}\n");
    var withoutSettings = DemoSite.openLocal(folder);
    var withSettings = DemoSite.openLocal(folder);
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    preferences.setSiteTrust(folder, false);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var unavailable = new WorkspaceView(withoutSettings);
      try {
        var available =
            new WorkspaceView(withSettings, path -> {}, StudioTheme::switchTo, null, preferences);
        try {
          assertNull(available.unavailableReason(ID));
          assertEquals(
              "Studio settings are unavailable, so you can’t start a site from a server.",
              unavailable.unavailableReason(ID));
        } finally {
          available.dispose();
        }
      } finally {
        unavailable.dispose();
      }
    });
  }
}
