package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeChannel;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Where the time of a far load goes, on the recorded region of 10,000 chunks with the pinned
/// Engine: the engine's answers to `ae/scene/tiles`, Studio's reading of the tile files into
/// meshes, and the GPU uploads those meshes need at the renderer's share per frame.
///
/// A journey saw far loads of 20 to 25 seconds. This splits them so a fix goes where the time is.
@Tag("bench")
class FarLoadBench {
  private static final Path AE = LinkSite.runtime().resolve("ae");

  @TempDir Path temp;

  @Test
  void farLoadOfTheRegion() throws Exception {
    RealTerrainFixture.requireRegionCapture();
    var site = temp.resolve("site");
    var copy =
        new ProcessBuilder(
                "cp", "-cR", RealTerrainFixture.regionWorld().toString(), site.toString())
            .inheritIO()
            .start();
    assertEquals(0, copy.waitFor());
    try (var session = WorldServeFixture.connect(AE, site)) {
      EngineWaits.awaitResponsive(session, 120);
      for (int run = 1; run <= 2; run++) measure(session, site, run);
    }
  }

  private static void measure(LanguageServerSession session, Path site, int run) throws Exception {
    var requests = new TimedTileRequests(ServeChannel.over(session));
    var reads = new TimedTileReads();
    var config =
        TileStreamer.Config.world(
            site,
            Optional.of(RealTerrainFixture.archive().toString()),
            RealTerrainFixture.REGION_SNAPSHOT);
    var streamer = new TileStreamer(new SceneClient(requests), config, reads);
    var failures = new CopyOnWriteArrayList<Throwable>();
    streamer.onFailure(failures::add);
    long started;
    long idle;
    MeshLoad mesh;
    try {
      started = System.nanoTime();
      // The middle of the region, from the distance that frames it: 1600 blocks across.
      streamer.view(800, 800, 2 * 1800);
      idle = awaitLoaded(streamer, started);
      mesh = MeshLoad.of(streamer.meshes());
    } finally {
      streamer.close();
      assertTrue(streamer.awaitStopped(30), "Tile streamer did not stop");
    }
    // Failure listeners run on a separate executor, which has now delivered the queued errors.
    assertEquals(List.of(), failures);
    assertTrue(requests.count.get() > 0, "No tile requests were measured");
    printLoad(run, requests, started, idle, mesh);
    reads.print(run, config.workers());
  }

  private static long awaitLoaded(TileStreamer streamer, long started) throws InterruptedException {
    long deadline = started + TimeUnit.SECONDS.toNanos(600);
    // view registers its requests before returning, so idle can be checked immediately.
    while (!streamer.idle()) {
      assertTrue(System.nanoTime() < deadline, "Timed out waiting for the region's tiles");
      Thread.sleep(10);
    }
    return System.nanoTime();
  }

  private static void printLoad(
      int run, TimedTileRequests requests, long started, long idle, MeshLoad mesh) {
    long frames =
        (mesh.bytes() + GlScene.UPLOAD_BYTES_PER_SYNC - 1) / GlScene.UPLOAD_BYTES_PER_SYNC;
    long lastReply = requests.lastReply.get();
    System.out.printf(
        Locale.ROOT,
        "run %d: %d requests, %d tiles (%d built), engine %.1f s summed, first request to last"
            + " reply %.1f s, last reply to idle (reading and meshing) %.1f s, whole %.1f s;"
            + " %d whole and %d skins, %.0f MiB of vertices, %d upload frames (%.1f s at 60"
            + " fps)%n",
        run,
        requests.count.get(),
        requests.tiles.get(),
        requests.built.get(),
        requests.engineNanos.get() / 1e9,
        (lastReply - requests.firstSent.get()) / 1e9,
        (idle - lastReply) / 1e9,
        (idle - started) / 1e9,
        mesh.whole(),
        mesh.skins(),
        mesh.bytes() / 1048576.0,
        frames,
        frames / 60.0);
  }

  private record MeshLoad(long bytes, int whole, int skins) {
    static MeshLoad of(List<TileMesh> meshes) {
      long bytes = 0;
      int skins = 0;
      for (var mesh : meshes) {
        bytes += mesh.vertices().remaining();
        if (mesh.detail() == TilePlan.SKIN) skins++;
      }
      return new MeshLoad(bytes, meshes.size() - skins, skins);
    }
  }

  private static final class TimedTileRequests implements ServeChannel {
    private final ServeChannel delegate;
    private final AtomicLong count = new AtomicLong();
    private final AtomicLong engineNanos = new AtomicLong();
    private final AtomicLong firstSent = new AtomicLong(Long.MAX_VALUE);
    private final AtomicLong lastReply = new AtomicLong();
    private final AtomicLong tiles = new AtomicLong();
    private final AtomicLong built = new AtomicLong();

    TimedTileRequests(ServeChannel delegate) {
      this.delegate = delegate;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      if (!method.equals("ae/scene/tiles")) return delegate.request(method, params);
      long sent = System.nanoTime();
      firstSent.accumulateAndGet(sent, Math::min);
      count.incrementAndGet();
      // Record the reply before handing it to the streamer, which can settle the batch at once.
      return delegate.request(method, params).whenComplete((reply, failure) -> record(sent, reply));
    }

    private void record(long sent, Object reply) {
      long now = System.nanoTime();
      engineNanos.addAndGet(now - sent);
      lastReply.accumulateAndGet(now, Math::max);
      if (reply instanceof Map<?, ?> map && map.get("tiles") instanceof List<?> list) {
        tiles.addAndGet(list.size());
        for (var tile : list)
          if (tile instanceof Map<?, ?> entry && Boolean.TRUE.equals(entry.get("built"))) {
            built.incrementAndGet();
          }
      }
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return delegate.notify(method, params, key);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return delegate.subscribe(method, listener);
    }
  }

  private static final class TimedTileReads implements TileStreamer.TileReader {
    private final AtomicLong nanos = new AtomicLong();
    private final AtomicLong bytes = new AtomicLong();

    @Override
    public SceneTile read(Path site, String path) throws IOException {
      long begun = System.nanoTime();
      var tile = SceneTile.read(site, path);
      nanos.addAndGet(System.nanoTime() - begun);
      bytes.addAndGet(Files.size(site.resolve(path)));
      return tile;
    }

    void print(int run, int workers) {
      double seconds = nanos.get() / 1e9;
      System.out.printf(
          Locale.ROOT,
          "run %d: tile files read %.0f MiB in %.1f s summed over %d workers (%.1f s if spread"
              + " evenly)%n",
          run,
          bytes.get() / 1048576.0,
          seconds,
          workers,
          seconds / workers);
    }
  }
}
