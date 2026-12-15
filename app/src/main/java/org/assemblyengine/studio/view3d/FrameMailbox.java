package org.assemblyengine.studio.view3d;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.view3d.RenderThread.Frame;

/// Owns one pending readback between the render thread and the event thread. An empty slot and a
/// closed slot must differ so a producer already inside the sink cannot refill it after close. The
/// pane presents and closes on the event thread, so they cannot interleave.
final class FrameMailbox {
  private static final Frame CLOSED = new Frame();

  private final AtomicReference<Frame> pending = new AtomicReference<>();
  private final AtomicBoolean notificationQueued = new AtomicBoolean();
  private final Runnable notifyReceiver;

  FrameMailbox(Runnable framesAvailable) {
    notifyReceiver =
        () -> {
          // A publication during presentation must be able to request another event.
          notificationQueued.set(false);
          if (pending.get() != CLOSED) framesAvailable.run();
        };
  }

  /// Transfers ownership to the mailbox, returning a replaced or rejected frame to its publisher.
  void publish(Frame frame, Consumer<Frame> recycle) {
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
  Frame take() {
    Frame frame;
    do {
      frame = pending.get();
      if (frame == null || frame == CLOSED) return null;
    } while (!pending.compareAndSet(frame, null));
    return frame;
  }

  /// Permanently seals the slot and transfers any remaining frame to the caller for recycling.
  Frame close() {
    var frame = pending.getAndSet(CLOSED);
    return frame == CLOSED ? null : frame;
  }
}
