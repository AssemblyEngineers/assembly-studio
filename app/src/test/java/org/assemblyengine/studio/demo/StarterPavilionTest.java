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
import org.assemblyengine.studio.view3d.RecordedScene;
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
    var site = DemoSite.open(STARTER.resolve("sites/pavilion"));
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

    var scene = new SceneClient(serve);
    var tiles = scene.tiles(WORLD).get(5, TimeUnit.SECONDS).tiles();
    assertEquals(1, tiles.size());
    var ref = tiles.getFirst();
    var tile = SceneTile.read(serve.siteRoot(), ref.path());
    assertEquals(SceneTile.Layer.WORLD, tile.layer());
    assertEquals(0, tile.tx());
    assertEquals(0, tile.tz());
    assertEquals(ref.quads(), tile.quads().count());
    assertEquals(814, tile.quads().count());
    assertTrue(tile.assets().isEmpty());
    var ground = levelGround(tile.quads());
    for (var cell : design) {
      if (cell.y() == 0) assertTrue(ground.contains(cell), "Missing support at " + cell);
    }
    try (var recorded =
        new RecordedScene(scene, serve.siteRoot(), List.of(WORLD), Optional.empty())) {
      recorded.loaded().get(5, TimeUnit.SECONDS);
      assertEquals(1, recorded.meshes().size());
      assertFalse(recorded.textured());
    }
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
