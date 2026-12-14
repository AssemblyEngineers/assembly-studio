package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.view3d.TileStreamer.Config;
import org.assemblyengine.studio.view3d.TileStreamer.DesignRefusal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The design layer of the loader against a stand-in engine that holds a retained compile: the
/// requests carry its identity, a new identity asks again, and the two refusals that asking again
/// cannot change are remembered until the identity changes.
class TileStreamerDesignTest {
  private static final String ONE = "1".repeat(64);
  private static final String TWO = "2".repeat(64);

  @TempDir Path site;
  private final List<TileStreamer> opened = new ArrayList<>();
  private final List<Throwable> failures = new CopyOnWriteArrayList<>();

  @BeforeEach
  void archive() throws IOException {
    Files.copy(TestTiles.conformanceArchive(), site.resolve("assets.zip"));
  }

  @AfterEach
  void close() throws InterruptedException {
    opened.forEach(TileStreamer::close);
    for (var streamer : opened) assertTrue(streamer.awaitStopped(10));
  }

  private TileStreamer streamer(FakeEngine engine) {
    var config =
        new Config(
            site,
            Optional.of("assets.zip"),
            Optional.empty(),
            Optional.empty(),
            "snap",
            List.of(SceneTile.Layer.WORLD, SceneTile.Layer.DESIGN),
            64,
            4,
            1 << 26,
            2,
            2);
    var streamer = new TileStreamer(new SceneClient(engine), config);
    streamer.onFailure(failures::add);
    opened.add(streamer);
    return streamer;
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean()) {
      assertTrue(System.nanoTime() < deadline, "timed out");
      Thread.sleep(5);
    }
  }

  private static List<FakeEngine.Request> designRequests(FakeEngine engine) {
    return engine.requests().stream().filter(r -> r.layers().contains("design")).toList();
  }

  @Test
  void noDesignIsAskedForWithoutACompileAndTheCompileRidesOnEveryDesignRequest() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    var streamer = streamer(engine);

    streamer.view(32, 32, 64);
    await(() -> streamer.idle() && !streamer.meshes().isEmpty());
    assertTrue(designRequests(engine).isEmpty(), "the engine would refuse design with no compile");
    assertTrue(streamer.designMeshes().isEmpty());

    streamer.setCompile(Optional.of(ONE));
    await(() -> streamer.idle() && !streamer.designMeshes().isEmpty());

    assertFalse(designRequests(engine).isEmpty());
    for (var request : designRequests(engine)) {
      assertEquals(Optional.of(ONE), request.compile());
      assertEquals(List.of("design"), request.layers(), "a request is for one layer");
    }
    for (var request : engine.requests())
      if (request.layers().contains("world"))
        assertEquals(Optional.empty(), request.compile(), "the world has no use for it");
    assertEquals(streamer.meshes().size(), streamer.designMeshes().size());
    assertEquals(Optional.of(ONE), streamer.compile());
    assertTrue(failures.isEmpty(), failures.toString());
  }

  @Test
  void aNewCompileAsksForTheDesignAgainAndLeavesTheWorldAlone() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    engine.cellRuns = List.of(run("floor", 2, 1, 3, 5));
    var streamer = streamer(engine);
    streamer.setCompile(Optional.of(ONE));
    streamer.view(32, 32, 64);
    await(() ->
        streamer.idle() && !streamer.designMeshes().isEmpty() && streamer.design().tilesHeld() > 0);
    var before = streamer.designMeshes();
    long worldRequests =
        engine.requests().stream().filter(r -> r.layers().contains("world")).count();
    assertTrue(
        engine.cellRequests().stream().allMatch(r -> ONE.equals(r.get("compile"))),
        "cells are asked for by the compile too");

    engine.retained = TWO;
    streamer.setCompile(Optional.of(TWO));
    await(() ->
        streamer.idle()
            && !streamer.designMeshes().isEmpty()
            && streamer.designMeshes().stream().noneMatch(before::contains));

    assertTrue(designRequests(engine).stream().anyMatch(r -> r.compile().equals(Optional.of(TWO))));
    assertEquals(
        worldRequests,
        engine.requests().stream().filter(r -> r.layers().contains("world")).count(),
        "the world is not asked for again");
    assertEquals(before.size(), streamer.designMeshes().size());
    for (var mesh : streamer.designMeshes()) assertFalse(before.contains(mesh));
    await(() ->
        engine.cellRequests().stream().anyMatch(r -> TWO.equals(r.get("compile")))
            && streamer.idle()
            && streamer.design().tilesHeld() > 0);
    assertTrue(failures.isEmpty(), failures.toString());
  }

  @Test
  void theSameCompileChangesNothing() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    var streamer = streamer(engine);
    streamer.setCompile(Optional.of(ONE));
    streamer.view(32, 32, 64);
    await(streamer::idle);
    int asked = engine.requests().size();
    streamer.setCompile(Optional.of(ONE));
    assertTrue(streamer.idle());
    assertEquals(asked, engine.requests().size());
  }

  @Test
  void aCompileWithNoDesignIsNotAskedAgainUntilTheCompileChanges() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = null;
    var streamer = streamer(engine);
    streamer.view(32, 32, 64);
    streamer.setCompile(Optional.of(ONE));

    await(() -> streamer.designRefusal().equals(Optional.of(DesignRefusal.NO_DESIGN)));
    await(streamer::idle);
    int asked = designRequests(engine).size();
    streamer.view(32, 32, 64);
    streamer.view(40, 40, 64);
    await(streamer::idle);
    assertEquals(asked, designRequests(engine).size(), "asking again cannot change the answer");
    assertTrue(failures.isEmpty(), "it is a state to show, not a failure to load: " + failures);
    assertFalse(streamer.meshes().isEmpty(), "the world draws all the same");

    engine.retained = TWO;
    streamer.setCompile(Optional.of(TWO));
    assertEquals(Optional.empty(), streamer.designRefusal());
    await(() -> streamer.idle() && !streamer.designMeshes().isEmpty());
  }

  @Test
  void contentModifiedLeavesTheDesignOnScreenAndWaitsForTheNextCompile() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    var streamer = streamer(engine);
    streamer.setCompile(Optional.of(ONE));
    streamer.view(32, 32, 64);
    await(() -> streamer.idle() && !streamer.designMeshes().isEmpty());
    var shown = streamer.designMeshes();

    // The engine has moved on, and the streamer has not heard the new identity yet.
    engine.retained = TWO;
    streamer.refresh();
    await(() ->
        streamer.designRefusal().equals(Optional.of(DesignRefusal.CONTENT_MODIFIED))
            && streamer.idle());
    assertEquals(shown, streamer.designMeshes(), "the old design stays until a new one arrives");
    int asked = designRequests(engine).size();
    streamer.refresh();
    streamer.view(33, 33, 64);
    await(streamer::idle);
    assertEquals(asked, designRequests(engine).size());
    assertTrue(failures.isEmpty(), failures.toString());

    streamer.setCompile(Optional.of(TWO));
    await(() -> streamer.idle() && streamer.designMeshes().stream().noneMatch(shown::contains));
    assertEquals(Optional.empty(), streamer.designRefusal());
  }

  @Test
  void aLayerCanBeHiddenAndShownAgainWithoutAnyRequest() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    var streamer = streamer(engine);
    streamer.setCompile(Optional.of(ONE));
    streamer.view(32, 32, 64);
    await(() -> streamer.idle() && !streamer.designMeshes().isEmpty());
    int asked = engine.requests().size();
    var design = streamer.designMeshes();

    streamer.setVisible(SceneTile.Layer.DESIGN, false);
    assertTrue(streamer.designMeshes().isEmpty());
    assertFalse(streamer.meshes().isEmpty());
    streamer.setVisible(SceneTile.Layer.WORLD, false);
    assertTrue(streamer.meshes().isEmpty());
    assertFalse(streamer.isVisible(SceneTile.Layer.WORLD));

    streamer.setVisible(SceneTile.Layer.DESIGN, true);
    streamer.setVisible(SceneTile.Layer.WORLD, true);
    assertEquals(design, streamer.designMeshes());
    assertNotEquals(0, streamer.meshes().size());
    assertEquals(asked, engine.requests().size());
  }

  @Test
  void aCompileThatGoesAwayTakesTheDesignWithIt() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    var streamer = streamer(engine);
    streamer.setCompile(Optional.of(ONE));
    streamer.view(32, 32, 64);
    await(() -> streamer.idle() && !streamer.designMeshes().isEmpty());

    streamer.setCompile(Optional.empty());
    assertTrue(streamer.designMeshes().isEmpty());
    assertEquals(0, streamer.design().tilesHeld(), "no cell outlives its compile");
    assertFalse(streamer.meshes().isEmpty());
  }

  /// A write run of the design cells file.
  static String run(String owner, int x, int y, int z, int length) {
    return "{\"block\":\"minecraft:stone\",\"held\":false,\"in_place\":false,\"length\":"
        + length
        + ",\"owner\":\""
        + owner
        + "\",\"properties\":{},\"role\":\"write\",\"x\":"
        + x
        + ",\"y\":"
        + y
        + ",\"z\":"
        + z
        + "}";
  }
}
