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
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanMaterials;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.InspectorGroup;
import org.assemblyengine.studio.ui.Prose;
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

  /// The counts and the block table each sit in a quiet group card, as the Element tab's settings
  /// do, and the note on what the totals mean is help text under them rather than in a card.
  @Test
  void countsAndBlocksSitInGroupCardsWithTheNoteUnderThem() throws Exception {
    var panel = new MaterialPanel[1];
    var completed = new CompletableFuture<?>[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      panel[0] = new MaterialPanel();
      completed[0] = panel[0].showPlan(cells());
    });
    completed[0].get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      var counts = named(panel[0], "recordedMaterialCounts");
      var blocks = (javax.swing.JTable) named(panel[0], "planMaterialBlocks");
      var countsCard = SwingUtilities.getAncestorOfClass(InspectorGroup.class, counts);
      var blocksCard = SwingUtilities.getAncestorOfClass(InspectorGroup.class, blocks);
      assertTrue(countsCard != null && blocksCard != null && countsCard != blocksCard);
      assertTrue(
          blocksCard.isAncestorOf(blocks.getTableHeader()), "the column names head the card");
      assertFalse(((javax.swing.JComponent) counts).isOpaque());
      assertEquals(StudioTheme.color("inspector-group"), blocks.getBackground());
      var note = (javax.swing.JComponent) countsCard.getParent().getComponent(2);
      assertTrue(note instanceof Prose && ((Prose) note).getText().contains("Preview filters"));
      assertTrue(note.isVisible());
    });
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
      assertEquals("Open a plan to see its materials.", panel[0].text());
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

  @Test
  void aPlanCountedButNotListedShowsItsMaterials() throws Exception {
    var tally =
        new PlanCells.Tally(
            102_400, 0, 0, 102_400, 0, 0, 0, Map.of("minecraft:stone", 102_400L), List.of());
    var panel = new MaterialPanel[1];
    var completed = new CompletableFuture<?>[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] = new MaterialPanel();
      completed[0] =
          panel[0].showPlan(
              new PlanCells.Result(
                  PlanCells.Status.LIMIT_EXCEEDED, "Too many to list", List.of(), tally));
    });
    completed[0].get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(panel[0].text().contains("Cells to write: 102400"), panel[0].text());
      var blocks = (javax.swing.JTable) named(panel[0], "planMaterialBlocks");
      assertEquals("minecraft:stone", blocks.getValueAt(0, 0));
      assertEquals(102_400L, blocks.getValueAt(0, 1));
    });
  }

  /// A plan too large to list is still counted, so there is nothing to plan again for.
  @Test
  void onlyUncountedCellsOfferToCreateThePlanAgain() throws Exception {
    var actions =
        new ActionContext() {
          public void run(String id) {}

          public String commandLine(String id) {
            return null;
          }

          public void status(String text) {}

          @Override
          public boolean primaryCommand(String id) {
            return true;
          }
        };
    var tally = new PlanCells.Tally(1, 0, 0, 1, 0, 0, 0, Map.of(), List.of());
    var counted =
        new PlanCells.Result(PlanCells.Status.LIMIT_EXCEEDED, "Too many", List.of(), tally);
    var uncounted = new PlanCells.Result(PlanCells.Status.LIMIT_EXCEEDED, "Too many", List.of());
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel = new MaterialPanel();
      panel.attachActions(actions);
      panel.showPlan(counted);
      assertFalse(named(panel, "materialCreatePlan").isVisible());
      panel.showPlan(uncounted);
      assertTrue(named(panel, "materialCreatePlan").isVisible());
      panel.clear();
    });
  }

  private static java.awt.Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var component : container.getComponents())
      if (component instanceof Container child) layout(child);
  }
}
