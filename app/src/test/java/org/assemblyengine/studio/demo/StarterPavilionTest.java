package org.assemblyengine.studio.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MemberValue.BoxValue;
import org.assemblyengine.studio.serve.MemberValue.TextValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.junit.jupiter.api.Test;

class StarterPavilionTest {
  private static final Path STARTER =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/starter");
  private static final Path DESIGN = Path.of("pavilion.ae");
  private static final SceneClient.TilesRequest WORLD =
      new SceneClient.TilesRequest(
          Optional.empty(),
          Optional.empty(),
          0,
          List.of(SceneTile.Layer.WORLD),
          new Span(new Point(0, 0, 0), new Point(15, 0, 15)),
          Optional.empty(),
          "8c4b99b178d9");
  private static final int UNITS_PER_CELL = 64;

  @Test
  void thePavilionOpensWithGroundUnderItsDesignAndMatchingInspectorMembers() throws Exception {
    var site = DemoSite.openSample(STARTER.resolve("sites/pavilion"), DESIGN);
    var language = site.lsp();
    assertEquals(List.of(Path.of("site.ae"), DESIGN), site.designFiles());
    assertTrue(language.diagnostics().isEmpty());
    assertTrue(language.planFindings().isEmpty());
    assertFalse(language.elementsStale());
    assertEquals("platform", language.elements().getFirst().name());
    assertEquals(0, language.elements().getFirst().first());
    assertEquals(16, language.elements().size());

    var serve = new RecordedServe(STARTER.resolve("serve"));
    assertTrue(new ToolClient(serve).list().join().isEmpty());
    assertTrue(new JobClient(serve).list().join().isEmpty());
    var inspector = new WorkspaceClient(serve);
    var source = site.read(DESIGN).lines().toList();
    var design = new HashSet<Point>();
    for (var element : language.elements()) {
      var block = checkInspector(inspector, source, element);
      var cells = language.elementCells(element.name()).orElseThrow();
      assertEquals(language.fileVersions(), cells.versions());
      checkCells(element, cells, block, design);
    }
    assertEquals(448, design.size());

    var world = new SceneClient(serve).tiles(WORLD).get(5, TimeUnit.SECONDS);
    var tile = onlyTile(serve, world, SceneTile.Layer.WORLD, 814);
    var ground = levelGround(tile.quads());
    for (var cell : design) {
      if (cell.y() == 0) assertTrue(ground.contains(cell), "Missing support at " + cell);
    }
  }

  @Test
  void theRetainedDesignTileDrawsOpaqueMaterialsWithDirectionalLight() throws Exception {
    var site = DemoSite.openSample(STARTER.resolve("sites/pavilion"), DESIGN);
    var recording = site.recording().orElseThrow();
    var serve = recording.serve();
    assertEquals(2, serve.sceneRequests().size());
    assertEquals(WORLD, serve.sceneRequests().getFirst());
    var request = serve.sceneRequests().getLast();
    assertEquals(List.of(SceneTile.Layer.DESIGN), request.layers());
    var elements = Json.object(Json.read(STARTER.resolve("lsp/pavilion/elements.json")));
    assertEquals(elements.get("snapshot"), request.compile().orElseThrow());
    var reply = new SceneClient(serve).tiles(request).get(5, TimeUnit.SECONDS);
    assertEquals(request.compile(), reply.compile());
    assertEquals(site.lsp().elementVersions(), reply.versions());
    assertFalse(reply.stale());
    var tile = onlyTile(serve, reply, SceneTile.Layer.DESIGN, 674);
    checkDesignMaterials(tile.quads());

    try (var recorded = recording.openScene()) {
      recorded.loaded().get(5, TimeUnit.SECONDS);
      assertEquals(1, recorded.meshes().size());
      assertEquals(814, recorded.meshes().getFirst().quadCount());
      assertEquals(1, recorded.designMeshes().size());
      assertFalse(recorded.textured());
      var mesh = recorded.designMeshes().getFirst();
      assertEquals(reply.tiles().getFirst().key(), mesh.key());
      assertEquals(tile.quads().count(), mesh.quadCount());
      assertEquals(0, mesh.translucentQuads());
      assertShade(mesh, faceAt(tile.quads(), new Point(7, 10, 7), 1), 255);
      assertShade(mesh, faceAt(tile.quads(), new Point(7, 9, 7), 2), 204);
      assertShade(mesh, faceAt(tile.quads(), new Point(5, 9, 7), 0), 153);
      assertShade(mesh, faceAt(tile.quads(), new Point(2, 6, 3), 1), 128);
    }
  }

  private static SceneTile onlyTile(
      RecordedServe serve, SceneClient.Tiles reply, SceneTile.Layer layer, int count)
      throws Exception {
    assertTrue(reply.assets().isEmpty());
    assertEquals(1, reply.tiles().size());
    var ref = reply.tiles().getFirst();
    var tile = SceneTile.read(serve.siteRoot(), ref.path());
    assertEquals(layer, ref.layer());
    assertEquals(layer, tile.layer());
    assertEquals(0, tile.tx());
    assertEquals(0, tile.tz());
    assertEquals(ref.quads(), tile.quads().count());
    assertEquals(count, tile.quads().count());
    assertTrue(tile.assets().isEmpty());
    return tile;
  }

  private static void checkDesignMaterials(SceneTile.Quads quads) {
    var tints = new HashSet<Integer>();
    for (int q = 0; q < quads.count(); q++) {
      assertEquals(0, quads.translucent(q));
      assertEquals(0, quads.mark(q));
      assertEquals(1, quads.shade(q));
      assertEquals(-1, quads.texture(q));
      assertTrue(quads.tint(q) >= 0 && quads.tint(q) != 0xFF00FF);
      tints.add(quads.tint(q));
    }
    var stone = tintAt(quads, new Point(6, 1, 13), 1);
    var sandstone = tintAt(quads, new Point(6, 2, 12), 1);
    var granite = tintAt(quads, new Point(5, 2, 11), 1);
    var oak = tintAt(quads, new Point(4, 3, 11), 2);
    var darkPrismarine = tintAt(quads, new Point(7, 9, 5), 1);
    var prismarine = tintAt(quads, new Point(7, 10, 7), 1);
    assertEquals(tints, Set.of(stone, sandstone, granite, oak, darkPrismarine, prismarine));
    assertEquals(granite, tintAt(quads, new Point(10, 2, 11), 1));
    assertEquals(sandstone, tintAt(quads, new Point(7, 2, 11), 1));
    assertEquals(oak, tintAt(quads, new Point(5, 3, 10), 0));
    assertEquals(prismarine, tintAt(quads, new Point(7, 9, 7), 2));
    assertEquals(darkPrismarine, tintAt(quads, new Point(2, 6, 3), 1));
  }

  private static int tintAt(SceneTile.Quads quads, Point corner, int axis) {
    return quads.tint(faceAt(quads, corner, axis));
  }

  /// Opposite corners bound a unit face. The perpendicular axis stays fixed across them.
  private static int faceAt(SceneTile.Quads quads, Point corner, int axis) {
    long[] min = {corner.x(), corner.y(), corner.z()};
    int match = -1;
    for (int q = 0; q < quads.count(); q++) {
      if (!matches(quads, q, min, axis)) continue;
      assertEquals(-1, match, "Duplicate face at " + corner);
      match = q;
    }
    assertTrue(match >= 0, "Missing face at " + corner);
    return match;
  }

  private static boolean matches(SceneTile.Quads quads, int q, long[] min, int axis) {
    for (int coordinate = 0; coordinate < 3; coordinate++) {
      int a = quads.vertex(q, coordinate);
      int b = quads.vertex(q, 10 + coordinate);
      if (Math.min(a, b) != UNITS_PER_CELL * min[coordinate]
          || Math.abs(a - b) != (coordinate == axis ? 0 : UNITS_PER_CELL)) return false;
    }
    return true;
  }

  private static void assertShade(TileMesh mesh, int quad, int shade) {
    int flags =
        mesh.vertices().getShort(quad * VertexLayout.BYTES_PER_QUAD + VertexLayout.OFFSET_FLAGS);
    assertEquals(shade, VertexLayout.shade(flags));
  }

  private static String checkInspector(
      WorkspaceClient inspector, List<String> source, Element element) {
    assertEquals(DESIGN.toString(), element.path());
    assertEquals("cells " + element.name() + " {", source.get(element.first()));
    assertEquals("}", source.get(element.last()));
    var reply = inspector.members(element.path(), new Position(element.first(), 0)).join();
    assertEquals(element.name(), reply.element().name());
    assertFalse(reply.retained().stale());
    var box = element.box();
    var span =
        new Span(
            new Point(box.minX(), box.minY(), box.minZ()),
            new Point(box.maxX(), box.maxY(), box.maxZ()));
    assertEquals(new BoxValue(span), reply.members().getFirst().written().orElseThrow().value());
    var written = reply.members().get(1).written().orElseThrow();
    var block = (TextValue) written.value();
    var range = written.range();
    assertEquals(range.start().line(), range.end().line());
    assertEquals(
        "\"" + block.text() + "\"",
        source
            .get((int) range.start().line())
            .substring((int) range.start().character(), (int) range.end().character()));
    return block.text();
  }

  private static void checkCells(
      Element element, ElementCells cells, String block, Set<Point> design) {
    var box = element.box();
    int volume =
        (box.maxX() - box.minX() + 1)
            * (box.maxY() - box.minY() + 1)
            * (box.maxZ() - box.minZ() + 1);
    assertEquals(volume, cells.runs().stream().mapToInt(run -> run.length()).sum());
    for (var run : cells.runs()) {
      assertEquals(block, run.block());
      assertEquals("write", run.role());
      assertTrue(run.length() > 0 && run.x() >= box.minX() && run.lastX() <= box.maxX());
      assertTrue(run.y() >= box.minY() && run.y() <= box.maxY());
      assertTrue(run.z() >= box.minZ() && run.z() <= box.maxZ());
      for (int x = run.x(); x <= run.lastX(); x++)
        assertTrue(
            design.add(new Point(x, run.y(), run.z())), "Repeated cell in " + element.name());
    }
  }

  /// Tile coordinates are in 1/64-block units. A ground cell at y=-1 has its top face at y=0.
  private static Set<Point> levelGround(SceneTile.Quads quads) {
    var ground = new HashSet<Point>();
    for (int q = 0; q < quads.count(); q++) {
      assertEquals(0, quads.translucent(q));
      assertEquals(-1, quads.texture(q));
      assertTrue(quads.tint(q) >= 0 && quads.tint(q) != 0xFF00FF);
      if (quads.vertex(q, 1) != 0
          || quads.vertex(q, 6) != 0
          || quads.vertex(q, 11) != 0
          || quads.vertex(q, 16) != 0) continue;
      int x = Math.min(quads.vertex(q, 0), quads.vertex(q, 10)) / UNITS_PER_CELL;
      int z = Math.min(quads.vertex(q, 2), quads.vertex(q, 12)) / UNITS_PER_CELL;
      ground.add(new Point(x, 0, z));
    }
    return ground;
  }
}
