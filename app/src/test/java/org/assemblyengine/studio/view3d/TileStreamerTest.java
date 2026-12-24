package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.view3d.TileStreamer.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The loader against a stand-in engine that writes real tile files, so the requests it makes, the
/// threads it uses and what it keeps are all observed.
class TileStreamerTest {
  @TempDir Path site;
  private final List<TileStreamer> opened = new ArrayList<>();

  @BeforeEach
  void archive() throws IOException {
    Files.copy(TestTiles.conformanceArchive(), site.resolve("assets.zip"));
  }

  @AfterEach
  void close() throws InterruptedException {
    opened.forEach(TileStreamer::close);
    // The stand-in engine and the workers write and read files of the temporary site, which is
    // removed once this returns.
    for (var streamer : opened) assertTrue(streamer.awaitStopped(10));
  }

  private Config config(double near, int maxTiles, long budget, int workers, int requests) {
    return new Config(
        site,
        Optional.of("assets.zip"),
        Optional.empty(),
        Optional.empty(),
        "snap",
        List.of(SceneTile.Layer.WORLD),
        near,
        maxTiles,
        budget,
        workers,
        requests);
  }

  private TileStreamer streamer(FakeEngine engine, Config config) {
    var streamer = new TileStreamer(new SceneClient(engine), config);
    opened.add(streamer);
    return streamer;
  }

  private TileStreamer streamer(FakeEngine engine, Config config, TileStreamer.AtlasMaker maker) {
    var streamer =
        new TileStreamer(
            new SceneClient(engine), config, SceneTile::read, Duration.ofSeconds(45), maker);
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

  @Test
  void theDefaultBoundsShowARegionOfTenThousandChunksWholeWhenTheCameraIsFarEnough()
      throws Exception {
    var engine = new FakeEngine(site, false);
    var config = TileStreamer.Config.world(site, Optional.of("assets.zip"), "snap");
    // A skin is about half a MiB on real terrain, and the cache holds all the region's.
    assertTrue(config.budgetBytes() >= 625L * 512 * 1024, "budget " + config.budgetBytes());
    var streamer = streamer(engine, config);

    // The camera is over the middle of a region of 25 by 25 tiles, 1600 blocks across, from the
    // distance that frames it, and the pane asks for twice that.
    streamer.view(800, 800, 2 * 1400);
    await(streamer::idle);

    int inRegion = 0;
    for (var mesh : streamer.meshes()) {
      long tx = tileX(mesh);
      long tz = Math.floorDiv(mesh.bounds().oz(), 64);
      boolean near = TilePlan.distance(800, 800, tx, tz) <= config.near();
      assertEquals(near ? TilePlan.WHOLE : TilePlan.SKIN, mesh.detail(), tx + "," + tz);
      if (tx >= 0 && tx < 25 && tz >= 0 && tz < 25) inRegion++;
    }
    assertEquals(625, inRegion, "every tile of the region, corners included");
  }

  private static long tileX(TileMesh mesh) {
    return Math.floorDiv(mesh.bounds().ox(), 64);
  }

  private static long tileZ(TileMesh mesh) {
    return Math.floorDiv(mesh.bounds().oz(), 64);
  }

  @Test
  void nearTilesLoadWholeAndFarOnesAsSkinsAndBothAreAskedForAtDetailZero() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 3, 2));

    // The camera is in the middle of tile (0, 0): tiles whose nearest point is within 64 blocks
    // are near, and that is the ring round it.
    streamer.view(32, 32, 64 * 3);
    await(() -> streamer.idle() && streamer.meshes().size() == wantedCount(32, 32, 192));

    for (var mesh : streamer.meshes()) {
      double d = TilePlan.distance(32, 32, tileX(mesh), tileZ(mesh));
      assertEquals(
          d <= 64 ? TilePlan.WHOLE : TilePlan.SKIN,
          mesh.detail(),
          "tile " + tileX(mesh) + "," + tileZ(mesh));
    }
    assertTrue(streamer.meshes().stream().anyMatch(m -> m.detail() == TilePlan.WHOLE));
    assertTrue(streamer.meshes().stream().anyMatch(m -> m.detail() == TilePlan.SKIN));
    assertEquals(TilePlan.WHOLE, streamer.meshes().get(0).detail(), "nearest first");
    for (var request : engine.requests()) {
      assertEquals(1, request.layers().size());
      assertEquals(
          0, request.detail(), "the engine's detail 1 has no snow, so it is not asked for");
    }
  }

  private static int wantedCount(double x, double z, double view) {
    return TilePlan.wanted(x, z, view, 64, 100, List.of(SceneTile.Layer.WORLD)).size();
  }

  private static Optional<TileMesh> meshOf(TileStreamer streamer, long tx, long tz) {
    return streamer.meshes().stream().filter(m -> tileX(m) == tx && tileZ(m) == tz).findFirst();
  }

  @Test
  void aTileKeepsItsOldMeshOnScreenUntilTheOneForItsNewDistanceIsReadyAndTheWorldSaysItIsLoading()
      throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(10, 100, 1 << 26, 1, 1));
    streamer.view(32, 32, 0);
    await(() -> engine.requests().size() == 1);
    engine.answer(0);
    await(() -> streamer.idle() && streamer.meshes().size() == 1);
    var whole = meshOf(streamer, 0, 0).orElseThrow();
    assertEquals(TilePlan.WHOLE, whole.detail());
    assertFalse(streamer.worldProgress().loading());

    // The camera moves on to the next tile, so tile (0, 0) is now far enough to be a skin: 36
    // blocks, past the 10 of a whole tile and the 16 more one is kept for. Nothing the engine is
    // asked for has been answered.
    streamer.view(100, 32, 40);
    await(() -> engine.requests().size() == 2);

    assertSame(
        whole, meshOf(streamer, 0, 0).orElseThrow(), "the whole tile stands in for its skin");
    assertTrue(streamer.worldProgress().loading(), "the view says its tiles are loading");
    assertTrue(streamer.worldProgress().completed() < streamer.worldProgress().total());

    // Every answer but the one that holds tile (0, 0): the others arrive and it is still there.
    int own = -1;
    for (int i = 1; ; i++) {
      int next = i;
      await(() -> engine.requests().size() > next || streamer.idle());
      if (streamer.idle()) break;
      var request = engine.requests().get(i);
      if (request.txMin() <= 0 && request.tzMin() <= 0 && request.tzMax() >= 0) {
        own = i;
        assertSame(whole, meshOf(streamer, 0, 0).orElseThrow(), "before request " + i);
        assertTrue(streamer.worldProgress().loading());
      }
      engine.answer(i);
    }
    assertTrue(own > 0, "the skin of tile (0, 0) was asked for");

    assertEquals(TilePlan.SKIN, meshOf(streamer, 0, 0).orElseThrow().detail());
    assertFalse(streamer.worldProgress().loading());
    assertEquals(5, streamer.meshes().size());
  }

  private static final Optional<CutRegion> UNDER_A_CUT = Optional.of(CutRegion.above(-1000));

  private static void viewUnderCut(TileStreamer streamer, double x, double z, double distance) {
    streamer.view(x, z, distance, Double.POSITIVE_INFINITY, Optional.empty(), UNDER_A_CUT);
  }

  @Test
  void aFullTileStandsInForItsSkinUntilTheSkinArrives() throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(10, 100, 1 << 26, 1, 1));
    viewUnderCut(streamer, 32, 32, 0);
    await(() -> engine.requests().size() == 1);
    engine.answer(0);
    await(() -> streamer.idle() && streamer.meshes().size() == 1);
    var full = meshOf(streamer, 0, 0).orElseThrow();
    assertTrue(full.key().endsWith("#full"));

    // The camera moves on, so the tile is a skin, and nothing the engine is asked for is answered.
    viewUnderCut(streamer, 100, 32, 40);
    await(() -> engine.requests().size() == 2);

    assertSame(full, meshOf(streamer, 0, 0).orElseThrow(), "the full tile stands in");
  }

  @Test
  void aFullTileIsKeptFullPastTheNearDistanceByTheMarginAWholeTileHas() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 3, 2));

    // Tile (2, 0) is 64 blocks from a camera at x 64, so it is near, and the cut makes it full.
    viewUnderCut(streamer, 64, 32, 100);
    await(streamer::idle);
    var tile = meshOf(streamer, 2, 0).orElseThrow();
    assertTrue(tile.key().endsWith("#full"));

    // 74 blocks is past the near distance and inside the margin.
    viewUnderCut(streamer, 54, 32, 100);
    await(streamer::idle);
    assertSame(tile, meshOf(streamer, 2, 0).orElseThrow(), "the tile was swapped");
  }

  @Test
  void fullTilesGiveWayToSkinsInTheBudgetAsWholeTilesDo() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.buried = 20;
    long[] bytes = meshBytes(engine);
    // Nine tiles are near enough to be whole, and the cache has room for five of them and four
    // skins. Full tiles are larger than shells, so fewer than five fit.
    var streamer = streamer(engine, config(64, 100, 5 * bytes[0] + 4 * bytes[1], 3, 2));

    viewUnderCut(streamer, 32, 32, 64);
    await(streamer::idle);

    assertEquals(0, streamer.worldProgress().leftOut(), "no tile is left out");
  }

  @Test
  void aTileTheEyeIsInIsMadeFullAndItsShellStaysOnScreenUntilThen() throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(10, 100, 1 << 26, 1, 1));
    streamer.view(32, 32, 0);
    await(() -> engine.requests().size() == 1);
    engine.answer(0);
    await(() -> streamer.idle() && streamer.meshes().size() == 1);
    var shell = meshOf(streamer, 0, 0).orElseThrow();
    assertFalse(shell.key().endsWith("#full"));

    var eye = new TilePlan.Reveal(Optional.of(new WalkingEye(32, 32)), Optional.empty());
    streamer.view(32, 32, 0, Double.POSITIVE_INFINITY, eye);
    await(() -> engine.requests().size() == 2);

    assertSame(shell, meshOf(streamer, 0, 0).orElseThrow(), "the shell stands in");
    engine.answer(1);
    await(() -> streamer.idle() && meshOf(streamer, 0, 0).orElseThrow() != shell);
    assertTrue(meshOf(streamer, 0, 0).orElseThrow().key().endsWith("#full"));
  }

  @Test
  void aFullTileStandsInForItsShellWhenTheEyeLeavesBeforeAnyShellWasMade() throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(10, 100, 1 << 26, 1, 1));
    var eye = new TilePlan.Reveal(Optional.of(new WalkingEye(32, 32)), Optional.empty());
    streamer.view(32, 32, 0, Double.POSITIVE_INFINITY, eye);
    await(() -> engine.requests().size() == 1);
    engine.answer(0);
    await(() -> streamer.idle() && streamer.meshes().size() == 1);
    var full = meshOf(streamer, 0, 0).orElseThrow();
    assertTrue(full.key().endsWith("#full"));

    streamer.view(32, 32, 0, Double.POSITIVE_INFINITY, TilePlan.Reveal.NONE);
    await(() -> engine.requests().size() == 2);

    assertSame(full, meshOf(streamer, 0, 0).orElseThrow(), "no gap while the shell is made");
    engine.answer(1);
    await(() -> streamer.idle() && meshOf(streamer, 0, 0).orElseThrow() != full);
    assertFalse(meshOf(streamer, 0, 0).orElseThrow().key().endsWith("#full"));
  }

  @Test
  void aTileACutOpensUpIsMadeFullAndOneItLeavesAloneIsNot() throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(10, 100, 1 << 26, 1, 1));
    streamer.view(32, 32, 0);
    await(() -> engine.requests().size() == 1);
    engine.answer(0);
    await(() -> streamer.idle() && streamer.meshes().size() == 1);
    int top = meshOf(streamer, 0, 0).orElseThrow().bounds().maxY();

    var above = new TilePlan.Reveal(Optional.empty(), Optional.of(CutRegion.above(top + 1)));
    streamer.view(32, 32, 0, Double.POSITIVE_INFINITY, above);
    assertTrue(engine.requests().size() == 1, "a cut above the top asks for nothing");

    var below = new TilePlan.Reveal(Optional.empty(), Optional.of(CutRegion.above(top - 1)));
    streamer.view(32, 32, 0, Double.POSITIVE_INFINITY, below);
    await(() -> engine.requests().size() == 2);
    engine.answer(1);
    await(() -> streamer.idle() && meshOf(streamer, 0, 0).orElseThrow().key().endsWith("#full"));
  }

  /// The bytes of a whole tile and of a skin of the stand-in engine, as a streamer makes them.
  private long[] meshBytes(FakeEngine engine) throws Exception {
    try (var probe = new TileStreamer(new SceneClient(engine), config(10, 100, 1 << 26, 2, 2))) {
      probe.view(32, 32, 40);
      await(() -> probe.idle() && probe.meshes().size() == 5);
      long whole = meshOf(probe, 0, 0).orElseThrow().vertices().capacity();
      long skin = meshOf(probe, 1, 0).orElseThrow().vertices().capacity();
      assertEquals(TilePlan.SKIN, meshOf(probe, 1, 0).orElseThrow().detail());
      return new long[] {whole, skin};
    }
  }

  @Test
  void aCacheTooSmallForTheWholeTilesDrawsTheFarthestAsSkinsAndLeavesNoHole() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.buried = 20;
    long[] bytes = meshBytes(engine);
    long whole = bytes[0];
    long skin = bytes[1];
    assertTrue(whole >= 4 * skin, "whole " + whole + ", skin " + skin);
    // The view is nine tiles, all near enough to be whole: the one under the camera, the four
    // beside it at 32 blocks and the four corners at 45. The cache has room for five whole tiles
    // and four skins.
    long budget = 5 * whole + 4 * skin;
    var reads = new ConcurrentHashMap<String, Integer>();
    var second = new AtomicReference<String>();
    var held = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var queued = new CountDownLatch(1);
    var streamer =
        new TileStreamer(
            new SceneClient(engine),
            config(64, 100, budget, 1, 2),
            (root, path) -> {
              // The view's tiles come in four requests, and the nearest holds a corner. Until all
              // nine wait, the one worker could read that corner before the sides of a later reply,
              // and two corners would then be whole when the cache overflows. The first read
              // waits for the rest so that the reads go nearest first.
              boolean first = reads.isEmpty();
              int times = reads.merge(path, 1, Integer::sum);
              if (first) waitFor(queued);
              // The first file read a second time is that of the first tile to be made a skin after
              // it was whole, and that read waits, as a large tile's does.
              if (times == 2 && second.compareAndSet(null, path)) {
                held.countDown();
                waitFor(release);
              }
              return SceneTile.read(root, path);
            });
    opened.add(streamer);
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);
    try {
      streamer.view(32, 32, 64);
      await(() -> streamer.readsWaiting() == 8);
      queued.countDown();
      assertTrue(held.await(10, TimeUnit.SECONDS));

      // The sixth whole tile did not fit. The farthest are the corners, so the corners are to be
      // skins, and until its skin is read the whole mesh of a corner is what is drawn: the cache
      // holds more than its budget for that time and the ground has no hole.
      assertEquals(List.of(), failures);
      TileMesh waiting = null;
      for (var mesh : streamer.meshes())
        if (engine.tilePath(tileX(mesh), tileZ(mesh), 0).equals(second.get())) waiting = mesh;
      assertNotNull(waiting, "the tile whose skin is being read is drawn");
      assertEquals(TilePlan.WHOLE, waiting.detail());
      assertEquals(1, Math.abs(tileX(waiting)) * Math.abs(tileZ(waiting)), "it is a corner");
      assertTrue(streamer.cachedBytes() > budget, "bytes " + streamer.cachedBytes());
      assertTrue(streamer.cachedBytes() <= budget + budget / 4, "bytes " + streamer.cachedBytes());
      assertTrue(streamer.worldProgress().loading());

      release.countDown();
      await(streamer::idle);

      assertEquals(List.of(), failures);
      assertEquals(9, streamer.meshes().size(), "every tile of the view is drawn");
      for (var mesh : streamer.meshes()) {
        boolean corner = Math.abs(tileX(mesh)) == 1 && Math.abs(tileZ(mesh)) == 1;
        assertEquals(
            corner ? TilePlan.SKIN : TilePlan.WHOLE,
            mesh.detail(),
            "tile " + tileX(mesh) + "," + tileZ(mesh));
      }
      assertEquals(budget, streamer.cachedBytes());
      var progress = streamer.worldProgress();
      assertEquals(9, progress.completed());
      assertEquals(9, progress.total());
      assertFalse(progress.loading());
    } finally {
      queued.countDown();
      release.countDown();
    }
  }

  /// Holds a tile read until the test lets it go.
  private static void waitFor(CountDownLatch latch) throws IOException {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) throw new IOException("Not released");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException(interrupted);
    }
  }

  @Test
  void aCameraThatMovesOffGetsWholeTilesAgainWhereTheCacheHasRoomForThem() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.buried = 20;
    long[] bytes = meshBytes(engine);
    // Room for five whole tiles and four skins, as above, so the corners of nine tiles are skins.
    var streamer = streamer(engine, config(64, 100, 5 * bytes[0] + 4 * bytes[1], 1, 2));
    streamer.view(32, 32, 64);
    await(() -> streamer.idle() && streamer.meshes().size() == 9);
    assertEquals(TilePlan.SKIN, meshOf(streamer, 1, 1).orElseThrow().detail());

    // Nine tiles of lighter ground elsewhere, which all fit whole. The limit the first view came to
    // was for its tiles, and it is not carried to these.
    engine.buried = 0;
    streamer.view(1056, 1056, 64);
    await(() -> streamer.idle() && streamer.meshes().size() == 9);

    for (var mesh : streamer.meshes())
      assertEquals(TilePlan.WHOLE, mesh.detail(), "tile " + tileX(mesh) + "," + tileZ(mesh));
  }

  @Test
  void aNarrowerViewGetsItsTilesWholeAgainAsSoonAsTheirBytesFitTheCache() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.buried = 20;
    long[] bytes = meshBytes(engine);
    long whole = bytes[0];
    long skin = bytes[1];
    // A wide view of 21 tiles, nine of them near enough to be whole, and a cache with room for
    // those nine whole and four skins. The twelve skins beyond them do not fit as well, so the
    // four corners of the nine are skins.
    long budget = 9 * whole + 4 * skin;
    assertTrue(9 * whole + 12 * skin > budget && 5 * whole + 16 * skin <= budget);
    var streamer = streamer(engine, config(64, 100, budget, 1, 2));
    streamer.view(32, 32, 128);
    await(() -> streamer.idle() && streamer.meshes().size() == 21);
    assertEquals(TilePlan.SKIN, meshOf(streamer, 1, 1).orElseThrow().detail());

    // The nine tiles nearest are all near enough to be whole, and nine whole tiles fit. What the
    // view draws now, five whole tiles and four skins, is more than half the cache, so room is
    // found by the bytes and not by the cache being half empty.
    assertTrue(9 * whole <= budget && 2 * (5 * whole + 4 * skin) > budget);
    streamer.view(32, 32, 64);
    await(() ->
        streamer.idle()
            && streamer.meshes().size() == 9
            && streamer.meshes().stream().allMatch(mesh -> mesh.detail() == TilePlan.WHOLE));

    for (var mesh : streamer.meshes())
      assertEquals(TilePlan.WHOLE, mesh.detail(), "tile " + tileX(mesh) + "," + tileZ(mesh));
  }

  @Test
  void aViewThatDoesNotFitWholeIsNotTriedWholeAgainEachTimeItIsLookedAt() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.buried = 20;
    long[] bytes = meshBytes(engine);
    var reads = new AtomicInteger();
    var streamer =
        new TileStreamer(
            new SceneClient(engine),
            config(64, 100, 5 * bytes[0] + 4 * bytes[1], 1, 2),
            (root, path) -> {
              reads.incrementAndGet();
              return SceneTile.read(root, path);
            });
    opened.add(streamer);
    streamer.view(32, 32, 64);
    await(() -> streamer.idle() && streamer.meshes().size() == 9);
    assertEquals(TilePlan.SKIN, meshOf(streamer, 1, 1).orElseThrow().detail());
    int read = reads.get();

    // The pane says where the camera is whenever it stops, moved or not.
    for (int again = 0; again < 5; again++) {
      streamer.view(32, 32, 64);
      await(streamer::idle);
    }

    assertEquals(read, reads.get(), "files read again");
    assertEquals(TilePlan.SKIN, meshOf(streamer, 1, 1).orElseThrow().detail());
  }

  @Test
  void aTileWhoseSkinDoesNotFitTheCacheIsLeftOutAndAskedForAgainWhenTheViewChanges()
      throws Exception {
    var engine = new FakeEngine(site, false);
    long skin = meshBytes(engine)[1];
    int asked = engine.requests().size();
    // Every tile is a skin, the camera sees nine of them and the cache has room for three. One
    // worker, so tiles arrive nearest first.
    var streamer = streamer(engine, config(-1, 100, 3 * skin, 1, 2));
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);

    streamer.view(32, 32, 64);
    await(() -> engine.requests().size() > asked);
    await(streamer::idle);

    assertEquals(List.of(), failures);
    assertEquals(3 * skin, streamer.cachedBytes());
    var shown = streamer.meshes();
    assertEquals(3, shown.size());
    for (var mesh : shown) {
      double d = TilePlan.centerDistance(32, 32, tileX(mesh), tileZ(mesh));
      assertTrue(d <= 64, "kept a tile " + d + " blocks from its middle");
    }
    // The view says what it has: six tiles are not drawn, and nothing more is on its way.
    var progress = streamer.worldProgress();
    assertEquals(3, progress.completed());
    assertEquals(9, progress.total());
    assertFalse(progress.loading());
    assertEquals(6, progress.leftOut());

    // A view of the five tiles nearest. The two of them that were left out are asked for again,
    // and are left out again, since the cache is no larger.
    int before = engine.requests().size();
    streamer.view(32, 32, 40);
    await(() -> engine.requests().size() > before);
    await(streamer::idle);

    assertEquals(List.of(), failures);
    assertEquals(3, streamer.meshes().size());
    assertEquals(3, streamer.worldProgress().completed());
    assertEquals(5, streamer.worldProgress().total());
  }

  @Test
  void aTileThatMakesWayForANearerOneInAFullCacheIsNoLongerCountedAsShown() throws Exception {
    var engine = new FakeEngine(site, false);
    long skin = meshBytes(engine)[1];
    // Every tile is a skin and the cache has room for three. The camera is off the middle of its
    // tile, so no two tiles are as far from it as each other.
    var streamer = streamer(engine, config(-1, 100, 3 * skin, 1, 2));
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);
    streamer.view(40, 36, 64);
    await(() -> streamer.idle() && streamer.meshes().size() == 3);
    assertTrue(meshOf(streamer, 0, 0).isPresent());
    assertTrue(meshOf(streamer, 1, 0).isPresent());
    assertTrue(meshOf(streamer, 0, 1).isPresent());
    assertEquals(3, streamer.worldProgress().completed());

    // One tile along. Tiles (0, 0) and (0, 1) are still in the view and were shown, and two
    // nearer ones arrive that the cache has no room for beside them.
    streamer.view(104, 36, 64);
    await(() -> streamer.idle() && meshOf(streamer, 2, 0).isPresent());

    assertEquals(List.of(), failures);
    assertTrue(meshOf(streamer, 1, 0).isPresent());
    assertTrue(meshOf(streamer, 1, 1).isPresent());
    assertEquals(3, streamer.meshes().size());
    assertEquals(3 * skin, streamer.cachedBytes());
    // What is said to be shown is what is drawn, and not the two that made way.
    assertEquals(3, streamer.worldProgress().completed());
    assertFalse(streamer.worldProgress().loading());
  }

  @Test
  void theMeshesThatStandInWhileTilesLoadNeverTakeTheCacheAQuarterOverItsBudget() throws Exception {
    var engine = new FakeEngine(site, false);
    engine.buried = 20;
    long[] bytes = meshBytes(engine);
    long whole = bytes[0];
    long skin = bytes[1];
    // Room for two whole tiles, which holds the nine skins of the view, and seven skins are more
    // than a quarter of it.
    long budget = 2 * whole;
    assertTrue(9 * skin <= budget && 7 * skin > budget / 4, "whole " + whole + ", skin " + skin);
    var reads = new AtomicInteger();
    var held = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var streamer =
        new TileStreamer(
            new SceneClient(engine),
            config(64, 100, budget, 1, 2),
            (root, path) -> {
              // Nine reads make the skins. The twelfth is of the third whole tile, and it waits
              // with two whole tiles in and seven skins standing in for the rest.
              if (reads.incrementAndGet() == 12) {
                held.countDown();
                try {
                  if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Not released");
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  throw new IOException(interrupted);
                }
              }
              return SceneTile.read(root, path);
            });
    opened.add(streamer);
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);
    try {
      // From far, where a block is under half a pixel, every tile is a skin.
      streamer.view(32, 32, 64, 0.4);
      await(() -> streamer.idle() && streamer.meshes().size() == 9);
      assertEquals(9, reads.get());
      assertEquals(9 * skin, streamer.cachedBytes());

      // Nearer, all nine are to be whole, and their skins are drawn until they are.
      streamer.view(32, 32, 64, 1.0);
      assertTrue(held.await(10, TimeUnit.SECONDS));

      assertEquals(List.of(), failures);
      long cached = streamer.cachedBytes();
      assertTrue(cached >= 2 * whole, "two whole tiles are in: " + cached);
      assertTrue(cached <= budget + budget / 4, cached + " bytes for a budget of " + budget);
      // The whole tiles are the nearest, and the skins that went were the farthest.
      assertEquals(TilePlan.WHOLE, meshOf(streamer, 0, 0).orElseThrow().detail());

      release.countDown();
      await(streamer::idle);

      assertEquals(List.of(), failures);
      assertTrue(streamer.cachedBytes() <= budget, "bytes " + streamer.cachedBytes());
      // Which of them are whole is the cache's to say. None is missing.
      assertEquals(9, streamer.meshes().size(), "every tile of the view is drawn");
      assertEquals(9, streamer.worldProgress().completed());
      assertFalse(streamer.worldProgress().loading());
    } finally {
      release.countDown();
    }
  }

  @Test
  void fromSoFarThatABlockIsUnderHalfAPixelEveryTileIsASkinAndTheSwitchDoesNotGoBackAndForth()
      throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 3, 2));

    // A block of three quarters of a pixel: the nine tiles round the camera are whole.
    streamer.view(32, 32, 64, 0.75);
    await(() -> streamer.idle() && streamer.meshes().size() == 9);
    var whole = List.copyOf(streamer.meshes());
    assertTrue(whole.stream().allMatch(m -> m.detail() == TilePlan.WHOLE));

    // A little over half a pixel is still whole, with nothing asked for.
    int asked = engine.requests().size();
    streamer.view(32, 32, 64, 0.52);
    await(streamer::idle);
    assertEquals(whole, streamer.meshes());
    assertEquals(asked, engine.requests().size());

    // Under half a pixel, every tile is a skin.
    streamer.view(32, 32, 64, 0.48);
    await(() ->
        streamer.idle() && streamer.meshes().stream().allMatch(m -> m.detail() == TilePlan.SKIN));
    assertEquals(9, streamer.meshes().size());
    var skins = List.copyOf(streamer.meshes());

    // Back a little over half a pixel, where the tiles were whole on the way out, they stay
    // skins.
    int askedForSkins = engine.requests().size();
    streamer.view(32, 32, 64, 0.52);
    streamer.view(32, 32, 64, 0.6);
    await(streamer::idle);
    assertEquals(skins, streamer.meshes());
    assertEquals(askedForSkins, engine.requests().size());

    // Well over half a pixel they are whole again.
    streamer.view(32, 32, 64, 0.65);
    await(() ->
        streamer.idle() && streamer.meshes().stream().allMatch(m -> m.detail() == TilePlan.WHOLE));
    assertEquals(9, streamer.meshes().size());
  }

  @Test
  void aCameraThatMovesBackAndForthOverTheLineOfWholeTilesSwapsNoTile() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 3, 2));

    // Tile (2, 0) starts at x 128, which is 64 blocks from a camera at x 64: whole.
    streamer.view(64, 32, 100);
    await(streamer::idle);
    var tile = meshOf(streamer, 2, 0).orElseThrow();
    assertEquals(TilePlan.WHOLE, tile.detail());

    // The camera goes ten blocks back and comes again, three times. The tile is past the line of
    // whole tiles at the far end of each move, by less than the margin a whole tile is given.
    int asked = engine.requests().size();
    for (int move = 0; move < 3; move++) {
      streamer.view(54, 32, 100);
      await(streamer::idle);
      assertSame(tile, meshOf(streamer, 2, 0).orElseThrow(), "the tile was swapped");
      streamer.view(64, 32, 100);
      await(streamer::idle);
      assertSame(tile, meshOf(streamer, 2, 0).orElseThrow(), "the tile was swapped");
    }
    for (var request : engine.requests().subList(asked, engine.requests().size()))
      assertFalse(
          request.txMin() <= 2
              && request.txMax() >= 2
              && request.tzMin() <= 0
              && request.tzMax() >= 0,
          "tile (2, 0) was asked for again");

    // Past the margin it is a skin, and it is not whole again until it is inside the line.
    streamer.view(40, 32, 100);
    await(streamer::idle);
    var skin = meshOf(streamer, 2, 0).orElseThrow();
    assertEquals(TilePlan.SKIN, skin.detail());
    streamer.view(54, 32, 100);
    await(streamer::idle);
    assertSame(skin, meshOf(streamer, 2, 0).orElseThrow());
  }

  @Test
  void theWholeTilesAndTheSkinsOfABlockAreAskedForInOneRequest() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 3, 2));

    // Whole tiles round the camera and skins beyond them, all in the block of tiles 0 to 4.
    streamer.view(160, 160, 150);
    await(streamer::idle);

    assertTrue(streamer.meshes().stream().anyMatch(m -> m.detail() == TilePlan.WHOLE));
    assertTrue(streamer.meshes().stream().anyMatch(m -> m.detail() == TilePlan.SKIN));
    var named = new HashSet<String>();
    for (var request : engine.requests())
      for (long tz = request.tzMin(); tz <= request.tzMax(); tz++)
        for (long tx = request.txMin(); tx <= request.txMax(); tx++)
          assertTrue(named.add(tx + "," + tz), "tile " + tx + "," + tz + " was asked for twice");
  }

  @Test
  void aWideViewIsRequestedInBlocksOfFourTiles() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 121, 1 << 28, 4, 2));

    streamer.view(32, 32, 64 * 8);
    int wanted = TilePlan.wanted(32, 32, 64 * 8, 64, 121, List.of(SceneTile.Layer.WORLD)).size();
    await(() -> streamer.meshes().size() == wanted);

    assertTrue(wanted > 100);
    assertTrue(engine.requests().size() >= wanted / 4, "a block covers 2 by 2 tiles at most");
    for (var request : engine.requests()) assertTrue(request.tiles() <= 4, request.toString());
  }

  @Test
  void aRequestSupersededByCameraMovementIsDroppedAndItsTilesAreNotLoaded() throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 1));

    // One request at a time, so the rest of the first view's blocks wait to be sent.
    streamer.view(32, 32, 64 * 6);
    await(() -> engine.requests().size() == 1);
    assertEquals(1, engine.requests().size());

    // The camera moves far away before the engine answers.
    streamer.view(6_400_032, 32, 64 * 2);
    engine.answer(0);

    // The late reply names tiles nobody wants now, and the unsent blocks of the first view were
    // replaced, so the next request is the new view's and no tile of the old one is loaded.
    await(() -> engine.requests().size() >= 2);
    assertEquals(0, streamer.cachedBytes());
    assertTrue(streamer.meshes().isEmpty());
    for (int i = 1; ; i++) {
      int next = i;
      await(() -> engine.requests().size() > next || streamer.idle());
      if (streamer.idle()) break;
      engine.answer(i);
    }
    await(() -> !streamer.meshes().isEmpty());
    assertEquals(1, engine.requests().stream().filter(r -> r.txMax() < 99_990).count());
    for (var request : engine.requests().subList(1, engine.requests().size()))
      assertTrue(request.txMin() >= 99_990, "a request for the old camera: " + request);
  }

  /// Several requests are out at once now, and every one of them is for the view that asked. The
  /// old view's are cancelled at the engine, which frees their places on the connection.
  @Test
  void everyRequestOutIsDroppedWhenTheCameraMovesAwayAndTheNewViewTakesTheirPlaces()
      throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(64, 121, 1 << 28, 2, 6));
    streamer.view(32, 32, 64 * 8);
    await(() -> engine.requests().size() == 6);

    streamer.view(6_400_032, 32, 64 * 2);
    await(() -> engine.requests().size() == 12);
    for (var request : engine.requests().subList(0, 6))
      assertTrue(request.reply().isCancelled(), "not cancelled at the engine: " + request);
    for (var request : engine.requests().subList(6, 12))
      assertTrue(
          request.txMin() >= 99_990, "the new view's request is for the old camera: " + request);

    for (int i = 6; ; i++) {
      int next = i;
      await(() -> engine.requests().size() > next || streamer.idle());
      if (streamer.idle()) break;
      engine.answer(i);
    }
    assertFalse(streamer.meshes().isEmpty());
    long shown = 0;
    for (var mesh : streamer.meshes()) shown += mesh.vertices().capacity();
    assertEquals(shown, streamer.cachedBytes(), "only the new view's meshes are held");
  }

  @Test
  void aSlowTileDoesNotHoldUpTheFasterOnes() throws Exception {
    var path = ".ae/scene/tiles/" + "f".repeat(64) + ".json";
    var tileFile = site.resolve(path);
    Files.createDirectories(tileFile.getParent());
    Files.writeString(
        tileFile,
        TestTiles.json(
            TestTiles.CONFORMANCE_ASSETS,
            0,
            0,
            0,
            List.of("minecraft:block/stone"),
            List.of(TestTiles.flat(0, 1, 0, -1, 64, 64, 64, 64))));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var fast = new CountDownLatch(1);
    var engine = new FakeEngine(site, false);
    engine.replace(0, 0, 0, path);
    var streamer =
        new TileStreamer(
            new SceneClient(engine),
            config(64 * 10, 100, 1 << 26, 2, 2),
            (root, tilePath) -> {
              if (path.equals(tilePath)) {
                entered.countDown();
                try {
                  if (!release.await(5, TimeUnit.SECONDS))
                    throw new IOException("Test reader not released");
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  throw new IOException(interrupted);
                }
              }
              return SceneTile.read(root, tilePath);
            });
    opened.add(streamer);
    var settled = settled(streamer);
    streamer.onChange(() -> {
      if (streamer.meshes().size() >= 8) fast.countDown();
    });

    try {
      edt(() -> streamer.view(32, 32, 64));
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      assertTrue(fast.await(2, TimeUnit.SECONDS));
      edt(() -> {
        assertEquals(8, streamer.meshes().size());
        assertTrue(streamer.meshes().stream().noneMatch(m -> tileX(m) == 0 && tileZ(m) == 0));
      });
    } finally {
      release.countDown();
    }
    assertTrue(settled.await(2, TimeUnit.SECONDS));
    assertEquals(9, streamer.meshes().size());
    assertTrue(streamer.meshes().stream().anyMatch(m -> tileX(m) == 0 && tileZ(m) == 0));
  }

  @Test
  void changingTheViewInvalidatesAndInterruptsTheActiveReadWithoutBlockingTheEdt()
      throws Exception {
    var engine = new FakeEngine(site, true);
    var entered = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var reads = new AtomicInteger();
    var streamer =
        new TileStreamer(
            new SceneClient(engine),
            config(64, 100, 1 << 26, 1, 1),
            (root, path) -> {
              if (reads.incrementAndGet() == 1) {
                entered.countDown();
                try {
                  release.await();
                } catch (InterruptedException expected) {
                  interrupted.countDown();
                }
              }
              return SceneTile.read(root, path);
            });
    opened.add(streamer);
    var settled = settled(streamer);
    try {
      edt(() -> streamer.view(32, 32, 0));
      engine.answer(0);
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      edt(() -> streamer.view(6_432, 32, 0));
      assertTrue(interrupted.await(2, TimeUnit.SECONDS));
      engine.answer(1);
      assertTrue(settled.await(2, TimeUnit.SECONDS));
      edt(() -> {
        assertEquals(1, streamer.meshes().size());
        assertEquals(100, tileX(streamer.meshes().getFirst()));
      });
    } finally {
      release.countDown();
    }
  }

  @Test
  void aFileReadIgnoringInterruptionStillSettlesOnTheDeadlineAndTheEdtAnswers() throws Exception {
    var engine = new FakeEngine(site, true);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var streamer =
        new TileStreamer(
            new SceneClient(engine),
            config(64, 100, 1 << 26, 1, 1),
            (root, path) -> {
              entered.countDown();
              for (; ; ) {
                try {
                  release.await();
                  break;
                } catch (InterruptedException ignored) {
                  // The test models a filesystem provider that cannot stop the native operation.
                }
              }
              return SceneTile.read(root, path);
            },
            Duration.ofSeconds(1));
    opened.add(streamer);
    var settled = settled(streamer);
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);
    try {
      edt(() -> streamer.view(32, 32, 0));
      engine.answer(0);
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      assertTrue(settled.await(3, TimeUnit.SECONDS));
      assertInstanceOf(TimeoutException.class, failures.getFirst());
      edt(() -> {
        assertFalse(streamer.worldProgress().loading());
        assertTrue(streamer.meshes().isEmpty());
      });
    } finally {
      release.countDown();
    }
  }

  @Test
  void changesAreAnnouncedOffTheCallersThreadAndNeverOnTheEventThread() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 2));
    var threads = new CopyOnWriteArrayList<Thread>();
    var announced = new CountDownLatch(1);
    streamer.onChange(() -> {
      threads.add(Thread.currentThread());
      if (!streamer.meshes().isEmpty()) announced.countDown();
    });

    streamer.view(32, 32, 64);

    assertTrue(announced.await(10, TimeUnit.SECONDS));
    assertFalse(threads.isEmpty());
    for (var thread : threads) {
      assertNotSame(Thread.currentThread(), thread);
      assertFalse(SwingUtilities.isEventDispatchThread());
      assertTrue(thread.getName().startsWith("studio-tiles-notify"), thread.getName());
    }
  }

  @Test
  void viewMeshesAndAtlasMayBeCalledOnTheEventThreadWithoutWaitingOnTheEngine() throws Exception {
    // A request that is never answered must not hold up any of the calls the renderer makes.
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 2));
    var done = new CountDownLatch(1);

    SwingUtilities.invokeLater(() -> {
      streamer.view(32, 32, 64 * 4);
      streamer.meshes();
      streamer.atlas();
      done.countDown();
    });

    assertTrue(done.await(10, TimeUnit.SECONDS));
  }

  @Test
  void theAtlasIsTheArchivesOnceTilesHaveLoaded() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 2));
    assertTrue(streamer.atlas().fingerprint().startsWith("none"));

    streamer.view(32, 32, 0);
    await(() -> !streamer.meshes().isEmpty());

    assertTrue(streamer.atlas().fingerprint().startsWith(TestTiles.CONFORMANCE_ASSETS));
    assertTrue(streamer.atlas().rgba().isDirect());
  }

  /// The replies of a first view come at once, each naming an archive the atlas is not yet of. Each
  /// reading the archive for itself held an atlas of its own in direct memory.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void repliesThatComeTogetherMakeOneAtlas(boolean lastReplyArrivesAfterPreparation)
      throws Exception {
    var engine = new FakeEngine(site, true);
    var attempts = new AtomicInteger();
    var preparing = new CountDownLatch(1);
    var prepare = new CountDownLatch(1);
    var prepared = new CountDownLatch(1);
    var streamer =
        streamer(
            engine,
            config(64, 100, 1 << 26, 2, 6),
            (fingerprint, archive) -> {
              attempts.incrementAndGet();
              preparing.countDown();
              allowArchiveRead(prepare);
              var builder = new AtlasBuilder(fingerprint, archive);
              prepared.countDown();
              return builder;
            });
    var settled = settled(streamer);
    var initial = streamer.atlas();
    viewSixBatches(streamer, engine);
    try {
      if (lastReplyArrivesAfterPreparation) engine.answerTogether(0, 1, 2, 3, 4);
      else engine.answerTogether(0, 1, 2, 3, 4, 5);
      assertTrue(preparing.await(5, TimeUnit.SECONDS));
      int waiters = lastReplyArrivesAfterPreparation ? 4 : 5;
      await(() -> streamer.atlasWaiters() == waiters);
      synchronized (streamerField(streamer, "lock")) {
        prepare.countDown();
        assertTrue(prepared.await(5, TimeUnit.SECONDS));
        if (lastReplyArrivesAfterPreparation) engine.answer(5);
        assertSame(initial, streamer.atlas(), "the buffer is ready before publication");
      }
      assertTrue(settled.await(5, TimeUnit.SECONDS));
      assertEquals(1, attempts.get());
      assertEquals(12, streamer.meshes().size());
      assertTrue(streamer.atlas().fingerprint().startsWith(TestTiles.CONFORMANCE_ASSETS));
    } finally {
      prepare.countDown();
    }

    // Replies that arrive after publication use that same builder.
    var published = streamer.atlas();
    streamer.refresh();
    await(() -> engine.requests().size() == 12);
    engine.answerTogether(6, 7, 8, 9, 10, 11);
    await(streamer::idle);
    assertEquals(1, attempts.get());
    assertSame(published, streamer.atlas());
  }

  /// Every request in the burst shares the original archive failure. A fresh view can retry.
  @Test
  void anArchiveThatCannotBeReadIsReadOnceForTheRepliesThatCameTogether() throws Exception {
    var engine = new FakeEngine(site, true);
    var attempts = new AtomicInteger();
    var prepare = new CountDownLatch(1);
    var broken = new IOException("The archive is broken.");
    var streamer =
        streamer(
            engine,
            config(64, 100, 1 << 26, 2, 6),
            (fingerprint, archive) -> {
              if (attempts.incrementAndGet() == 1) {
                allowArchiveRead(prepare);
                throw broken;
              }
              return new AtlasBuilder(fingerprint, archive);
            });
    var failures = new LinkedBlockingQueue<Throwable>();
    streamer.onFailure(failures::add);
    viewSixBatches(streamer, engine);
    try {
      engine.answerTogether(0, 1, 2, 3, 4, 5);
      await(() -> streamer.atlasWaiters() == 5);
      prepare.countDown();
      for (int i = 0; i < 6; i++) assertSame(broken, failures.poll(5, TimeUnit.SECONDS));
      assertEquals(1, attempts.get());
    } finally {
      prepare.countDown();
    }

    streamer.refresh();
    await(() -> engine.requests().size() == 12);
    engine.answerTogether(6, 7, 8, 9, 10, 11);
    await(streamer::idle);
    assertEquals(2, attempts.get());
    assertEquals(12, streamer.meshes().size());
    assertTrue(failures.isEmpty());
  }

  private static void viewSixBatches(TileStreamer streamer, FakeEngine engine) {
    streamer.worldArea(0, 0, 12 * 64, 64);
    streamer.view(6 * 64, 32, 6 * 64);
    assertEquals(6, engine.requests().size());
  }

  private static void allowArchiveRead(CountDownLatch release) {
    try {
      assertTrue(release.await(10, TimeUnit.SECONDS));
    } catch (InterruptedException cancelled) {
      Thread.currentThread().interrupt();
      throw new CancellationException();
    }
  }

  @Test
  void aRetiredReadCannotHandItsPreparedAtlasToADifferentView() throws Exception {
    var engine = new FakeEngine(site, true);
    var attempts = new AtomicInteger();
    var retired = new CountDownLatch(1);
    var replacement = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var releaseRetired = new CountDownLatch(1);
    var releaseReplacement = new CountDownLatch(1);
    var streamer =
        streamer(
            engine,
            config(64, 100, 1 << 26, 2, 2),
            (fingerprint, archive) -> {
              var prepared = new AtlasBuilder(fingerprint, archive);
              if (attempts.incrementAndGet() == 1) {
                retired.countDown();
                finishUninterruptibleRead(releaseRetired, interrupted);
              } else {
                replacement.countDown();
                finishUninterruptibleRead(releaseReplacement, interrupted);
              }
              return prepared;
            });
    var settled = settled(streamer);
    var initial = streamer.atlas();
    try {
      streamer.view(32, 32, 0);
      engine.answer(0);
      assertTrue(retired.await(5, TimeUnit.SECONDS));
      edt(() -> streamer.view(6_432, 32, 0));
      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      engine.answer(1);
      await(() -> streamer.atlasWaiters() == 1);

      releaseRetired.countDown();
      assertTrue(replacement.await(5, TimeUnit.SECONDS));
      assertSame(initial, streamer.atlas());
      assertTrue(streamer.meshes().isEmpty());
      releaseReplacement.countDown();
      assertTrue(settled.await(5, TimeUnit.SECONDS));
      assertEquals(2, attempts.get());
      assertEquals(1, streamer.meshes().size());
      assertEquals(100, tileX(streamer.meshes().getFirst()));
    } finally {
      releaseRetired.countDown();
      releaseReplacement.countDown();
    }
  }

  private static void finishUninterruptibleRead(
      CountDownLatch release, CountDownLatch interrupted) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    for (; ; ) {
      try {
        assertTrue(release.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS));
        return;
      } catch (InterruptedException ignored) {
        interrupted.countDown();
      }
    }
  }

  @Test
  void reopeningWhileAPreparedReadIsAbandonedGivesTheNewStreamerItsOwnAtlas() throws Exception {
    var engine = new FakeEngine(site, true);
    var prepared = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var config = config(64, 100, 1 << 26, 2, 1);
    var retired =
        streamer(
            engine,
            config,
            (fingerprint, archive) -> {
              var builder = new AtlasBuilder(fingerprint, archive);
              prepared.countDown();
              finishUninterruptibleRead(release, interrupted);
              return builder;
            });
    var initial = retired.atlas();
    var failures = new CopyOnWriteArrayList<Throwable>();
    retired.onFailure(failures::add);
    try {
      retired.view(32, 32, 0);
      engine.answer(0);
      assertTrue(prepared.await(5, TimeUnit.SECONDS));
      edt(retired::stopLoading);
      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      assertTrue(retired.idle());
      assertSame(initial, retired.atlas());
      edt(retired::close);

      var reopened = streamer(engine, config);
      var settled = settled(reopened);
      reopened.view(32, 32, 0);
      engine.answer(1);
      assertTrue(settled.await(5, TimeUnit.SECONDS));
      var published = reopened.atlas();
      assertEquals(TestTiles.CONFORMANCE_ASSETS, reopened.textures().fingerprint());
      assertEquals(1, reopened.meshes().size());

      release.countDown();
      assertTrue(retired.awaitStopped(5));
      assertNull(retired.atlas());
      assertTrue(retired.meshes().isEmpty());
      assertTrue(failures.isEmpty());
      assertSame(published, reopened.atlas());
    } finally {
      release.countDown();
    }
  }

  @Test
  void cancellationOfOneReadDoesNotFailAnotherBatchForTheSameArchive() throws Exception {
    var engine = new FakeEngine(site, true);
    var attempts = new AtomicInteger();
    var cancel = new CountDownLatch(1);
    var cancelled = new CancellationException();
    var streamer =
        streamer(
            engine,
            config(64, 100, 1 << 26, 2, 2),
            (fingerprint, archive) -> {
              if (attempts.incrementAndGet() == 1) {
                allowArchiveRead(cancel);
                throw cancelled;
              }
              return new AtlasBuilder(fingerprint, archive);
            });
    var failures = new LinkedBlockingQueue<Throwable>();
    streamer.onFailure(failures::add);
    streamer.worldArea(0, 0, 256, 64);
    streamer.view(128, 32, 200);
    assertEquals(2, engine.requests().size());
    try {
      engine.answerTogether(0, 1);
      await(() -> streamer.atlasWaiters() == 1);
      cancel.countDown();
      assertSame(cancelled, failures.poll(5, TimeUnit.SECONDS));
      await(() -> streamer.meshes().size() == 2);
      assertEquals(2, attempts.get());
      assertEquals(TestTiles.CONFORMANCE_ASSETS, streamer.textures().fingerprint());
    } finally {
      cancel.countDown();
    }
  }

  @Test
  void aRetryDoesNotReplaceTheFailureOwedToAnEarlierBatch() throws Exception {
    var engine = new FakeEngine(site, true);
    var attempts = new AtomicInteger();
    var original = new IOException("First read failed");
    var retry = new IOException("Second read failed");
    var streamer =
        streamer(
            engine,
            config(64, 100, 1 << 26, 2, 2),
            (fingerprint, archive) -> {
              throw attempts.incrementAndGet() == 1 ? original : retry;
            });
    var failures = new LinkedBlockingQueue<Throwable>();
    streamer.onFailure(failures::add);
    streamer.worldArea(0, 0, 256, 64);
    streamer.view(128, 32, 200);
    assertEquals(2, engine.requests().size());

    engine.answer(0);
    assertSame(original, failures.poll(5, TimeUnit.SECONDS));
    streamer.refresh();
    await(() -> engine.requests().size() == 3);
    engine.answer(2);
    assertSame(retry, failures.poll(5, TimeUnit.SECONDS));

    engine.answer(1);
    assertSame(original, failures.poll(5, TimeUnit.SECONDS));
    assertEquals(2, attempts.get());
    assertTrue(streamer.idle());
  }

  @Test
  void aNewArchiveReplacesTheAtlasAndEveryMeshBuiltForTheOldOne() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 2));
    streamer.view(32, 32, 0);
    await(() -> streamer.meshes().size() == 1);
    String before = streamer.meshes().get(0).key();

    engine.assets = "sha256:" + "b".repeat(64);
    streamer.refresh();

    await(() -> streamer.atlas().fingerprint().startsWith(engine.assets));
    await(() -> streamer.idle() && streamer.meshes().size() == 1);
    assertNotEquals(before, streamer.meshes().get(0).key());
  }

  @Test
  void aFailedRequestIsReportedAndItsTilesAreAskedForAgain() throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 1));
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);

    streamer.view(32, 32, 0);
    await(() -> engine.requests().size() == 1);
    engine.fail(0, new IOException("the engine went away"));
    await(() -> !failures.isEmpty());
    assertEquals("the engine went away", failures.get(0).getMessage());

    streamer.view(32, 32, 0);
    await(() -> engine.requests().size() == 2);
    engine.answer(1);
    await(() -> streamer.meshes().size() == 1);
  }

  @Test
  void aTileFileThatIsNotATileIsReportedAndTheOthersStillLoad() throws Exception {
    var bad = "e".repeat(64);
    Files.createDirectories(site.resolve(".ae/scene/tiles"));
    Files.writeString(site.resolve(".ae/scene/tiles/" + bad + ".json"), "{\"count\":0}");
    var engine = new FakeEngine(site, false);
    engine.replace(0, 0, 0, ".ae/scene/tiles/" + bad + ".json");
    var streamer = streamer(engine, config(64 * 10, 100, 1 << 26, 2, 2));
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);

    streamer.view(32, 32, 64);
    await(() -> streamer.meshes().size() == 8);
    await(() -> !failures.isEmpty());

    assertInstanceOf(org.assemblyengine.studio.serve.MalformedReply.class, failures.get(0));
  }

  @Test
  void refreshAsksAgainButKeepsTheMeshesOnScreenAndDoesNotParseASameKeyTwice() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 2));
    streamer.view(32, 32, 0);
    await(() -> streamer.meshes().size() == 1);
    var before = streamer.meshes().get(0);

    streamer.refresh();
    await(() -> engine.requests().size() == 2);

    assertSame(before, streamer.meshes().get(0));
    assertEquals(1, streamer.meshes().size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"replies", "workers", "notifier"})
  void rejectedDispatchStillSettlesEveryTileAndTheEdtAnswers(String pool) throws Exception {
    var engine = new FakeEngine(site, true);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 1));
    var failed = new CountDownLatch(1);
    var settled = settled(streamer);
    streamer.onFailure(failure -> failed.countDown());

    edt(() -> streamer.view(32, 32, 0));
    assertEquals(1, engine.requests().size());
    ((ExecutorService) streamerField(streamer, pool)).shutdownNow();
    if (pool.equals("notifier")) engine.fail(0, new IOException("engine failed"));
    else engine.answer(0);

    assertTrue(failed.await(2, TimeUnit.SECONDS), pool);
    assertTrue(settled.await(2, TimeUnit.SECONDS), pool);
    edt(() -> assertFalse(streamer.worldProgress().loading()));
    assertTrue(streamer.idle());
  }

  @Test
  void fifoTileIsRefusedWithoutOpeningItAndTheEdtAnswers() throws Exception {
    var fifo = ".ae/scene/tiles/" + "e".repeat(64) + ".json";
    Files.createDirectories(site.resolve(fifo).getParent());
    var process = new ProcessBuilder("mkfifo", site.resolve(fifo).toString()).start();
    assertTrue(process.waitFor(2, TimeUnit.SECONDS));
    assertEquals(0, process.exitValue());
    var engine = new FakeEngine(site, true);
    engine.replace(0, 0, 0, fifo);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 1));
    var settled = settled(streamer);
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);

    edt(() -> streamer.view(32, 32, 0));
    engine.answer(0);
    edt(() -> assertNotNull(streamer.worldProgress()));
    assertTrue(settled.await(2, TimeUnit.SECONDS));
    assertEquals(1, failures.size());
    assertTrue(failures.getFirst().getMessage().contains("Not a regular file"));
    assertFalse(streamer.worldProgress().loading());
  }

  @Test
  void failedAtlasConstructionAndDiscardedMeshesBothPublishASettlement() throws Exception {
    var engine = new FakeEngine(site, true);
    var invalid =
        new Config(
            site,
            Optional.of("\0"),
            Optional.empty(),
            Optional.empty(),
            "snap",
            List.of(SceneTile.Layer.WORLD),
            64,
            100,
            1L << 26,
            2,
            1);
    var failed = streamer(engine, invalid);
    var failureSettled = settled(failed);
    var failures = new CopyOnWriteArrayList<Throwable>();
    failed.onFailure(failures::add);
    edt(() -> failed.view(32, 32, 0));
    engine.answer(0);
    assertTrue(failureSettled.await(2, TimeUnit.SECONDS));
    assertInstanceOf(java.nio.file.InvalidPathException.class, failures.getFirst());

    var discarded = streamer(engine, config(64, 100, 1, 2, 1));
    var discardSettled = settled(discarded);
    edt(() -> discarded.view(32, 32, 0));
    engine.answer(1);
    // The whole tile does not fit a cache of one byte, so its skin is asked for, and that does not
    // fit either.
    await(() -> engine.requests().size() == 3);
    engine.answer(2);
    assertTrue(discardSettled.await(2, TimeUnit.SECONDS));
    edt(() -> {
      // The tile is not drawn, and the view says it is left out and not that it is drawn.
      assertEquals(new TileStreamer.WorldProgress(0, 1, false, 1), discarded.worldProgress());
      assertTrue(discarded.meshes().isEmpty());
    });
  }

  @Test
  void atlasPresentationDoesNotBorrowTheTextureBuilderMonitor() throws Exception {
    var streamer = streamer(new FakeEngine(site, true), config(64, 100, 1 << 26, 2, 1));
    var held = new CountDownLatch(1);
    var unlock = new CountDownLatch(1);
    var atlas = streamerField(streamer, "atlas");
    var holder =
        Thread.ofPlatform()
            .daemon()
            .start(() -> {
              synchronized (atlas) {
                held.countDown();
                try {
                  unlock.await();
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                }
              }
            });
    assertTrue(held.await(2, TimeUnit.SECONDS));
    try {
      edt(() -> {
        assertNotNull(streamer.atlas());
        assertFalse(streamer.worldProgress().loading());
      });
    } finally {
      unlock.countDown();
      holder.join();
    }
  }

  @Test
  void whatTheRenderThreadReadsDoesNotWaitOnTheLockWorkersHold() throws Exception {
    var streamer = streamer(new FakeEngine(site, false), config(64, 100, 1 << 26, 2, 1));
    streamer.view(32, 32, 64 * 3);
    await(() -> streamer.idle() && !streamer.meshes().isEmpty());
    var shown = streamer.meshes();
    var held = new CountDownLatch(1);
    var unlock = new CountDownLatch(1);
    var lock = streamerField(streamer, "lock");
    var atlas = streamerField(streamer, "atlas");
    var holder =
        Thread.ofPlatform()
            .daemon()
            .start(() -> {
              synchronized (lock) {
                synchronized (atlas) {
                  held.countDown();
                  try {
                    unlock.await();
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                  }
                }
              }
            });
    assertTrue(held.await(2, TimeUnit.SECONDS));
    try {
      var read =
          new FutureTask<>(() -> {
            assertEquals(shown, streamer.meshes());
            assertTrue(streamer.designMeshes().isEmpty());
            assertTrue(streamer.highlightMeshes().isEmpty());
            assertEquals(SceneSource.DesignCells.NONE, streamer.designCells());
            assertNotNull(streamer.atlas());
            return null;
          });
      Thread.ofPlatform().daemon().start(read);
      read.get(2, TimeUnit.SECONDS);
    } finally {
      unlock.countDown();
      holder.join();
    }
  }

  private static CountDownLatch settled(TileStreamer streamer) {
    var settled = new CountDownLatch(1);
    streamer.onWorldSettled(() -> {
      if (streamer.worldProgress().total() > 0) settled.countDown();
    });
    return settled;
  }

  private static Object streamerField(TileStreamer streamer, String name) throws Exception {
    var field = TileStreamer.class.getDeclaredField(name);
    field.setAccessible(true);
    return field.get(streamer);
  }

  private static void edt(Runnable action) throws Exception {
    var pulse = new FutureTask<>(action, null);
    SwingUtilities.invokeLater(pulse);
    pulse.get(2, TimeUnit.SECONDS);
  }

  @Test
  void aClosedStreamerStopsItsThreads() throws Exception {
    var engine = new FakeEngine(site, false);
    var streamer = streamer(engine, config(64, 100, 1 << 26, 2, 2));
    streamer.view(32, 32, 64);
    await(() -> !streamer.meshes().isEmpty());

    streamer.close();
    streamer.view(0, 0, 64 * 4);

    assertTrue(streamer.meshes().isEmpty());
    assertEquals(0, streamer.cachedBytes());
    await(() ->
        Thread.getAllStackTraces().keySet().stream()
            .noneMatch(t -> t.getName().startsWith("studio-tiles-") && t.isAlive()));
  }
}
