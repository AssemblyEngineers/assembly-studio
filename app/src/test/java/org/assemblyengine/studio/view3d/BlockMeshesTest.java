package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.junit.jupiter.api.Test;

/// Blocks built from design cells match the quads the engine writes for the same cells, which its
/// conformance tiles hold.
class BlockMeshesTest {
  private static final int QUAD_NUMBERS = VertexLayout.BYTES_PER_QUAD / Integer.BYTES;

  private static Run block(int x, int y, int z, String block, Map<String, String> properties) {
    return new Run(x, y, z, 1, Role.WRITE, List.of("a"), block, false, false, properties);
  }

  private static AtlasBuilder atlas() throws Exception {
    return new AtlasBuilder(
        TestTiles.CONFORMANCE_ASSETS, Optional.of(TestTiles.conformanceArchive()));
  }

  /// Every quad's bytes, in an order that does not depend on how the mesh lists them.
  private static List<List<Integer>> quads(TileMesh mesh) {
    var numbers = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
    var quads = new ArrayList<List<Integer>>();
    for (int q = 0; q < mesh.quadCount(); q++) {
      var quad = new ArrayList<Integer>();
      for (int i = 0; i < QUAD_NUMBERS; i++) quad.add(numbers.get(q * QUAD_NUMBERS + i));
      quads.add(quad);
    }
    quads.sort((a, b) -> a.toString().compareTo(b.toString()));
    return quads;
  }

  private static void assertSameAsEngine(String fixture, List<Run> cells) throws Exception {
    var atlas = atlas();
    var tile = TestTiles.fixture(fixture, TestTiles.keys(fixture).getFirst());
    var engine = MeshBuilder.build("engine", tile, atlas).mesh();
    var built = atlas.blocks().build("ours", cells);
    assertEquals(List.of(), built.left());
    assertEquals(1, built.meshes().size());
    assertEquals(quads(engine), quads(built.meshes().getFirst()));
  }

  @Test
  void aTurnedStairAndTheStoneBesideItMatchTheEnginesTile() throws Exception {
    assertSameAsEngine(
        "cull-turned",
        List.of(
            block(1, 1, 1, "minecraft:oak_stairs", Map.of("facing", "south")),
            block(2, 1, 1, "minecraft:stone", Map.of()),
            block(1, 1, 2, "minecraft:stone", Map.of())));
  }

  @Test
  void blocksWithNoModelAreTheEnginesPlainCubes() throws Exception {
    assertSameAsEngine(
        "fallbacks",
        List.of(
            block(1, 1, 1, "fixture:no_model", Map.of()),
            block(2, 1, 1, "minecraft:stone", Map.of()),
            block(4, 1, 1, "fixture:no_texture", Map.of()),
            block(6, 1, 1, "fixture:unknown", Map.of())));
  }

  @Test
  void cellsThatSetNoBlockAreLeftForTheirMarks() throws Exception {
    var stone = block(1, 1, 1, "minecraft:stone", Map.of());
    var clear =
        new Run(2, 1, 1, 1, Role.CLEAR, List.of("a"), "minecraft:air", false, false, Map.of());
    var held =
        new Run(3, 1, 1, 1, Role.WRITE, List.of("a"), "minecraft:stone", true, false, Map.of());
    var conflict =
        new Run(4, 1, 1, 1, Role.CONFLICT, List.of("a", "b"), "", false, false, Map.of());
    var water = block(5, 1, 1, "minecraft:water", Map.of("level", "0"));
    var built = atlas().blocks().build("cells", List.of(stone, clear, held, conflict, water));
    assertEquals(6, built.meshes().getFirst().quadCount());
    assertEquals(4, built.left().size());
    assertTrue(built.left().containsAll(List.of(clear, held, conflict, water)));
  }

  @Test
  void aRunAcrossATileEdgeIsOneShellInTwoMeshes() throws Exception {
    var run =
        new Run(63, 1, 1, 2, Role.WRITE, List.of("a"), "minecraft:stone", false, false, Map.of());
    var meshes = atlas().blocks().build("cells", List.of(run)).meshes();
    assertEquals(List.of(5, 5), meshes.stream().map(TileMesh::quadCount).toList());
    assertEquals(List.of(0, 64), meshes.stream().map(mesh -> mesh.bounds().ox()).toList());
  }
}
