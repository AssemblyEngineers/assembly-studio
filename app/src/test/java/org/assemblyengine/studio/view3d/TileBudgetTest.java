package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.view3d.MeshCache.Entry;
import org.assemblyengine.studio.view3d.TilePlan.Id;
import org.assemblyengine.studio.view3d.TilePlan.Wanted;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The rules that keep a region of 10,000 chunks smooth: 625 tiles of 64 by 64 blocks, asked for in
/// blocks of 4 and their cells in blocks of 25, held within a budget, drawn only where the camera
/// looks, and sent to the GPU a few at a time.
class TileBudgetTest {
  private static final List<Layer> WORLD = List.of(Layer.WORLD);
  private static final Path DEMO =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/serve/scene");

  @TempDir Path temp;

  // ---- detail by distance ----

  @Test
  void aRegionOfTenThousandChunksIsWholeNearTheCameraAndSkinsFarther() {
    // The camera is in the middle of a 25 by 25 tile region, close enough for a view of 500 blocks.
    var wanted = TilePlan.wanted(800, 800, 500, 192, 625, WORLD);

    assertTrue(wanted.size() > 150, "a disc of the region is wanted: " + wanted.size());
    long near = wanted.stream().filter(w -> w.id().detail() == TilePlan.WHOLE).count();
    assertTrue(near > 20 && near < 60, "a few tiles round the camera are whole: " + near);
    for (var w : wanted) {
      int expected = w.distance() <= 192 ? TilePlan.WHOLE : TilePlan.SKIN;
      assertEquals(expected, w.id().detail(), w.toString());
    }
  }

  @Test
  void aWiderViewAddsTilesAndDrawsNoTileItAlreadyHadAnotherWay() {
    // Zooming out used to turn whole tiles into skins, which have no walls, plants or sides, so
    // the ground a person was looking at changed under them.
    var close = TilePlan.wanted(800, 800, 460, 192, 625, WORLD);
    for (double view : new double[] {513, 576, 900, 1025, 1126, 2800}) {
      var wide = TilePlan.wanted(800, 800, view, 192, 625, WORLD);
      var ids = wide.stream().map(Wanted::id).collect(Collectors.toSet());
      assertTrue(wide.size() > close.size(), "view " + view);
      for (var w : close) assertTrue(ids.contains(w.id()), "view " + view + " lost " + w);
      assertEquals(
          close.stream().filter(w -> w.id().detail() == TilePlan.WHOLE).count(),
          wide.stream().filter(w -> w.id().detail() == TilePlan.WHOLE).count(),
          "view " + view);
    }
  }

  // ---- request batching ----

  @Test
  void aRegionInBlocksOfFiveOnASideIsTwentyFiveRequestsOfTwentyFiveTiles() {
    var wanted = new ArrayList<Wanted>();
    for (int tz = 0; tz < 25; tz++)
      for (int tx = 0; tx < 25; tx++)
        wanted.add(new Wanted(new Id(Layer.WORLD, tx, tz, 1), Math.hypot(tx - 12, tz - 12) * 64));

    var batches = TilePlan.batches(wanted, TilePlan.CELLS_BLOCK_TILES);

    assertEquals(25, batches.size(), "the region is 5 by 5 blocks of 5 by 5 tiles");
    var seen = new HashSet<Id>();
    for (var batch : batches) {
      assertEquals(25, batch.tiles());
      assertEquals(25, batch.missing().size());
      // A block is aligned, so a pan reuses the requests it made before.
      assertEquals(0, batch.txMin() % 5);
      assertEquals(0, batch.tzMin() % 5);
      for (var w : batch.missing()) assertTrue(seen.add(w.id()), "asked twice: " + w);
    }
    assertEquals(625, seen.size());
  }

  @Test
  void aPanThatMovesOneTileAsksOnlyForTheTilesItIsMissing() {
    var before = TilePlan.wanted(800, 800, 640, 192, 121, WORLD);
    var after = TilePlan.wanted(864, 800, 640, 192, 121, WORLD);
    var had = new HashSet<Id>();
    for (var w : before) had.add(w.id());
    var missing = after.stream().filter(w -> !had.contains(w.id())).toList();

    var batches = TilePlan.batches(missing);

    int asked = batches.stream().mapToInt(b -> b.missing().size()).sum();
    assertEquals(missing.size(), asked);
    assertTrue(asked < 60, "one tile of pan is a strip of tiles, not the view: " + asked);
    assertTrue(batches.stream().allMatch(b -> b.tiles() <= TilePlan.MAX_TILES_PER_REQUEST));
  }

  // ---- cache eviction ----

  private static Entry entry(long tx, long tz, int bytes) {
    var mesh =
        new TileMesh(
            "k" + tx + "," + tz,
            0,
            ByteBuffer.allocateDirect(bytes),
            bytes / 64,
            new Bounds((int) tx * 64, (int) tz * 64, 0, 0));
    return new Entry(new Id(Layer.WORLD, tx, tz, 0), mesh);
  }

  @Test
  void aCacheOfTheRegionNeverHoldsMoreThanItsBudgetAndKeepsWhatIsNearTheCamera() {
    long tile = 64 * 1024;
    var cache = new MeshCache(100 * tile);
    for (int tz = 0; tz < 25; tz++) {
      for (int tx = 0; tx < 25; tx++) {
        cache.put(entry(tx, tz, (int) tile), 12 * 64 + 32, 12 * 64 + 32);
        assertTrue(cache.bytes() <= 100 * tile);
      }
    }

    assertEquals(100, cache.size());
    double farthest = 0;
    for (var kept : cache.entries())
      farthest =
          Math.max(farthest, TilePlan.centerDistance(800, 800, kept.id().tx(), kept.id().tz()));
    // A hundred tiles round the middle fit in a disc of radius six tiles.
    assertTrue(farthest <= 6.5 * 64, "the farthest kept tile is " + farthest + " blocks away");
  }

  @Test
  void aStreamerOverTheRegionKeepsItsCacheWithinTheBudgetWhileTheCameraMoves() throws Exception {
    var world = new BenchWorld(temp, DEMO, 6);
    // Room for about eight tiles of detail 1, which are 1 MiB or so each.
    long budget = 8L * 1024 * 1024;
    var config =
        new TileStreamer.Config(
            world.site(),
            Optional.of(world.archiveName()),
            Optional.empty(),
            Optional.empty(),
            "bench",
            WORLD,
            0,
            25,
            budget,
            2,
            2);
    try (var streamer = new TileStreamer(new SceneClient(world.channel()), config)) {
      var failures = new CopyOnWriteArrayList<Throwable>();
      streamer.onFailure(failures::add);
      for (double x = 64; x < 6 * 64; x += 128) {
        streamer.view(x, 192, 400);
        await(streamer::idle);
        assertTrue(streamer.cachedBytes() <= budget, "cache " + streamer.cachedBytes());
      }
      assertEquals(List.of(), failures);
      assertTrue(streamer.cachedBytes() > 0);
      assertFalse(streamer.meshes().isEmpty());
      for (var request : world.requests()) {
        assertTrue(request[1] <= TilePlan.MAX_TILES_PER_REQUEST, "request of " + request[1]);
      }
    }
  }

  // ---- culling ----

  @Test
  void aTileBehindTheCameraOrOffToTheSideIsCulledAndOneInFrontIsNot() {
    // Looking north-east, down, at the middle of a tile at 320, 320.
    var camera = new Camera(320, 64, 320, Math.toRadians(180), Math.toRadians(35), 150);
    var frustum = new Frustum(camera.viewProjection(1.6));

    assertTrue(frustum.sees(new Bounds(320, 320, 50, 80)), "the target");
    assertTrue(frustum.sees(new Bounds(256, 256, 50, 80)), "near the target");
    assertFalse(frustum.sees(new Bounds(320 - 64 * 40, 320, 50, 80)), "far to the side");
    assertFalse(frustum.sees(new Bounds(320, 320 + 64 * 40, 50, 80)), "far behind the camera");
    assertFalse(frustum.sees(new Bounds(320, 320 - 64 * 140, 50, 80)), "past the far plane");
  }

  @Test
  void theTileUnderTheCamerasTargetIsNeverCulledFromAnyDirection() {
    for (int yaw = 0; yaw < 360; yaw += 30) {
      for (int pitch : new int[] {-60, 0, 20, 45, 85}) {
        var camera =
            new Camera(330, 64, 340, Math.toRadians(yaw), Math.toRadians(pitch), 60 + yaw / 3.0);
        var frustum = new Frustum(camera.viewProjection(1.6));
        assertTrue(frustum.sees(new Bounds(320, 320, 50, 80)), "yaw " + yaw + " pitch " + pitch);
      }
    }
  }

  // ---- the atlas ----

  private static int[] red() {
    var pixels = new int[256];
    java.util.Arrays.fill(pixels, 0xFFFF0000);
    return pixels;
  }

  @Test
  void anAtlasThatGrowsKeepsOneBufferAndSaysWhichRowsChanged() throws Exception {
    var names = new ArrayList<String>();
    var textures = new java.util.TreeMap<String, java.awt.image.BufferedImage>();
    for (int i = 0; i < 40; i++) {
      names.add("minecraft:block/t" + i);
      textures.put(
          "assets/minecraft/textures/block/t" + i + ".png", TestTiles.image(16, 16, red()));
    }
    var zip = temp.resolve("assets.zip");
    TestTiles.archive(zip, textures);
    var atlas = new AtlasBuilder("sha256:grow", Optional.of(zip));

    var first = atlas.atlas();
    atlas.slots(names.subList(0, 3));
    var second = atlas.atlas();
    atlas.slots(names.subList(3, 20));
    var third = atlas.atlas();

    assertEquals(first.lineage(), third.lineage());
    assertEquals(first.width(), third.width());
    assertFalse(first.fingerprint().equals(second.fingerprint()));
    assertTrue(second.settled() >= first.settled());
    assertTrue(third.settled() >= second.settled());
    assertTrue(third.filled() > second.filled(), "more textures fill more rows");
    assertTrue(third.settled() <= third.filled());
    assertTrue(third.filled() <= third.height());
    // No copy of the pixels was made: a texture written after the first atlas was published shows
    // in it, which is also why the rows above `settled` are all a later upload has to send.
    int slot = atlas.slots(List.of(names.get(30)))[0];
    var cell = atlas.cellOf(slot);
    assertEquals(
        (byte) 0xFF,
        first.rgba().get(((cell.row() * 16) * first.width() + cell.column() * 16) * 4));
  }

  // ---- upload in slices ----

  @Test
  void manyNewTilesGoToTheGpuAFewAFrameAndNoFrameTakesThemAll() throws Exception {
    // 40 tiles of 1 MiB. A frame sends 1.5 MiB of them and a piece, so it takes thirty frames.
    var meshes = new ArrayList<TileMesh>();
    int quads = (1 << 20) / TileMesh.VERTEX_BYTES / 4;
    for (int i = 0; i < 40; i++) {
      meshes.add(
          new TileMesh(
              "t" + i,
              0,
              ByteBuffer.allocateDirect(quads * 4 * TileMesh.VERTEX_BYTES),
              quads,
              new Bounds(64 * i, 0, 0, 10)));
    }
    // The source has no tiles until a turn the test's timing watches has begun, so the turn that
    // sends the first piece is always one it records. A turn begun before the timing was set
    // draws an empty scene.
    var watched = new java.util.concurrent.atomic.AtomicBoolean();
    var scene = new TestScene();
    var source =
        new SceneSource() {
          @Override
          public TextureAtlas atlas() {
            return scene.atlas();
          }

          @Override
          public List<TileMesh> meshes() {
            return watched.get() ? meshes : List.of();
          }

          @Override
          public void onChange(Runnable listener) {}
        };
    var uploadFrames = new AtomicInteger();
    var uploaded = new java.util.concurrent.atomic.AtomicLong();
    var biggest = new java.util.concurrent.atomic.AtomicLong();
    var failures = new CopyOnWriteArrayList<Throwable>();
    var params =
        new RenderThread.Params(
            Camera.initial(), RenderThread.NO_CUT, 64, 64, 1f, 0, 0, 0, 0f, List.of());
    try (var thread =
        new RenderThread(
            source,
            params,
            new RenderThread.Sink() {
              @Override
              public void frame(RenderThread.Frame frame) {
                // The upload budget is measured on render turns, not delivered readbacks.
              }

              @Override
              public void failed(Throwable cause) {
                failures.add(cause);
              }
            })) {
      thread.timing(
          new RenderThread.Timing() {
            @Override
            public void parts(RenderThread.Parts parts) {
              biggest.accumulateAndGet(parts.uploadBytes(), Math::max);
              if (parts.uploadBytes() > 0) uploadFrames.incrementAndGet();
              uploaded.addAndGet(parts.uploadBytes());
            }

            @Override
            public void frame(long syncNanos, long totalNanos) {}

            @Override
            public void starting() {
              watched.set(true);
            }
          });
      thread.sceneChanged();
      // A thread that went on drawing once every tile was in would never come to rest.
      boolean rested = thread.awaitRest(60_000);
      assertEquals(List.of(), failures);
      assertTrue(rested, "it idles once every tile is in");
      assertEquals(40L * quads * 4 * TileMesh.VERTEX_BYTES, uploaded.get(), "every tile is sent");
      assertTrue(uploadFrames.get() >= 20, "upload frames: " + uploadFrames.get());
      assertTrue(
          biggest.get() <= GlScene.UPLOAD_BYTES_PER_SYNC + GlScene.UPLOAD_PIECE_BYTES,
          "most sent in a frame: " + biggest.get());
    }
  }

  @Test
  void aTileLargerThanAFramesShareIsSentInPiecesOverSeveralFrames() throws Exception {
    int quads = (6 << 20) / TileMesh.VERTEX_BYTES / 4;
    var big =
        new TileMesh(
            "big",
            0,
            ByteBuffer.allocateDirect(quads * 4 * TileMesh.VERTEX_BYTES),
            quads,
            new Bounds(0, 0, 0, 10));
    // The source has no tiles until a turn the test's timing watches has begun, so the turn that
    // sends the first piece is always one it records. A turn begun before the timing was set
    // draws an empty scene.
    var watched = new java.util.concurrent.atomic.AtomicBoolean();
    var scene = new TestScene();
    var source =
        new SceneSource() {
          @Override
          public TextureAtlas atlas() {
            return scene.atlas();
          }

          @Override
          public List<TileMesh> meshes() {
            return watched.get() ? List.of(big) : List.of();
          }

          @Override
          public void onChange(Runnable listener) {}
        };
    var empty = new CopyOnWriteArrayList<Boolean>();
    // What each render turn sent and drew, in order. A delivered frame is not a turn: the GPU can
    // finish two frames before the thread looks, and then the older is given up.
    var turns = new CopyOnWriteArrayList<long[]>();
    var failures = new CopyOnWriteArrayList<Throwable>();
    var params =
        new RenderThread.Params(
            Camera.initial(), RenderThread.NO_CUT, 64, 64, 1f, 0, 0, 0, 0f, List.of());
    try (var thread =
        new RenderThread(
            source,
            params,
            new RenderThread.Sink() {
              @Override
              public void frame(RenderThread.Frame frame) {
                empty.add(frame.isEmpty());
              }

              @Override
              public void failed(Throwable cause) {
                failures.add(cause);
              }
            })) {
      thread.timing(
          new RenderThread.Timing() {
            @Override
            public void parts(RenderThread.Parts parts) {
              turns.add(new long[] {parts.uploadBytes(), parts.tilesDrawn()});
            }

            @Override
            public void frame(long syncNanos, long totalNanos) {}

            @Override
            public void starting() {
              watched.set(true);
            }
          });
      thread.sceneChanged();
      boolean rested = thread.awaitRest(60_000);
      assertEquals(List.of(), failures);
      assertTrue(rested, "it idles once the tile is in");

      long total = (long) quads * 4 * TileMesh.VERTEX_BYTES;
      long sent = 0;
      int sending = 0;
      for (int i = 0; i < turns.size(); i++) {
        long bytes = turns.get(i)[0];
        long drawn = turns.get(i)[1];
        assertTrue(bytes <= GlScene.UPLOAD_BYTES_PER_SYNC, "turn " + i + " sent " + bytes);
        if (bytes > 0) sending++;
        sent += bytes;
        // It is not drawn until the last piece is in, and from then on it is.
        assertEquals(sent < total ? 0 : 1, drawn, "turn " + i + " with " + sent + " of " + total);
      }
      assertEquals(total, sent);
      // 6 MiB is four frames of 1.5 MiB.
      assertTrue(sending >= 4, "turns that sent a piece: " + sending);
      // The frames that reached the sink are in order: none after the tile is in is empty.
      assertEquals(Boolean.FALSE, empty.get(empty.size() - 1));
      assertFalse(empty.subList(empty.indexOf(false), empty.size()).contains(true), "" + empty);
    }
  }

  private static void await(BooleanSupplier done) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!done.getAsBoolean()) {
      if (System.nanoTime() > deadline) throw new AssertionError("Timed out");
      Thread.sleep(20);
    }
  }
}
