package org.assemblyengine.studio.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BackgroundReadTest {
  @Test
  void deadlineSettlesEvenThoughNativeReadIgnoresCancellation() throws Exception {
    var entered = new CountDownLatch(1);
    var exited = new CountDownLatch(1);
    var allowRead = new CompletableFuture<Void>();
    var expire = new AtomicReference<Runnable>();
    var attempt =
        new BackgroundRead<>(
            task -> Thread.ofVirtual().start(task),
            deadline -> {
              expire.set(deadline);
              return () -> {};
            },
            () -> {
              entered.countDown();
              allowRead.join();
              exited.countDown();
              return "late";
            });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      expire.get().run();
      var failure =
          assertThrows(ExecutionException.class, () -> attempt.result().get(5, TimeUnit.SECONDS));
      assertInstanceOf(TimeoutException.class, failure.getCause());
      assertEquals(1, exited.getCount());
    } finally {
      allowRead.complete(null);
    }
  }

  @Test
  void rejectedDispatchHasATerminalOutcome() {
    var attempt =
        new BackgroundRead<>(
            task -> {
              throw new RejectedExecutionException();
            },
            java.time.Duration.ofSeconds(10),
            () -> "unreachable");
    var failure =
        assertThrows(ExecutionException.class, () -> attempt.result().get(5, TimeUnit.SECONDS));
    assertInstanceOf(RejectedExecutionException.class, failure.getCause());
  }
}
