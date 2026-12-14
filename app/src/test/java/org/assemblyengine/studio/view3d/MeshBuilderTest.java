package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.view3d.TestTiles.Quad;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Meshes and the atlas, on the Engine's conformance tiles and on tiles written to order.
class MeshBuilderTest {
  private static final String CUBE =
      "b427550bfcd0b3c0509d147bd023af44f7434766b8bd85a63de3e4c6528ac2cb";
  private static final String FALLBACKS =
      "c52d1ce612400658ce806a6dbe744a6a5c1c5e98147cdb6c939a658d0ec73650";
  private static final String NEGATIVE =
      "c38413751ea969638e8e3f0964581078e0b15ce46bf1c07ddf105d2cd89ab0ee";
  private static final int STONE = 0xFF7D7D7D;
  private static final int WHITE = 0xFFFFFFFF;
  private static final int MAGENTA = 0xFFFF00FF;

  @TempDir Path temp;

  private static AtlasBuilder conformanceAtlas() throws IOException {
    return new AtlasBuilder(
        TestTiles.CONFORMANCE_ASSETS, Optional.of(TestTiles.conformanceArchive()));
  }

  /// The buffer for reading, which a `duplicate` gives big-endian unless told otherwise.
  private static ByteBuffer read(TileMesh mesh) {
    return mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
  }

  private static int u16(ByteBuffer b, int at) {
    return b.getShort(at) & 0xffff;
  }

  /// The atlas pixel a sampler reads at normalized coordinates, as ARGB.
  private static int sample(TextureAtlas atlas, int u, int v) {
    int x = Math.min(atlas.width() - 1, (int) Math.floor(u / 65535.0 * atlas.width()));
    int y = Math.min(atlas.height() - 1, (int) Math.floor(v / 65535.0 * atlas.height()));
    var rgba = atlas.rgba();
    int at = (y * atlas.width() + x) * 4;
    return (rgba.get(at + 3) & 0xff) << 24
        | (rgba.get(at) & 0xff) << 16
        | (rgba.get(at + 1) & 0xff) << 8
        | (rgba.get(at + 2) & 0xff);
  }

  private static int sampleVertex(TextureAtlas atlas, ByteBuffer b, int vertex) {
    int at = vertex * VertexLayout.BYTES_PER_VERTEX;
    return sample(
        atlas, u16(b, at + VertexLayout.OFFSET_UV), u16(b, at + VertexLayout.OFFSET_UV + 2));
  }

  @Test
  void aTileBecomesFourSixteenByteVerticesAQuadInADirectLittleEndianBuffer() throws Exception {
    var tile = TestTiles.fixture("cube-faces", CUBE);
    var built = MeshBuilder.build("key", tile, conformanceAtlas());
    var mesh = built.mesh();

    assertEquals(0, built.dropped());
    assertEquals("key", mesh.key());
    assertEquals(0, mesh.detail());
    assertEquals(6, mesh.quadCount());
    assertTrue(mesh.vertices().isDirect());
    assertEquals(ByteOrder.LITTLE_ENDIAN, mesh.vertices().order());
    assertEquals(0, mesh.vertices().position());
    assertEquals(6 * 4 * 16, mesh.vertices().limit());
    assertEquals(new Bounds(0, 0, 1, 2), mesh.bounds());

    var b = read(mesh);
    for (int q = 0; q < 6; q++) {
      for (int k = 0; k < 4; k++) {
        int at = (4 * q + k) * 16;
        assertEquals(tile.quads().vertex(q, 5 * k), b.getShort(at), "x of " + q + "/" + k);
        assertEquals(tile.quads().vertex(q, 5 * k + 1), b.getShort(at + 2));
        assertEquals(tile.quads().vertex(q, 5 * k + 2), b.getShort(at + 4));
      }
    }
    // The first vertex, as the file gives it.
    assertEquals(64, b.getShort(0));
    assertEquals(64, b.getShort(2));
    assertEquals(128, b.getShort(4));
  }

  @Test
  void aTexturedQuadSamplesItsTextureAtEveryCorner() throws Exception {
    var atlas = conformanceAtlas();
    var mesh = MeshBuilder.build("key", TestTiles.fixture("cube-faces", CUBE), atlas).mesh();
    var b = read(mesh);

    for (int vertex = 0; vertex < 24; vertex++)
      assertEquals(STONE, sampleVertex(atlas.atlas(), b, vertex), "vertex " + vertex);
  }

  @Test
  void shadeIsTheBrightnessOfTheSideTheQuadFaces() throws Exception {
    var mesh =
        MeshBuilder.build("key", TestTiles.fixture("cube-faces", CUBE), conformanceAtlas()).mesh();
    var b = read(mesh);
    // The contract's order of faces: down, up, north, south, west, east.
    int[] expected = {128, 255, 204, 204, 153, 153};
    for (int q = 0; q < 6; q++) {
      int flags = u16(b, 4 * q * 16 + VertexLayout.OFFSET_FLAGS);
      assertEquals(expected[q], VertexLayout.shade(flags), "face " + q);
      assertEquals(VertexLayout.FLAG_SHADED, flags & VertexLayout.FLAG_SHADED);
      assertEquals(0, flags & VertexLayout.FLAG_TINTED);
      assertEquals(0, VertexLayout.mark(flags));
      assertEquals(0, flags & VertexLayout.FLAG_UNTEXTURED);
      assertEquals(0, flags & 0b11000000, "the spare bits stay zero");
    }
    // An untinted quad leaves the texture as it is.
    assertEquals(0xff, b.get(VertexLayout.OFFSET_TINT) & 0xff);
    assertEquals(0xff, b.get(VertexLayout.OFFSET_TINT + 1) & 0xff);
    assertEquals(0xff, b.get(VertexLayout.OFFSET_TINT + 2) & 0xff);
    assertEquals(0xff, b.get(VertexLayout.OFFSET_TINT + 3) & 0xff);
  }

  @Test
  void aQuadWithNoTextureSamplesWhiteAndCarriesItsColorAsATint() throws Exception {
    var atlas = conformanceAtlas();
    var tile = TestTiles.fixture("fallbacks", FALLBACKS);
    var mesh = MeshBuilder.build("key", tile, atlas).mesh();
    var b = read(mesh);

    assertEquals(22, mesh.quadCount());
    // The quads 0 to 4 are a fallback cube's faces: no texture, the color FF00FF.
    for (int vertex = 0; vertex < 4 * 5; vertex++) {
      int at = vertex * 16;
      int flags = u16(b, at + VertexLayout.OFFSET_FLAGS);
      assertEquals(WHITE, sampleVertex(atlas.atlas(), b, vertex));
      assertEquals(VertexLayout.FLAG_TINTED, flags & VertexLayout.FLAG_TINTED);
      assertEquals(VertexLayout.FLAG_UNTEXTURED, flags & VertexLayout.FLAG_UNTEXTURED);
      assertEquals(0xff, b.get(at + VertexLayout.OFFSET_TINT) & 0xff);
      assertEquals(0x00, b.get(at + VertexLayout.OFFSET_TINT + 1) & 0xff);
      assertEquals(0xff, b.get(at + VertexLayout.OFFSET_TINT + 2) & 0xff);
      assertEquals(0xff, b.get(at + VertexLayout.OFFSET_TINT + 3) & 0xff);
    }
    // The quads 5 to 9 are the stone cube beside it, textured and untinted.
    for (int vertex = 4 * 5; vertex < 4 * 10; vertex++)
      assertEquals(STONE, sampleVertex(atlas.atlas(), b, vertex));
  }

  @Test
  void aNegativeTileIsMeasuredFromItsOwnOrigin() throws Exception {
    var tile = TestTiles.fixture("grid-negative", NEGATIVE);
    var mesh = MeshBuilder.build("key", tile, conformanceAtlas()).mesh();
    var b = read(mesh);

    assertEquals(-1, tile.tx());
    // The file's first vertex is (-64, 64, 0) in units, and the tile's origin is (-4096, -4096).
    assertEquals(4032, b.getShort(0));
    assertEquals(64, b.getShort(2));
    assertEquals(4096, b.getShort(4));
    assertEquals(new Bounds(-64, -64, 1, 2), mesh.bounds());
  }

  @Test
  void theFrustumKeepsGeometryThatExtendsBeyondItsTile() throws Exception {
    var quad = TestTiles.flat(0, 1, -1, 0xFFFFFF, 65 * 64, 64, 0, 64);
    var tile = TestTiles.read(temp, TestTiles.json(null, 0, 0, 0, List.of(), List.of(quad)));
    var mesh = MeshBuilder.build("edge", tile, new AtlasBuilder("none", Optional.empty())).mesh();
    var frustum = new Frustum(new float[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -66, -1, -1, 1});

    assertEquals(66, mesh.bounds().maxX());
    assertFalse(frustum.sees(new Bounds(0, 0, 1, 1)));
    assertTrue(frustum.sees(mesh.bounds()));
  }

  @Test
  void marksTintsAndShadeReachTheFlagsAndTheTint() throws Exception {
    var quads =
        List.of(
            TestTiles.flat(0, 1, 0, 0x7CBD6B, 0, 64, 0, 64),
            TestTiles.flat(1, 1, -1, 0x33CC66, 64, 64, 0, 64),
            TestTiles.flat(2, 0, -1, 0x123456, 128, 64, 0, 64),
            TestTiles.flat(3, 1, -1, 0xFFFFFF, 192, 64, 0, 64),
            TestTiles.flat(4, 1, -1, 0x000000, 256, 64, 0, 64),
            TestTiles.flat(5, 1, -1, 0xE53935, 320, 64, 0, 64));
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                TestTiles.CONFORMANCE_ASSETS, 0, 0, 0, List.of("minecraft:block/stone"), quads));
    var b = read(MeshBuilder.build("key", tile, conformanceAtlas()).mesh());

    int[] marks = {0, 1, 2, 3, 4, 5};
    for (int q = 0; q < 6; q++) {
      int flags = u16(b, 4 * q * 16 + VertexLayout.OFFSET_FLAGS);
      assertEquals(marks[q], VertexLayout.mark(flags), "mark of quad " + q);
      assertEquals(VertexLayout.FLAG_TINTED, flags & VertexLayout.FLAG_TINTED);
    }
    assertEquals(0, u16(b, VertexLayout.OFFSET_FLAGS) & VertexLayout.FLAG_UNTEXTURED);
    assertEquals(
        VertexLayout.FLAG_UNTEXTURED,
        u16(b, 4 * 16 + VertexLayout.OFFSET_FLAGS) & VertexLayout.FLAG_UNTEXTURED);
    int flagsOfUnshaded = u16(b, 2 * 4 * 16 + VertexLayout.OFFSET_FLAGS);
    assertEquals(0, flagsOfUnshaded & VertexLayout.FLAG_SHADED);
    assertEquals(255, VertexLayout.shade(flagsOfUnshaded));
    // A flat square facing up is shaded fully bright.
    assertEquals(255, VertexLayout.shade(u16(b, VertexLayout.OFFSET_FLAGS)));
    int at = 5 * 4 * 16 + VertexLayout.OFFSET_TINT;
    assertEquals(0xE5, b.get(at) & 0xff);
    assertEquals(0x39, b.get(at + 1) & 0xff);
    assertEquals(0x35, b.get(at + 2) & 0xff);
    assertEquals(0xff, b.get(at + 3) & 0xff);
  }

  @Test
  void quadsWhoseVerticesDoNotFitSixteenBitsAreLeftOutAndCounted() throws Exception {
    // Block row 700 is 44,800 units, past 32,767, as is a row below -512.
    var quads =
        List.of(
            TestTiles.flat(0, 1, -1, 0xFFFFFF, 0, 64, 0, 64),
            TestTiles.flat(0, 1, -1, 0xFFFFFF, 0, 44_800, 0, 64),
            TestTiles.flat(0, 1, -1, 0xFFFFFF, 0, -33_000, 0, 64),
            TestTiles.flat(0, 1, -1, 0xFFFFFF, 40_000, 64, 0, 64));
    var tile = TestTiles.read(temp, TestTiles.json(null, 0, 0, 0, List.of(), quads));
    var built = MeshBuilder.build("key", tile, new AtlasBuilder("none", Optional.empty()));

    assertEquals(3, built.dropped());
    assertEquals(1, built.mesh().quadCount());
    assertEquals(64, built.mesh().vertices().limit());
    assertEquals(new Bounds(0, 0, 1, 1), built.mesh().bounds());
  }

  @Test
  void aTileWithNoQuadsIsAnEmptyMesh() throws Exception {
    var tile = TestTiles.read(temp, TestTiles.json(null, 1, 3, -2, List.of(), List.<Quad>of()));
    var mesh = MeshBuilder.build("key", tile, new AtlasBuilder("none", Optional.empty())).mesh();

    assertEquals(0, mesh.quadCount());
    assertEquals(0, mesh.vertices().limit());
    assertEquals(1, mesh.detail());
    assertEquals(new Bounds(192, -128, 0, 0), mesh.bounds());
  }

  // The atlas

  private static final int RED = 0xFFFF0000;
  private static final int GREEN = 0xFF00FF00;
  private static final int BLUE = 0xFF0000FF;
  private static final int YELLOW = 0xFFFFFF00;

  @Test
  void eachCornerOfATextureReadsTheTexturePixelAtThatCorner() throws Exception {
    var zip = temp.resolve("pack.zip");
    TestTiles.archive(
        zip,
        Map.of(
            "assets/minecraft/textures/block/four.png",
            TestTiles.image(2, 2, RED, GREEN, BLUE, YELLOW)));
    var atlas = new AtlasBuilder("sha256:" + "a".repeat(64), Optional.of(zip));
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                null,
                0,
                0,
                0,
                List.of("minecraft:block/four"),
                List.of(TestTiles.flat(0, 1, 0, -1, 0, 64, 0, 64))));
    var b = read(MeshBuilder.build("key", tile, atlas).mesh());
    var picture = atlas.atlas();

    // The flat quad's corners are (0,0), (0,1024), (1024,1024) and (1024,0) in texture units.
    assertEquals(RED, sampleVertex(picture, b, 0));
    assertEquals(BLUE, sampleVertex(picture, b, 1));
    assertEquals(YELLOW, sampleVertex(picture, b, 2));
    assertEquals(GREEN, sampleVertex(picture, b, 3));
  }

  @Test
  void aTextureStaysWhereItIsWhenLaterTilesNameMore() throws Exception {
    var zip = temp.resolve("pack.zip");
    TestTiles.archive(
        zip,
        Map.of(
            "assets/minecraft/textures/block/a.png", TestTiles.image(1, 1, RED),
            "assets/minecraft/textures/block/b.png", TestTiles.image(1, 1, BLUE)));
    var atlas = new AtlasBuilder("sha256:" + "a".repeat(64), Optional.of(zip));
    var first =
        MeshBuilder.build(
                "a",
                TestTiles.read(
                    temp,
                    TestTiles.json(
                        null,
                        0,
                        0,
                        0,
                        List.of("minecraft:block/a"),
                        List.of(TestTiles.flat(0, 1, 0, -1, 0, 64, 0, 64)))),
                atlas)
            .mesh();
    var before = atlas.atlas();
    var bytes = read(first).duplicate().order(ByteOrder.LITTLE_ENDIAN);

    var second =
        MeshBuilder.build(
                "b",
                TestTiles.read(
                    temp,
                    TestTiles.json(
                        null,
                        0,
                        1,
                        0,
                        List.of("minecraft:block/b"),
                        List.of(TestTiles.flat(0, 1, 0, -1, 4096, 64, 0, 64)))),
                atlas)
            .mesh();
    var after = atlas.atlas();

    assertNotEquals(before.fingerprint(), after.fingerprint());
    assertSame(after, atlas.atlas());
    assertEquals(before.width(), after.width());
    assertEquals(before.height(), after.height());
    assertEquals(RED, sampleVertex(after, bytes, 0));
    assertEquals(BLUE, sampleVertex(after, read(second), 0));
    assertTrue(after.rgba().isDirect());
  }

  @Test
  void aMissingTextureIsTheContractsFallbackMagenta() throws Exception {
    var atlas = conformanceAtlas();
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                TestTiles.CONFORMANCE_ASSETS,
                0,
                0,
                0,
                List.of("minecraft:block/not_there"),
                List.of(TestTiles.flat(0, 1, 0, -1, 0, 64, 0, 64))));
    var b = read(MeshBuilder.build("key", tile, atlas).mesh());

    assertEquals(MAGENTA, sampleVertex(atlas.atlas(), b, 0));
    assertEquals(1, atlas.missing());
  }

  @Test
  void onlyTheFirstFrameOfAnAnimatedTextureIsUsed() throws Exception {
    var atlas = conformanceAtlas();
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                TestTiles.CONFORMANCE_ASSETS,
                0,
                0,
                0,
                List.of("fixture:block/tall"),
                List.of(TestTiles.flat(0, 1, 0, -1, 0, 64, 0, 64))));
    var b = read(MeshBuilder.build("key", tile, atlas).mesh());

    // The fixture is 2 wide and 4 tall: a blue first frame, then a clear second one.
    for (int vertex = 0; vertex < 4; vertex++)
      assertEquals(0xFF5A5AC8, sampleVertex(atlas.atlas(), b, vertex));
  }

  @Test
  void aPixelKeepsItsAlphaForTheShaderToCutAtOneTwentyEightOrToBlend() throws Exception {
    var zip = temp.resolve("pack.zip");
    TestTiles.archive(
        zip,
        Map.of(
            "assets/minecraft/textures/block/edge.png",
            TestTiles.image(2, 2, 0x80102030, 0x7F102030, 0x80102030, 0x7F102030)));
    var atlas = new AtlasBuilder("sha256:" + "a".repeat(64), Optional.of(zip));
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                null,
                0,
                0,
                0,
                List.of("minecraft:block/edge"),
                List.of(TestTiles.flat(0, 1, 0, -1, 0, 64, 0, 64))));
    var b = read(MeshBuilder.build("key", tile, atlas).mesh());

    assertEquals(0x80102030, sampleVertex(atlas.atlas(), b, 0));
    assertEquals(0x7F102030, sampleVertex(atlas.atlas(), b, 3));
  }

  @Test
  void anArchiveWithNoTexturesStillHasTheWhiteAndTheFallbackBlocks() throws Exception {
    var atlas = new AtlasBuilder("none", Optional.empty());
    var picture = atlas.atlas();

    assertEquals(32, picture.width());
    assertEquals(WHITE, sample(picture, 0, 0));
    assertEquals(MAGENTA, sample(picture, 65535, 0));
    assertEquals(picture.width() * picture.height() * 4, picture.rgba().capacity());
  }
}
