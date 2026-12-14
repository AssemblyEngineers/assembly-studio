package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.SceneClient;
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
        new ProcessBuilder("cp", "-cR", RealTerrainFixture.regionSite().toString(), site.toString())
            .inheritIO()
            .start();
    assertEquals(0, copy.waitFor());
    try (var session = new LanguageServerSession()) {
      session.connect(List.of(AE.toString(), "serve"), site);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
      while (session.state() != LanguageServer.State.READY
          && session.state() != LanguageServer.State.PAUSED) {
        assertTrue(System.nanoTime() < deadline, "engine ready");
        Thread.sleep(20);
      }
      for (int run = 1; run <= 2; run++) measure(session, site, run);
    }
  }

  private static void measure(LanguageServerSession session, Path site, int run) throws Exception {
    var real = ServeChannel.over(session);
    var requests = new AtomicLong();
    var engineNanos = new AtomicLong();
    var firstSent = new AtomicLong(Long.MAX_VALUE);
    var lastReply = new AtomicLong();
    var tiles = new AtomicLong();
    var built = new AtomicLong();
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            if (!method.equals("ae/scene/tiles")) return real.request(method, params);
            long sent = System.nanoTime();
            firstSent.accumulateAndGet(sent, Math::min);
            requests.incrementAndGet();
            return real.request(method, params)
                .whenComplete((reply, failure) -> {
                  long now = System.nanoTime();
                  engineNanos.addAndGet(now - sent);
                  lastReply.accumulateAndGet(now, Math::max);
                  if (reply instanceof Map<?, ?> map && map.get("tiles") instanceof List<?> list) {
                    tiles.addAndGet(list.size());
                    for (var tile : list)
                      if (tile instanceof Map<?, ?> one && Boolean.TRUE.equals(one.get("built")))
                        built.incrementAndGet();
                  }
                });
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object key) {
            return real.notify(method, params, key);
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return real.subscribe(method, listener);
          }
        };
    var failures = new CopyOnWriteArrayList<Throwable>();
    var readNanos = new AtomicLong();
    var readBytes = new AtomicLong();
    var config =
        TileStreamer.Config.world(
            site,
            Optional.of(RealTerrainFixture.archive().toString()),
            RealTerrainFixture.REGION_SNAPSHOT);
    var streamer =
        new TileStreamer(
            new SceneClient(channel),
            config,
            (folder, path) -> {
              long begun = System.nanoTime();
              var tile = org.assemblyengine.studio.serve.SceneTile.read(folder, path);
              readNanos.addAndGet(System.nanoTime() - begun);
              readBytes.addAndGet(Files.size(folder.resolve(path)));
              return tile;
            });
    streamer.onFailure(failures::add);
    try {
      long started = System.nanoTime();
      // The middle of the region, from the distance that frames it: 1600 blocks across.
      streamer.view(800, 800, 2 * 1800);
      long deadline = started + TimeUnit.SECONDS.toNanos(600);
      Thread.sleep(200);
      while (!streamer.idle()) {
        assertTrue(System.nanoTime() < deadline, "loaded");
        Thread.sleep(10);
      }
      long idle = System.nanoTime();
      assertEquals(List.of(), failures);
      long bytes = 0;
      int whole = 0;
      int skins = 0;
      for (var mesh : streamer.meshes()) {
        bytes += mesh.vertices().remaining();
        if (mesh.detail() == TilePlan.SKIN) skins++;
        else whole++;
      }
      long frames = (bytes + GlScene.UPLOAD_BYTES_PER_SYNC - 1) / GlScene.UPLOAD_BYTES_PER_SYNC;
      System.out.printf(
          Locale.ROOT,
          "run %d: %d requests, %d tiles (%d built), engine %.1f s summed, first request to last"
              + " reply %.1f s, last reply to idle (reading and meshing) %.1f s, whole %.1f s;"
              + " %d whole and %d skins, %.0f MiB of vertices, %d upload frames (%.1f s at 60"
              + " fps)%n",
          run,
          requests.get(),
          tiles.get(),
          built.get(),
          engineNanos.get() / 1e9,
          (lastReply.get() - firstSent.get()) / 1e9,
          (idle - lastReply.get()) / 1e9,
          (idle - started) / 1e9,
          whole,
          skins,
          bytes / 1048576.0,
          frames,
          frames / 60.0);
      System.out.printf(
          Locale.ROOT,
          "run %d: tile files read %.0f MiB in %.1f s summed over %d workers (%.1f s if spread"
              + " evenly)%n",
          run,
          readBytes.get() / 1048576.0,
          readNanos.get() / 1e9,
          config.workers(),
          readNanos.get() / 1e9 / config.workers());
    } finally {
      streamer.close();
      streamer.awaitStopped(30);
    }
  }
}
