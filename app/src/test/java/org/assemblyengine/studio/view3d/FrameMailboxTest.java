package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.view3d.RenderThread.Frame;
import org.junit.jupiter.api.Test;

class FrameMailboxTest {
  @Test
  void publicationsCoalesceAndOnlyTheNewestFrameCanBeTaken() throws Exception {
    var notifications = new AtomicInteger();
    var mailbox = mailbox(notifications);
    var recycled = new ArrayList<Frame>();
    var first = new Frame();
    var newest = new Frame();
    var sink = attach(mailbox, recycled::add);

    SwingUtilities.invokeAndWait(() -> {
      sink.frame(first);
      sink.frame(newest);
      assertEquals(List.of(first), recycled);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, notifications.get());
      assertSame(newest, mailbox.take());
      assertNull(mailbox.take());
      mailbox.close(null);
      assertEquals(List.of(first), recycled);
    });
  }

  @Test
  void closeDrainsTheSlotAndRejectsEveryLaterPublication() throws Exception {
    var notifications = new AtomicInteger();
    var mailbox = mailbox(notifications);
    var recycled = new ArrayList<Frame>();
    var pending = new Frame();
    var late = new Frame();
    var sink = attach(mailbox, recycled::add);

    SwingUtilities.invokeAndWait(() -> {
      sink.frame(pending);
      mailbox.close(null);
    });
    sink.frame(late);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(mailbox.take());
      mailbox.close(null);
      assertEquals(List.of(pending, late), recycled);
      assertEquals(0, notifications.get());
    });
  }

  @Test
  void closeCanDrainAPublicationBeforeItsProducerQueuesTheNotification() throws Exception {
    var notifications = new AtomicInteger();
    var mailbox = mailbox(notifications);
    var first = new Frame();
    var newest = new Frame();
    var drained = new ArrayList<Frame>();
    var recycling = new CountDownLatch(1);
    var recycled = new CountDownLatch(1);
    var sink =
        attach(
            mailbox,
            frame -> {
              if (frame == newest) {
                drained.add(frame);
              } else {
                assertSame(first, frame);
                recycling.countDown();
                await(recycled);
              }
            });
    var publish = new FutureTask<Void>(() -> sink.frame(newest), null);

    sink.frame(first);
    SwingUtilities.invokeAndWait(() -> assertEquals(1, notifications.get()));
    new Thread(publish, "publish-frame").start();
    try {
      await(recycling);
      SwingUtilities.invokeAndWait(() -> {
        mailbox.close(null);
        assertEquals(List.of(newest), drained);
      });
    } finally {
      recycled.countDown();
    }
    publish.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> assertEquals(1, notifications.get()));
  }

  private static FrameMailbox mailbox(AtomicInteger notifications) {
    return new FrameMailbox(notifications::incrementAndGet, cause -> fail(cause));
  }

  private static RenderThread.Sink attach(FrameMailbox mailbox, Consumer<Frame> recycle)
      throws Exception {
    var attach = new FutureTask<>(() -> mailbox.attach(recycle));
    SwingUtilities.invokeAndWait(attach);
    return attach.get();
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(5, TimeUnit.SECONDS), "the other thread did not reach the handoff");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }
}
