package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/// The tile budget's measurements: what a fetched region of 10,000 chunks costs to parse, mesh,
/// hold and draw. Not a test of behavior, so it is tagged and left out of `check`; run it with
/// `./gradlew :app:tileBudget`. Labeled runs also write a report beside the benchmark output
/// folder.
///
/// The world is 25 by 25 tiles, which is 100 by 100 chunks or 1600 by 1600 blocks, built by
/// [BenchWorld] from the demo's recorded tiles. The camera follows a script of orbits and pans
/// through the real [RenderThread], so each frame includes the upload of what arrived, the draw and
/// the readback of the pixels, and the tiles come through a real [TileStreamer] that is told where
/// the camera is every few frames.
///
/// What it leaves out: the engine's own time to build a tile, which is another process, and the
/// event thread's painting of the readback, which is the same for any scene.
@Tag("bench")
class TileBudgetBench {
  private static final int GRID = 25;
  private static final int WIDTH = 1280;
  private static final int HEIGHT = 800;

  // The streamer is told where the camera is this often while it moves. A pane tells it after the
  // camera has paused, so this is the harder case.
  private static final int VIEW_EVERY_FRAMES = 10;
  private static final long FRAME_NANOS = 1_000_000_000L / 60;
  private static final int WARMUP_FRAMES = 5;
  private static final double TARGET_P95_MILLIS = 16;
  private static final double TARGET_MAX_MILLIS = 50;

  /// One scripted leg of camera motion.
  private record Leg(String name, int frames, java.util.function.IntFunction<Camera> camera) {}

  @Test
  void measure() throws Exception {
    Path root = Path.of(System.getProperty("studio.root", "."));
    Path work =
        Path.of(
            System.getProperty(
                "studio.bench.dir", root.resolve("app/build/tile-budget").toString()));
    String label = System.getProperty("studio.bench.label", "");
    var world = new BenchWorld(work, root.resolve("demo/serve/scene"), GRID);
    var out = new StringBuilder();

    out.append(parseAndMesh(world));
    out.append(holdEverything(world));
    out.append(frames(world));

    System.out.println(out);
    if (!label.isEmpty()) record(work.resolveSibling("tile-budget.md"), label, out.toString());
    if (System.getProperty("studio.bench.keep") == null) deleteTree(world.root());
  }

  // ---- parse, mesh and atlas, 25 tiles ----

  private String parseAndMesh(BenchWorld world) throws Exception {
    var out = new StringBuilder();
    var refs = new ArrayList<String>();
    for (int tz = 0; tz < 5; tz++) for (int tx = 0; tx < 5; tx++) refs.add(world.tile(tx, tz, 0));
    long bytes = 0;
    for (var ref : refs) bytes += Files.size(world.site().resolve(ref));

    var pass = new ArrayList<double[]>();
    for (int round = 0; round < 3; round++) {
      long t0 = System.nanoTime();
      var tiles = new ArrayList<SceneTile>();
      for (var ref : refs) tiles.add(SceneTile.read(world.site(), ref));
      long parsed = System.nanoTime();
      long a0 = System.nanoTime();
      var atlas =
          new AtlasBuilder("sha256:bench", Optional.of(world.site().resolve(world.archiveName())));
      atlas.slots(world.textures());
      atlas.atlas();
      long a1 = System.nanoTime();
      long m0 = System.nanoTime();
      long vertexBytes = 0;
      for (var tile : tiles)
        vertexBytes += MeshBuilder.build("k", tile, atlas).mesh().vertices().capacity();
      long m1 = System.nanoTime();
      pass.add(new double[] {ms(parsed - t0), ms(a1 - a0), ms(m1 - m0), vertexBytes / 1048576.0});
    }
    out.append("### Parse, atlas and mesh of 25 tiles (5 by 5, detail 0)\n\n");
    out.append(
        "| Run | Parse | Atlas load | Mesh build | Tile files | Vertices |\n|---|---|---|---|---|---|\n");
    String[] names = {"cold", "second", "third"};
    for (int i = 0; i < pass.size(); i++) {
      var p = pass.get(i);
      out.append(
          String.format(
              Locale.ROOT,
              "| %s | %.0f ms | %.0f ms | %.0f ms | %.1f MiB | %.1f MiB |%n",
              names[i],
              p[0],
              p[1],
              p[2],
              bytes / 1048576.0,
              p[3]));
    }
    out.append(
        String.format(
            Locale.ROOT,
            "%nParse is %.1f ms a tile at its best, for %.1f MiB of JSON a tile.%n%n",
            pass.stream().mapToDouble(p -> p[0]).min().orElse(0) / 25,
            bytes / 25 / 1048576.0));
    return out.toString();
  }

  // ---- memory with all 625 tiles held ----

  private String holdEverything(BenchWorld world) throws Exception {
    var out = new StringBuilder();
    gc();
    long heap0 = heap();
    long direct0 = direct();
    var atlas =
        new AtlasBuilder("sha256:bench", Optional.of(world.site().resolve(world.archiveName())));
    var held = new ArrayList<TileMesh>();
    long t0 = System.nanoTime();
    long quads = 0;
    for (int tz = 0; tz < GRID; tz++) {
      for (int tx = 0; tx < GRID; tx++) {
        var tile = SceneTile.read(world.site(), world.tile(tx, tz, 1));
        var mesh = MeshBuilder.build("k" + tx + "," + tz, tile, atlas).mesh();
        quads += mesh.quadCount();
        held.add(mesh);
      }
    }
    long loaded = System.nanoTime();
    gc();
    long heap1 = heap();
    long direct1 = direct();
    long atlasBytes = (long) atlas.side() * atlas.side() * 4;
    long detail0 = 0;
    for (int tz = 0; tz < GRID; tz++)
      for (int tx = 0; tx < GRID; tx++)
        detail0 += (long) world.quads(tx, tz, 0) * VertexLayout.BYTES_PER_QUAD;
    out.append("### Memory with all 625 tiles held\n\n| What | Value |\n|---|---|\n");
    out.append(
        String.format(
            Locale.ROOT,
            "| 625 tiles at detail 1, parse and mesh, one thread | %.1f s |%n",
            (loaded - t0) / 1e9));
    out.append(String.format(Locale.ROOT, "| Quads at detail 1 | %,d |%n", quads));
    out.append(
        String.format(
            Locale.ROOT,
            "| Direct memory held, detail 1 | %.0f MiB (atlas %.1f MiB of it) |%n",
            (direct1 - direct0) / 1048576.0,
            atlasBytes / 1048576.0));
    out.append(
        String.format(
            Locale.ROOT, "| Heap held, detail 1 | %.0f MiB |%n", (heap1 - heap0) / 1048576.0));
    out.append(
        String.format(
            Locale.ROOT,
            "| Vertices at detail 0 for all 625, from the quad counts | %.0f MiB |%n%n",
            detail0 / 1048576.0));
    held.clear();
    return out.toString();
  }

  // ---- frames ----

  private record LegFill(String name, String settles) {}

  private record FrameRun(
      Frames times,
      List<LegFill> fills,
      Sampler sampler,
      long afterHeap,
      long cached,
      int wholeRegion) {}

  private String frames(BenchWorld world) throws Exception {
    gc();
    var legs = script();
    prime(world, legs);
    var run = renderScript(world, legs);
    var out = new StringBuilder();
    appendFrameTimes(out, run.times(), run.fills());
    appendMemory(out, world, run);
    return out.toString();
  }

  private FrameRun renderScript(BenchWorld world, List<Leg> legs) throws Exception {
    var config = TileStreamer.Config.world(world.site(), Optional.of(world.archiveName()), "bench");
    var streamer = new TileStreamer(new SceneClient(world.channel()), config);
    var failures = new CopyOnWriteArrayList<Throwable>();
    var dead = new AtomicBoolean();
    streamer.onFailure(failures::add);
    var thread = startRenderer(streamer, legs.get(0).camera().apply(0), failures, dead);
    pending = thread;
    streamer.onChange(thread::sceneChanged);
    var times = new Frames();
    thread.timing(times);
    var sampler = new Sampler(streamer);
    try {
      var fills = new ArrayList<LegFill>();
      sampler.start();
      try {
        for (var leg : legs) {
          times.phase(leg.name());
          moveCamera(leg, streamer, thread, dead);
          fills.add(new LegFill(leg.name(), settle(leg, streamer, thread, dead)));
        }
      } finally {
        sampler.stop();
      }
      // The final leg leaves the camera framing the whole region.
      int wholeRegion = (int) streamer.meshes().stream().filter(TileBudgetBench::inRegion).count();
      gc();
      long afterHeap = heap();
      long cached = streamer.cachedBytes();
      if (!failures.isEmpty()) {
        throw new AssertionError("The run failed: " + failures.get(0), failures.get(0));
      }
      assertTrue(
          wholeRegion >= GRID * GRID,
          "Zoomed out, the view showed " + wholeRegion + " of " + GRID * GRID + " tiles");
      return new FrameRun(times, fills, sampler, afterHeap, cached, wholeRegion);
    } finally {
      thread.timing(null);
      var stopped = thread.requestStop();
      streamer.close();
      pending = null;
      stopped.get(30, TimeUnit.SECONDS);
      assertTrue(streamer.awaitStopped(30), "Tile streamer did not stop");
    }
  }

  private RenderThread startRenderer(
      TileStreamer streamer, Camera initial, List<Throwable> failures, AtomicBoolean dead) {
    return new RenderThread(
        streamer,
        params(initial),
        new RenderThread.Sink() {
          @Override
          public void frame(RenderThread.Frame frame) {
            // The pixels are not painted here, so the frame goes straight back.
            var running = pending;
            if (running != null) running.release(frame);
          }

          @Override
          public void failed(Throwable cause) {
            failures.add(cause);
            dead.set(true);
          }
        });
  }

  private static void moveCamera(
      Leg leg, TileStreamer streamer, RenderThread thread, AtomicBoolean dead) {
    for (int frame = 0; frame < leg.frames() && !dead.get(); frame++) {
      long begun = System.nanoTime();
      var camera = leg.camera().apply(frame);
      if (frame % VIEW_EVERY_FRAMES == 0) requestView(streamer, camera);
      long before = thread.frames();
      thread.update(params(camera));
      while (thread.frames() == before
          && !dead.get()
          && System.nanoTime() - begun < 10_000_000_000L) LockSupport.parkNanos(50_000);
      long left = FRAME_NANOS - (System.nanoTime() - begun);
      if (left > 0) LockSupport.parkNanos(left);
    }
  }

  private static String settle(
      Leg leg, TileStreamer streamer, RenderThread thread, AtomicBoolean dead)
      throws InterruptedException {
    long rest = System.nanoTime();
    requestView(streamer, leg.camera().apply(leg.frames() - 1));
    long deadline = rest + TimeUnit.SECONDS.toNanos(180);
    while (!streamer.idle() && System.nanoTime() < deadline && !dead.get())
      LockSupport.parkNanos(2_000_000);
    var fill = String.format(Locale.ROOT, "%.2f s", (System.nanoTime() - rest) / 1e9);
    if (!dead.get()) {
      // Idle describes the cache. Its last notification can still be queued, so explicitly ask
      // for a draw and keep its upload and readback in this leg's measurements.
      thread.sceneChanged();
      boolean rendered = thread.awaitRest(10_000);
      assertTrue(rendered || dead.get(), "No settled frame for " + leg.name());
    }
    return fill;
  }

  private static void requestView(TileStreamer streamer, Camera camera) {
    streamer.view(camera.x(), camera.z(), viewBlocks(camera.distance()));
  }

  private static boolean inRegion(TileMesh mesh) {
    int tx = Math.floorDiv(mesh.bounds().ox(), 64);
    int tz = Math.floorDiv(mesh.bounds().oz(), 64);
    return tx >= 0 && tx < GRID && tz >= 0 && tz < GRID;
  }

  private static void appendFrameTimes(StringBuilder out, Frames sink, List<LegFill> fills) {
    out.append(
        "### Frame time through the real offscreen path (" + WIDTH + " by " + HEIGHT + ")\n\n");
    out.append(
        "Each frame is the render thread's whole turn: upload of what arrived, draw and readback.\n");
    out.append(sink.warmup()).append("\n\n");
    out.append(
        "| Leg | Frames | Mean | p50 | p95 | p99 | Max | Worst upload | Settles in |\n|---|---|---|---|---|---|---|---|---|\n");
    for (var fill : fills) out.append(sink.row(fill.name(), fill.settles()));
    out.append(sink.row(null, ""));
    out.append(
        String.format(
            Locale.ROOT,
            "%nTargets: p95 under %.0f ms and no frame over %.0f ms in the legs that move.%n",
            TARGET_P95_MILLIS,
            TARGET_MAX_MILLIS));
    out.append(sink.verdict(TARGET_P95_MILLIS, TARGET_MAX_MILLIS)).append("\n\n");
  }

  private static void appendMemory(StringBuilder out, BenchWorld world, FrameRun run) {
    out.append("### Memory during the run\n\n| What | Value |\n|---|---|\n");
    out.append(
        String.format(
            Locale.ROOT,
            "| Peak direct memory | %.0f MiB |%n",
            run.sampler().peakDirect / 1048576.0));
    out.append(
        String.format(
            Locale.ROOT,
            "| Peak heap in use, garbage included | %.0f MiB |%n",
            run.sampler().peakHeap / 1048576.0));
    out.append(
        String.format(
            Locale.ROOT,
            "| Heap in use after the run, collected | %.0f MiB |%n",
            run.afterHeap() / 1048576.0));
    out.append(
        String.format(
            Locale.ROOT,
            "| Mesh cache at its largest | %.0f MiB |%n",
            run.sampler().peakCache / 1048576.0));
    out.append(
        String.format(
            Locale.ROOT, "| Mesh cache at the end | %.0f MiB |%n", run.cached() / 1048576.0));
    out.append(
        String.format(
            Locale.ROOT, "| Most tiles drawn in a frame | %d |%n", run.sampler().peakTiles));
    out.append(
        String.format(
            Locale.ROOT,
            "| Tiles of the region shown when zoomed out to see all of it | %d of %d |%n",
            run.wholeRegion(),
            GRID * GRID));
    out.append(
        String.format(
            Locale.ROOT,
            "| Requests to the engine | %d, of at most %d tiles |%n%n",
            world.requests().size(),
            world.requests().stream().mapToInt(r -> r[1]).max().orElse(0)));
  }

  private volatile RenderThread pending;

  private static double viewBlocks(double distance) {
    // As LocalScene asks the streamer: twice the camera's distance, and at least three tiles.
    return Math.max(192, 2 * distance);
  }

  private static RenderThread.Params params(Camera camera) {
    return new RenderThread.Params(
        camera, RenderThread.NO_CUT, WIDTH, HEIGHT, 1f, 0.1f, 0.1f, 0.12f, 0f, List.of());
  }

  /// The camera's script. Distances are from the camera to what it looks at, in blocks, and the
  /// world spans 0 to 1600.
  private List<Leg> script() {
    double middle = GRID * 64 / 2.0;
    var legs = new ArrayList<Leg>();
    legs.add(
        new Leg(
            "Orbit near",
            360,
            f -> new Camera(middle, 70, middle, Math.toRadians(f), Math.toRadians(35), 220)));
    legs.add(
        new Leg(
            "Pan near",
            600,
            f -> {
              double t = f / 599.0;
              double along = 120 + t * (GRID * 64 - 240);
              return new Camera(
                  along,
                  70,
                  120 + t * 300 + 400 * Math.sin(t * Math.PI),
                  Math.toRadians(160),
                  Math.toRadians(40),
                  220);
            }));
    legs.add(
        new Leg(
            "Orbit far",
            360,
            f -> new Camera(middle, 60, middle, Math.toRadians(f), Math.toRadians(40), 1400)));
    legs.add(
        new Leg(
            "Pan far",
            600,
            f -> {
              double t = f / 599.0;
              return new Camera(
                  300 + t * (GRID * 64 - 600),
                  60,
                  300 + t * (GRID * 64 - 600),
                  Math.toRadians(20),
                  Math.toRadians(45),
                  700);
            }));
    // Zooms out from a close view to the one that frames the whole region, and rests there, so the
    // last leg shows whether the region is drawn whole.
    legs.add(
        new Leg(
            "Zoom out",
            400,
            f ->
                new Camera(
                    middle,
                    60,
                    middle,
                    Math.toRadians(20),
                    Math.toRadians(50),
                    220 + (1700 - 220) * f / 399.0)));
    return legs;
  }

  /// Makes the tile files the script will ask for before anything is timed, as the engine had made
  /// them by the time a person looks at a fetched site.
  private void prime(BenchWorld world, List<Leg> legs) {
    var layers = List.of(SceneTile.Layer.WORLD);
    var config = TileStreamer.Config.world(world.site(), Optional.of(world.archiveName()), "bench");
    for (var leg : legs) {
      for (int frame = 0; frame < leg.frames(); frame += VIEW_EVERY_FRAMES) {
        var camera = leg.camera().apply(frame);
        for (var w :
            TilePlan.wanted(
                camera.x(),
                camera.z(),
                viewBlocks(camera.distance()),
                config.near(),
                config.maxTiles(),
                layers)) {
          if (w.id().tx() >= 0 && w.id().tz() >= 0 && w.id().tx() < GRID && w.id().tz() < GRID)
            world.tile(w.id().tx(), w.id().tz(), TilePlan.ENGINE_DETAIL);
        }
      }
    }
  }

  // ---- measuring ----

  /// Collects the render thread's frame times, by leg.
  private static final class Frames implements RenderThread.Timing {
    private final List<String> names = new ArrayList<>();
    private final List<long[]> totals = new ArrayList<>();
    private final List<long[]> syncs = new ArrayList<>();
    private long[] total = new long[1 << 16];
    private long[] sync = new long[1 << 16];
    private int count;
    private volatile String phase = "";
    private final List<Long> warmup = new ArrayList<>();

    /// The frames before the camera's script begins: the context, the shaders and the first tiles.
    synchronized String warmup() {
      return String.format(
          Locale.ROOT,
          "The first %d frames (graphics context, shader and first tiles) are not counted below;"
              + " they took %s ms.",
          WARMUP_FRAMES,
          warmup.stream().map(n -> String.format(Locale.ROOT, "%.1f", n / 1e6)).toList());
    }

    synchronized void phase(String next) {
      if (!phase.isEmpty()) close();
      phase = next;
    }

    private void close() {
      names.add(phase);
      totals.add(Arrays.copyOf(total, count));
      syncs.add(Arrays.copyOf(sync, count));
      count = 0;
    }

    @Override
    public synchronized void frame(long syncNanos, long totalNanos) {
      if (warmup.size() < WARMUP_FRAMES) {
        warmup.add(totalNanos);
        return;
      }
      if (count == total.length) return;
      total[count] = totalNanos;
      sync[count++] = syncNanos;
    }

    private synchronized void flush() {
      if (count > 0 && !names.contains(phase)) close();
    }

    synchronized String row(String name, String settles) {
      flush();
      long[] all;
      long[] up;
      if (name == null) {
        all = totals.stream().flatMapToLong(Arrays::stream).toArray();
        up = syncs.stream().flatMapToLong(Arrays::stream).toArray();
        name = "All";
      } else {
        int at = names.indexOf(name);
        all = totals.get(at);
        up = syncs.get(at);
      }
      if (all.length == 0) return "| " + name + " | 0 | | | | | | | " + settles + " |\n";
      var sorted = all.clone();
      Arrays.sort(sorted);
      double mean = Arrays.stream(all).average().orElse(0);
      return String.format(
          Locale.ROOT,
          "| %s | %d | %.1f ms | %.1f ms | %.1f ms | %.1f ms | %.1f ms | %.1f ms | %s |%n",
          name,
          all.length,
          mean / 1e6,
          pct(sorted, 0.50),
          pct(sorted, 0.95),
          pct(sorted, 0.99),
          sorted[sorted.length - 1] / 1e6,
          Arrays.stream(up).max().orElse(0) / 1e6,
          settles.isEmpty() ? "" : settles);
    }

    String verdict(double p95, double max) {
      flush();
      var all = totals.stream().flatMapToLong(Arrays::stream).sorted().toArray();
      if (all.length == 0) return "No frames were drawn.";
      double got95 = pct(all, 0.95);
      double gotMax = all[all.length - 1] / 1e6;
      return String.format(
          Locale.ROOT,
          "Result: p95 %.1f ms (%s), worst frame %.1f ms (%s).",
          got95,
          got95 < p95 ? "met" : "missed",
          gotMax,
          gotMax < max ? "met" : "missed");
    }

    private static double pct(long[] sorted, double fraction) {
      return sorted[Math.min(sorted.length - 1, (int) Math.ceil(fraction * sorted.length) - 1)]
          / 1e6;
    }
  }

  /// Polls memory, the cache and the count of tiles on the GPU while the script runs.
  private static final class Sampler implements Runnable {
    private final TileStreamer streamer;
    private volatile boolean running = true;
    private final Thread thread = new Thread(this, "bench-sampler");
    volatile long peakDirect;
    volatile long peakHeap;
    volatile long peakCache;
    volatile int peakTiles;

    Sampler(TileStreamer streamer) {
      this.streamer = streamer;
      thread.setDaemon(true);
    }

    void start() {
      thread.start();
    }

    void stop() throws InterruptedException {
      running = false;
      thread.join();
    }

    @Override
    public void run() {
      while (running) {
        peakDirect = Math.max(peakDirect, direct());
        peakHeap = Math.max(peakHeap, heap());
        peakCache = Math.max(peakCache, streamer.cachedBytes());
        peakTiles = Math.max(peakTiles, streamer.meshes().size());
        LockSupport.parkNanos(100_000_000L);
      }
    }
  }

  private static double ms(long nanos) {
    return nanos / 1e6;
  }

  private static long direct() {
    return ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
        .filter(pool -> pool.getName().equals("direct"))
        .mapToLong(BufferPoolMXBean::getMemoryUsed)
        .sum();
  }

  private static long heap() {
    var runtime = Runtime.getRuntime();
    return runtime.totalMemory() - runtime.freeMemory();
  }

  private static void gc() throws InterruptedException {
    // Give the direct-buffer cleaners time to run between collections before reading memory.
    for (int i = 0; i < 3; i++) {
      System.gc();
      Thread.sleep(150);
    }
  }

  private void record(Path file, String label, String body) throws IOException {
    var text = new StringBuilder();
    if (!Files.exists(file)) text.append("# Tile budget\n\n");
    var runtime = Runtime.getRuntime();
    text.append("## ").append(LocalDate.now()).append(", ").append(label).append("\n\n");
    text.append(
        String.format(
            Locale.ROOT,
            "Java %s, %d cores, heap limit %d MiB, direct limit %s. World of %d by %d tiles.%n%n",
            System.getProperty("java.version"),
            runtime.availableProcessors(),
            runtime.maxMemory() / 1048576,
            System.getProperty("studio.bench.direct", "default"),
            GRID,
            GRID));
    text.append(body);
    Files.writeString(
        file,
        text.toString(),
        java.nio.file.StandardOpenOption.CREATE,
        java.nio.file.StandardOpenOption.APPEND);
  }

  private static void deleteTree(Path root) throws IOException {
    if (!Files.exists(root)) return;
    try (var walk = Files.walk(root)) {
      for (var path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
    }
  }
}
