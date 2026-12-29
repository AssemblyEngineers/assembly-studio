package org.assemblyengine.studio.view3d;

import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// The one thread that touches OpenGL for a 3D view.
///
/// It creates the context, uploads the scene, draws, reads each frame back and ends the context, so
/// no GL call is ever made from the event thread or from two threads. A frame's readback is asked
/// for when it is drawn and delivered when the GPU has finished it, so the thread never waits for
/// the GPU, and while a frame is on its way it looks again every millisecond. The event thread only
/// hands it values: the camera and size as one [Params] it replaces whole, and a wake-up when the
/// scene source reports a change.
///
/// While nothing changes the thread waits on a lock and draws nothing. A new [Params], a scene
/// change or [#close] wakes it. Each pane owns one render thread and, through it, one context, so a
/// second workspace window gets its own.
final class RenderThread implements AutoCloseable {
  /// Everything a frame depends on besides the scene. Pixel sizes, not component sizes.
  ///
  /// @param camera where the frame is seen from
  /// @param cut the cells left out of the frame, or null for none
  /// @param width the frame width in pixels
  /// @param height the frame height in pixels
  /// @param scale physical framebuffer pixels per logical screen pixel
  /// @param red the clear color's red, from 0 to 1
  /// @param green the clear color's green, from 0 to 1
  /// @param blue the clear color's blue, from 0 to 1
  /// @param seeThrough the radius in blocks, around the camera's target, within which the world is
  ///   drawn translucent, or zero for none
  /// @param marks the color of each mark and swatch from 1, as `0xRRGGBB`: the design's five, the
  ///   highlight, then the layers' swatches. See [MarkStyle].
  /// @param placement the opening authority this draw belongs to
  /// @param sceneRevision the scene change this draw includes, or [#INCOMPLETE_SCENE] during upload
  /// @param walking whether the pose walks, which picks the near plane the draw and the frustum use
  /// @param look how a comparison the scene has is shown
  /// @param element the cells of the element seen through to, or empty for none. It is compared
  ///   with the frame's, so give the same list while the cells stay the same
  record Params(
      Camera camera,
      @Nullable CutRegion cut,
      int width,
      int height,
      float scale,
      float red,
      float green,
      float blue,
      float seeThrough,
      List<Integer> marks,
      long placement,
      long sceneRevision,
      boolean walking,
      ComparisonLook look,
      List<LanguageServer.Box> element) {
    Params(
        Camera camera,
        @Nullable CutRegion cut,
        int width,
        int height,
        float scale,
        float red,
        float green,
        float blue,
        float seeThrough,
        List<Integer> marks,
        long placement,
        long sceneRevision) {
      this(
          camera,
          cut,
          width,
          height,
          scale,
          red,
          green,
          blue,
          seeThrough,
          marks,
          placement,
          sceneRevision,
          false,
          ComparisonLook.AFTER,
          List.of());
    }

    Params(
        Camera camera,
        @Nullable CutRegion cut,
        int width,
        int height,
        float scale,
        float red,
        float green,
        float blue,
        float seeThrough,
        List<Integer> marks) {
      this(camera, cut, width, height, scale, red, green, blue, seeThrough, marks, 0, 0);
    }

    Params {
      Objects.requireNonNull(camera);
      width = Math.max(MIN_SIZE, width);
      height = Math.max(MIN_SIZE, height);
      marks = List.copyOf(marks);
    }

    Params withSceneRevision(long revision) {
      return new Params(
          camera,
          cut,
          width,
          height,
          scale,
          red,
          green,
          blue,
          seeThrough,
          marks,
          placement,
          revision,
          walking,
          look,
          element);
    }

    /// Whether any terrain of the frame is drawn translucent.
    boolean seesThrough() {
      return seeThrough > 0 || !element.isEmpty();
    }

    boolean matchesViewport(
        int pixelsWide, int pixelsHigh, float pixelScale, @Nullable CutRegion cutRegion) {
      return width == Math.max(MIN_SIZE, pixelsWide)
          && height == Math.max(MIN_SIZE, pixelsHigh)
          && scale == pixelScale
          && Objects.equals(cut, cutRegion);
    }
  }

  /// Where finished frames and a failed start go. Both run on the render thread.
  interface Sink {
    /// A drawn frame. The sink owns it until it passes it to [RenderThread#release].
    void frame(Frame frame);

    /// The context or a frame could not be made, and the thread is ending.
    void failed(Throwable cause);
  }

  /// Binds a sink on the starting thread before the worker can deliver frames or report failure.
  /// The recycler returns frames to this worker's bounded pool and stays valid after stop.
  @FunctionalInterface
  interface SinkFactory {
    Sink attach(Consumer<Frame> recycle);
  }

  /// Where the time of each frame goes. Runs on the render thread, so it must be quick. A seam for
  /// the measurement harness, which has no other way to tell a slow upload from a slow draw.
  interface Timing {
    /// @param syncNanos the time spent bringing the GPU's tiles in line with the source
    /// @param totalNanos the whole frame: that, the draw and the readback
    void frame(long syncNanos, long totalNanos);

    /// What the frame just reported by [#frame] spent where. Called before it, on the same thread.
    default void parts(Parts parts) {}

    /// Runs before the frame's work starts so a benchmark can measure thread CPU time.
    default void starting() {}

    /// A frame reached the sink, which can be a turn or two after the one that drew it, as the GPU
    /// finishes it.
    ///
    /// @param latencyNanos from the start of the turn that drew the frame to its delivery
    default void delivered(long latencyNanos) {}
  }

  /// Where a frame's time went, in nanoseconds, and what it drew and sent.
  ///
  /// @param atlas sending the atlas
  /// @param upload sending tiles, which were `uploads` of `uploadBytes`
  /// @param free deleting tiles, `frees` of them
  /// @param sort sorting water, `sorts` tiles of it
  /// @param draw the calls that draw, which only queue the work for the GPU
  /// @param read asking for the frame's pixels, and copying out a finished earlier frame
  /// @param gpuOpaque the GPU's time on the opaque draws, of a frame or two before
  /// @param gpuTranslucent the same for the translucent draws
  /// @param skinBufferBytes the bytes on the graphics card of the buffers the skins share
  record Parts(
      long atlas,
      long upload,
      long free,
      long sort,
      long draw,
      long read,
      long gpuOpaque,
      long gpuTranslucent,
      int uploads,
      long uploadBytes,
      int frees,
      int sorts,
      int tilesDrawn,
      long opaqueQuads,
      long translucentQuads,
      long skinBufferBytes) {}

  /// One frame's pixels, recycled through the thread so a moving camera allocates nothing.
  static final class Frame {
    private @Nullable BufferedImage image;
    private boolean empty;
    private @Nullable Params params;

    /// The rendered pixels, valid until the frame is returned.
    @Nullable BufferedImage image() {
      return image;
    }

    /// Whether the scene had nothing to draw, so the pixels are only the background.
    boolean isEmpty() {
      return empty;
    }

    Params params() {
      // Only a frame that the render thread has filled is asked what drew it.
      return Objects.requireNonNull(params);
    }
  }

  private static final long INCOMPLETE_SCENE = -1;

  private static final int MIN_SIZE = 16;

  private final SceneSource source;
  private volatile @Nullable Sink sink;
  private final CompletableFuture<Void> stopped = new CompletableFuture<>();
  private final @Nullable FrameLog frameLog;
  private final Thread thread;
  private final ArrayBlockingQueue<Frame> free = new ArrayBlockingQueue<>(3);
  private final Object lock = new Object();
  private volatile Params params;
  private volatile @Nullable Timing timing;
  private long drawNanos;
  private long readNanos;
  // How long an idle thread waits before it asks again whether the GPU has finished a frame.
  private static final long POLL_MILLIS = 1;

  private boolean running = true;
  private boolean dirty = true;
  private boolean sceneChanged = true;
  // Whether the thread waits with nothing to draw and no frame on its way. Guarded by the lock.
  private boolean resting;
  // Whether the thread has ended, for whatever reason. Guarded by the lock.
  private boolean ended;
  private volatile long frames;
  private volatile long turns;

  /// Starts the thread. It draws a first frame as soon as the context is up.
  RenderThread(SceneSource source, Params initial, Sink sink) {
    this(source, initial, recycle -> sink);
  }

  static RenderThread start(SceneSource source, Params initial, SinkFactory sinkFactory) {
    return new RenderThread(source, initial, sinkFactory);
  }

  private RenderThread(SceneSource source, Params initial, SinkFactory sinkFactory) {
    this.source = Objects.requireNonNull(source);
    this.params = Objects.requireNonNull(initial);
    this.sink = Objects.requireNonNull(sinkFactory.attach(free::offer));
    thread = new Thread(this::run, "studio-3d-render");
    // The JVM may exit with a view open; a daemon thread cannot hold it up.
    thread.setDaemon(true);
    frameLog = FrameLog.fromProperty();
    timing = frameLog;
    thread.start();
  }

  /// Reports the time of each frame from now on to `next`, or to none for null.
  void timing(@Nullable Timing next) {
    timing = next;
  }

  /// Replaces the camera, size or cut and asks for a frame if anything differs.
  void update(Params next) {
    Objects.requireNonNull(next);
    synchronized (lock) {
      // A source publication can reach the worker while Swing is assembling the next projection.
      if (next.sceneRevision() < params.sceneRevision())
        next = next.withSceneRevision(params.sceneRevision());
      if (next.equals(params)) return;
      if (next.sceneRevision() != params.sceneRevision()) sceneChanged = true;
      params = next;
      dirty = true;
      lock.notifyAll();
    }
  }

  /// Requests a sync for a source publication independently of the event thread's camera updates.
  void sceneChanged(long revision) {
    synchronized (lock) {
      if (revision <= params.sceneRevision()) return;
      params = params.withSceneRevision(revision);
      sceneChanged();
    }
  }

  /// Tells the thread the source's meshes or atlas changed. Safe from any thread.
  void sceneChanged() {
    synchronized (lock) {
      dirty = true;
      sceneChanged = true;
      lock.notifyAll();
    }
  }

  /// Gives a frame back once it has been painted or replaced.
  void release(Frame frame) {
    if (frame != null) free.offer(frame);
  }

  /// How many frames have reached the sink. A frame the GPU finished after a newer one is given up,
  /// so this can be fewer than [#turns].
  long frames() {
    return frames;
  }

  /// How many times the thread has synced the scene and drawn, whether or not the frame of each
  /// turn reached the sink.
  long turns() {
    return turns;
  }

  /// Waits until the thread is at rest, and says whether it got there within `millis`. At rest it
  /// has drawn every change it was told of, and every frame it issued has been delivered to the
  /// sink or given up for a newer one that was, so none is still on its way and the last frame the
  /// sink got shows the last change. It then waits for the next change. A thread that keeps drawing
  /// with nothing changed never gets there. A thread that has ended returns at once, false, so a
  /// test sees why from the sink rather than a timeout. For tests, which need to know when the work
  /// a change asked for is done without guessing how long it takes.
  boolean awaitRest(long millis) throws InterruptedException {
    long deadline = System.nanoTime() + millis * 1_000_000L;
    synchronized (lock) {
      while (!(resting && !dirty) && running && !ended) {
        long left = deadline - System.nanoTime();
        if (left <= 0) return false;
        lock.wait(Math.max(1, left / 1_000_000L));
      }
      return resting && !dirty && !ended;
    }
  }

  /// Whether the thread is still running.
  boolean isAlive() {
    return thread.isAlive();
  }

  private void run() {
    GlContext context = null;
    GlScene scene = null;
    FrameBuffer frameBuffer = null;
    var start = NativeResources.record();
    try {
      context = GlContext.create();
      scene = new GlScene();
      frameBuffer = new FrameBuffer();
      var initial = params;
      frameBuffer.resize(initial.width(), initial.height());
      frameBuffer.bind();
      scene.warmUp();
      start.keep();
      renderFrames(scene, frameBuffer);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Throwable e) {
      // A start that failed (no accelerated GL, natives that would not load) and a frame that
      // failed both end the view the same way: it shows why, and the thread goes.
      var listener = sink;
      if (listener != null) listener.failed(e);
    } finally {
      try {
        releaseGraphics(frameBuffer, scene, start, context);
      } catch (Throwable cleanup) {
        stopped.completeExceptionally(cleanup);
        throw cleanup;
      } finally {
        if (frameLog != null) frameLog.close();
        stopped.complete(null);
        synchronized (lock) {
          ended = true;
          lock.notifyAll();
        }
      }
    }
  }

  private enum Work {
    STOP,
    READBACK,
    DRAW,
    SYNC_AND_DRAW
  }

  private record Turn(Work work, @Nullable Params draw) {
    private static final Turn STOP = new Turn(Work.STOP, null);
    private static final Turn READBACK = new Turn(Work.READBACK, null);
  }

  private void renderFrames(GlScene scene, FrameBuffer frameBuffer) throws InterruptedException {
    while (true) {
      var turn = awaitTurn(frameBuffer);
      switch (turn.work()) {
        case STOP -> {
          return;
        }
        case READBACK -> deliver(frameBuffer);
        case DRAW, SYNC_AND_DRAW -> render(scene, frameBuffer, turn);
      }
    }
  }

  private Turn awaitTurn(FrameBuffer frameBuffer) throws InterruptedException {
    synchronized (lock) {
      while (running && !dirty) {
        if (frameBuffer.pending()) {
          lock.wait(POLL_MILLIS);
          break;
        }
        resting = true;
        lock.notifyAll();
        lock.wait();
      }
      resting = false;
      if (!running) return Turn.STOP;
      if (!dirty) return Turn.READBACK;
      // Consume both flags under the lock so a wake during rendering survives for the next turn.
      // Capture the placement with the sync flag so a new placement cannot stamp an old draw.
      var turn = new Turn(sceneChanged ? Work.SYNC_AND_DRAW : Work.DRAW, params);
      dirty = false;
      sceneChanged = false;
      return turn;
    }
  }

  private void render(GlScene scene, FrameBuffer frameBuffer, Turn turn) {
    var watcher = timing;
    if (watcher != null) watcher.starting();
    long started = System.nanoTime();
    scene.stats.reset();
    boolean more = turn.work() == Work.SYNC_AND_DRAW && sync(scene);
    long synced = System.nanoTime();
    // Only a turn that draws comes here, and it has what to draw.
    var next = Objects.requireNonNull(turn.draw());
    var drawn = more ? next.withSceneRevision(INCOMPLETE_SCENE) : next;
    draw(scene, frameBuffer, drawn, started);
    turns++;
    // Draw between upload batches so a camera change never waits for every tile.
    // Water left waiting for its first sort is not in this frame. Nothing else would ask for the
    // frame that draws it, so the tile stayed bare until the camera next moved.
    if (more || scene.waterWaiting()) sceneChanged();
    if (watcher != null && timing == watcher) reportTiming(watcher, scene, started, synced);
  }

  /// Sends what the source draws now, and says whether more of it has to follow.
  private boolean sync(GlScene scene) {
    var comparison = source.comparison();
    return scene.sync(
        source.atlas(),
        source.meshes(),
        comparison == SceneComparison.NONE ? source.designMeshes() : List.of(),
        source.planMeshes(),
        source.highlightMeshes(),
        source.findingMeshes(),
        source.annotationMeshes(),
        source.annotationsThroughTerrain(),
        comparison);
  }

  private void reportTiming(Timing watcher, GlScene scene, long started, long synced) {
    var st = scene.stats;
    watcher.parts(
        new Parts(
            st.atlasNanos,
            st.uploadNanos,
            st.freeNanos,
            st.sortNanos,
            drawNanos,
            readNanos,
            st.gpuOpaqueNanos,
            st.gpuTranslucentNanos,
            st.uploads,
            st.uploadBytes,
            st.frees,
            st.sorts,
            st.tilesDrawn,
            st.opaqueQuads,
            st.translucentQuads,
            st.skinBufferBytes));
    watcher.frame(synced - started, System.nanoTime() - started);
  }

  private static void releaseGraphics(
      @Nullable FrameBuffer frameBuffer,
      @Nullable GlScene scene,
      NativeResources.Start start,
      @Nullable GlContext context) {
    // Even when deletion fails, release the remaining objects before closing their context.
    try {
      if (frameBuffer != null) frameBuffer.release();
    } finally {
      try {
        if (scene != null) scene.release();
      } finally {
        try {
          // A start that failed halfway has no owner for some of what it had made.
          start.rollback();
        } finally {
          if (context != null) context.close();
        }
      }
    }
  }

  private void draw(GlScene scene, FrameBuffer frameBuffer, Params p, long started) {
    frameBuffer.resize(p.width(), p.height());
    frameBuffer.bind();
    glClearColor(p.red(), p.green(), p.blue(), 1f);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    var camera = p.camera();
    var see =
        p.seesThrough()
            ? GlScene.SeeThrough.of(camera, p.seeThrough(), p.element())
            : GlScene.SeeThrough.OFF;
    scene.compareAs(p.look(), p.width(), p.height());
    long drawBegun = System.nanoTime();
    scene.draw(
        camera.viewProjection((double) p.width() / p.height(), p.walking()),
        camera.eye(),
        p.cut(),
        markRgb(p),
        see,
        2f * p.scale() / p.width(),
        2f * p.scale() / p.height(),
        stage(p));
    drawNanos = System.nanoTime() - drawBegun;

    long readBegun = System.nanoTime();
    // Known only after the draw: a frame missing some water is not the whole scene.
    var issued = scene.waterWaiting() ? p.withSceneRevision(INCOMPLETE_SCENE) : p;
    frameBuffer.issue(scene.isEmpty(), started, issued);
    readNanos = System.nanoTime() - readBegun;
    deliver(frameBuffer);
  }

  /// Hands the sink the newest frame the GPU has finished, if there is one, and counts the time of
  /// the copy as readback.
  private void deliver(FrameBuffer frameBuffer) {
    var done = frameBuffer.newest();
    if (done == null) return;
    Frame frame = free.poll();
    if (frame == null) frame = new Frame();
    if (frame.image == null
        || frame.image.getWidth() != done.width()
        || frame.image.getHeight() != done.height()) {
      frame.image = done.newImage();
    }
    long copyBegun = System.nanoTime();
    frameBuffer.copy(done, frame.image);
    readNanos += System.nanoTime() - copyBegun;
    frame.empty = done.empty();
    frame.params = done.params();
    frames++;
    var watcher = timing;
    if (watcher != null) watcher.delivered(System.nanoTime() - done.started());
    var listener = sink;
    if (listener != null) listener.frame(frame);
    else release(frame);
  }

  /// Fog toward the canvas, and the ground grid unless the camera walks inside the world, where a
  /// floor under everything would only show through the gaps.
  private static GlScene.Stage stage(Params p) {
    var camera = p.camera();
    return new GlScene.Stage(
        new float[] {p.red(), p.green(), p.blue()},
        new double[] {camera.x(), camera.y(), camera.z()},
        camera.distance(),
        p.walking() ? 0 : GroundGrid.weight(p.scale()));
  }

  /// The mark colors as the shader reads them: three floats for each mark from 0, which has none.
  private static float[] markRgb(Params p) {
    var rgb = new float[3 * GlScene.MARKS];
    for (int i = 0; i < p.marks().size() && i + 1 < GlScene.MARKS; i++) {
      int color = p.marks().get(i);
      rgb[3 * (i + 1)] = ((color >> 16) & 0xff) / 255f;
      rgb[3 * (i + 1) + 1] = ((color >> 8) & 0xff) / 255f;
      rgb[3 * (i + 1) + 2] = (color & 0xff) / 255f;
    }
    return rgb;
  }

  /// Detaches the UI immediately. Only the render thread may release its GPU resources.
  CompletableFuture<Void> requestStop() {
    sink = null;
    synchronized (lock) {
      running = false;
      lock.notifyAll();
    }
    return stopped;
  }

  @Override
  public void close() {
    requestStop();
  }
}
