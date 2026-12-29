package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.view3d.RenderThread.Frame;
import org.jspecify.annotations.Nullable;

/// The 3D view's render thread, the mailbox its frames come through and the frame on screen.
///
/// It keeps two rules. There is at most one render thread, ever: [#start] does nothing once a
/// thread has started or graphics failed, and the mailbox refuses a second producer. And a stopped
/// renderer's last frame never stays on screen or answers a pick: [#fail] and [#close] take it off.
///
/// Threads: the event thread starts, updates, presents and closes. [#sceneChanged] is also called
/// from whichever thread publishes a scene change, so the thread reference is volatile and the
/// revision atomic, and that method touches no Swing state. The owner keeps its own closed flag:
/// [#seal] and [#close] are separate so it can seal the mailbox first and stop the thread last.
final class SceneRendering {
  private final SceneSource source;
  private final FrameMailbox frameMailbox;
  private final DisplayedFrame displayed = new DisplayedFrame();
  private volatile @Nullable RenderThread thread;
  private volatile @Nullable String failure;

  /// @param framesAvailable runs on the event thread when a drawn frame waits to be presented
  /// @param failed runs on the event thread when the renderer reports that graphics failed
  SceneRendering(SceneSource source, Runnable framesAvailable, Consumer<Throwable> failed) {
    this.source = source;
    frameMailbox = new FrameMailbox(framesAvailable, failed);
  }

  /// Starts the render thread unless one has started or graphics failed. `params` is asked only
  /// when a thread starts.
  void start(Supplier<RenderThread.Params> params) {
    if (thread != null || failure != null) return;
    var running = RenderThread.start(source, params.get(), frameMailbox::attach);
    thread = running;
    running.sceneChanged(displayed.revision());
  }

  /// Sends the running thread a new set of parameters. `params` is asked only while one runs.
  void update(Supplier<RenderThread.Params> params) {
    var running = thread;
    if (running != null) running.update(params.get());
  }

  /// Declares every frame drawn so far to be of a replaced scene and tells the thread. Safe off the
  /// event thread.
  void sceneChanged() {
    long revision = displayed.retire();
    var running = thread;
    if (running != null) running.sceneChanged(revision);
  }

  /// Asks the running thread to sync and draw again for a change that leaves the frame on screen
  /// true for picking, such as a mark drawn over the scene. Safe off the event thread.
  void marksChanged() {
    var running = thread;
    if (running != null) running.sceneChanged();
  }

  /// The scene revision the next frame must be drawn under.
  long revision() {
    return displayed.revision();
  }

  /// Takes the newest frame waiting to be presented, or null.
  @Nullable Frame take() {
    return frameMailbox.take();
  }

  /// Puts `fresh` on screen and returns the frame it replaced to the renderer.
  void show(Frame fresh) {
    frameMailbox.recycle(displayed.show(fresh));
  }

  /// Returns a frame that will not be presented to the renderer.
  void discard(Frame frame) {
    frameMailbox.recycle(frame);
  }

  /// The frame on screen, or null.
  @Nullable Frame shown() {
    return displayed.current();
  }

  boolean hasMesh() {
    return displayed.hasMesh();
  }

  boolean wasDrawnWith(RenderThread.Params params) {
    return displayed.wasDrawnWith(params);
  }

  boolean answersInput(
      Camera camera,
      float seeThrough,
      List<LanguageServer.Box> element,
      int pixelsWide,
      int pixelsHigh,
      float pixelScale,
      @Nullable CutRegion cut) {
    return displayed.answersInput(
        camera, seeThrough, element, pixelsWide, pixelsHigh, pixelScale, cut);
  }

  /// Records that graphics failed. The mailbox is sealed with the frame on screen taken off before
  /// anything else, so a pick in between finds no frame. Returns the failure's text.
  String fail(Throwable cause) {
    frameMailbox.close(displayed.clear());
    thread = null;
    failure = cause.toString();
    return failure;
  }

  boolean failed() {
    return failure != null;
  }

  /// Why graphics failed, or null.
  @Nullable String failure() {
    return failure;
  }

  /// Seals the mailbox, so a late frame goes back to the renderer and nothing new is presented.
  void seal() {
    frameMailbox.close(null);
  }

  /// Stops the render thread and takes the frame on screen off it.
  void close() {
    var running = thread;
    thread = null;
    if (running != null) running.close();
    displayed.clear();
  }

  boolean isRendering() {
    var running = thread;
    return running != null && running.isAlive();
  }

  long framesDrawn() {
    var running = thread;
    return running == null ? 0 : running.frames();
  }

  long renderTurns() {
    var running = thread;
    return running == null ? 0 : running.turns();
  }

  boolean awaitRest(long millis) throws InterruptedException {
    var running = thread;
    return running != null && running.awaitRest(millis);
  }

  /// Puts a frame on screen without returning the one it replaces, for tests.
  void showForTest(Frame frame) {
    displayed.show(frame);
  }

  RenderThread.Sink attachForTest(Consumer<Frame> recycle) {
    return frameMailbox.attach(recycle);
  }
}
