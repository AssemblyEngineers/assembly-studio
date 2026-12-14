package org.assemblyengine.studio.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.demo.DemoChanges;
import org.assemblyengine.studio.review.DesignChanges.CellChange;
import org.assemblyengine.studio.review.DesignChanges.Kind;
import org.assemblyengine.studio.review.DesignChanges.Outcome;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.junit.jupiter.api.Test;

class DesignChangesTest {
  private static final Span BOX = new Span(new Point(0, 0, 0), new Point(63, 15, 63));

  private static DesignCellsFile file(Run... runs) {
    return new DesignCellsFile(BOX, List.of(runs));
  }

  private static Run run(String owner, int x, int y, int z, int length, String block) {
    return new Run(x, y, z, length, Role.WRITE, List.of(owner), block, false, false);
  }

  private static Run withProperties(
      String owner, int x, int y, int z, int length, String block, Map<String, String> props) {
    return new Run(x, y, z, length, Role.WRITE, List.of(owner), block, false, false, props);
  }

  private static final String STONE = "minecraft:stone";
  private static final String DIRT = "minecraft:dirt";

  @Test
  void identicalFilesHaveNoChangeAndCountTheUnchangedElements() {
    var a = file(run("floor", 0, 0, 0, 4, STONE), run("wall", 0, 1, 0, 2, DIRT));
    var changes = DesignChanges.compare(a, a);
    assertEquals(Outcome.COMPARED, changes.outcome());
    assertTrue(changes.isEmpty());
    assertEquals(2, changes.unchangedElements());
    assertEquals(Optional.of(BOX), changes.compared());
  }

  @Test
  void anElementOnlyInTheSecondFileIsAddedWithAllItsCells() {
    var changes =
        DesignChanges.compare(
            file(run("floor", 0, 0, 0, 4, STONE)),
            file(run("floor", 0, 0, 0, 4, STONE), run("wall", 5, 1, 2, 3, DIRT)));
    assertEquals(1, changes.elements().size());
    var wall = changes.elements().getFirst();
    assertEquals("wall", wall.name());
    assertEquals(Kind.ADDED, wall.kind());
    assertEquals(3, wall.cellsAdded());
    assertEquals(0, wall.cellsRemoved());
    assertEquals(0, wall.cellsChanged());
    assertEquals(
        new CellChange(
            Kind.ADDED, 5, 1, 2, 3, 1, Optional.empty(), Optional.of(state(DIRT, Map.of()))),
        wall.cells().getFirst());
    assertEquals(1, changes.unchangedElements());
  }

  @Test
  void anElementOnlyInTheFirstFileIsRemoved() {
    var changes =
        DesignChanges.compare(
            file(run("floor", 0, 0, 0, 4, STONE), run("wall", 5, 1, 2, 3, DIRT)),
            file(run("floor", 0, 0, 0, 4, STONE)));
    var wall = changes.elements().getFirst();
    assertEquals(Kind.REMOVED, wall.kind());
    assertEquals(3, wall.cellsRemoved());
    assertEquals(Optional.of(state(DIRT, Map.of())), wall.cells().getFirst().before());
    assertEquals(Optional.empty(), wall.cells().getFirst().after());
  }

  @Test
  void aRenamedElementIsOneRemovedAndOneAdded() {
    var changes =
        DesignChanges.compare(
            file(run("old_name", 0, 0, 0, 4, STONE)), file(run("new_name", 0, 0, 0, 4, STONE)));
    assertEquals(
        List.of("new_name:ADDED", "old_name:REMOVED"),
        changes.elements().stream().map(e -> e.name() + ":" + e.kind()).toList());
  }

  @Test
  void aBlockThatDiffersIsAChangedCellWithBothValues() {
    var changes =
        DesignChanges.compare(
            file(run("floor", 0, 0, 0, 4, STONE)), file(run("floor", 0, 0, 0, 4, DIRT)));
    var floor = changes.elements().getFirst();
    assertEquals(Kind.CHANGED, floor.kind());
    assertEquals(4, floor.cellsChanged());
    var cell = floor.cells().getFirst();
    assertEquals(Optional.of(state(STONE, Map.of())), cell.before());
    assertEquals(Optional.of(state(DIRT, Map.of())), cell.after());
  }

  @Test
  void aPropertyThatDiffersIsAChangedCell() {
    var changes =
        DesignChanges.compare(
            file(withProperties("a", 0, 0, 0, 2, "minecraft:oak_stairs", Map.of("facing", "east"))),
            file(
                withProperties(
                    "a", 0, 0, 0, 2, "minecraft:oak_stairs", Map.of("facing", "north"))));
    assertEquals(2, changes.elements().getFirst().cellsChanged());
  }

  @Test
  void heldAndRoleDifferencesAreChangesButInPlaceIsNot() {
    var plain = new Run(0, 0, 0, 1, Role.WRITE, List.of("a"), STONE, false, false);
    var held = new Run(0, 0, 0, 1, Role.WRITE, List.of("a"), STONE, true, false);
    var inPlace = new Run(0, 0, 0, 1, Role.WRITE, List.of("a"), STONE, false, true);
    var clear = new Run(0, 0, 0, 1, Role.CLEAR, List.of("a"), "minecraft:air", false, false);
    assertEquals(1, DesignChanges.compare(file(plain), file(held)).elements().size());
    assertEquals(1, DesignChanges.compare(file(plain), file(clear)).elements().size());
    assertTrue(DesignChanges.compare(file(plain), file(inPlace)).isEmpty());
  }

  @Test
  void anElementWithSomeCellsChangedCountsEachKindAndKeepsTheRest() {
    // Before: x 0 to 9 stone. After: x 0 to 3 stone, x 4 to 5 dirt, x 6 to 9 gone, x 10 to 11
    // stone.
    var changes =
        DesignChanges.compare(
            file(run("floor", 0, 0, 0, 10, STONE)),
            file(
                run("floor", 0, 0, 0, 4, STONE),
                run("floor", 4, 0, 0, 2, DIRT),
                run("floor", 10, 0, 0, 2, STONE)));
    var floor = changes.elements().getFirst();
    assertEquals(Kind.CHANGED, floor.kind());
    assertEquals(2, floor.cellsAdded());
    assertEquals(4, floor.cellsRemoved());
    assertEquals(2, floor.cellsChanged());
    assertEquals(
        List.of(
            new CellChange(
                Kind.CHANGED,
                4,
                0,
                0,
                2,
                1,
                Optional.of(state(STONE, Map.of())),
                Optional.of(state(DIRT, Map.of()))),
            new CellChange(
                Kind.REMOVED, 6, 0, 0, 4, 1, Optional.of(state(STONE, Map.of())), Optional.empty()),
            new CellChange(
                Kind.ADDED, 10, 0, 0, 2, 1, Optional.empty(), Optional.of(state(STONE, Map.of())))),
        floor.cells());
  }

  @Test
  void runsThatOnlyDifferInPlaceAreOneStretchOfCells() {
    // The engine splits a row where in_place changes, which is not a design change, so these two
    // runs of the first file must not split the changed stretch.
    var changes =
        DesignChanges.compare(
            file(
                new Run(0, 0, 0, 2, Role.WRITE, List.of("a"), STONE, false, false),
                new Run(2, 0, 0, 2, Role.WRITE, List.of("a"), STONE, false, true)),
            file(run("a", 0, 0, 0, 4, DIRT)));
    assertEquals(1, changes.elements().getFirst().cells().size());
    assertEquals(4, changes.elements().getFirst().cells().getFirst().length());
  }

  @Test
  void rowsSideBySideWithTheSameChangeAreOneBox() {
    var changes =
        DesignChanges.compare(
            file(),
            file(
                run("a", 2, 0, 5, 3, STONE),
                run("a", 2, 0, 6, 3, STONE),
                run("a", 2, 0, 7, 3, STONE),
                // None of these joins the box: the same stretch after a gap, at another height,
                // a stretch beside it and a different block.
                run("a", 2, 0, 9, 3, STONE),
                run("a", 2, 1, 5, 3, STONE),
                run("a", 10, 0, 6, 1, STONE),
                run("a", 6, 0, 7, 3, DIRT)));
    var a = changes.elements().getFirst();
    assertEquals(
        List.of("2,0,5 3x3", "10,0,6 1x1", "6,0,7 3x1", "2,0,9 3x1", "2,1,5 3x1"),
        a.cells().stream()
            .map(c -> c.x() + "," + c.y() + "," + c.z() + " " + c.length() + "x" + c.depth())
            .toList());
    assertEquals(9 + 1 + 3 + 3 + 3, a.cellsAdded());
  }

  @Test
  void aCellThatMovesToAnotherElementIsRemovedFromOneAndAddedToTheOther() {
    var changes =
        DesignChanges.compare(file(run("a", 0, 0, 0, 3, STONE)), file(run("b", 0, 0, 0, 3, STONE)));
    assertEquals(
        List.of("a:REMOVED", "b:ADDED"),
        changes.elements().stream().map(e -> e.name() + ":" + e.kind()).toList());
  }

  @Test
  void aConflictIsACellOfEachContenderAndChangesWhenTheContendersDo() {
    var conflictAB = new Run(0, 0, 0, 2, Role.CONFLICT, List.of("a", "b"), "", false, false);
    var conflictAC = new Run(0, 0, 0, 2, Role.CONFLICT, List.of("a", "c"), "", false, false);
    var same = DesignChanges.compare(file(conflictAB), file(conflictAB));
    assertTrue(same.isEmpty());
    assertEquals(2, same.unchangedElements());

    var changes = DesignChanges.compare(file(conflictAB), file(conflictAC));
    assertEquals(
        List.of("a:CHANGED", "b:REMOVED", "c:ADDED"),
        changes.elements().stream().map(e -> e.name() + ":" + e.kind()).toList());
    assertEquals(
        List.of("a", "b"),
        changes.elements().getFirst().cells().getFirst().before().get().contenders());
  }

  @Test
  void elementsComeInCodePointOrderAndCellsInTheOrderOfTheFile() {
    var changes =
        DesignChanges.compare(
            file(),
            file(
                run("b", 5, 0, 0, 1, STONE),
                run("a", 9, 2, 1, 1, STONE),
                run("a", 3, 2, 1, 1, STONE),
                run("a", 7, 1, 4, 1, STONE),
                run("a", 7, 1, 2, 1, STONE),
                run("B", 0, 0, 0, 1, STONE)));
    assertEquals(List.of("B", "a", "b"), changes.elements().stream().map(e -> e.name()).toList());
    var places = new ArrayList<String>();
    for (var cells : changes.elements().get(1).cells())
      places.add(cells.x() + "," + cells.y() + "," + cells.z());
    // Ascending y, then z, then x.
    assertEquals(List.of("7,1,2", "7,1,4", "3,2,1", "9,2,1"), places);
  }

  @Test
  void aMissingFirstFileIsSaidSoAndNothingIsCalledAdded() {
    var changes = DesignChanges.compare(Optional.empty(), file(run("floor", 0, 0, 0, 4, STONE)));
    assertEquals(Outcome.NO_CHECKPOINT_CELLS, changes.outcome());
    assertTrue(changes.elements().isEmpty());
    assertEquals(Optional.empty(), changes.compared());
  }

  @Test
  void onlyTheBoxBothFilesCoverIsCompared() {
    var left =
        new DesignCellsFile(
            new Span(new Point(0, 0, 0), new Point(9, 0, 0)),
            List.of(run("a", 0, 0, 0, 10, STONE)));
    var right =
        new DesignCellsFile(
            new Span(new Point(5, 0, 0), new Point(20, 0, 0)),
            List.of(run("a", 5, 0, 0, 16, STONE)));
    var changes = DesignChanges.compare(left, right);
    assertEquals(Outcome.COMPARED, changes.outcome());
    assertEquals(Optional.of(new Span(new Point(5, 0, 0), new Point(9, 0, 0))), changes.compared());
    assertTrue(changes.isEmpty(), "cells outside the shared box are not changes");
  }

  @Test
  void filesWhoseBoxesDoNotMeetAreNotCompared() {
    var left = new DesignCellsFile(new Span(new Point(0, 0, 0), new Point(1, 1, 1)), List.of());
    var right = new DesignCellsFile(new Span(new Point(5, 0, 0), new Point(6, 1, 1)), List.of());
    assertEquals(Outcome.NO_COMMON_REGION, DesignChanges.compare(left, right).outcome());
  }

  @Test
  void theDemoPairShowsEachKindOfChange() throws Exception {
    var changes = DemoChanges.changes(Path.of("../demo/sites/neotrains-east").toAbsolutePath());
    assertEquals(Outcome.COMPARED, changes.outcome());
    assertEquals(
        List.of(
            "east_approach:CHANGED",
            "fence_rent_line:REMOVED",
            "platform_deck:CHANGED",
            "signal_post:ADDED"),
        changes.elements().stream().map(e -> e.name() + ":" + e.kind()).toList());
    assertEquals(1, changes.unchangedElements());
    var deck = changes.elements().get(2);
    assertEquals(36, deck.cellsAdded());
    assertEquals(18, deck.cellsRemoved());
    assertEquals(60, deck.cellsChanged());
    assertEquals(2, changes.elements().getFirst().cellsChanged());
    assertEquals(56, changes.elements().get(1).cellsRemoved());
    assertEquals(3, changes.elements().get(3).cellsAdded());
  }

  private static DesignChanges.CellState state(String block, Map<String, String> properties) {
    return new DesignChanges.CellState(Role.WRITE, block, properties, false, List.of());
  }
}
