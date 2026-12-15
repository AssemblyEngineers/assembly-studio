package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/// The readback is asked for when a frame is drawn and delivered when the GPU is done with it, so
/// these hold what that must not lose: the last frame of a motion, and a frame of the new size and
/// view after a resize or a jump.
class RenderThreadReadbackTest {
  private static final SceneSource NOTHING =
      new SceneSource() {
        @Override
        public TextureAtlas atlas() {
          return null;
        }

        @Override
        public List<TileMesh> meshes() {
          return List.of();
        }

        @Override
        public void onChange(Runnable listener) {}
      };

  private static RenderThread.Params params(int width, int height, float red, float blue) {
    return new RenderThread.Params(
        new Camera(0, 70, 0, 0, Math.toRadians(45), 100),
        RenderThread.NO_CUT,
        width,
        height,
        1f,
        red,
        0f,
        blue,
        0f,
        List.of());
  }

  private static RenderThread start(
      LinkedBlockingQueue<RenderThread.Frame> frames, RenderThread.Params first) {
    var thread =
        new RenderThread(
            NOTHING,
            first,
            new RenderThread.Sink() {
              @Override
              public void frame(RenderThread.Frame frame) {
                frames.add(frame);
              }

              @Override
              public void failed(Throwable cause) {
                throw new AssertionError(cause);
              }
            });
    return thread;
  }

  private static int pixel(RenderThread.Frame frame, int x, int y) {
    return frame.image().getRGB(x, y) & 0xFFFFFF;
  }

  /// Frames up to the one the queue holds last, which the pane would be showing.
  private static RenderThread.Frame lastWithin(
      LinkedBlockingQueue<RenderThread.Frame> frames, int expectedWidth) throws Exception {
    RenderThread.Frame last = null;
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      var next = frames.poll(100, TimeUnit.MILLISECONDS);
      if (next != null) last = next;
      else if (last != null && last.image().getWidth() == expectedWidth) return last;
    }
    throw new AssertionError("no frame of width " + expectedWidth);
  }

  @Test
  void theLastFrameOfAMotionIsDeliveredWithNothingDrawnAfterIt() throws Exception {
    var frames = new LinkedBlockingQueue<RenderThread.Frame>();
    var thread = start(frames, params(64, 48, 1f, 0f));
    try {
      for (int i = 0; i < 20; i++) thread.update(params(64, 48, i / 20f, 1f - i / 20f));
      thread.update(params(64, 48, 0f, 1f));
      var last = lastWithin(frames, 64);
      assertEquals(0x0000FF, pixel(last, 10, 10));
      assertTrue(last.isEmpty());
    } finally {
      thread.close();
    }
  }

  @Test
  void aResizeDeliversAFrameOfTheNewSizeAndNeverAnOldOneAfterIt() throws Exception {
    var frames = new LinkedBlockingQueue<RenderThread.Frame>();
    var thread = start(frames, params(64, 48, 1f, 0f));
    try {
      lastWithin(frames, 64);
      thread.update(params(96, 40, 0f, 1f));
      var resized = lastWithin(frames, 96);
      assertEquals(40, resized.image().getHeight());
      assertEquals(0x0000FF, pixel(resized, 95, 39));
      // Nothing of the old size comes after it.
      assertEquals(null, frames.poll(300, TimeUnit.MILLISECONDS));
    } finally {
      thread.close();
    }
  }

  @Test
  void aResizePreparedBeforeASceneChangeKeepsTheNewerSceneRevision() throws Exception {
    var frames = new LinkedBlockingQueue<RenderThread.Frame>();
    try (var thread = start(frames, params(64, 48, 1f, 0f))) {
      assertEquals(0, lastWithin(frames, 64).params().sceneRevision());
      var resize = params(96, 40, 0f, 1f);
      thread.sceneChanged(2);
      thread.sceneChanged(1);
      thread.update(resize);
      var drawn = lastWithin(frames, 96);
      assertEquals(0x0000FF, pixel(drawn, 95, 39));
      assertEquals(2, drawn.params().sceneRevision());
    }
  }
}
