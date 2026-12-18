package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanMaterials;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class MaterialPanelTest {
  private static PlanCells.Result cells() {
    var content = new PlanCells.Content("minecraft:stone", Map.of(), null);
    return new PlanCells.Result(
        PlanCells.Status.AVAILABLE,
        "Observed",
        List.of(
            new PlanCells.Cell(
                0, 0, 0, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, content)));
  }

  @Test
  void completeCountsAndScopeRemainScrollableInEveryTheme() throws Exception {
    for (var theme : Theme.values()) {
      var panel = new MaterialPanel[1];
      var completed = new CompletableFuture<?>[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel[0] = new MaterialPanel();
        completed[0] = panel[0].showPlan(cells());
      });
      completed[0].get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel[0].text().contains("minecraft:stone: 1"));
        assertTrue(panel[0].text().contains("not item requirements"));
        assertTrue(panel[0].text().contains("Preview filters do not change"));
        panel[0].setSize(300, 480);
        layout(panel[0]);
        var area =
            org.assemblyengine.studio.WorkspaceTestSupport.component(
                panel[0], javax.swing.JTextArea.class);
        var scroll =
            (javax.swing.JScrollPane)
                SwingUtilities.getAncestorOfClass(javax.swing.JScrollPane.class, area);
        assertTrue(scroll.getViewport().getHeight() > 0);
        area.setCaretPosition(area.getDocument().getLength());
        var image = new BufferedImage(300, 480, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        panel[0].paint(graphics);
        graphics.dispose();
        try {
          var output = Path.of("build/screenshots/material-" + theme.name().toLowerCase() + ".png");
          Files.createDirectories(output.getParent());
          ImageIO.write(image, "png", output.toFile());
        } catch (java.io.IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
        panel[0].clear();
      });
    }
  }

  @Test
  void clearedSelectionRejectsLateCountsAndRefusedDataDoesNotShowTotals() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var panel = new MaterialPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] =
          new MaterialPanel(cells -> {
            started.countDown();
            boolean waiting = true;
            while (waiting) {
              try {
                release.await();
                waiting = false;
              } catch (InterruptedException ignored) {
                /* Simulate completion after cancellation. */
              }
            }
            try {
              return PlanMaterials.summarize(cells);
            } finally {
              finished.countDown();
            }
          });
      panel[0].showPlan(cells());
    });
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> panel[0].clear());
    } finally {
      release.countDown();
    }
    assertTrue(finished.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel[0].text().startsWith("Select a plan"));
      assertFalse(panel[0].text().contains("old-plan"));
    });
    var completed = new CompletableFuture<?>[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] = new MaterialPanel();
      completed[0] =
          panel[0].showPlan(
              new PlanCells.Result(PlanCells.Status.LIMIT_EXCEEDED, "Too many cells", List.of()));
    });
    completed[0].get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("This plan has more cells than Studio can count here.", panel[0].text());
      assertFalse(panel[0].canRetry());
    });
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var component : container.getComponents())
      if (component instanceof Container child) layout(child);
  }
}
