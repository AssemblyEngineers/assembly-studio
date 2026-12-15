package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
    var panel =
        new RenderAllPanel(
            site,
            () -> {},
            (path, id) -> manifest(),
            commands -> {
              throw new AssertionError("nothing may run");
            });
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
      await(() -> ((JButton) find(panel.get(), "renderAllRun")).isEnabled());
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
      await(() -> ((JButton) find(panel.get(), "renderAllRun")).isEnabled());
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
    var initial = CommandDefaults.load(site, preferences, null, null, null, null);
    var first = archive("First pack");
    var second = archive("Second pack");
    initial.files().archives().save(second);
    var later = CommandDefaults.load(site, preferences, null, null, null, null);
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
        assertFalse(run.isEnabled());
        assertTrue(choose.isVisible() && choose.isEnabled());
        choose.doClick(0);
        assertArchiveCommand(panel, first);
        panel.refreshDefaults(later);
        choose.doClick(0);
        assertArchiveCommand(panel, first);
        choose.doClick(0);
        assertArchiveCommand(panel, second);
      });
      assertEquals(Optional.of(second), initial.files().archives().read());
      assertEquals(3, folders.size());
      assertNull(folders.getFirst());
      assertEquals(List.of(first.getParent(), first.getParent()), folders.subList(1, 3));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private void assertArchiveCommand(RenderAllPanel panel, Path archive) {
    var display = (JLabel) find(panel, "renderAllAssetsDisplay");
    var preview = (JTextArea) find(panel, "renderAllPreview");
    assertEquals(archive.getFileName().toString(), display.getText());
    assertEquals(archive.toString(), display.getToolTipText());
    assertEquals("Asset archive: " + archive, display.getAccessibleContext().getAccessibleName());
    assertTrue(((JButton) find(panel, "renderAllRun")).isEnabled());
    assertEquals(expected(VIEWS.getFirst(), archive.toString(), "change"), preview.getText());
    assertEquals(archive.toString(), panel.invocations().getFirst().arguments().get(4));
  }

  private Path archive(String folder) throws IOException {
    var archive = Files.createDirectory(machine.resolve(folder)).resolve("Builder's textures.zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      zip.putNextEntry(new ZipEntry("pack.mcmeta"));
      zip.write(
          "{\"pack\":{\"description\":\"Synthetic test pack\",\"pack_format\":15}}"
              .getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return archive;
  }

  private static Journey.Browser archiveChooser(Deque<Optional<Path>> choices, List<Path> folders) {
    return new Journey.Browser() {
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
