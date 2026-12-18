package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.junit.jupiter.api.Test;

class SharedSiteOwnershipTest {
  @Test
  void pendingResolutionDoesNotBlockEdtAndPreventsQuit() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var coordinator =
        new SiteCommandOwnership(path -> {
          entered.countDown();
          try {
            if (!release.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("timeout");
          } catch (InterruptedException e) {
            throw new java.io.IOException(e);
          }
          return path;
        });
    var owner = new LocalCommandRuns(coordinator);
    var invocation = new Invocation(Path.of("/ae"), Path.of("/site"), List.of("fmt"));
    LocalCommandRuns.Entry[] entry = new LocalCommandRuns.Entry[1];
    SwingUtilities.invokeAndWait(
        () -> entry[0] = owner.submit("format", invocation, command(), 10000));
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertFalse(owner.prepareQuit());
    } finally {
      release.countDown();
    }
    awaitDone(entry[0]);
    assertTrue(owner.prepareQuit());
    owner.resumeAfterQuit();
  }

  @Test
  void changedIdentityRefusesLaunchAndPreservesInvocation() throws Exception {
    var calls = new AtomicInteger();
    var coordinator =
        new SiteCommandOwnership(
            path -> Path.of(calls.getAndIncrement() == 0 ? "/first" : "/second"));
    var owner = new LocalCommandRuns(coordinator);
    var invocation = new Invocation(Path.of("/ae"), Path.of("/alias"), List.of("fmt"));
    var launches = new AtomicInteger();
    var entry =
        owner.submit(
            "format",
            invocation,
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation ignored) {
                launches.incrementAndGet();
                return new CommandReport("done", "", "");
              }

              public void cancel() {}
            },
            10000);
    awaitDone(entry);
    assertEquals(0, launches.get());
    assertSame(invocation, entry.invocation);
    assertTrue(entry.report().summary().contains("Site location changed"));
    assertTrue(owner.prepareQuit());
    owner.resumeAfterQuit();
  }

  private static LocalCommandPanel.Run command() {
    return new LocalCommandPanel.Run() {
      public CommandReport run(Invocation invocation) {
        return new CommandReport("done", "", "");
      }

      public void cancel() {}
    };
  }

  @Test
  void historyObserversAttachAndDetachCoordinatorListener() throws Exception {
    var coordinator = new SiteCommandOwnership(path -> path);
    var owner = new LocalCommandRuns(coordinator);
    var notifications = new AtomicInteger();
    Runnable listener =
        () -> {
          assertFalse(Thread.holdsLock(owner));
          assertFalse(Thread.holdsLock(coordinator));
          owner.history(Path.of("/site"), "format");
          coordinator.blocked(Path.of("/site"));
          notifications.incrementAndGet();
        };
    var field = SiteCommandOwnership.class.getDeclaredField("listeners");
    field.setAccessible(true);
    var listeners = (List<?>) field.get(coordinator);
    assertEquals(0, listeners.size());
    owner.subscribeHistory(listener);
    assertEquals(1, listeners.size());
    Runnable second = () -> {};
    owner.subscribeHistory(second);
    assertEquals(1, listeners.size());
    var lease = coordinator.acquire(Path.of("/site"));
    lease.release();
    assertEquals(2, notifications.get());
    owner.unsubscribeHistory(listener);
    assertEquals(1, listeners.size());
    owner.unsubscribeHistory(second);
    assertEquals(0, listeners.size());
    owner.subscribeHistory(listener);
    assertEquals(1, listeners.size());
    coordinator.acquire(Path.of("/site")).release();
    assertEquals(4, notifications.get());
    owner.unsubscribeHistory(listener);
    assertEquals(0, listeners.size());
  }

  private static void awaitDone(LocalCommandRuns.Entry entry) throws Exception {
    var finished = new CountDownLatch(1);
    Runnable listener =
        () -> {
          if (!entry.running()) finished.countDown();
        };
    entry.subscribe(listener);
    try {
      if (!entry.running()) finished.countDown();
      assertTrue(finished.await(5, TimeUnit.SECONDS));
    } finally {
      entry.unsubscribe(listener);
    }
  }
}
