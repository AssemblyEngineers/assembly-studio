package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.junit.jupiter.api.Test;

class ComparedCellsTest {
  private static final int QUADS_OF_A_BOX = 6;
  private static final int EDGES_OF_A_BOX = 12;

  /// A scene whose textures the test replaces.
  private static final class Scene implements SceneSource {
    AtlasBuilder atlas = AtlasBuilder.flat("first", 0x808080);

    @Override
    public TextureAtlas atlas() {
      return atlas.atlas();
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public BlockMeshes blocks() {
      return atlas == null ? null : atlas.blocks();
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private static Run run(int x, int length, Role role, boolean inPlace) {
    var block = role == Role.CLEAR ? "minecraft:air" : "minecraft:stone";
    return new Run(x, 0, 0, length, role, List.of("a"), block, false, inPlace, Map.of());
  }

  private static ReviewLayer.Box box(ReviewLayer.Kind kind, int x, int length) {
    return new ReviewLayer.Box("a", 0, kind, x, 0, 0, length, 1);
  }

  private static void await(ComparedCells cells) throws InterruptedException {
    long deadline = System.nanoTime() + 10_000_000_000L;
    while (cells.isBuilding() && System.nanoTime() < deadline) Thread.sleep(2);
    assertFalse(cells.isBuilding(), "the cells were built");
  }

  private static Optional<TileMesh> mark(ComparedCells cells, String part) {
    return cells.marks().stream().filter(mesh -> mesh.key().contains(part)).findFirst();
  }

  // Which mark a mesh's quads carry, and the opacity and hatching a layer's quads say in the tint.
  private static int markOf(TileMesh mesh) {
    return VertexLayout.mark(mesh.vertices().getShort(VertexLayout.OFFSET_FLAGS) & 0xffff);
  }

  private static int tint(TileMesh mesh, int channel) {
    return mesh.vertices().get(VertexLayout.OFFSET_TINT + channel) & 0xff;
  }

  /// The pass that draws blocks does not blend, so a mark among them hid the blocks it marked.
  @Test
  void aChangedBlockIsDrawnWithItsMarkApartFromIt() throws Exception {
    try (var cells = new ComparedCells(new Scene(), () -> {})) {
      cells.show(List.of(run(0, 3, Role.WRITE, false)), List.of(box(ReviewLayer.Kind.ADDED, 0, 2)));
      await(cells);
      assertEquals(1, cells.blocks().size());
      assertEquals(0, markOf(cells.blocks().getFirst()), "the block has no mark of its own");
      var tint = mark(cells, ":tint").orElseThrow();
      assertEquals(HighlightMesh.LAYER, markOf(tint));
      assertTrue(tint(tint, 1) < 64, "the tint leaves the block readable");
      assertEquals(0, tint(tint, 2), "an added block is not hatched");
      assertEquals(
          EDGES_OF_A_BOX * QUADS_OF_A_BOX, mark(cells, ":edges").orElseThrow().quadCount());
    }
  }

  @Test
  void removedAndClearedCellsAreHatchedAndClearingNothingIsNotMarked() throws Exception {
    try (var cells = new ComparedCells(new Scene(), () -> {})) {
      cells.show(
          List.of(run(0, 1, Role.WRITE, false)), List.of(box(ReviewLayer.Kind.REMOVED, 0, 1)));
      await(cells);
      assertEquals(255, tint(mark(cells, ":tint").orElseThrow(), 2));

      cells.show(List.of(run(0, 1, Role.CLEAR, false)), List.of(box(ReviewLayer.Kind.ADDED, 0, 1)));
      await(cells);
      assertEquals(255, tint(mark(cells, ":tint").orElseThrow(), 2));

      cells.show(List.of(run(0, 1, Role.CLEAR, true)), List.of(box(ReviewLayer.Kind.ADDED, 0, 1)));
      await(cells);
      assertEquals(List.of(), cells.marks());
    }
  }

  @Test
  void theMarksStandAloneWhenTheCellsAreNotKnown() throws Exception {
    try (var cells = new ComparedCells(new Scene(), () -> {})) {
      cells.show(List.of(), List.of(box(ReviewLayer.Kind.CHANGED, 0, 1)));
      await(cells);
      assertEquals(List.of(), cells.blocks());
      assertTrue(mark(cells, ":tint").isPresent());
    }
  }

  /// A mesh points into the atlas it was built with, so new textures need new meshes, and a scene
  /// change that keeps the textures must not build a large design again.
  @Test
  void newTexturesBuildTheBlocksAgainAndOtherChangesDoNot() throws Exception {
    var scene = new Scene();
    var first = scene.atlas;
    scene.atlas = null;
    try (var cells = new ComparedCells(scene, () -> {})) {
      cells.show(List.of(run(0, 1, Role.WRITE, false)), List.of());
      await(cells);
      var plain = cells.blocks().getFirst();
      assertEquals(QUADS_OF_A_BOX, plain.quadCount(), "a plain cube until textures arrive");

      scene.atlas = first;
      cells.worldChanged();
      await(cells);
      var built = cells.blocks().getFirst();
      assertFalse(plain == built);
      cells.worldChanged();
      await(cells);
      assertTrue(built == cells.blocks().getFirst());

      scene.atlas = AtlasBuilder.flat("second", 0x808080);
      cells.worldChanged();
      await(cells);
      assertFalse(built == cells.blocks().getFirst());
    }
  }

  @Test
  void anOutlineFollowsTheCornersOfAGroupAndSkipsTheFlatBetweenCells() {
    var look = HighlightMesh.Look.layer(MarkStyle.ADDED, 255, false, 0);
    var corner =
        List.of(
            run(0, 2, Role.WRITE, false),
            new Run(0, 0, 1, 1, Role.WRITE, List.of("a"), "", false, false));
    // An L has six edges round its top, six round its bottom and six upright.
    assertEquals(
        18 * QUADS_OF_A_BOX, CellEdges.build("edges", corner, look).getFirst().quadCount());
    // The four long edges are cut where the tile ends.
    var across = CellEdges.build("edges", List.of(run(63, 2, Role.WRITE, false)), look);
    assertEquals(
        (EDGES_OF_A_BOX + 4) * QUADS_OF_A_BOX, across.stream().mapToInt(TileMesh::quadCount).sum());
  }
}
