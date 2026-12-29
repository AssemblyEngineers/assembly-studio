package org.assemblyengine.studio.view3d;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.view3d.RenderThread.Frame;
import org.jspecify.annotations.Nullable;

/// Owns one pending readback between the render thread and the event thread. An empty slot and a
/// closed slot must differ so a producer already inside the sink cannot refill it after close. The
/// pane presents and closes on the event thread, so they cannot interleave.
final class FrameMailbox {
  private static final Frame CLOSED = new Frame();

  private final AtomicReference<@Nullable Frame> pending = new AtomicReference<>();
  private final AtomicBoolean notificationQueued = new AtomicBoolean();
  private final Runnable notifyReceiver;
  private final Consumer<Throwable> graphicsFailed;
  // Swing owns this reference. The sink captures its own copy for callbacks already in flight.
  private @Nullable Consumer<Frame> recycler;

  FrameMailbox(Runnable framesAvailable, Consumer<Throwable> graphicsFailed) {
    this.graphicsFailed = graphicsFailed;
    notifyReceiver =
        () -> {
          // A publication during presentation must be able to request another event.
          notificationQueued.set(false);
          if (pending.get() != CLOSED) framesAvailable.run();
        };
  }

  /// Attaches the sole producer on the event thread before it starts.
  RenderThread.Sink attach(Consumer<Frame> recycle) {
    if (recycler != null || pending.get() == CLOSED) {
      throw new IllegalStateException("A frame mailbox can only be attached once");
    }
    recycler = Objects.requireNonNull(recycle);
    return new RenderThread.Sink() {
      @Override
      public void frame(Frame frame) {
        publish(frame, recycle);
      }

      @Override
      public void failed(Throwable cause) {
        SwingUtilities.invokeLater(() -> graphicsFailed.accept(cause));
      }
    };
  }

  private void publish(Frame frame, Consumer<Frame> recycle) {
    Frame previous;
    do {
      previous = pending.get();
      if (previous == CLOSED) {
        recycle.accept(frame);
        return;
      }
    } while (!pending.compareAndSet(previous, frame));
    if (previous != null) recycle.accept(previous);
    if (notificationQueued.compareAndSet(false, true)) SwingUtilities.invokeLater(notifyReceiver);
  }

  /// Transfers the newest pending frame to the event thread when it is ready to present it.
  @Nullable Frame take() {
    Frame frame;
    do {
      frame = pending.get();
      if (frame == null || frame == CLOSED) return null;
    } while (!pending.compareAndSet(frame, null));
    return frame;
  }

  /// Returns a frame the receiver no longer needs. Called on the event thread.
  void recycle(@Nullable Frame frame) {
    // A frame comes from the attached producer, and close returns the last ones before it lets go.
    if (frame != null) Objects.requireNonNull(recycler).accept(frame);
  }

  /// Seals the slot before returning the pending frame and any frame relinquished by the receiver.
  void close(@Nullable Frame shown) {
    var frame = pending.getAndSet(CLOSED);
    if (frame == CLOSED) return;
    recycle(frame);
    recycle(shown);
    recycler = null;
  }
}
