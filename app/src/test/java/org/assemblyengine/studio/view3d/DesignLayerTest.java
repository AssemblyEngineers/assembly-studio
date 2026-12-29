package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The design cells Studio holds for picking and for the highlight, against a stand-in engine that
/// writes real cells files.
class DesignLayerTest {
  private static final String ONE = "1".repeat(64);
  private static final String TWO = "2".repeat(64);

  @TempDir Path site;
  private final List<Throwable> failures = new CopyOnWriteArrayList<>();
  private DesignLayer layer;

  @AfterEach
  void close() {
    if (layer != null) layer.close();
  }

  private DesignLayer layer(ServeChannel channel) {
    layer = new DesignLayer(new SceneClient(channel), site, () -> {}, (c, f) -> failures.add(f));
    return layer;
  }

  private static List<TilePlan.Wanted> tiles(long... coordinates) {
    var wanted = new java.util.ArrayList<TilePlan.Wanted>();
    for (int i = 0; i < coordinates.length; i += 2)
      wanted.add(
          new TilePlan.Wanted(
              new TilePlan.Id(SceneTile.Layer.DESIGN, coordinates[i], coordinates[i + 1], 0), 0));
    return wanted;
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean()) {
      assertTrue(System.nanoTime() < deadline, "timed out");
      Thread.sleep(5);
    }
  }

  private static Ray down(double x, double z) {
    return new Ray(new double[] {x, 30, z}, new double[] {0, -1, 0});
  }

  private static String conflictRun(int x, int y, int z, int length, String... elements) {
    var names = new java.util.StringJoiner("\",\"", "[\"", "\"]");
    for (var element : elements) names.add(element);
    return "{\"elements\":"
        + names
        + ",\"length\":"
        + length
        + ",\"role\":\"conflict\",\"x\":"
        + x
        + ",\"y\":"
        + y
        + ",\"z\":"
        + z
        + "}";
  }

  @Test
  void cellsAreAskedForByCompileOverWholeTilesAndThenPickable() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    engine.cellRuns =
        List.of(
            TileStreamerDesignTest.run("floor", 2, 1, 3, 5),
            conflictRun(8, 2, 8, 2, "floor", "wall"));
    var layer = layer(engine);
    layer.compile(Optional.of(ONE));

    layer.ensure(Optional.of(ONE), tiles(0, 0), 0, 0);
    await(() -> layer.idle() && layer.tilesHeld() == 1);

    var request = engine.cellRequests().getFirst();
    assertEquals(ONE, request.get("compile"));
    assertEquals(
        Map.of("min", List.of(0L, -512L, 0L), "max", List.of(63L, 511L, 63L)),
        request.get("region"));
    var floor = layer.pick(down(4.5, 3.5), null).orElseThrow();
    assertEquals("floor", floor.owner());
    assertEquals(List.of(), floor.others());
    var contested = layer.pick(down(9.5, 8.5), null).orElseThrow();
    assertEquals(Role.CONFLICT, contested.role());
    assertEquals("floor", contested.owner());
    assertEquals(List.of("wall"), contested.others());
    assertTrue(layer.pick(down(30.5, 30.5), null).isEmpty(), "no cell there");

    layer.ensure(Optional.of(ONE), tiles(0, 0), 0, 0);
    assertEquals(1, engine.cellRequests().size(), "a tile held is not asked for again");
    assertTrue(failures.isEmpty(), failures.toString());
  }

  @Test
  void theCellsHeldAreReadAsSlicesAndTheListenersHearEachArrival() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    engine.cellRuns =
        List.of(
            TileStreamerDesignTest.run("floor", 2, 1, 3, 5),
            conflictRun(8, 2, 8, 2, "floor", "wall"));
    var layer = layer(engine);
    var heard = new java.util.concurrent.atomic.AtomicInteger();
    layer.onChange(heard::incrementAndGet);
    assertTrue(layer.extent().isEmpty(), "nothing is held before the first tiles");
    layer.compile(Optional.of(ONE));
    assertTrue(layer.kinds().isEmpty());
    layer.ensure(Optional.of(ONE), tiles(0, 0), 0, 0);
    await(() -> layer.idle() && layer.tilesHeld() == 1);
    assertTrue(heard.get() >= 1, "the arrival of cells is reported");

    var floor = layer.slice(SliceSource.Plane.LAYER, 1, 100);
    assertEquals(1, floor.runs().size());
    assertEquals("floor", floor.runs().getFirst().owner());
    var conflict = layer.slice(SliceSource.Plane.SECTION, 8, 100).runs().getFirst();
    assertEquals(CellRun.Kind.CONFLICT, conflict.kind());
    assertEquals(List.of("floor", "wall"), conflict.elements());
    assertEquals(2, layer.extent().orElseThrow().maxY());
    assertEquals(java.util.Set.of(CellRun.Kind.WRITE, CellRun.Kind.CONFLICT), layer.kinds());

    int before = heard.get();
    layer.compile(Optional.of(TWO));
    assertTrue(heard.get() > before, "a new compile is reported");
    assertTrue(layer.holdsOlderCells(), "keep the previous slices until the replacement arrives");
    assertEquals(floor, layer.slice(SliceSource.Plane.LAYER, 1, 100));
    assertTrue(layer.pick(down(4.5, 3.5), null).isEmpty(), "do not pick from the older design");
    engine.retained = TWO;
    engine.cellRuns = List.of(TileStreamerDesignTest.run("wall", 2, 5, 3, 5));
    layer.ensure(Optional.of(TWO), tiles(0, 0), 0, 0);
    await(() -> layer.idle() && !layer.holdsOlderCells());
    assertTrue(layer.slice(SliceSource.Plane.LAYER, 1, 100).runs().isEmpty());
    assertEquals("wall", layer.slice(SliceSource.Plane.LAYER, 5, 100).runs().getFirst().owner());
  }

  @Test
  void aNewCompileDropsTheCellsAndAReplyForTheOldOneChangesNothing() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    engine.cellRuns = List.of(TileStreamerDesignTest.run("floor", 2, 1, 3, 5));
    var held = new Held(engine);
    var layer = layer(held);
    layer.compile(Optional.of(ONE));
    layer.ensure(Optional.of(ONE), tiles(0, 0), 0, 0);
    await(() -> held.pending() == 1);

    layer.compile(Optional.of(TWO));
    held.release();
    Thread.sleep(100);
    assertEquals(0, layer.tilesHeld(), "the late reply is for a compile that has gone");
    assertTrue(layer.pick(down(4.5, 3.5), null).isEmpty());

    // The same tile is asked for again, by the new compile.
    engine.retained = TWO;
    layer.ensure(Optional.of(TWO), tiles(0, 0), 0, 0);
    held.release();
    await(() -> layer.tilesHeld() == 1);
    assertEquals(TWO, engine.cellRequests().getLast().get("compile"));

    layer.compile(Optional.empty());
    assertEquals(0, layer.tilesHeld(), "no cell outlives its compile");
    assertTrue(layer.pick(down(4.5, 3.5), null).isEmpty());
  }

  @Test
  void theHighlightMarksTheCellsOfTheElementWithoutAShellBetweenNeighbouringRuns()
      throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    engine.cellRuns =
        List.of(
            TileStreamerDesignTest.run("floor", 2, 1, 3, 5),
            TileStreamerDesignTest.run("floor", 2, 1, 4, 5),
            TileStreamerDesignTest.run("roof", 2, 6, 3, 5),
            conflictRun(8, 2, 8, 1, "wall", "floor"));
    var layer = layer(engine);
    layer.compile(Optional.of(ONE));
    layer.ensure(Optional.of(ONE), tiles(0, 0), 0, 0);
    await(() -> layer.idle() && layer.tilesHeld() == 1);

    layer.highlight("floor");
    await(() -> !layer.highlightMeshes().isEmpty());
    assertEquals("floor", layer.highlighted());
    int quads = layer.highlightMeshes().stream().mapToInt(TileMesh::quadCount).sum();
    // Two touching runs are one slab: its six faces less nothing, plus the six of the cell it
    // contests, minus the side the two runs share.
    assertEquals(12 - 2 + 6, quads);

    layer.highlight("roof");
    await(() -> layer.highlightMeshes().stream().mapToInt(TileMesh::quadCount).sum() == 6);

    layer.highlight("nobody");
    await(() -> layer.highlightMeshes().isEmpty());

    layer.highlight("floor");
    await(() -> !layer.highlightMeshes().isEmpty());
    layer.highlight(null);
    assertTrue(layer.highlightMeshes().isEmpty(), "clearing is immediate");
    assertNull(layer.highlighted());
  }

  @Test
  void theHighlightIsDroppedWithItsCompile() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    engine.cellRuns = List.of(TileStreamerDesignTest.run("floor", 2, 1, 3, 5));
    var layer = layer(engine);
    layer.compile(Optional.of(ONE));
    layer.ensure(Optional.of(ONE), tiles(0, 0), 0, 0);
    await(() -> layer.idle() && layer.tilesHeld() == 1);
    layer.highlight("floor");
    await(() -> !layer.highlightMeshes().isEmpty());

    layer.compile(Optional.of(TWO));
    assertTrue(layer.highlightMeshes().isEmpty());
    assertEquals("floor", layer.highlighted(), "the selection stays, its cells are read again");

    engine.retained = TWO;
    layer.ensure(Optional.of(TWO), tiles(0, 0), 0, 0);
    await(() -> !layer.highlightMeshes().isEmpty());
  }

  @Test
  void aCellsFileThatBreaksTheContractIsAFailureAndNothingIsHeld() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    engine.cellRuns = List.of("{\"role\":\"write\",\"x\":1}");
    var layer = layer(engine);
    layer.compile(Optional.of(ONE));
    layer.ensure(Optional.of(ONE), tiles(0, 0), 0, 0);
    await(() -> !failures.isEmpty());
    assertInstanceOf(MalformedReply.class, failures.getFirst());
    assertEquals(0, layer.tilesHeld());
  }

  /// The tiles of a square `side` tiles across from the origin, each as far as its centre is from
  /// the camera at `(x, z)`.
  private static List<TilePlan.Wanted> square(int side, double x, double z) {
    var wanted = new java.util.ArrayList<TilePlan.Wanted>();
    for (int tz = 0; tz < side; tz++)
      for (int tx = 0; tx < side; tx++)
        wanted.add(
            new TilePlan.Wanted(
                new TilePlan.Id(SceneTile.Layer.DESIGN, tx, tz, 0),
                TilePlan.centerDistance(x, z, tx, tz)));
    return wanted;
  }

  private static long tileX(Map<String, Object> request, int corner) {
    var region = (Map<?, ?>) request.get("region");
    return Math.floorDiv((Long) ((List<?>) region.get(corner == 0 ? "min" : "max")).get(0), 64);
  }

  private static long tileZ(Map<String, Object> request, int corner) {
    var region = (Map<?, ?>) request.get("region");
    return Math.floorDiv((Long) ((List<?>) region.get(corner == 0 ? "min" : "max")).get(2), 64);
  }

  /// A far view wants the cells of hundreds of tiles. Asked for all at once, they took every place
  /// the engine connection has for an unanswered request, and the cells read of an agent's
  /// checkpoint was refused as busy, so the checkpoint kept no cells.
  @Test
  void aFarViewAsksForItsCellsAFewRequestsAtATimeNearestFirst() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    var held = new Held(engine);
    var layer = layer(held);
    layer.compile(Optional.of(ONE));

    layer.ensure(Optional.of(ONE), square(20, 0, 0), 0, 0);

    assertEquals(DesignLayer.MAX_REQUESTS, held.pending(), "only a few are out at once");
    var first = engine.cellRequests().getFirst();
    assertEquals(0, tileX(first, 0), "the nearest is asked for first");
    assertEquals(0, tileZ(first, 0));
    var tilesAsked = new java.util.HashSet<String>();
    int answered = 0;
    while (!layer.idle()) {
      assertTrue(answered++ < 100, "the cells were all asked for");
      assertTrue(held.pending() <= DesignLayer.MAX_REQUESTS, "pending " + held.pending());
      held.release();
      await(() -> held.pending() > 0 || layer.idle());
    }
    for (var request : engine.cellRequests())
      for (long tz = tileZ(request, 0); tz <= tileZ(request, 1); tz++)
        for (long tx = tileX(request, 0); tx <= tileX(request, 1); tx++)
          assertTrue(tilesAsked.add(tx + "," + tz), "asked twice: " + tx + "," + tz);
    assertEquals(400, tilesAsked.size());
    assertEquals(16, engine.cellRequests().size(), "in blocks of 25 tiles");
    assertTrue(failures.isEmpty(), failures.toString());
  }

  /// The engine gives every tile of a compile it no longer holds the same refusal, so the requests
  /// that wait are not sent once one is refused.
  @Test
  void aCompileTheEngineRefusesIsNotAskedAboutAgain() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = TWO;
    var held = new Held(engine);
    var layer = layer(held);
    layer.compile(Optional.of(ONE));
    layer.ensure(Optional.of(ONE), square(20, 0, 0), 0, 0);
    assertEquals(DesignLayer.MAX_REQUESTS, held.pending());

    held.release();
    await(layer::idle);

    assertEquals(DesignLayer.MAX_REQUESTS, engine.cellRequests().size(), "nothing more is asked");
    assertEquals(DesignLayer.MAX_REQUESTS, failures.size(), failures.toString());
  }

  /// The requests not yet sent are for the view that asked, so a view that moves on drops them.
  @Test
  void aViewThatMovesOnDoesNotAskForTheCellsOfTheOneItLeft() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.retained = ONE;
    var held = new Held(engine);
    var layer = layer(held);
    layer.compile(Optional.of(ONE));
    layer.ensure(Optional.of(ONE), square(20, 0, 0), 0, 0);
    var sent = engine.cellRequests();
    assertEquals(DesignLayer.MAX_REQUESTS, sent.size());

    // The camera moves to the first tile alone, whose cells are on their way.
    layer.ensure(Optional.of(ONE), square(1, 0, 0), 0, 0);
    while (!layer.idle()) {
      held.release();
      await(() -> held.pending() > 0 || layer.idle());
    }
    assertEquals(sent, engine.cellRequests(), "nothing more is asked for");
  }

  /// A channel that holds each design cells reply until the test lets it go.
  private static final class Held implements ServeChannel {
    private final FakeEngine engine;
    private final List<Runnable> held = new CopyOnWriteArrayList<>();

    Held(FakeEngine engine) {
      this.engine = engine;
    }

    int pending() {
      return held.size();
    }

    void release() {
      var now = List.copyOf(held);
      held.clear();
      now.forEach(Runnable::run);
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      var reply = new CompletableFuture<Object>();
      var answer = engine.request(method, params);
      held.add(() ->
          answer.whenComplete((r, f) -> {
            if (f != null) reply.completeExceptionally(f);
            else reply.complete(r);
          }));
      return reply;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
