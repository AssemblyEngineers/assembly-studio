package org.assemblyengine.studio.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.RecordedScene;
import org.assemblyengine.studio.view3d.TileMesh;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The world the demo's 3D view shows: the recorded tiles, the scene built from them, and the
/// camera it starts with.
class DemoSceneTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path SITE = ROOT.resolve("demo/sites/neotrains-east");
  private static final Path ARCHIVE = RealTerrainFixture.archive();
  private static final long WAIT_SECONDS = 60;
  // The tint of the fallback cube.
  private static final int FALLBACK_TINT = 0xFF00FF;

  @TempDir Path temp;

  private static RecordedServe serve() {
    return new RecordedServe(DemoScene.recordings(SITE));
  }

  @Test
  void theRecordedTilesAreTheOnesTheEngineListedAndValidateAgainstTheTileSchema() throws Exception {
    var serve = serve();
    var client = new SceneClient(serve);
    var seen = new ArrayList<String>();
    for (var request : DemoScene.requests()) {
      var reply = client.tiles(request).get(WAIT_SECONDS, TimeUnit.SECONDS);
      assertEquals(
          request.equals(DemoScene.requests().getLast()) ? 1 : 2,
          reply.tiles().size(),
          "each request lists the two tiles of its row, and the tower's lists its one");
      for (var ref : reply.tiles()) {
        // The read checks the file against the vendored scene-tile schema.
        var tile = SceneTile.read(serve.siteRoot(), ref.path());
        assertEquals(request.detail(), tile.detail());
        assertEquals(ref.detail(), tile.detail());
        assertEquals(ref.tx(), tile.tx());
        assertEquals(ref.tz(), tile.tz());
        assertEquals(ref.quads(), tile.quads().count());
        assertEquals(SceneTile.Layer.WORLD, tile.layer());
        assertEquals(reply.assets(), tile.assets());
        // The store names a tile's file for its key.
        assertTrue(ref.path().endsWith(ref.key().substring("sha256:".length()) + ".json"));
        seen.add(ref.tx() + "," + ref.tz() + "@" + ref.detail());
      }
    }
    assertEquals(List.of("1,-1@0", "2,-1@0", "1,0@1", "2,0@1", "2,-2@0"), seen);
  }

  @Test
  void theRecordedRegionsCoverTheDesignAndTheTilesAreSmall() throws Exception {
    long bytes = 0;
    var client = new SceneClient(serve());
    for (var request : DemoScene.requests())
      for (var ref : client.tiles(request).get(WAIT_SECONDS, TimeUnit.SECONDS).tiles())
        bytes += Files.size(serve().siteRoot().resolve(ref.path()));
    assertTrue(bytes < 16_000_000, "the recording stays small: " + bytes + " bytes");

    // The design's tiles are the detail 0 row, which is the one with z -64 to -1.
    var near = DemoScene.requests().get(0).region();
    assertTrue(near.min().x() <= DemoScene.DESIGN.min().x());
    assertTrue(near.max().x() >= DemoScene.DESIGN.max().x());
    assertTrue(near.min().z() <= DemoScene.DESIGN.min().z());
    assertTrue(near.max().z() >= DemoScene.DESIGN.max().z());
  }

  @Test
  void theDemoSourceBuildsMeshesFromTheRecordedTiles() throws Exception {
    var scene =
        new RecordedScene(
            new SceneClient(serve()), serve().siteRoot(), DemoScene.requests(), Optional.empty());
    scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);

    var meshes = scene.meshes();
    assertEquals(5, meshes.size());
    assertEquals(
        List.of(38_357, 40_252, 18_244, 23_425, 21_594),
        meshes.stream().map(TileMesh::quadCount).toList());
    assertEquals(
        List.of(0, 0, 1, 1, 0),
        meshes.stream().map(TileMesh::detail).toList(),
        "near, then far, then the tower's");
    for (var mesh : meshes) {
      assertTrue(mesh.vertices().isDirect());
      assertTrue(mesh.bounds().minY() < mesh.bounds().maxY());
    }
    assertEquals(
        List.of(64, 128, 64, 128, 128), meshes.stream().map(m -> m.bounds().ox()).toList());
    assertEquals(List.of(-64, -64, 0, 0, -128), meshes.stream().map(m -> m.bounds().oz()).toList());
    assertFalse(scene.textured(), "no archive was given");
  }

  @Test
  void theTowerTileRisesMoreThanSixteenBlocksAboveTheMeadowTheRealTerrainStopsAt()
      throws Exception {
    var scene =
        new RecordedScene(
            new SceneClient(serve()), serve().siteRoot(), DemoScene.requests(), Optional.empty());
    scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);

    var terrain = scene.meshes().subList(0, 4);
    for (var mesh : terrain) assertTrue(mesh.bounds().maxY() <= 64, "the real tiles stop at 63");
    var tower = scene.meshes().get(4).bounds();
    assertTrue(tower.maxY() - 63 > 16, "the tower stands over 16 blocks tall: " + tower);
    // The tower's footprint lies inside the one tile the tower request lists.
    var tile = DemoScene.TOWER_TILE;
    assertTrue(DemoScene.TOWER.min().x() >= tile.min().x());
    assertTrue(DemoScene.TOWER.max().x() <= tile.max().x());
    assertTrue(DemoScene.TOWER.min().z() >= tile.min().z());
    assertTrue(DemoScene.TOWER.max().z() <= tile.max().z());
  }

  @Test
  void theRecordedTilesDrawWaterAsTranslucentQuadsOfTheWaterTexturesNotTheFallback()
      throws Exception {
    var serve = serve();
    var client = new SceneClient(serve);
    var water = Set.of("minecraft:block/water_still", "minecraft:block/water_flow");
    int translucent = 0;
    int fallback = 0;
    // The tower's meadow has no water, so only the captured terrain is read here.
    for (var request : DemoScene.requests().subList(0, 2)) {
      for (var ref : client.tiles(request).get(WAIT_SECONDS, TimeUnit.SECONDS).tiles()) {
        var tile = SceneTile.read(serve.siteRoot(), ref.path());
        var quads = tile.quads();
        assertTrue(quads.hasTranslucent(), ref.path() + " is a tile of format 3");
        int inTile = 0;
        for (int q = 0; q < quads.count(); q++) {
          boolean textured = quads.texture(q) >= 0;
          boolean isWater = textured && water.contains(tile.textures().get(quads.texture(q)));
          if (quads.translucent(q) == 1) {
            inTile++;
            assertTrue(isWater, "a translucent quad has a water texture: " + q);
          }
          // The magenta of a block the archive has no model for, which the water no longer is.
          if (quads.tint(q) == FALLBACK_TINT) {
            fallback++;
            assertFalse(textured, "a fallback quad has no texture: " + q);
            assertEquals(0, quads.translucent(q));
          }
          if (isWater) assertTrue(quads.tint(q) != FALLBACK_TINT);
        }
        assertTrue(inTile > 0, ref.path() + " has water");
        translucent += inTile;
      }
    }
    assertEquals(18_024, translucent);
    // Two chests, which the archive has no block model for, are the only fallback left.
    assertEquals(8, fallback);
  }

  @Test
  void theDemoSceneKeepsTheWaterQuadsLastInEachMeshAsTheViewDrawsThemBlended() throws Exception {
    var scene =
        new RecordedScene(
            new SceneClient(serve()), serve().siteRoot(), DemoScene.requests(), Optional.empty());
    scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);

    assertEquals(
        List.of(4_959, 6_635, 3_233, 3_197, 0),
        scene.meshes().stream().map(TileMesh::translucentQuads).toList());
  }

  @Test
  void withoutTheArchiveEveryTextureIsOneFlatGrayAndNeverTheMissingMagenta() throws Exception {
    var scene =
        new RecordedScene(
            new SceneClient(serve()), serve().siteRoot(), DemoScene.requests(), Optional.empty());
    scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);

    // The atlas is a grid of two by two cells whose third, bottom left, is the flat gray. No vertex
    // samples the second, top right, which is the magenta a missing texture gets. A quad of no
    // texture samples the white first cell.
    var atlas = scene.atlas();
    int side = atlas.width();
    int at = (side / 2) * side * 4;
    for (int channel = 0; channel < 3; channel++)
      assertEquals(0xA8, atlas.rgba().get(at + channel) & 0xff);
    for (var mesh : scene.meshes()) {
      var vertices = mesh.vertices().duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
      for (int v = 0; v < mesh.quadCount() * 4; v += 53) {
        int u = vertices.getShort(v * TileMesh.VERTEX_BYTES + 6) & 0xffff;
        int t = vertices.getShort(v * TileMesh.VERTEX_BYTES + 8) & 0xffff;
        assertFalse(u >= 0x8000 && t < 0x8000, "vertex " + v + " samples the magenta cell");
      }
    }
  }

  @Test
  void anArchiveThatIsNotTheOneTheTilesNameIsNotUsed() throws Exception {
    var other = temp.resolve("other.zip");
    Files.write(other, "not the archive".getBytes(StandardCharsets.UTF_8));
    var scene =
        new RecordedScene(
            new SceneClient(serve()), serve().siteRoot(), DemoScene.requests(), Optional.of(other));
    scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);

    assertFalse(scene.textured());
    assertEquals(5, scene.meshes().size());
  }

  @Test
  void theArchiveTheTilesNameTexturesTheQuadsWhenItIsAtHand() throws Exception {
    assertTrue(Files.isRegularFile(ARCHIVE), RealTerrainFixture.instructions());
    var scene =
        new RecordedScene(
            new SceneClient(serve()),
            serve().siteRoot(),
            DemoScene.requests(),
            Optional.of(ARCHIVE));
    scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);

    assertTrue(scene.textured());
    assertEquals(5, scene.meshes().size());
  }

  @Test
  void aRequestNoRecordingAnswersFailsTheLoadInsteadOfInventingTiles() {
    var unrecorded =
        new SceneClient.TilesRequest(
            Optional.of("assets.zip"),
            Optional.empty(),
            0,
            List.of(SceneTile.Layer.WORLD),
            DemoScene.requests().get(1).region(),
            Optional.empty(),
            "fd1ccbebc1d0");
    var scene =
        new RecordedScene(
            new SceneClient(serve()), serve().siteRoot(), List.of(unrecorded), Optional.empty());

    var failure =
        assertThrows(
            ExecutionException.class, () -> scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS));
    assertInstanceOfIo(failure.getCause());
    assertTrue(scene.meshes().isEmpty());
    assertNull(scene.atlas());
  }

  private static void assertInstanceOfIo(Throwable failure) {
    assertNotNull(failure);
    assertTrue(failure instanceof IOException, failure.toString());
  }

  @Test
  void theDesignAreaIsTheBoxAroundTheCellsOfTheDemoPlots() throws Exception {
    var box = Pattern.compile("(min|max) = \\[(-?\\d+), (-?\\d+), (-?\\d+)]");
    long[] low = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE};
    long[] high = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};
    try (Stream<Path> plots = Files.list(SITE.resolve("plots"))) {
      for (var plot : plots.filter(p -> p.toString().endsWith(".ae")).toList()) {
        var matcher = box.matcher(Files.readString(plot));
        while (matcher.find()) {
          for (int axis = 0; axis < 3; axis++) {
            long value = Long.parseLong(matcher.group(2 + axis));
            if (matcher.group(1).equals("min")) low[axis] = Math.min(low[axis], value);
            else high[axis] = Math.max(high[axis], value);
          }
        }
      }
    }
    assertEquals(new Point(low[0], low[1], low[2]), DemoScene.DESIGN.min());
    assertEquals(new Point(high[0], high[1], high[2]), DemoScene.DESIGN.max());
  }

  @Test
  void theHomeCameraSeesTheDesignTheTowerAndItsMeadowWholeInATallPane() {
    var home = DemoScene.home();
    assertTrue(home.distance() > 20 && home.distance() < 200, "distance " + home.distance());
    // The eye is south of the design, in the region the recorded terrain covers.
    assertTrue(home.eye()[2] > DemoScene.DESIGN.max().z());

    // 0.75 is the 3D view of a 1440 by 900 workspace with the site tree open, the narrowest pane
    // that shows the recorded camera unchanged. The tower stood past its right edge when the
    // camera framed the design alone, and the recorded-home fit cannot see terrain to correct that.
    for (double aspect : new double[] {0.75, 1.0, 1.8}) {
      for (var box : List.of(DemoScene.DESIGN, DemoScene.TOWER, meadow())) {
        for (double[] corner : corners(box.min(), box.max())) {
          double[] ndc = project(home, aspect, corner);
          assertTrue(
              Math.abs(ndc[0]) <= 1 && Math.abs(ndc[1]) <= 1 && ndc[2] <= 1,
              "corner "
                  + java.util.Arrays.toString(corner)
                  + " at aspect "
                  + aspect
                  + " projects to "
                  + ndc[0]
                  + ", "
                  + ndc[1]);
        }
      }
    }
  }

  // The top of the tower tile, at the height of the tower's lowest floor. Its east edge was cut
  // off by the pane when only the design and the tower were measured.
  private static Span meadow() {
    var tile = DemoScene.TOWER_TILE;
    long floor = DemoScene.TOWER.min().y();
    return new Span(
        new Point(tile.min().x(), floor, tile.min().z()),
        new Point(tile.max().x(), floor, tile.max().z()));
  }

  private static List<double[]> corners(Point min, Point max) {
    var out = new ArrayList<double[]>();
    for (long x : new long[] {min.x(), max.x() + 1})
      for (long y : new long[] {min.y(), max.y() + 1})
        for (long z : new long[] {min.z(), max.z() + 1}) out.add(new double[] {x, y, z});
    return out;
  }

  private static double[] project(Camera camera, double aspect, double[] p) {
    float[] m = camera.viewProjection(aspect, false);
    double x = m[0] * p[0] + m[4] * p[1] + m[8] * p[2] + m[12];
    double y = m[1] * p[0] + m[5] * p[1] + m[9] * p[2] + m[13];
    double z = m[2] * p[0] + m[6] * p[1] + m[10] * p[2] + m[14];
    double w = m[3] * p[0] + m[7] * p[1] + m[11] * p[2] + m[15];
    return new double[] {x / w, y / w, z / w};
  }
}
