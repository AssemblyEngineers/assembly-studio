package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.opengl.GL11C.glFinish;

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
    private final Map<Kind, Integer> freed = new EnumMap<>(Kind.class);
    private final List<String> rolledBack = new ArrayList<>();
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
      freed.merge(kind, 1, Integer::sum);
      if (!live.getOrDefault(kind, new HashSet<>()).remove(handle))
        strays.add(kind + " " + handle + " freed and not held");
    }

    @Override
    public synchronized void rolledBack(Kind kind, long handle) {
      if (Thread.currentThread() == thread) rolledBack.add(kind + " " + handle);
    }

    synchronized int attempts() {
      return attempts;
    }

    synchronized int made(Kind kind) {
      return made.getOrDefault(kind, 0);
    }

    synchronized boolean rolledBackAny() {
      return !rolledBack.isEmpty();
    }

    synchronized int freed(Kind kind) {
      return freed.getOrDefault(kind, 0);
    }

    /// Fails when a renderer that started left anything to its context or to the rollback of its
    /// start, or freed what it did not hold.
    synchronized void assertNothingLeft(String when) {
      assertNothingHeld(when);
      assertEquals(List.of(), rolledBack, "freed by no owner " + when);
    }

    /// Fails when anything is still held, as for a start that failed and was rolled back.
    synchronized void assertNothingHeld(String when) {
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
  void aFramePassedOverForANewerOneLeavesNothing() {
    var tally = listen();
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var surface = new FrameBuffer();
      surface.resize(64, 64);
      surface.bind();
      surface.issue(false, 0);
      surface.issue(false, 0);
      glFinish();
      assertNotNull(surface.newest());
      surface.release();
    }
    assertEquals(2, tally.made(Kind.SYNC));
    tally.assertNothingLeft("after a frame passed over for a newer one");
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aRendererWhoseSkinBufferGrewLeavesNothing() throws Exception {
    var tally = listen();
    var source = new Source();
    // A little skin, and one that fills a whole step of the buffer the two share.
    source.world =
        List.of(
            tile("skin", TilePlan.SKIN, 0, 4, 0),
            tile("large", TilePlan.SKIN, 1, SkinArena.GROWTH_VERTICES / 4, 0));
    var thread = new RenderThread(source, params(64, List.of()), new Failures());
    rest(thread);
    assertTrue(tally.freed(Kind.BUFFER) > 0, "the buffer grew");
    end(thread);
    tally.assertNothingLeft("after a renderer whose skin buffer grew");
  }

  @Test
  @EnabledOnOs(OS.MAC)
  void aProgramThatCannotBeMadeLeavesNothing() {
    var tally = listen();
    var vertex = "#version 410 core\nvoid main() { gl_Position = vec4(0); }";
    // It compiles, and calls what no stage defines, so it does not link.
    var fragment =
        "#version 410 core\nout vec4 color; void missing(); void main() { missing(); color = vec4(1); }";
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var compile =
          assertThrows(IllegalStateException.class, () -> GlScene.link("no shader", fragment));
      assertTrue(compile.getMessage().contains("compilation failed"), compile.getMessage());
      var link = assertThrows(IllegalStateException.class, () -> GlScene.link(vertex, fragment));
      assertTrue(link.getMessage().contains("link failed"), link.getMessage());
    }
    tally.assertNothingLeft("after programs that could not be made");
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

    boolean rolledBack = false;
    for (int failing = 0; failing < count; failing++) {
      var tally = listen();
      tally.failing = failing;
      var failures = new Failures();
      var thread = new RenderThread(new Source(), params(64, List.of()), failures);
      var when = "after allocation " + failing + " of " + count + " failed";
      assertNotNull(failures.cause.get(30, TimeUnit.SECONDS), when);
      end(thread);
      tally.assertNothingHeld(when);
      rolledBack |= tally.rolledBackAny();
    }
    // Some start fails with an object that no owner holds yet, and the other tests rely on the
    // rollback telling of it.
    assertTrue(rolledBack, "a rollback told what it freed");
  }

  // Each makes or frees something outside the Java heap, so only NativeResources may name one.
  private static final Pattern ALLOCATORS =
      Pattern.compile(
          "\\b(?:glGen[A-Z]\\w*|glCreate[A-Z]\\w*|glDelete[A-Z]\\w*|glFenceSync"
              + "|memAlloc\\w*|memCalloc\\w*|memRealloc\\w*|memAlignedAlloc\\w*|memAlignedFree|memFree"
              + "|nmem\\w*(?:[Aa]lloc|Free)\\w*|mem(?:ASCII|UTF8|UTF16)(?:Safe)?)\\b");
  // GlContext makes the context and the pixel format, and tells NativeResources of them itself.
  private static final Pattern CONTEXT_CALLS =
      Pattern.compile(
          "\\bCGL(?:ChoosePixelFormat|(?:Create|Destroy|Retain|Release)(?:Context|PBuffer|PixelFormat))\\b");
  // Looked for in the renderer's package only: other parts of the app hold memory of their own.
  private static final Pattern ARENAS = Pattern.compile("\\bArena\\.(?:of\\w+|global)\\b");

  /// What the tally is told is only what goes through [NativeResources], so nothing else in the app
  /// may make or free these.
  @Test
  void onlyNativeResourcesAllocatesAndFrees() throws IOException {
    for (var call :
        List.of("memCallocInt", "nmemAlloc", "nmemAllocChecked", "nmemCalloc", "memUTF8"))
      assertTrue(ALLOCATORS.matcher(call + "(").find(), call);
    var sources = Path.of(System.getProperty("studio.root"), "app/src/main/java");
    var found = new ArrayList<String>();
    try (var files = Files.walk(sources)) {
      for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
        var name = file.getFileName().toString();
        if (name.equals("NativeResources.java")) continue;
        var text = Files.readString(file);
        var patterns = new ArrayList<>(List.of(ALLOCATORS));
        if (!name.equals("GlContext.java")) patterns.add(CONTEXT_CALLS);
        if (sources.relativize(file).toString().contains("view3d")) patterns.add(ARENAS);
        for (var pattern : patterns) {
          var matcher = pattern.matcher(text);
          while (matcher.find()) found.add(sources.relativize(file) + ": " + matcher.group());
        }
      }
    }
    assertEquals(List.of(), found);
  }
}
