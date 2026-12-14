package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.view3d.TestTiles.Quad;
import org.assemblyengine.studio.view3d.TileStreamer.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Tiles of format 3 from the Engine's conformance fixtures: which quads are translucent, how that
/// reaches a mesh, and that a tile of format 2 is refused.
class LiquidTilesTest {
  private static final int WATER_TINT = 0x3F76E4;

  @TempDir Path site;
  private TileStreamer opened;

  @AfterEach
  void close() throws InterruptedException {
    if (opened != null) {
      opened.close();
      assertTrue(opened.awaitStopped(10));
    }
  }

  private static AtlasBuilder liquidsAtlas() throws IOException {
    return new AtlasBuilder(TestTiles.LIQUIDS_ASSETS, Optional.of(TestTiles.liquidsArchive()));
  }

  private static SceneTile only(String name) {
    var tiles = TestTiles.liquidTiles(name).values();
    assertEquals(1, tiles.size(), name);
    return tiles.iterator().next();
  }

  private static boolean isWater(SceneTile tile, int quad) {
    int texture = tile.quads().texture(quad);
    return texture >= 0 && tile.textures().get(texture).startsWith("minecraft:block/water_");
  }

  private static int flags(TileMesh mesh, int quad) {
    ByteBuffer b = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    int first = b.getShort(quad * VertexLayout.BYTES_PER_QUAD + VertexLayout.OFFSET_FLAGS) & 0xffff;
    // A quad's four vertices carry the same flags.
    for (int k = 1; k < 4; k++)
      assertEquals(
          first,
          b.getShort(
                  quad * VertexLayout.BYTES_PER_QUAD
                      + k * VertexLayout.BYTES_PER_VERTEX
                      + VertexLayout.OFFSET_FLAGS)
              & 0xffff);
    return first;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "water-source",
        "lava",
        "water-beside-stone",
        "water-beside-lava",
        "plain-blocks",
        "no-archive",
        "waterlogged"
      })
  void aTileOfFormatThreeIsReadAndOnlyWaterQuadsAreTranslucent(String name) {
    var tile = only(name);
    assertTrue(tile.quads().hasTranslucent());
    int water = 0;
    for (int q = 0; q < tile.quads().count(); q++) {
      boolean expected = isWater(tile, q) || (tile.quads().texture(q) < 0 && isFlatWater(tile, q));
      assertEquals(expected ? 1 : 0, tile.quads().translucent(q), name + " quad " + q);
      water += tile.quads().translucent(q);
    }
    if (name.equals("plain-blocks") || name.equals("lava")) assertEquals(0, water, name);
    else assertTrue(water > 0, name);
  }

  /// A quad of no texture and the color of water. The fallback cube is magenta, lava is orange.
  private static boolean isFlatWater(SceneTile tile, int quad) {
    return tile.quads().tint(quad) == WATER_TINT;
  }

  @Test
  void aWaterSourceIsSixTranslucentQuadsWithTheBitSetOnEveryVertex() throws Exception {
    var tile = only("water-source");
    var built = MeshBuilder.build("water", tile, liquidsAtlas());
    var mesh = built.mesh();

    assertEquals(0, built.dropped());
    assertEquals(6, mesh.quadCount());
    assertEquals(6, mesh.translucentQuads());
    // Bit 6 is the one the vertex layout documents, and nothing else of the word is in it.
    assertEquals(1 << 6, VertexLayout.FLAG_TRANSLUCENT);
    for (int q = 0; q < 6; q++) {
      int flags = flags(mesh, q);
      assertTrue((flags & VertexLayout.FLAG_TRANSLUCENT) != 0, "quad " + q);
      assertTrue((flags & VertexLayout.FLAG_TINTED) != 0, "water is tinted");
      assertTrue((flags & VertexLayout.FLAG_SHADED) != 0, "a liquid quad has shade 1");
      assertEquals(0, flags & (1 << 7), "bit 7 stays spare");
    }
  }

  @Test
  void lavaIsOpaqueWhateverTheAlphaOfItsTexture() throws Exception {
    var tile = only("lava");
    var mesh = MeshBuilder.build("lava", tile, liquidsAtlas()).mesh();

    assertEquals(0, mesh.translucentQuads());
    for (int q = 0; q < mesh.quadCount(); q++)
      assertEquals(0, flags(mesh, q) & VertexLayout.FLAG_TRANSLUCENT, "quad " + q);
  }

  @Test
  void translucentQuadsAreWrittenAfterTheOpaqueOnesInTheTilesOrderAndTheFlagFollowsThem()
      throws Exception {
    // Water first in the file, then lava: the mesh holds the lava, which is opaque, and then the
    // water.
    var tile = only("water-beside-lava");
    assertEquals(1, tile.quads().translucent(0));
    assertEquals(0, tile.quads().translucent(11));
    var mesh = MeshBuilder.build("both", tile, liquidsAtlas()).mesh();

    assertEquals(12, mesh.quadCount());
    assertEquals(6, mesh.translucentQuads());
    var b = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    for (int q = 0; q < 12; q++) {
      boolean translucent = q >= 6;
      assertEquals(translucent, (flags(mesh, q) & VertexLayout.FLAG_TRANSLUCENT) != 0, "quad " + q);
      // The opaque ones are the file's quads 6 to 11, and the translucent ones its quads 0 to 5.
      int source = translucent ? q - 6 : q + 6;
      assertEquals(tile.quads().vertex(source, 0), b.getShort(q * VertexLayout.BYTES_PER_QUAD));
      assertEquals(tile.quads().vertex(source, 6), b.getShort((q * 4 + 1) * 16 + 2));
    }
  }

  @Test
  void aWaterloggedBlocksOwnQuadsStayOpaqueAndItsWaterQuadsAreTranslucent() throws Exception {
    var tile = only("waterlogged");
    var mesh = MeshBuilder.build("logged", tile, liquidsAtlas()).mesh();

    int water = 0;
    for (int q = 0; q < tile.quads().count(); q++) water += tile.quads().translucent(q);
    assertEquals(water, mesh.translucentQuads());
    for (int q = 0; q < mesh.quadCount(); q++)
      assertEquals(
          q >= mesh.quadCount() - water,
          (flags(mesh, q) & VertexLayout.FLAG_TRANSLUCENT) != 0,
          "quad " + q);
  }

  @Test
  void waterWithNoArchiveIsAFlatTranslucentColor() throws Exception {
    var tile = only("no-archive");
    var mesh = MeshBuilder.build("flat", tile, new AtlasBuilder("none", Optional.empty())).mesh();

    assertTrue(mesh.translucentQuads() > 0);
    for (int q = mesh.quadCount() - mesh.translucentQuads(); q < mesh.quadCount(); q++) {
      int flags = flags(mesh, q);
      assertTrue((flags & VertexLayout.FLAG_UNTEXTURED) != 0, "quad " + q);
      assertTrue((flags & VertexLayout.FLAG_TRANSLUCENT) != 0, "quad " + q);
    }
  }

  @Test
  void aTileOfFormatTwoHasNoTranslucentMemberAndIsRefusedByTheSchema() throws Exception {
    var site = TestTiles.liquidsSite("format-2-stored");
    var oldKey = "e6a51a6e15becf6d158574214e2550078ac910a985958b34137fb5472b11c19e";
    var current =
        SceneTile.read(
            site,
            TestTiles.path("3e79c1ae91da4b5cec3bb3284ba96a27b2d0c2c6fada1a6ebf0a53df202442dd"));

    // The engine's schema requires the member. Studio refuses format 2 tiles left in a store.
    assertThrows(MalformedReply.class, () -> SceneTile.read(site, TestTiles.path(oldKey)));

    assertTrue(current.quads().hasTranslucent());
    var currentMesh = MeshBuilder.build("current", current, liquidsAtlas()).mesh();
    assertTrue(currentMesh.translucentQuads() > 0);
  }

  @Test
  void aTileWithWaterReplacesTheCachedTileWithoutItUnderItsNewKey() throws Exception {
    Files.copy(TestTiles.liquidsArchive(), site.resolve("assets.zip"));
    var engine = new FakeEngine(site, false);
    engine.assets = TestTiles.LIQUIDS_ASSETS;
    var config =
        new Config(
            site,
            Optional.of("assets.zip"),
            Optional.empty(),
            Optional.empty(),
            "snap",
            List.of(SceneTile.Layer.WORLD),
            64,
            100,
            1 << 26,
            2,
            2);
    opened = new TileStreamer(new SceneClient(engine), config);

    var stone = TestTiles.flat(0, 1, 0, -1, 64, 64, 64, 64);
    var textures = List.of("minecraft:block/stone");
    String dry =
        TestTiles.write(
            site, TestTiles.json(TestTiles.LIQUIDS_ASSETS, 0, 0, 0, textures, List.of(stone)));
    engine.replace(0, 0, 0, dry);
    opened.view(32, 32, 0);
    await(() -> opened.meshes().size() == 1);
    var before = opened.meshes().get(0);
    assertEquals(0, before.translucentQuads());

    // The engine names the tile by another key once it has water, and its file has the water.
    String wet =
        TestTiles.write(
            site,
            TestTiles.json(
                TestTiles.LIQUIDS_ASSETS,
                0,
                0,
                0,
                textures,
                List.of(stone, TestTiles.flat(0, 1, 0, WATER_TINT, 64, 120, 64, 64).water())));
    engine.replace(0, 0, 0, wet);
    opened.refresh();
    await(() -> opened.meshes().size() == 1 && opened.meshes().get(0).translucentQuads() == 1);

    assertNotSame(before, opened.meshes().get(0));
    assertNotNull(opened.meshes().get(0).key());
    assertEquals(1, opened.meshes().size());
    assertTrue(!before.key().equals(opened.meshes().get(0).key()));
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean()) {
      assertTrue(System.nanoTime() < deadline, "timed out");
      Thread.sleep(5);
    }
  }

  @Test
  void aQuadFlaggedTranslucentInATestTileIsWrittenAsTheMemberAndReadBack() throws Exception {
    Quad water = TestTiles.flat(0, 1, -1, WATER_TINT, 0, 0, 0, 64).water();
    var tile =
        TestTiles.read(
            site,
            TestTiles.json(
                null,
                0,
                0,
                0,
                List.of(),
                List.of(TestTiles.flat(0, 0, -1, 0, 0, 0, 0, 64), water)));
    assertTrue(tile.quads().hasTranslucent());
    assertEquals(0, tile.quads().translucent(0));
    assertEquals(1, tile.quads().translucent(1));
  }
}
