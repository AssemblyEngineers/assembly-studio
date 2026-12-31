package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.serve.SceneTile;
import org.junit.jupiter.api.Test;

/// Meshes of real terrain tiles from the saved 10,000 chunk region.
class RealTilesTest {
  private static final Path SITE = RealTerrainFixture.regionWorld();
  private static final Path TILES = SITE.resolve(".ae-world/scene/tiles");
  private static final Path ARCHIVE = RealTerrainFixture.archive();

  @Test
  void aFewRealTilesBecomeMeshesWithTheirQuadsAndBytesCounted() throws Exception {
    RealTerrainFixture.requireRegionCapture();
    assertTrue(Files.isDirectory(TILES), RealTerrainFixture.instructions());
    assertTrue(Files.isRegularFile(ARCHIVE), RealTerrainFixture.instructions());

    // The three largest tiles, so the check is on real work and not on empty columns.
    List<Path> largest;
    try (var files = Files.list(TILES)) {
      largest =
          files
              .filter(f -> f.getFileName().toString().endsWith(".json"))
              .sorted(Comparator.comparingLong(RealTilesTest::size).reversed())
              .limit(3)
              .toList();
    }
    assertFalse(largest.isEmpty());

    long totalQuads = 0;
    long totalBytes = 0;
    long started = System.nanoTime();
    AtlasBuilder atlas = null;
    for (Path file : largest) {
      SceneTile tile = SceneTile.read(SITE, SITE.relativize(file).toString());
      if (atlas == null)
        atlas = new AtlasBuilder(tile.assets().orElse("none"), Optional.of(ARCHIVE));
      var built = MeshBuilder.build("real", tile, atlas);
      var mesh = built.mesh();

      assertEquals(tile.quads().count(), mesh.quadCount() + built.dropped());
      assertEquals(mesh.quadCount() * VertexLayout.BYTES_PER_QUAD, mesh.vertices().limit());
      assertTrue(mesh.vertices().isDirect());
      assertEquals(ByteOrder.LITTLE_ENDIAN, mesh.vertices().order());
      assertEquals(tile.tx() * 64, mesh.bounds().ox());
      assertEquals(tile.tz() * 64, mesh.bounds().oz());
      assertTrue(mesh.bounds().minY() <= mesh.bounds().maxY());
      var b = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
      for (int v = 0; v < mesh.quadCount() * 4; v += 97) {
        int at = v * VertexLayout.BYTES_PER_VERTEX;
        int x = b.getShort(at);
        int z = b.getShort(at + 4);
        assertTrue(x >= -128 && x <= VertexLayout.TILE_UNITS + 128, "x " + x);
        assertTrue(z >= -128 && z <= VertexLayout.TILE_UNITS + 128, "z " + z);
      }
      totalQuads += mesh.quadCount();
      totalBytes += mesh.vertices().limit();
      System.out.printf(
          "real tile (%d, %d) detail %d: %d quads, %d vertex bytes, %d dropped, file %d bytes%n",
          tile.tx(),
          tile.tz(),
          tile.detail(),
          mesh.quadCount(),
          mesh.vertices().limit(),
          built.dropped(),
          size(file));
    }
    long millis = (System.nanoTime() - started) / 1_000_000;
    var picture = atlas.atlas();
    System.out.printf(
        "real tiles: %d quads, %d bytes in %d ms; atlas %d by %d (%d bytes), %d textures missing%n",
        totalQuads,
        totalBytes,
        millis,
        picture.width(),
        picture.height(),
        picture.rgba().capacity(),
        atlas.missing());
    assertTrue(totalQuads > 0);
  }

  private static long size(Path file) {
    try {
      return Files.size(file);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
