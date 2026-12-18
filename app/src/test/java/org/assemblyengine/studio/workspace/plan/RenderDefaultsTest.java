package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.assemblyengine.studio.workspace.command.ArchiveSelection;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.FileBrowser;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.assemblyengine.studio.workspace.preview.SceneAssets;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The unified render form: one view or every view of the plan the site names first.
class RenderDefaultsTest {
  private static final String PLAN = "p-aaaaaaaaaaaaaaaa";
  private static final List<String> VIEWS = List.of("iso", "top", "side");
  @TempDir Path site;
  // A servers file is machine-local and never in the site, so it has a folder of its own.
  @TempDir Path machine;

  private PlanInspection.Result manifest() {
    return new PlanInspection.Result(
        PlanInspection.Status.UNVERIFIED,
        "unverified",
        new PlanInspection.Manifest(PLAN, false, 1, null, VIEWS));
  }

  private CommandDefaults defaults(Path archive) {
    return new CommandFixture(site)
        .plans(List.of(PLAN, "p-bbbbbbbbbbbbbbbb"), PLAN)
        .views(Map.of(PLAN, VIEWS))
        .servers(machine.resolve("servers.json"), List.of(), "")
        .archive(archive == null ? "" : archive.toString())
        .build();
  }

  private RenderAllPanel panel(Path archive) {
    return preparedPanel(defaults(archive));
  }

  private RenderAllPanel preparedPanel(CommandDefaults defaults) {
    return preparedPanel(defaults, null);
  }

  private RenderAllPanel preparedPanel(CommandDefaults defaults, SceneAssets shared) {
    var panel =
        new RenderAllPanel(
            site,
            () -> {},
            (path, id) -> manifest(),
            commands -> {
              throw new AssertionError("nothing may run");
            });
    if (shared != null) panel.shareArchiveChoice(shared);
    LocalCommandPanel.withEngine(
        panel, WorkspaceEngine.fixed(new Engine(site.resolve("ae").toAbsolutePath().normalize())));
    LocalCommandPanel.withDefaults(panel, defaults);
    return panel;
  }

  private static void await(java.util.function.BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var value = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() -> value.set(condition.getAsBoolean()));
      if (value.get()) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for panel state");
  }

  private String expected(String view, String assets, String image) {
    return CommandConfirmation.commands(
        List.of(
            RenderGeneration.invocation(site.resolve("ae"), site, PLAN, assets, view, image)
                .with(new Engine(site.resolve("ae").toAbsolutePath().normalize()))));
  }

  @Test
  void theFirstPlanAndRememberedArchiveFillTheFormAndAllViewsLoad() throws Exception {
    var archive = site.resolve("assets.zip").toAbsolutePath().normalize();
    var panel = new AtomicReference<RenderAllPanel>();
    SwingUtilities.invokeAndWait(() -> panel.set(panel(archive)));
    try {
      await(() -> Buttons.acts((JButton) find(panel.get(), "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        assertEquals(PLAN, ((JTextField) find(p, "renderAllPlan")).getText());
        assertEquals(archive.toString(), ((JTextField) find(p, "renderAllAssets")).getText());
        @SuppressWarnings("unchecked")
        var view = (JComboBox<String>) find(p, "renderAllView");
        assertEquals("All views", view.getSelectedItem());
        assertEquals(4, view.getItemCount());
        for (int index = 0; index < VIEWS.size(); index++) {
          var part = index == 0 ? "renderAll" : "renderAllCommand" + (index + 1);
          var preview = ((JTextArea) find(p, part + "Preview")).getText();
          assertEquals(expected(VIEWS.get(index), archive.toString(), "change"), preview);
        }
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void pickingOneViewPreviewsExactlyThatCommand() throws Exception {
    var archive = site.resolve("assets.zip").toAbsolutePath().normalize();
    var panel = new AtomicReference<RenderAllPanel>();
    SwingUtilities.invokeAndWait(() -> panel.set(panel(archive)));
    try {
      await(() -> Buttons.acts((JButton) find(panel.get(), "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        @SuppressWarnings("unchecked")
        var view = (JComboBox<String>) find(p, "renderAllView");
        view.setSelectedItem("top");
        @SuppressWarnings("unchecked")
        var image = (JComboBox<String>) find(p, "renderAllImage");
        image.setSelectedItem("before");
        var preview = ((JTextArea) find(p, "renderAllPreview")).getText();
        assertEquals(expected("top", archive.toString(), "before"), preview);
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void archiveApprovalUpdatesTheReviewedCommandAndCancelLeavesTheChoiceAlone() throws Exception {
    Files.createDirectories(site.resolve(".ae/plans").resolve(PLAN));
    var preferences = new StudioPreferences(machine.resolve("preferences.properties"));
    var initial = CommandTestHooks.loadDefaults(site, preferences, null, null, null, null);
    var first = archive("First pack");
    var second = archive("Second pack");
    initial.files().archives().save(second);
    var later = CommandTestHooks.loadDefaults(site, preferences, null, null, null, null);
    var choices =
        new ArrayDeque<>(List.of(Optional.of(first), Optional.<Path>empty(), Optional.of(second)));
    var folders = new ArrayList<Path>();
    var panel =
        SwingTestSignals.onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var p = preparedPanel(initial);
          p.archiveBrowser(archiveChooser(choices, folders));
          return p;
        });
    try {
      await(() ->
          ((javax.swing.text.JTextComponent) find(panel, "renderAllDiscovery"))
              .getText()
              .contains("3 saved"));
      SwingUtilities.invokeAndWait(() -> {
        var choose = (JButton) find(panel, "renderAllAssetsChoose");
        var run = (JButton) find(panel, "renderAllRun");
        BlockedButtons.assertInert(run);
        assertTrue(choose.isVisible() && Buttons.acts(choose));
        choose.doClick(0);
      });
      await(() -> Buttons.acts((JButton) find(panel, "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> {
        assertArchiveCommand(panel, first);
        panel.refreshDefaults(later);
        var choose = (JButton) find(panel, "renderAllAssetsChoose");
        choose.doClick(0);
        assertArchiveCommand(panel, first);
        choose.doClick(0);
      });
      await(() -> Buttons.acts((JButton) find(panel, "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> assertArchiveCommand(panel, second));
      assertEquals(Optional.of(second), initial.files().archives().read());
      assertEquals(3, folders.size());
      assertNull(folders.getFirst());
      assertEquals(List.of(first.getParent(), first.getParent()), folders.subList(1, 3));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void aFailedSiteSaveLeavesTheReviewedCommandRunnableAndCanBeRetried() throws Exception {
    var archive = archive("Chosen pack");
    var blocked = Files.writeString(machine.resolve("blocked-settings"), "not a directory");
    var store = new AssetArchiveStore(blocked.resolve("site.txt"));
    var choices = new ArrayDeque<>(List.of(Optional.of(archive)));
    var owners =
        SwingTestSignals.onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var assets =
              PreviewTestHooks.sceneAssets(
                  site, store, GameAssets.in(null), () -> {}, (setting, problem) -> {});
          var panel = preparedPanel(defaults(null), assets);
          panel.archiveBrowser(archiveChooser(choices, new ArrayList<>()));
          ((JButton) find(panel, "renderAllAssetsChoose")).doClick(0);
          return new ArchiveForm(assets, panel);
        });
    var panel = owners.panel();
    try {
      await(() ->
          find(panel, "renderAllRetryArchiveSave") != null
              && Buttons.acts((JButton) find(panel, "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> assertArchiveCommand(panel, archive));
      assertTrue(store.read().isEmpty());

      Files.delete(blocked);
      SwingUtilities.invokeAndWait(
          () -> ((JButton) find(panel, "renderAllRetryArchiveSave")).doClick(0));
      assertEquals(Optional.of(archive), store.read());
      SwingUtilities.invokeAndWait(() -> {
        assertNull(find(panel, "renderAllRetryArchiveSave"));
        assertArchiveCommand(panel, archive);
      });
      assertTrue(choices.isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(owners::close);
    }
  }

  @Test
  void changingToAnOlderPlanRetainsTheReviewedPathAndAllowsAnExplicitCompatibleArchive()
      throws Exception {
    var oldPlan = "p-bbbbbbbbbbbbbbbb";
    var current = planForGame(PLAN, "1.20.1");
    var older = planForGame(oldPlan, "1.19");
    var currentArchive = archive("Current pack", "1.20.1");
    var oldArchive = archive("Older pack", "1.19");
    var store = new AssetArchiveStore(machine.resolve("asset-archives/site.txt"));
    store.save(currentArchive);
    var owners =
        SwingTestSignals.onEdt(() -> {
          var assets =
              PreviewTestHooks.sceneAssets(
                  site, store, GameAssets.in(null), () -> {}, (setting, problem) -> {});
          PreviewTestHooks.checkGameWith(
              assets,
              () ->
                  new SceneAssets.GameCheck(
                      () -> new ArchiveSelection.BlockListGame("1.20.1", false), () -> true));
          var panel =
              new RenderAllPanel(
                  site,
                  () -> {},
                  (root, id) -> id.equals(PLAN) ? current : older,
                  commands -> fail("Changing the reviewed plan must not run a command"));
          panel.shareArchiveChoice(assets);
          LocalCommandPanel.withEngine(
              panel, WorkspaceEngine.fixed(new Engine(site.resolve("ae"))));
          LocalCommandPanel.withDefaults(panel, defaults(null));
          panel.archiveBrowser(
              archiveChooser(
                  new ArrayDeque<>(List.of(Optional.of(oldArchive))), new ArrayList<>()));
          return new ArchiveForm(assets, panel);
        });
    var panel = owners.panel();
    try {
      await(() -> Buttons.acts((JButton) find(panel, "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> {
        assertArchiveCommand(panel, currentArchive);
        ((JComboBox<?>) find(panel, "renderAllPlanPicker")).setSelectedItem(oldPlan);
      });
      await(() ->
          ((Prose) find(panel, "renderAllArchiveHint")).getText().contains("saved plan uses 1.19"));
      SwingUtilities.invokeAndWait(() -> {
        BlockedButtons.assertInert((JButton) find(panel, "renderAllRun"));
        assertEquals(
            currentArchive.toString(),
            ((JLabel) find(panel, "renderAllAssetsDisplay")).getToolTipText());
        ((JButton) find(panel, "renderAllAssetsChoose")).doClick(0);
      });
      await(() -> Buttons.acts((JButton) find(panel, "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> {
        var reviewed = panel.invocations().getFirst().arguments();
        assertEquals(oldPlan, reviewed.get(2));
        assertEquals(oldArchive.toString(), reviewed.get(4));
        var hint = ((Prose) find(panel, "renderAllArchiveHint")).getText();
        assertTrue(hint.contains("only to this render form"), hint);
        assertEquals(Optional.of(currentArchive), PreviewTestHooks.selected(owners.assets()));
        ((JComboBox<?>) find(panel, "renderAllPlanPicker")).setSelectedItem(PLAN);
      });
      await(() ->
          ((Prose) find(panel, "renderAllArchiveHint"))
              .getText()
              .contains("saved plan uses 1.20.1"));
      SwingUtilities.invokeAndWait(() -> {
        BlockedButtons.assertInert((JButton) find(panel, "renderAllRun"));
        assertEquals(
            oldArchive.toString(),
            ((JLabel) find(panel, "renderAllAssetsDisplay")).getToolTipText());
      });
      assertEquals(Optional.of(currentArchive), store.read());
    } finally {
      SwingUtilities.invokeAndWait(owners::close);
    }
  }

  private PlanInspection.Result planForGame(String id, String game) throws Exception {
    var path =
        Files.createDirectories(site.resolve(".ae/plans").resolve(id)).resolve("registry.json");
    var bytes = ("{\"game\":\"" + game + "\"}").getBytes(StandardCharsets.UTF_8);
    Files.write(path, bytes);
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    return new PlanInspection.Result(
        PlanInspection.Status.UNVERIFIED,
        "test plan",
        new PlanInspection.Manifest(
            id,
            false,
            1,
            new PlanInspection.Provenance(null, null, null, "sha256:" + digest),
            VIEWS));
  }

  private record ArchiveForm(SceneAssets assets, RenderAllPanel panel) {
    void close() {
      panel.close();
      assets.close();
    }
  }

  private void assertArchiveCommand(RenderAllPanel panel, Path archive) {
    var display = (JLabel) find(panel, "renderAllAssetsDisplay");
    var preview = (JTextArea) find(panel, "renderAllPreview");
    assertEquals(archive.getFileName().toString(), display.getText());
    assertEquals(archive.toString(), display.getToolTipText());
    assertEquals("Asset archive: " + archive, display.getAccessibleContext().getAccessibleName());
    assertTrue(Buttons.acts((JButton) find(panel, "renderAllRun")));
    assertEquals(expected(VIEWS.getFirst(), archive.toString(), "change"), preview.getText());
    assertEquals(archive.toString(), panel.invocations().getFirst().arguments().get(4));
  }

  private Path archive(String folder) throws IOException {
    return archive(folder, null);
  }

  private Path archive(String folder, String game) throws IOException {
    var archive = Files.createDirectory(machine.resolve(folder)).resolve("Builder's textures.zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      zip.putNextEntry(new ZipEntry("pack.mcmeta"));
      zip.write(
          "{\"pack\":{\"description\":\"Synthetic test pack\",\"pack_format\":15}}"
              .getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      if (game != null) {
        zip.putNextEntry(new ZipEntry("assembly-assets.json"));
        zip.write(("{\"game\":\"" + game + "\"}").getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
    }
    return archive;
  }

  private static FileBrowser archiveChooser(Deque<Optional<Path>> choices, List<Path> folders) {
    return new FileBrowser() {
      public Optional<Path> folder(Component parent, String title, String result, Path start) {
        return fail("Render needs an archive file");
      }

      public Optional<Path> file(
          Component parent, String title, String result, Path start, String extension) {
        assertEquals("Choose asset archive", title);
        assertEquals("Use asset archive", result);
        assertEquals("zip", extension);
        folders.add(start);
        return choices.removeFirst();
      }
    };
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
