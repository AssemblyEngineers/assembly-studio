package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.RenderGeneration;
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
    return new CommandDefaults(
        site,
        List.of(),
        List.of(),
        List.of(PLAN, "p-bbbbbbbbbbbbbbbb"),
        List.of(),
        List.of(),
        Map.of(PLAN, VIEWS),
        Map.of(),
        machine.resolve("servers.json"),
        List.of(),
        "",
        null,
        Map.of(),
        AssetArchiveStore.NONE,
        archive == null ? "" : archive.toString(),
        new InspectorStore(null),
        "",
        "",
        PLAN,
        "");
  }

  private RenderAllPanel panel(Path archive) {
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
    LocalCommandPanel.withDefaults(panel, defaults(archive));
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
  void anAbsentArchiveLeavesRunOffUntilOneIsChosen() throws Exception {
    var panel = new AtomicReference<RenderAllPanel>();
    SwingUtilities.invokeAndWait(() -> panel.set(panel(null)));
    try {
      await(() ->
          ((javax.swing.text.JTextComponent) find(panel.get(), "renderAllDiscovery"))
              .getText()
              .contains("3 saved"));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("", ((JTextField) find(panel.get(), "renderAllAssets")).getText());
        assertFalse(((JButton) find(panel.get(), "renderAllRun")).isEnabled());
        assertNotNull(find(panel.get(), "renderAllAssetsChoose"));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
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
