package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.junit.jupiter.api.Test;

/// Picking against hand-made design cells: the cell a ray enters first, the owner it names, a
/// conflict that names its contenders, a cell held out, and what a cut hides.
class DesignIndexTest {
  private static Run owned(String owner, int x, int y, int z, int length) {
    return new Run(x, y, z, length, Role.WRITE, List.of(owner), "minecraft:stone", false, false);
  }

  private static Run held(String owner, int x, int y, int z, int length) {
    return new Run(x, y, z, length, Role.WRITE, List.of(owner), "minecraft:stone", true, false);
  }

  private static Run conflict(int x, int y, int z, int length, String... contenders) {
    return new Run(x, y, z, length, Role.CONFLICT, List.of(contenders), "", false, false);
  }

  /// The tile (0, 0) and the one beside it on x, whole.
  private static DesignCellsFile file(Run... runs) {
    return new DesignCellsFile(
        new Span(new Point(0, -512, 0), new Point(127, 511, 63)), List.of(runs));
  }

  private static Ray down(double x, double y, double z) {
    return new Ray(new double[] {x, y, z}, new double[] {0, -1, 0});
  }

  @Test
  void aRayFromAboveEntersTheTopCellItMeetsAndNamesItsOwner() {
    var index = new DesignIndex();
    index.add(file(owned("floor", 2, 1, 3, 5), owned("roof", 4, 5, 3, 1)));

    var hit = index.pick(down(5.5, 20, 3.5), null).orElseThrow();
    assertEquals("floor", hit.run().owner());
    assertEquals(5, hit.x());
    assertEquals(1, hit.y());
    assertEquals(3, hit.z());
    assertEquals(20 - 2, hit.distance(), 1e-9, "the top of a cell at row 1 is 2 blocks up");

    // The roof is nearer to a ray that comes down over it, and hides what is under it.
    var over = index.pick(down(4.5, 20, 3.5), null).orElseThrow();
    assertEquals("roof", over.run().owner());
    assertEquals(4, over.x());
  }

  @Test
  void aRayThatMissesEveryCellFindsNothing() {
    var index = new DesignIndex();
    index.add(file(owned("floor", 2, 1, 3, 5)));
    assertTrue(index.pick(down(9.5, 20, 3.5), null).isEmpty(), "beside the run");
    assertTrue(index.pick(down(3.5, 20, 10.5), null).isEmpty(), "beside it on z");
    assertTrue(
        index
            .pick(
                new Ray(new double[] {3.5, 10, 3.5}, new double[] {0, 1, 0}), CutRegion.above(100))
            .isEmpty(),
        "a cell behind the ray is not hit");
  }

  @Test
  void aSlantedRayNamesTheCellItEntersNotTheOneAtTheEndOfTheRun() {
    var index = new DesignIndex();
    index.add(file(owned("wall", 10, 0, 0, 20)));
    // From the west and a little above, along +x and down: it enters the run's west end.
    var ray = new Ray(new double[] {0, 3, 0.5}, new double[] {1, -0.2, 0});
    var hit = index.pick(ray, null).orElseThrow();
    assertEquals(10, hit.x(), "the first cell of the run");

    var fromEast = new Ray(new double[] {40, 3, 0.5}, new double[] {-1, -0.2, 0});
    assertEquals(29, index.pick(fromEast, null).orElseThrow().x());
  }

  @Test
  void aConflictCellNamesItsContendersAndTheFirstIsTheOneSelected() {
    var index = new DesignIndex();
    index.add(file(conflict(8, 2, 8, 2, "floor", "wall", "yard")));
    var hit = index.pick(down(9.5, 10, 8.5), null).orElseThrow();
    assertEquals(Role.CONFLICT, hit.run().role());
    assertEquals(List.of("floor", "wall", "yard"), hit.run().elements());
    assertEquals("floor", hit.run().owner());
    assertEquals(5, hit.run().mark());
  }

  @Test
  void aCellHeldOutIsStillPickedAndTheOwnerIsNamed() {
    var index = new DesignIndex();
    index.add(file(held("annex", 20, 0, 20, 3)));
    var hit = index.pick(down(21.5, 10, 20.5), null).orElseThrow();
    assertEquals("annex", hit.run().owner());
    assertTrue(hit.run().held());
    assertEquals(3, hit.run().mark());
  }

  @Test
  void theNamesFollowTheColumnsHeld() {
    var index = new DesignIndex();
    assertEquals(java.util.Set.of(), index.names());
    index.add(file(owned("floor", 2, 1, 3, 5), conflict(70, 2, 8, 2, "wall", "yard")));
    assertEquals(java.util.Set.of("floor", "wall", "yard"), index.names());
    index.retain(10, 10, 1);
    assertEquals(java.util.Set.of("floor"), index.names());
    var ready = new DesignIndex();
    ready.add(file(conflict(70, 2, 8, 2, "wall", "yard")));
    index.mergePrepared(ready);
    assertEquals(java.util.Set.of("floor", "wall", "yard"), index.names());
  }

  @Test
  void aCutHidesTheCellsAboveItFromPicking() {
    var index = new DesignIndex();
    index.add(file(owned("floor", 2, 1, 3, 5), owned("roof", 2, 5, 3, 5)));
    assertEquals(
        "roof", index.pick(down(3.5, 20, 3.5), CutRegion.above(5)).orElseThrow().run().owner());
    assertEquals(
        "floor", index.pick(down(3.5, 20, 3.5), CutRegion.above(4)).orElseThrow().run().owner());
    assertTrue(index.pick(down(3.5, 20, 3.5), CutRegion.above(0)).isEmpty());
  }

  @Test
  void aRunAcrossTheEdgeOfATileIsCutThereAndStillPicksOnBothSides() {
    var index = new DesignIndex();
    index.add(file(owned("road", 60, 0, 5, 10)));
    var cut = CutRegion.above(10);
    assertEquals(63, index.pick(down(63.5, 5, 5.5), cut).orElseThrow().x());
    assertEquals(64, index.pick(down(64.5, 5, 5.5), cut).orElseThrow().x());
    assertEquals(2, index.runsOf("road").size(), "one piece in each tile");
  }

  @Test
  void aTileIsHeldWholeOnlyWhenTheRegionCoversIt() {
    var index = new DesignIndex();
    index.add(file(owned("floor", 2, 1, 3, 5)));
    assertTrue(index.has(0, 0));
    assertTrue(index.has(1, 0));
    assertFalse(index.has(2, 0));

    var partial = new DesignIndex();
    partial.add(
        new DesignCellsFile(
            new Span(new Point(2, 0, 0), new Point(20, 2, 5)),
            List.of(owned("floor", 2, 1, 3, 5))));
    assertEquals(0, partial.tiles(), "a box inside a tile does not say the tile is complete");
  }

  @Test
  void anElementsRunsIncludeTheCellsItContests() {
    var index = new DesignIndex();
    index.add(file(owned("floor", 2, 1, 3, 5), conflict(8, 2, 8, 2, "floor", "wall")));
    assertEquals(2, index.runsOf("floor").size());
    assertEquals(1, index.runsOf("wall").size());
    assertEquals(0, index.runsOf("roof").size());
  }

  @Test
  void theFarthestTilesAreDroppedFirstWhenTheIndexIsOverItsLimit() {
    var index = new DesignIndex();
    index.add(file(owned("floor", 2, 1, 3, 5), owned("far", 70, 1, 3, 5)));
    index.retain(10, 10, 1);
    assertTrue(index.has(0, 0));
    assertFalse(index.has(1, 0));
  }

  @Test
  void theMarkOfARunIsTheContractsOrder() {
    assertEquals(5, new Run(0, 0, 0, 1, Role.CONFLICT, List.of("a", "b"), "", false, false).mark());
    assertEquals(
        3, new Run(0, 0, 0, 1, Role.CLEAR, List.of("a"), "minecraft:air", true, false).mark());
    assertEquals(
        4, new Run(0, 0, 0, 1, Role.CLEAR, List.of("a"), "minecraft:air", false, true).mark());
    assertEquals(
        2, new Run(0, 0, 0, 1, Role.WRITE, List.of("a"), "minecraft:stone", false, true).mark());
    assertEquals(1, owned("a", 0, 0, 0, 1).mark());
  }
}
