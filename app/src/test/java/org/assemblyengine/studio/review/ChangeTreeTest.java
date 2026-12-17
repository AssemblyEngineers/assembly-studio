package org.assemblyengine.studio.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.demo.DemoChanges;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.review.ChangeTree.Target;
import org.assemblyengine.studio.review.DesignChanges.Outcome;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChangeTreeTest {
  private static final Path SITE =
      Path.of(System.getProperty("studio.root", ".."))
          .resolve("demo/sites/neotrains-east")
          .toAbsolutePath();

  private static void onEdt(ThrowingRunnable body) throws Exception {
    var failure = new Throwable[1];
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        body.run();
      } catch (Throwable thrown) {
        failure[0] = thrown;
      }
    });
    if (failure[0] instanceof Exception e) throw e;
    if (failure[0] instanceof Error e) throw e;
  }

  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  /// Runs what the tree binds the key to, as pressing it while the tree has focus would. The tree
  /// is not on screen in a test, so the key event itself is never delivered.
  private static void press(ChangeTree list, int keyCode) {
    var tree = list.tree();
    var key = KeyStroke.getKeyStroke(keyCode, 0);
    var name = tree.getInputMap(JComponent.WHEN_FOCUSED).get(key);
    assertNotNull(name, "the tree binds " + key);
    var action = tree.getActionMap().get(name);
    action.actionPerformed(new ActionEvent(tree, ActionEvent.ACTION_PERFORMED, name.toString()));
  }

  private static ChangeTree demo() throws Exception {
    var list = new ChangeTree();
    list.setChanges(DemoChanges.changes(SITE));
    return list;
  }

  @Test
  void listsEachElementWithItsCountsInTheEnginesWords() throws Exception {
    onEdt(() -> {
      var list = demo();
      assertEquals(
          List.of(
              "Changed east_approach 2 cells changed",
              "Removed fence_rent_line 56 cells removed",
              "Changed platform_deck 36 cells added, 18 removed, 60 changed",
              "Added signal_post 3 cells added"),
          list.rowTexts());
      assertEquals(
          "4 elements changed: 1 added, 1 removed, 2 changed, 1 unchanged",
          ((JTextComponent) find(list, "changeTreeSummary")).getText());
    });
  }

  @Test
  void aPendingSolveHasNoCellCounts() throws Exception {
    onEdt(() -> {
      var list = new ChangeTree();
      var area = new Span(new Point(0, 0, 0), new Point(1, 1, 1));
      var pending =
          new DesignChanges.ElementChange("grade", DesignChanges.Kind.CHANGED, 0, 0, 0, List.of());
      list.setChanges(new DesignChanges(Outcome.COMPARED, Optional.of(area), List.of(pending), 0));
      assertEquals(List.of("Changed grade Not solved since the change"), list.rowTexts());
    });
  }

  @Test
  void anOpenElementListsItsCellsWithBeforeAndAfter() throws Exception {
    onEdt(() -> {
      var list = demo();
      list.expand("east_approach");
      list.expand("signal_post");
      var rows = list.rowTexts();
      assertTrue(
          rows.contains(
              "  Changed x 108 to 109, y 63, z -36"
                  + " minecraft:stone_brick_stairs[facing=east] to"
                  + " minecraft:stone_brick_stairs[facing=north]"),
          rows.toString());
      assertTrue(rows.contains("  Added x 130, y 66, z -36 minecraft:iron_bars"), rows.toString());
    });
  }

  @Test
  void arrowsMoveAndEnterActivatesTheSelectedRow() throws Exception {
    onEdt(() -> {
      var list = demo();
      var selected = new ArrayList<Target>();
      var activated = new ArrayList<Target>();
      list.onSelect(selected::add);
      list.onActivate(activated::add);

      // Arriving on the list takes its first row, which the arrow keys then move from.
      var arrival = new FocusEvent(list.tree(), FocusEvent.FOCUS_GAINED);
      for (var focus : list.tree().getFocusListeners()) focus.focusGained(arrival);
      assertEquals(Optional.of(new Target.OfElement("east_approach")), list.selected());
      press(list, KeyEvent.VK_DOWN);
      assertEquals(Optional.of(new Target.OfElement("fence_rent_line")), list.selected());
      press(list, KeyEvent.VK_UP);
      assertEquals(Optional.of(new Target.OfElement("east_approach")), list.selected());
      assertEquals(3, selected.size());
      assertTrue(activated.isEmpty(), "moving does not activate");

      press(list, KeyEvent.VK_ENTER);
      assertEquals(List.of(new Target.OfElement("east_approach")), activated);
      assertEquals(3, selected.size());

      // Right opens the element, and down then reaches its cells, which Enter activates.
      press(list, KeyEvent.VK_RIGHT);
      press(list, KeyEvent.VK_DOWN);
      press(list, KeyEvent.VK_ENTER);
      var cells = (Target.OfCells) activated.getLast();
      assertEquals("east_approach", cells.element());
      assertEquals(108, cells.cells().x());
      assertEquals(2, cells.cells().length());
    });
  }

  @Test
  void selectingAnElementFromOutsideTellsTheListeners() throws Exception {
    onEdt(() -> {
      var list = demo();
      var selected = new ArrayList<Target>();
      list.onSelect(selected::add);
      list.select("signal_post");
      list.select("not_an_element");
      assertEquals(List.of(new Target.OfElement("signal_post")), selected);
    });
  }

  @Test
  void aNewComparisonKeepsOpenElementsOpenAndTheSelection() throws Exception {
    onEdt(() -> {
      var list = demo();
      list.expand("platform_deck");
      list.select("platform_deck");
      int rows = list.rowTexts().size();
      list.setChanges(DemoChanges.changes(SITE));
      assertEquals(rows, list.rowTexts().size());
      assertEquals(Optional.of(new Target.OfElement("platform_deck")), list.selected());
      assertTrue(list.tree().isExpanded(list.tree().getSelectionPath()));
    });
  }

  @Test
  void retainedAccessibleCellsLoseTheirGeometryWhenTheComparisonReloads() throws Exception {
    onEdt(() -> {
      var list = demo();
      list.expand("east_approach");
      var tree = list.tree();
      var context = tree.getAccessibleContext();
      var element = context.getAccessibleChild(0).getAccessibleContext();
      var cells = element.getAccessibleChild(0).getAccessibleContext().getAccessibleComponent();
      assertEquals(tree.getRowBounds(1).getSize(), cells.getSize());

      list.setChanges(DemoChanges.changes(SITE));
      assertNull(cells.getSize(), "a replaced row has no size");
      assertNull(cells.getBounds());
      var replacement = context.getAccessibleChild(0).getAccessibleContext();
      assertEquals(tree.getRowBounds(0), replacement.getAccessibleComponent().getBounds());

      var replacementCells =
          replacement.getAccessibleChild(0).getAccessibleContext().getAccessibleComponent();
      list.showMessage("Not compared", "Today's design cells are not known.");
      assertEquals(0, context.getAccessibleChildrenCount());
      assertNull(replacementCells.getSize(), "a row removed by the message card has no size");
    });
  }

  @Test
  void saysSoWhenTheCheckpointKeptNoCellsAndWhenNothingChanged() throws Exception {
    onEdt(() -> {
      var list = new ChangeTree();
      var empty = new DesignCellsFile(new Span(new Point(0, 0, 0), new Point(1, 1, 1)), List.of());
      list.setChanges(DesignChanges.compare(Optional.empty(), empty));
      assertTrue(text(list).contains("checkpoint has no cells to compare"), text(list));
      assertTrue(text(list).contains("Review the file changes instead"), text(list));
      assertTrue(list.rowTexts().isEmpty());

      var same = DesignChanges.compare(empty, empty);
      assertEquals(Outcome.COMPARED, same.outcome());
      list.setChanges(same);
      assertTrue(text(list).contains("No cell has changed"), text(list));
      assertEquals(
          "No elements with changed cells",
          ((JTextComponent) find(list, "changeTreeSummary")).getText());
      var populated =
          DesignCellsFile.readAt(
              SITE.getParent().getParent().resolve("changes/neotrains-east/before.json"));
      list.setChanges(DesignChanges.compare(populated, populated));
      assertTrue(
          ((JTextComponent) find(list, "changeTreeSummary"))
              .getText()
              .endsWith("with unchanged cells"));
    });
  }

  @Test
  void checkpointResizeDoesNotClaimTheDesignHasNoElements(@TempDir Path temp) throws Exception {
    var site = Files.createDirectories(temp.resolve("site"));
    Files.writeString(
        site.resolve("site.ae"),
        """
        site sample {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [15, -49, 15] }
        }
        """);
    Files.writeString(
        site.resolve("grade.ae"),
        """
        earthwork grade {
          areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]
        }
        """);
    var cellsPath = ".ae/scene/cells/" + "aa".repeat(32) + ".json";
    var cellsFile = site.resolve(cellsPath);
    Files.createDirectories(cellsFile.getParent());
    Files.writeString(cellsFile, "{\"region\":{\"min\":[0,0,0],\"max\":[15,1,15]},\"runs\":[]}");
    var proposal = Proposal.open(temp.resolve("checkpoints"), site);
    proposal.saveCheckpoint(Optional.of(cellsPath));
    var grade = site.resolve("grade.ae");
    var before = Files.readString(grade);
    var after = before.replace("min = [4, -64, 4]", "min = [5, -64, 4]");
    assertTrue(!before.equals(after));
    Files.writeString(grade, after);
    proposal.compareCheckpoint();
    var review = proposal.review(Optional.of(DesignCellsFile.read(site, cellsPath)), "");
    var file =
        review.files().stream().filter(f -> f.path().equals("grade.ae")).findFirst().orElseThrow();
    assertTrue(file.before().contains("min = [4, -64, 4]"));
    assertTrue(file.after().contains("min = [5, -64, 4]"));
    onEdt(() -> {
      var list = new ChangeTree();
      list.setChanges(review.design().orElseThrow());
      assertEquals(
          "No elements with changed cells",
          ((JTextComponent) find(list, "changeTreeSummary")).getText());
      assertEquals("No cell has changed since the checkpoint.", text(list));
    });
  }

  @Test
  void selectingTheRowOfCellsOpensItsElementAndTellsTheListeners() throws Exception {
    onEdt(() -> {
      var list = demo();
      var deck =
          DemoChanges.changes(SITE).elements().stream()
              .filter(e -> e.name().equals("platform_deck"))
              .findFirst()
              .orElseThrow();
      var cells = deck.cells().get(1);
      var heard = new ArrayList<Target>();
      list.onSelect(heard::add);

      list.select("platform_deck", cells);

      var selected = list.selected().orElseThrow();
      assertEquals(new Target.OfCells("platform_deck", cells), selected);
      assertEquals(selected, heard.getLast());
      // The element is open, so the row of cells shows.
      assertTrue(list.rowTexts().size() > 4, list.rowTexts().toString());
      // Cells that are not in the list leave the selection alone.
      list.select("platform_deck", DemoChanges.changes(SITE).elements().get(0).cells().get(0));
      assertEquals(selected, list.selected().orElseThrow());
    });
  }

  @Test
  void aMessageTakesThePlaceOfTheList() throws Exception {
    onEdt(() -> {
      var list = demo();

      list.showMessage("Not compared", "Today's design cells are not known.");

      assertEquals("Today's design cells are not known.", text(list));
      assertTrue(list.rowTexts().isEmpty());
      assertTrue(list.selected().isEmpty());
    });
  }

  private static String text(ChangeTree list) {
    return ((JTextArea) find(list, "changeTreeMessage")).getText();
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
