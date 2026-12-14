package org.assemblyengine.studio.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class StallWatchdogTest {
  @Test
  void reportsAtThreeAndTenSecondsThenOncePerMinuteUntilHeartbeatRecovers() {
    var now = new AtomicLong();
    var posted = new ArrayList<Runnable>();
    var dumps = new ArrayList<String>();
    var recovered = new ArrayList<String>();
    var watchdog = new StallWatchdog(recovered::add, now::get, posted::add, dumps::add);
    watchdog.tick();
    for (var second : new int[] {2, 3, 4, 9, 10, 11, 69, 70, 71}) {
      now.set(TimeUnit.SECONDS.toNanos(second));
      watchdog.tick();
    }
    assertEquals(1, posted.size());
    assertEquals(3, dumps.size());
    assertTrue(dumps.get(0).startsWith("EDT blocked 3000ms"));
    assertTrue(dumps.get(1).startsWith("EDT blocked 10000ms"));
    assertTrue(dumps.get(2).startsWith("EDT blocked 70000ms"));
    posted.getFirst().run();
    watchdog.tick();
    assertEquals(2, posted.size());
    assertEquals("EDT recovered after 71000ms", recovered.getFirst());
  }

  @Test
  void aRealBlockedEventThreadReportIncludesTheMonitorOwner() throws Exception {
    var lock = new Object();
    var held = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CompletableFuture<Void>();
    var owner =
        Thread.ofPlatform()
            .daemon()
            .name("fixture-storage-owner")
            .start(() -> {
              synchronized (lock) {
                held.countDown();
                release.join();
              }
            });
    try {
      assertTrue(held.await(5, TimeUnit.SECONDS));
      var waiting = new java.util.concurrent.CompletableFuture<Thread>();
      java.awt.EventQueue.invokeLater(() -> {
        waiting.complete(Thread.currentThread());
        synchronized (lock) {
          // The watchdog must not need the event thread or this monitor to report it.
        }
      });
      var eventThread = waiting.get(5, TimeUnit.SECONDS);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (eventThread.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline)
        Thread.yield();
      assertEquals(Thread.State.BLOCKED, eventThread.getState());
      var now = new AtomicLong();
      var reports = new ArrayList<String>();
      var watchdog =
          new StallWatchdog(reports::add, now::get, java.awt.EventQueue::invokeLater, null);
      watchdog.tick();
      now.set(TimeUnit.SECONDS.toNanos(3));
      watchdog.tick();
      assertEquals(1, reports.size());
      assertTrue(reports.getFirst().contains("AWT-EventQueue"));
      assertTrue(reports.getFirst().contains("fixture-storage-owner"));
      assertTrue(reports.getFirst().contains("Lock owner:"));
    } finally {
      release.complete(null);
      owner.join();
    }
  }

  @Test
  void launchOptionsKeepPipelineFlagsButDoNotExposeCredentials() {
    assertEquals(
        "-Dsun.java2d.metal=false", StudioDiagnostics.safeOption("-Dsun.java2d.metal=false"));
    assertEquals(
        "-XX:MaxDirectMemorySize=1g", StudioDiagnostics.safeOption("-XX:MaxDirectMemorySize=1g"));
    assertFalse(StudioDiagnostics.safeOption("-Dhttp.password=credential").contains("credential"));
    assertFalse(StudioDiagnostics.safeOption("-agentlib:jdwp=credential").contains("credential"));
  }
}
