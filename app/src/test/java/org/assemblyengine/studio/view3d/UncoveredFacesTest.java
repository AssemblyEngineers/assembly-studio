package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.WorldTile.run;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.view3d.BlockMeshes.Face;
import org.junit.jupiter.api.Test;

class UncoveredFacesTest {
  private static final BlockMeshes BLOCKS = AtlasBuilder.flat("blocks", 0x808080).blocks();

  private static Set<Face> find(List<Run> before, List<Run> after, List<TileMesh> world) {
    return Set.copyOf(UncoveredFaces.find(before, after, HiddenCells.of(before), world, BLOCKS));
  }

  /// A floor of stone at y 0 with one block standing on it.
  @Test
  void onlyTheSideAgainstSomethingSolidIsFilledIn() {
    var world = WorldTile.stone(4, 0, 4, 3, 4, 0, 5, 3, 4, 0, 6, 3, 5, 1, 5, 1);

    assertEquals(
        Set.of(new Face(5, 0, 5, BlockSide.UP)),
        find(List.of(run(5, 1, 5, 1, "stone")), List.of(), world));
  }

  @Test
  void aBlockTakenFromTheGroundUncoversItsNeighboursAndNotTheSky() {
    var world =
        WorldTile.stone(4, 1, 4, 3, 4, 1, 5, 3, 4, 1, 6, 3, 4, 0, 4, 3, 4, 0, 5, 3, 4, 0, 6, 3);

    assertEquals(
        Set.of(
            new Face(5, 0, 5, BlockSide.UP),
            new Face(4, 1, 5, BlockSide.EAST),
            new Face(6, 1, 5, BlockSide.WEST),
            new Face(5, 1, 4, BlockSide.SOUTH),
            new Face(5, 1, 6, BlockSide.NORTH)),
        find(List.of(run(5, 1, 5, 1, "stone")), List.of(), world));
  }

  @Test
  void aSideBetweenTwoChangedCellsIsLeftToTheirBlocks() {
    var world = WorldTile.stone(4, 0, 0, 4);

    assertEquals(
        Set.of(new Face(4, 0, 0, BlockSide.EAST), new Face(7, 0, 0, BlockSide.WEST)),
        find(List.of(run(5, 0, 0, 2, "stone")), List.of(), world));
  }

  @Test
  void aSolidBlockInItsPlaceUncoversNothing() {
    var world = WorldTile.stone(4, 0, 0, 3);

    assertEquals(
        Set.of(),
        find(List.of(run(5, 0, 0, 1, "stone")), List.of(run(5, 0, 0, 1, "oak_planks")), world));
  }

  @Test
  void cellsInTilesThatAreNotLoadedAreNotGuessedAt() {
    assertEquals(Set.of(), find(List.of(run(5, 0, 0, 1, "stone")), List.of(), List.of()));
  }

  /// The tile's origin is below zero, and its cells are counted from there.
  @Test
  void findsTheSidesInATileBelowZero() {
    var world = WorldTile.stone(-6, 0, -70, 2);

    assertEquals(
        Set.of(new Face(-6, 0, -70, BlockSide.EAST)),
        find(List.of(run(-5, 0, -70, 1, "stone")), List.of(), world));
  }
}
