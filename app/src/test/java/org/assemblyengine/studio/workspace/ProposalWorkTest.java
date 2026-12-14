package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ProposalWorkTest {
  @Test
  void anExclusiveStepRetiresAnAlreadyQueuedRefreshAndReleasesBeforePublication()
      throws InterruptedException {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var published = new ArrayList<String>();
    try (var work = new ProposalWork(events::add)) {
      work.refresh(() -> "old review", (value, failure) -> published.add(value));
      var old = next(events);
      work.step(
          () -> "checkpoint saved",
          () -> assertTrue(work.busy()),
          (value, failure) -> {
            assertNull(failure);
            assertFalse(work.busy());
            published.add(value);
          });

      old.run();
      next(events).run();
      assertEquals(List.of("checkpoint saved"), published);
    }
  }

  @Test
  void onlyTheLatestRefreshPublishesAndCloseRetiresAnAlreadyQueuedAnswer()
      throws InterruptedException {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var published = new ArrayList<String>();
    Runnable afterClose;
    try (var work = new ProposalWork(events::add)) {
      work.refresh(() -> "old", (value, failure) -> published.add(value));
      var old = next(events);
      work.refresh(() -> "current", (value, failure) -> published.add(value));
      old.run();
      next(events).run();

      work.refresh(() -> "closed", (value, failure) -> published.add(value));
      afterClose = next(events);
    }
    afterClose.run();
    assertEquals(List.of("current"), published);
  }

  private static Runnable next(BlockingQueue<Runnable> events) throws InterruptedException {
    var event = events.poll(5, TimeUnit.SECONDS);
    assertNotNull(event, "the worker posts a completion");
    return event;
  }
}
