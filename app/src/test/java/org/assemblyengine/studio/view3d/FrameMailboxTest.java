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
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.view3d.RenderThread.Frame;
import org.junit.jupiter.api.Test;

class FrameMailboxTest {
  @Test
  void publicationsCoalesceAndOnlyTheNewestFrameCanBeTaken() throws Exception {
    var notifications = new AtomicInteger();
    var mailbox = new FrameMailbox(notifications::incrementAndGet);
    var recycled = new ArrayList<Frame>();
    var first = new Frame();
    var newest = new Frame();

    SwingUtilities.invokeAndWait(() -> {
      mailbox.publish(first, recycled::add);
      mailbox.publish(newest, recycled::add);
      assertEquals(List.of(first), recycled);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, notifications.get());
      assertSame(newest, mailbox.take());
      assertNull(mailbox.take());
      assertNull(mailbox.close());
    });
  }

  @Test
  void closeDrainsTheSlotAndRejectsEveryLaterPublication() throws Exception {
    var notifications = new AtomicInteger();
    var mailbox = new FrameMailbox(notifications::incrementAndGet);
    var recycled = new ArrayList<Frame>();
    var pending = new Frame();
    var late = new Frame();

    SwingUtilities.invokeAndWait(() -> {
      mailbox.publish(pending, recycled::add);
      assertSame(pending, mailbox.close());
    });
    mailbox.publish(late, recycled::add);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(mailbox.take());
      assertNull(mailbox.close());
      assertEquals(List.of(late), recycled);
      assertEquals(0, notifications.get());
    });
  }

  @Test
  void closeCanDrainAPublicationBeforeItsProducerQueuesTheNotification() throws Exception {
    var notifications = new AtomicInteger();
    var mailbox = new FrameMailbox(notifications::incrementAndGet);
    var first = new Frame();
    var newest = new Frame();
    var recycling = new CountDownLatch(1);
    var recycled = new CountDownLatch(1);
    var publish =
        new FutureTask<>(() -> {
          mailbox.publish(
              newest,
              frame -> {
                assertSame(first, frame);
                recycling.countDown();
                await(recycled);
              });
          return null;
        });

    mailbox.publish(first, frame -> fail("the first publication has nothing to replace"));
    SwingUtilities.invokeAndWait(() -> assertEquals(1, notifications.get()));
    new Thread(publish, "publish-frame").start();
    try {
      await(recycling);
      SwingUtilities.invokeAndWait(() -> assertSame(newest, mailbox.close()));
    } finally {
      recycled.countDown();
    }
    publish.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> assertEquals(1, notifications.get()));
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
