package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.NativeResources.deleteBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteFramebuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteRenderbuffer;
import static org.assemblyengine.studio.view3d.NativeResources.deleteSync;
import static org.assemblyengine.studio.view3d.NativeResources.deleteTexture;
import static org.assemblyengine.studio.view3d.NativeResources.newBuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newFence;
import static org.assemblyengine.studio.view3d.NativeResources.newFramebuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newRenderbuffer;
import static org.assemblyengine.studio.view3d.NativeResources.newTexture;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_NEAREST;
import static org.lwjgl.opengl.GL11C.GL_PACK_ALIGNMENT;
import static org.lwjgl.opengl.GL11C.GL_RGBA;
import static org.lwjgl.opengl.GL11C.GL_RGBA8;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11C.GL_UNSIGNED_BYTE;
import static org.lwjgl.opengl.GL11C.glFinish;
import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_ATTACHMENT;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_COMPONENT24;
import static org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_COMPLETE;
import static org.lwjgl.opengl.GL30C.GL_MAP_READ_BIT;
import static org.lwjgl.opengl.GL30C.GL_MAX_SAMPLES;
import static org.lwjgl.opengl.GL30C.GL_PIXEL_PACK_BUFFER;
import static org.lwjgl.opengl.GL30C.GL_READ_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_RENDERBUFFER;
import static org.lwjgl.opengl.GL30C.GL_STREAM_READ;
import static org.lwjgl.opengl.GL30C.glBindBuffer;
import static org.lwjgl.opengl.GL30C.glBindFramebuffer;
import static org.lwjgl.opengl.GL30C.glBindRenderbuffer;
import static org.lwjgl.opengl.GL30C.glBindTexture;
import static org.lwjgl.opengl.GL30C.glBlitFramebuffer;
import static org.lwjgl.opengl.GL30C.glBufferData;
import static org.lwjgl.opengl.GL30C.glCheckFramebufferStatus;
import static org.lwjgl.opengl.GL30C.glFlush;
import static org.lwjgl.opengl.GL30C.glFramebufferRenderbuffer;
import static org.lwjgl.opengl.GL30C.glFramebufferTexture2D;
import static org.lwjgl.opengl.GL30C.glGetInteger;
import static org.lwjgl.opengl.GL30C.glMapBufferRange;
import static org.lwjgl.opengl.GL30C.glPixelStorei;
import static org.lwjgl.opengl.GL30C.glReadPixels;
import static org.lwjgl.opengl.GL30C.glRenderbufferStorage;
import static org.lwjgl.opengl.GL30C.glRenderbufferStorageMultisample;
import static org.lwjgl.opengl.GL30C.glTexImage2D;
import static org.lwjgl.opengl.GL30C.glUnmapBuffer;
import static org.lwjgl.opengl.GL30C.glViewport;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL32C;

/// The offscreen surface a frame is drawn into, and the readback that turns it into an image.
///
/// A color texture and a depth renderbuffer sit in one framebuffer object, sized to the pane. Where
/// the driver offers it, the frame is drawn into a second, multisampled framebuffer and resolved
/// into the first before it is read, so block edges are smooth instead of stepped.
///
/// A frame is read back without waiting for the GPU. [#issue] asks for the pixels into a pixel
/// buffer object and puts a fence behind the request, and returns at once. [#newest] says whether
/// the fence of a frame has passed, and only then does [#copy] map the buffer, which then waits for
/// nothing. A frame the GPU has not finished is left until a later call, so the render thread never
/// stands waiting for the GPU's work, and a frame is delivered about as soon as the GPU is done
/// with it: the latency is the GPU's own, and the thread polls for it while it is idle.
///
/// Every method runs on the render thread, with the context current.
final class FrameBuffer {
  /// The frames that may be in flight at once. When all are, the oldest is given up for the new
  /// one, which supersedes it.
  private static final int RING = 3;

  /// The samples a pixel of the multisampled surface takes. Four smooths a block edge to the eye,
  /// and more costs memory and fill for little a viewer can see.
  private static final int SAMPLES = 4;

  /// A frame asked for and not yet delivered.
  static final class Readback {
    private final int slot;
    private final long fence;
    private final int width;
    private final int height;
    private final boolean empty;
    private final long started;
    private final RenderThread.@Nullable Params params;

    private Readback(
        int slot,
        long fence,
        int width,
        int height,
        boolean empty,
        long started,
        RenderThread.@Nullable Params params) {
      this.slot = slot;
      this.fence = fence;
      this.width = width;
      this.height = height;
      this.empty = empty;
      this.started = started;
      this.params = params;
    }

    int width() {
      return width;
    }

    int height() {
      return height;
    }

    /// RGBA bytes read as little-endian integers have red in the low byte. The image ignores the
    /// alpha byte, so each row can be copied unchanged.
    BufferedImage newImage() {
      return new BufferedImage(width, height, BufferedImage.TYPE_INT_BGR);
    }

    /// Whether the scene had nothing to draw.
    boolean empty() {
      return empty;
    }

    /// The time, from [System#nanoTime], at which the frame's turn began.
    long started() {
      return started;
    }

    RenderThread.@Nullable Params params() {
      return params;
    }
  }

  private int framebuffer;
  private int color;
  private int depth;
  // The multisampled surface a frame is drawn into, or 0 where the driver offers too few samples.
  private int multisample;
  private int multisampleColor;
  private int multisampleDepth;
  private int width;
  private int height;
  private final int[] buffers = new int[RING];
  private final boolean[] busy = new boolean[RING];
  private final ArrayDeque<Readback> inFlight = new ArrayDeque<>();

  /// Makes the surface this size, replacing the old one when the size differs.
  void resize(int newWidth, int newHeight) {
    if (framebuffer != 0 && newWidth == width && newHeight == height) return;
    release();
    framebuffer = newFramebuffer();
    color = newTexture();
    glBindTexture(GL_TEXTURE_2D, color);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, newWidth, newHeight, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
    depth = newRenderbuffer();
    glBindRenderbuffer(GL_RENDERBUFFER, depth);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, newWidth, newHeight);
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
    int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE) {
      release();
      throw new IllegalStateException(
          "glCheckFramebufferStatus returned 0x"
              + Integer.toHexString(status)
              + " for a "
              + newWidth
              + " × "
              + newHeight
              + " framebuffer.");
    }
    width = newWidth;
    height = newHeight;
    createMultisample();
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    long bytes = 4L * newWidth * newHeight;
    for (int i = 0; i < RING; i++) {
      buffers[i] = newBuffer();
      glBindBuffer(GL_PIXEL_PACK_BUFFER, buffers[i]);
      glBufferData(GL_PIXEL_PACK_BUFFER, bytes, GL_STREAM_READ);
    }
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
  }

  // A driver that cannot make the multisampled surface still draws, without the smoothing, so the
  // view never fails over its looks.
  private void createMultisample() {
    int samples = Math.min(SAMPLES, glGetInteger(GL_MAX_SAMPLES));
    if (samples < 2) return;
    multisample = newFramebuffer();
    multisampleColor = newRenderbuffer();
    glBindRenderbuffer(GL_RENDERBUFFER, multisampleColor);
    glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, GL_RGBA8, width, height);
    multisampleDepth = newRenderbuffer();
    glBindRenderbuffer(GL_RENDERBUFFER, multisampleDepth);
    glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, GL_DEPTH_COMPONENT24, width, height);
    glBindFramebuffer(GL_FRAMEBUFFER, multisample);
    glFramebufferRenderbuffer(
        GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, multisampleColor);
    glFramebufferRenderbuffer(
        GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, multisampleDepth);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) releaseMultisample();
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
  }

  private void releaseMultisample() {
    if (multisample == 0) return;
    deleteFramebuffer(multisample);
    deleteRenderbuffer(multisampleColor);
    deleteRenderbuffer(multisampleDepth);
    multisample = 0;
    multisampleColor = 0;
    multisampleDepth = 0;
  }

  /// Binds the surface and sets the viewport to cover it.
  void bind() {
    glBindFramebuffer(GL_FRAMEBUFFER, multisample != 0 ? multisample : framebuffer);
    glViewport(0, 0, width, height);
  }

  int width() {
    return width;
  }

  int height() {
    return height;
  }

  /// Asks for the drawn frame's pixels and returns at once.
  ///
  /// @param empty whether the scene had nothing to draw, which the frame carries to its delivery
  /// @param started when the frame's turn began, which the frame carries to its delivery
  void issue(boolean empty, long started) {
    issue(empty, started, null);
  }

  /// Carries the draw parameters through the GPU fence, even if the pane changes in the meantime.
  void issue(boolean empty, long started, RenderThread.@Nullable Params params) {
    int slot = freeSlot();
    if (multisample != 0) {
      // Resolve the samples into the single-sample surface, which is the one read back.
      glBindFramebuffer(GL_READ_FRAMEBUFFER, multisample);
      glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
      glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    }
    glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, buffers[slot]);
    glPixelStorei(GL_PACK_ALIGNMENT, 1);
    // Match the RGBA8 attachment. Requesting BGRA here invokes a macOS driver conversion
    // that can crash when multiple previews resize or close at once.
    glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    // The resolve bound the single-sample surface for drawing. Put the surface that is drawn into
    // back, so a caller that draws again without binding does not draw where the resolve writes.
    if (multisample != 0) glBindFramebuffer(GL_DRAW_FRAMEBUFFER, multisample);
    long fence = newFence();
    // The fence is only reached once the commands before it are on their way to the GPU.
    glFlush();
    busy[slot] = true;
    inFlight.addLast(new Readback(slot, fence, width, height, empty, started, params));
  }

  /// A slot for a new frame: one that holds none, or the oldest frame's, which is given up.
  private int freeSlot() {
    for (int i = 0; i < RING; i++) if (!busy[i]) return i;
    var oldest = inFlight.removeFirst();
    deleteSync(oldest.fence);
    return oldest.slot;
  }

  /// Whether a frame has been asked for and not delivered, so the caller looks again soon.
  boolean pending() {
    return !inFlight.isEmpty();
  }

  /// The newest frame the GPU has finished, or null. The frames before it are given up, as it
  /// supersedes them, and one the GPU has not finished stays for a later call.
  @Nullable Readback newest() {
    Readback done = null;
    for (var frame : inFlight) {
      int status = GL32C.glClientWaitSync(frame.fence, 0, 0);
      if (status != GL32C.GL_ALREADY_SIGNALED && status != GL32C.GL_CONDITION_SATISFIED) break;
      done = frame;
    }
    if (done == null) return null;
    while (inFlight.peekFirst() != done) {
      var older = inFlight.removeFirst();
      deleteSync(older.fence);
      busy[older.slot] = false;
    }
    return done;
  }

  /// Copies the frame [#newest] returned into an image from [Readback#newImage] of the same size,
  /// and frees its slot. GL rows run from the bottom, so they are written bottom to top.
  void copy(Readback frame, BufferedImage image) {
    inFlight.removeFirst();
    glBindBuffer(GL_PIXEL_PACK_BUFFER, buffers[frame.slot]);
    var mapped =
        glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, 4L * frame.width * frame.height, GL_MAP_READ_BIT);
    if (mapped != null) {
      var pixels = mapped.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
      int[] target = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
      for (int row = 0; row < frame.height; row++) {
        pixels.position((frame.height - 1 - row) * frame.width);
        pixels.get(target, row * frame.width, frame.width);
      }
      glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
    }
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    deleteSync(frame.fence);
    busy[frame.slot] = false;
  }

  /// Deletes the GL objects and frees the readback memory.
  void release() {
    // A resize can replace the surface while both sides of a transfer are still in use.
    // Drain those reads before deleting the buffers, outside the normal frame loop.
    if (pending()) glFinish();
    for (var frame : inFlight) deleteSync(frame.fence);
    inFlight.clear();
    if (framebuffer != 0) {
      for (int i = 0; i < RING; i++) {
        deleteBuffer(buffers[i]);
        busy[i] = false;
      }
      deleteFramebuffer(framebuffer);
      deleteTexture(color);
      deleteRenderbuffer(depth);
      releaseMultisample();
      framebuffer = 0;
    }
    width = 0;
    height = 0;
  }
}
