package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.ApplyDryRun;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Plan, dry run and check start from the newest saved choices, and the command they show is the
/// one they would run.
class FormDefaultsTest {
  private static final String MANIFEST = "c".repeat(64);
  private static final String TILE = "a".repeat(64);
  private static final String REGISTRY = "d".repeat(64);
  private static final String PLAN = "p-aaaaaaaaaaaaaaaa";
  @TempDir Path site;
  // A servers file is machine-local and never in the site, so it has a folder of its own.
  @TempDir Path machine;

  @BeforeAll
  static void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private CommandDefaults defaults() {
    return new CommandFixture(site)
        .snapshots(List.of(MANIFEST, TILE), MANIFEST)
        .registries(List.of(REGISTRY), REGISTRY)
        .plans(List.of(PLAN, "p-bbbbbbbbbbbbbbbb"), PLAN)
        .receipts(List.of("r-000000000002", "r-000000000001"), "r-000000000002")
        .rollback(List.of("r-000000000002"))
        .servers(machine.resolve("servers.json"), List.of("sandbox"), "sandbox")
        .build();
  }

  private static <T extends LocalCommandPanel> T prepared(T panel, Path site, CommandDefaults d) {
    LocalCommandPanel.withEngine(
        panel, WorkspaceEngine.fixed(new Engine(site.resolve("ae").toAbsolutePath().normalize())));
    return LocalCommandPanel.withDefaults(panel, d);
  }

  private static String preview(Container root, String prefix) {
    return ((JTextArea) find(root, prefix + "Preview")).getText();
  }

  private static String text(Container root, String name) {
    return ((JTextField) find(root, name)).getText();
  }

  @Test
  void planStartsFromTheWholeSiteManifestAndTheNewestRegistry() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = prepared(new PlanGenerationPanel(site, () -> {}), site, defaults());
      assertEquals(MANIFEST, text(panel, "planGenerationSnapshot"));
      assertEquals(REGISTRY, text(panel, "planGenerationRegistry"));
      assertEquals("", text(panel, "planGenerationStage"));
      var expected =
          PlanGeneration.invocation(site.resolve("ae"), site, MANIFEST, REGISTRY, "")
              .with(new Engine(site.resolve("ae").toAbsolutePath().normalize()));
      assertEquals(
          CommandConfirmation.commands(List.of(expected)), preview(panel, "planGeneration"));
      var details = ((JTextArea) find(panel, "planGenerationArguments")).getText();
      assertTrue(details.startsWith("Engine: "));
      assertTrue(details.endsWith(expected.preview()));
      assertTrue(Buttons.acts((JButton) find(panel, "planGenerationRun")));
      @SuppressWarnings("unchecked")
      var picker = (JComboBox<String>) find(panel, "planGenerationSnapshotPicker");
      assertEquals(List.of(MANIFEST, TILE), items(picker));
      assertFalse(picker.isEditable());
      assertFalse(((JTextField) find(panel, "planGenerationSnapshot")).isEditable());
      panel.close();
    });
  }

  @Test
  void aChoiceMadeByTheUserSurvivesARefreshAndTheListKeepsItsOrder() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = prepared(new PlanGenerationPanel(site, () -> {}), site, defaults());
      @SuppressWarnings("unchecked")
      var picker = (JComboBox<String>) find(panel, "planGenerationSnapshotPicker");
      picker.setSelectedItem(TILE);
      LocalCommandPanel.withDefaults(panel, defaults());
      assertEquals(TILE, text(panel, "planGenerationSnapshot"));
      assertEquals(List.of(MANIFEST, TILE), items(picker));
      panel.close();
    });
  }

  @Test
  void dryRunStartsFromTheFirstPlanAndServerOfTheSite() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          prepared(WorldChangeTestHooks.dryRunPanel(site, null, () -> {}), site, defaults());
      assertEquals(PLAN, text(panel, "applyDryRunPlan"));
      assertEquals("sandbox", text(panel, "applyDryRunServer"));
      var expected =
          ApplyDryRun.invocation(
                  site.resolve("ae"), site, machine.resolve("servers.json"), "sandbox", PLAN)
              .with(new Engine(site.resolve("ae").toAbsolutePath().normalize()));
      assertEquals(CommandConfirmation.commands(List.of(expected)), preview(panel, "applyDryRun"));
      var details = ((JTextArea) find(panel, "applyDryRunArguments")).getText();
      assertTrue(details.startsWith("Engine: "));
      assertTrue(details.endsWith(expected.preview()));
      panel.close();
    });
  }

  @Test
  void checkStartsFromTheNewestReceiptAndTheChosenSnapshot() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = prepared(new CheckEvidencePanel(site, () -> {}), site, defaults());
      assertEquals("r-000000000002", text(panel, "checkEvidenceReceipt"));
      assertEquals(MANIFEST, text(panel, "checkEvidenceSnapshot"));
      var expected =
          CheckEvidence.invocation(
              new Engine(site.resolve("ae").toAbsolutePath().normalize()),
              site,
              "r-000000000002",
              MANIFEST);
      assertEquals(
          CommandConfirmation.commands(List.of(expected)), preview(panel, "checkEvidence"));
      var details = ((JTextArea) find(panel, "checkEvidenceArguments")).getText();
      assertTrue(details.startsWith("Engine: "));
      assertTrue(details.endsWith(expected.preview()));
      panel.close();
    });
  }

  private static List<String> items(JComboBox<String> picker) {
    var items = new java.util.ArrayList<String>();
    for (int i = 0; i < picker.getItemCount(); i++) items.add(picker.getItemAt(i));
    return items;
  }

  private static Component find(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        Component found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
