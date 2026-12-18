package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.ServerChoices;
import org.assemblyengine.studio.workspace.command.ServerInputs;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.ApplyDryRunPanel;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerInputsTest {
  @TempDir Path temp;

  @Test
  void everyServerFormUsesFreshMatchesAndOffersRecoveryInsteadOfAnEmptyPicker() throws Exception {
    var site = Files.createDirectory(temp.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site s {}\n");
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    // Studio's own folder, where a site that remembers no file looks. Never the site folder.
    var file =
        Files.createDirectories(preferences.directory()).toRealPath().resolve("servers.json");
    preferences.setServerSelection(temp.resolve("deleted.json"), "main");
    var absent = CommandTestHooks.loadDefaults(site, preferences, null, null, null, null);
    assertNull(absent.serverChoices().configuration());
    Files.writeString(file, configuration(temp.resolve("elsewhere")));
    var noMatch = CommandTestHooks.loadDefaults(site, preferences, null, null, null, null);
    assertEquals(file, noMatch.serverChoices().configuration());
    Files.writeString(file, configuration(site));
    var matched = CommandTestHooks.loadDefaults(site, preferences, null, null, null, null);
    assertEquals("main", matched.serverChoices().preferred());
    Files.delete(file);
    assertNull(
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, null)
            .serverChoices()
            .configuration());

    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var engine = WorkspaceEngine.fixed(new Engine(site.resolve("ae")));
        assertMutationForms(
            site, preferences, engine, absent, noMatch, matched, file, output, theme);
        assertLocalForms(site, preferences, engine, absent, noMatch, matched, file);
      });
    }
  }

  private static void assertMutationForms(
      Path site,
      StudioPreferences preferences,
      WorkspaceEngine engine,
      CommandDefaults absent,
      CommandDefaults noMatch,
      CommandDefaults matched,
      Path file,
      Path output,
      Theme theme) {
    for (var mode : List.of(MutationReview.Mode.APPLY, MutationReview.Mode.ROLLBACK)) {
      var form =
          new MutationPanel(
              site,
              preferences,
              new MutationRuns(),
              mode,
              engine,
              (m, e, s, c, n, id) -> fail("No world command should run"));
      try {
        var recoveries = new ArrayList<ServerInputs.Recovery>();
        form.onServerRecovery(recoveries::add);
        form.refreshDefaults(absent);
        assertBlocked(form, "mutationConfiguration", "mutationReview", "", "Add server…");
        if (mode == MutationReview.Mode.APPLY) {
          assertTrue(find(form, "mutationConfigurationRecovery").isEnabled());
          paint(form, output.resolve("apply-no-servers-" + theme.id() + ".png"));
        }
        form.refreshDefaults(noMatch);
        assertBlocked(
            form,
            "mutationConfiguration",
            "mutationReview",
            file.toString(),
            "Add this site to a server…");
        if (mode == MutationReview.Mode.APPLY) {
          assertTrue(find(form, "mutationConfigurationRecovery").isEnabled());
          paint(form, output.resolve("apply-no-match-" + theme.id() + ".png"));
        }
        form.refreshDefaults(matched);
        assertMatched(form, "mutationServer");
        form.refreshDefaults(noMatch);
        ((JButton) find(form, "mutationConfigurationRecovery")).doClick();
        assertEquals(
            List.of(new ServerInputs.Recovery(file, ServerChoices.Trouble.NOT_LISTED)), recoveries);
      } finally {
        form.close();
      }
    }
  }

  private static void assertLocalForms(
      Path site,
      StudioPreferences preferences,
      WorkspaceEngine engine,
      CommandDefaults absent,
      CommandDefaults noMatch,
      CommandDefaults matched,
      Path file) {
    for (var form :
        List.of(
            WorldChangeTestHooks.dryRunPanel(site, preferences, () -> {}),
            PlanTestHooks.fetchWorldPanel(
                site, preferences, () -> {}, ignored -> fail("No fetch should run")))) {
      var prefix = form instanceof ApplyDryRunPanel ? "applyDryRun" : "fetchWorld";
      CommandTestHooks.attachEngine(form, engine);
      try {
        form.refreshDefaults(absent);
        assertBlocked(form, prefix + "Configuration", prefix + "Run", "", "Add server…");
        form.refreshDefaults(noMatch);
        assertBlocked(
            form,
            prefix + "Configuration",
            prefix + "Run",
            file.toString(),
            "Add this site to a server…");
        form.refreshDefaults(matched);
        assertMatched(form, prefix + "Server");
      } finally {
        form.close();
      }
    }
  }

  private static String configuration(Path site) {
    return "{\"main\":{\"key\":\"abc\",\"port\":25565,\"sandbox\":true,\"sites\":[\""
        + site
        + "\"]}}";
  }

  private static void assertBlocked(
      Container form, String configuration, String command, String path, String recovery) {
    var button = (JButton) find(form, configuration + "Recovery");
    assertEquals(recovery, button.getText());
    assertTrue(visibleIn(form, button));
    var field = (JTextField) find(form, configuration);
    assertFalse(visibleIn(form, field));
    assertEquals(path, field.getText());
    assertFalse(Buttons.acts((JButton) find(form, command)));
  }

  private static void assertMatched(Container form, String server) {
    var picker = (JComboBox<?>) find(form, server + "Picker");
    assertTrue(visibleIn(form, picker));
    assertEquals(1, picker.getItemCount());
    assertEquals("main", picker.getSelectedItem());
  }

  private static boolean visibleIn(Container root, Component component) {
    while (component != root) {
      if (!component.isVisible()) return false;
      component = component.getParent();
    }
    return true;
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container childContainer) {
        var found = find(childContainer, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void paint(JComponent panel, Path output) {
    panel.setSize(panel.getPreferredSize());
    layout(panel);
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    panel.printAll(graphics);
    graphics.dispose();
    try {
      ImageIO.write(image, "png", output.toFile());
    } catch (java.io.IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layout(child);
    }
  }
}
