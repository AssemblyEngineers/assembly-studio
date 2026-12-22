package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.view3d.ComparedCells.Drawn;
import org.junit.jupiter.api.Test;

class ComparedCellsTest {
  private static final int QUADS_OF_A_BOX = 6;
  private static final int EDGES_OF_A_BOX = 12;

  private static Drawn draw(List<Run> runs, List<ReviewLayer.Box> changes) {
    return ComparedCells.draw("", runs, changes, AtlasBuilder.flat("first", 0x808080).blocks());
  }

  private static Run run(int x, int length, Role role, boolean inPlace) {
    var block = role == Role.CLEAR ? "minecraft:air" : "minecraft:stone";
    return new Run(x, 0, 0, length, role, List.of("a"), block, false, inPlace, Map.of());
  }

  private static ReviewLayer.Box box(ReviewLayer.Kind kind, int x, int length) {
    return new ReviewLayer.Box("a", 0, kind, x, 0, 0, length, 1);
  }

  private static Optional<TileMesh> mark(Drawn cells, String part) {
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
    var cells =
        draw(List.of(run(0, 3, Role.WRITE, false)), List.of(box(ReviewLayer.Kind.ADDED, 0, 2)));
    assertEquals(1, cells.blocks().size());
    assertEquals(0, markOf(cells.blocks().getFirst()), "the block has no mark of its own");
    var tint = mark(cells, ":tint").orElseThrow();
    assertEquals(HighlightMesh.LAYER, markOf(tint));
    assertTrue(tint(tint, 1) < 64, "the tint leaves the block readable");
    assertEquals(0, tint(tint, 2), "an added block is not hatched");
    assertEquals(EDGES_OF_A_BOX * QUADS_OF_A_BOX, mark(cells, ":edges").orElseThrow().quadCount());
  }

  @Test
  void removedAndClearedCellsAreHatchedAndClearingNothingIsNotMarked() throws Exception {
    var cells =
        draw(List.of(run(0, 1, Role.WRITE, false)), List.of(box(ReviewLayer.Kind.REMOVED, 0, 1)));
    assertEquals(255, tint(mark(cells, ":tint").orElseThrow(), 2));

    cells = draw(List.of(run(0, 1, Role.CLEAR, false)), List.of(box(ReviewLayer.Kind.ADDED, 0, 1)));
    assertEquals(255, tint(mark(cells, ":tint").orElseThrow(), 2));

    cells = draw(List.of(run(0, 1, Role.CLEAR, true)), List.of(box(ReviewLayer.Kind.ADDED, 0, 1)));
    assertEquals(List.of(), cells.marks());
  }

  @Test
  void theMarksStandAloneWhenTheCellsAreNotKnown() throws Exception {
    var cells = draw(List.of(), List.of(box(ReviewLayer.Kind.CHANGED, 0, 1)));
    assertEquals(List.of(), cells.blocks());
    assertTrue(mark(cells, ":tint").isPresent());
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
