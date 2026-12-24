package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.view3d.NativeResources.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// Everything a renderer makes outside the Java heap is freed by the time its thread ends, however
/// it ends. The counts are of Studio's own calls, so they are exact on any machine under any load.
class RendererAllocationsTest {
  /// A tile of two megabytes, more than one sync sends, so the first leaves it partly sent.
  private static final int LARGE_QUADS = 1 << 15;

  /// Counts what one render thread made and has not freed: the first thread that starts to make a
  /// renderer while this listens.
  private static final class Tally implements NativeResources.Watcher {
    private final Map<Kind, Set<Long>> live = new EnumMap<>(Kind.class);
    private final Map<Kind, Integer> made = new EnumMap<>(Kind.class);
    private final List<String> strays = new ArrayList<>();
    private Thread thread;
    private int attempts;
    // The allocation to fail, counted from 0, or -1 for none.
    private int failing = -1;
    private Runnable onSync = () -> {};

    @Override
    public synchronized void making(Kind kind) {
      if (thread == null && kind == Kind.PIXEL_FORMAT) thread = Thread.currentThread();
      if (Thread.currentThread() != thread) return;
      if (attempts++ == failing) throw new IllegalStateException("No " + kind + " to be had");
    }

    @Override
    public void made(Kind kind, long handle) {
      Runnable then;
      synchronized (this) {
        if (Thread.currentThread() != thread) return;
        made.merge(kind, 1, Integer::sum);
        if (!live.computeIfAbsent(kind, k -> new HashSet<>()).add(handle))
          strays.add(kind + " " + handle + " made twice");
        then = kind == Kind.SYNC ? onSync : () -> {};
      }
      then.run();
    }

    @Override
    public synchronized void freed(Kind kind, long handle) {
      if (Thread.currentThread() != thread) return;
      if (!live.getOrDefault(kind, new HashSet<>()).remove(handle))
        strays.add(kind + " " + handle + " freed and not held");
    }

    synchronized int attempts() {
      return attempts;
    }

    synchronized int made(Kind kind) {
      return made.getOrDefault(kind, 0);
    }

    /// Fails when the renderer left anything, or freed what it did not hold.
    synchronized void assertNothingLeft(String when) {
      var left = new EnumMap<Kind, Integer>(Kind.class);
      live.forEach((kind, handles) -> {
        if (!handles.isEmpty()) left.put(kind, handles.size());
      });
      assertEquals(Map.of(), left, "left behind " + when);
      assertEquals(List.of(), strays, when);
    }
  }

  private static final class Source implements SceneSource {
    volatile List<TileMesh> world = List.of();
    volatile List<TileMesh> marks = List.of();
    volatile Runnable onRead = () -> {};

    @Override
    public TextureAtlas atlas() {
      return new TextureAtlas("one", 2, 2, ByteBuffer.allocateDirect(16));
    }

    @Override
    public List<TileMesh> meshes() {
      onRead.run();
      return world;
    }

    @Override
    public List<TileMesh> designMeshes() {
      return marks;
    }

    @Override
    public List<TileMesh> planMeshes() {
      return marks;
    }

    @Override
    public List<TileMesh> highlightMeshes() {
      return marks;
    }

    @Override
    public List<TileMesh> findingMeshes() {
      return marks;
    }

    @Override
    public List<TileMesh> annotationMeshes() {
      return marks;
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private static final class Failures implements RenderThread.Sink {
    final CompletableFuture<Throwable> cause = new CompletableFuture<>();

    @Override
    public void frame(RenderThread.Frame frame) {}

    @Override
    public void failed(Throwable failure) {
      cause.complete(failure);
    }
  }

  @AfterEach
  void stopListening() {
    NativeResources.watcher = null;
  }

  private static Tally listen() {
    var tally = new Tally();
    NativeResources.watcher = tally;
    return tally;
  }

  /// A tile of `quads` quads with no size, the last `water` of them translucent.
  private static TileMesh tile(String key, int detail, int place, int quads, int water) {
    var vertices =
        ByteBuffer.allocateDirect(quads * 4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    return new TileMesh(
        key, detail, vertices, quads, water, new Bounds(place * TilePlan.TILE_BLOCKS, 0, 0, 8));
  }

  private static List<TileMesh> tiles(int count) {
    var tiles = new ArrayList<TileMesh>();
    for (int i = 0; i < count; i++) tiles.add(tile("tile " + i, 0, i, 4, 1));
    return tiles;
  }

  private static RenderThread.Params params(int size, List<LanguageServer.Box> element) {
    return new RenderThread.Params(
        new Camera(8, 4, 8, 0, Math.toRadians(45), 80),
        null,
        size,
        size,
        1f,
        0,
        0,
        0,
        0,
        List.of(),
        0,
        0,
        false,
        ComparisonLook.AFTER,
        element);
  }

  private static void rest(RenderThread thread) throws InterruptedException {
    assertTrue(thread.awaitRest(30_000), "the renderer came to rest");
  }

  private static void end(RenderThread thread) throws Exception {
    thread.requestStop().get(30, TimeUnit.SECONDS);
  }

  /// Waits for the end of a renderer that was asked to stop from its own thread, at a moment a
  /// request from this one could not choose.
  private static void awaitEnd(CompletableFuture<CompletableFuture<Void>> asked) throws Exception {
    asked.get(30, TimeUnit.SECONDS).get(30, TimeUnit.SECONDS);
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aRendererThatEndsLeavesNothing() throws Exception {
    var tally = listen();
    var source = new Source();
    source.world = List.of(tile("near", 0, 0, 4, 2), tile("skin", TilePlan.SKIN, 1, 4, 2));
    source.marks = List.of(tile("mark", 0, 0, 2, 1));
    var element = List.of(new LanguageServer.Box(0, 0, 0, 3, 3, 3));
    var failures = new Failures();
    var thread = new RenderThread(source, params(64, element), failures);
    rest(thread);
    // Another size, another element and other tiles, so each thing made again is freed again.
    source.world = List.of(tile("other", 0, 0, 8, 1), tile("far", TilePlan.SKIN, 5, 4, 2));
    source.marks = List.of();
    thread.update(params(96, List.of(new LanguageServer.Box(1, 1, 1, 2, 2, 2))));
    thread.sceneChanged();
    rest(thread);
    end(thread);

    assertFalse(failures.cause.isDone());
    for (var kind : Kind.values()) assertTrue(tally.made(kind) > 0, "the scene makes a " + kind);
    tally.assertNothingLeft("after a renderer that ended");
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aRendererThatEndsWithAFrameUnderWayLeavesNothing() throws Exception {
    var tally = listen();
    var held = new CompletableFuture<RenderThread>();
    var asked = new CompletableFuture<CompletableFuture<Void>>();
    // Asked to stop as the first frame's fence is made, before the frame can have been collected.
    tally.onSync = () -> asked.complete(held.join().requestStop());
    var thread = new RenderThread(new Source(), params(64, List.of()), new Failures());
    held.complete(thread);
    awaitEnd(asked);
    tally.assertNothingLeft("after a renderer that ended with a frame under way");
  }

  // Whether the GPU has finished a frame by the time the renderer above ends is up to the machine.
  // Here nothing collects the frames, so they are still held whatever the GPU has done.
  @Test
  @EnabledOnOs(OS.MAC)
  void aSurfaceReleasedWithFramesNotCollectedLeavesNothing() {
    var tally = listen();
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var surface = new FrameBuffer();
      surface.resize(64, 64);
      surface.bind();
      // One more than the surface holds, so the oldest is given up.
      for (int i = 0; i < 4; i++) surface.issue(false, 0);
      surface.resize(32, 32);
      surface.bind();
      surface.issue(false, 0);
      assertTrue(surface.pending());
      surface.release();
    }
    assertEquals(5, tally.made(Kind.SYNC));
    tally.assertNothingLeft("after a surface released with frames not collected");
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aRendererThatEndsWithATilePartlySentLeavesNothing() throws Exception {
    var tally = listen();
    var source = new Source();
    source.world = List.of(tile("large", 0, 0, LARGE_QUADS, 1));
    var held = new CompletableFuture<RenderThread>();
    var asked = new CompletableFuture<CompletableFuture<Void>>();
    var before = new CompletableFuture<Integer>();
    source.onRead =
        () -> {
          before.complete(tally.made(Kind.VERTEX_ARRAY));
          asked.complete(held.join().requestStop());
        };
    var thread = new RenderThread(source, params(64, List.of()), new Failures());
    held.complete(thread);
    awaitEnd(asked);
    // A tile that is all in has two arrays, one of them for its water, and one on its way has one.
    int arrays = tally.made(Kind.VERTEX_ARRAY) - before.get(30, TimeUnit.SECONDS);
    assertEquals(1, arrays, "the tile was partly sent");
    tally.assertNothingLeft("after a renderer that ended with a tile partly sent");
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aRendererThatEndsWithTilesWaitingToBeFreedLeavesNothing() throws Exception {
    var tally = listen();
    var source = new Source();
    source.world = tiles(3 * GlScene.FREES_PER_SYNC);
    var thread = new RenderThread(source, params(64, List.of()), new Failures());
    rest(thread);
    long turns = thread.turns();
    // The one turn that takes the tiles out is also the last, and frees only some of them.
    var asked = new CompletableFuture<CompletableFuture<Void>>();
    source.onRead = () -> asked.complete(thread.requestStop());
    source.world = List.of();
    thread.sceneChanged();
    awaitEnd(asked);
    assertEquals(turns + 1, thread.turns());
    tally.assertNothingLeft("after a renderer that ended with tiles to free");
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aRendererThatFailsAnywhereInItsStartLeavesNothing() throws Exception {
    // A start that succeeds counts the allocations there are to fail: all made before the source
    // is first read.
    var clean = listen();
    var source = new Source();
    var allocations = new CompletableFuture<Integer>();
    source.onRead = () -> allocations.complete(clean.attempts());
    var first = new RenderThread(source, params(64, List.of()), new Failures());
    int count = allocations.get(30, TimeUnit.SECONDS);
    end(first);
    clean.assertNothingLeft("after the start that succeeded");

    for (int failing = 0; failing < count; failing++) {
      var tally = listen();
      tally.failing = failing;
      var failures = new Failures();
      var thread = new RenderThread(new Source(), params(64, List.of()), failures);
      var when = "after allocation " + failing + " of " + count + " failed";
      assertNotNull(failures.cause.get(30, TimeUnit.SECONDS), when);
      end(thread);
      tally.assertNothingLeft(when);
    }
  }

  /// What the tally is told is only what goes through [NativeResources], so nothing else in the app
  /// may make or free these.
  @Test
  void onlyNativeResourcesAllocatesAndFrees() throws IOException {
    var calls =
        Pattern.compile(
            "\\b(glGen[A-Z]\\w*|glCreate[A-Z]\\w*|glDelete[A-Z]\\w*|glFenceSync|memAlloc\\w*"
                + "|memCalloc|memRealloc|memAlignedAlloc\\w*|memFree|nmem\\w*alloc\\w*)\\b");
    var sources = Path.of(System.getProperty("studio.root"), "app/src/main/java");
    var found = new ArrayList<String>();
    try (var files = Files.walk(sources)) {
      for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
        if (file.getFileName().toString().equals("NativeResources.java")) continue;
        var matcher = calls.matcher(Files.readString(file));
        while (matcher.find()) found.add(sources.relativize(file) + ": " + matcher.group());
      }
    }
    assertEquals(List.of(), found);
  }
}
