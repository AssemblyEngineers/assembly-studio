package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteMemoryTest {
  private static final int PAUSE = 40;

  @TempDir Path temp;

  private Path site() throws Exception {
    var site = Files.createDirectories(temp.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    return site;
  }

  private Path root() {
    return temp.resolve("config").resolve("sites");
  }

  private SiteMemory open(SiteMemory.SaveFeedback feedback) throws Exception {
    var prepared = SiteMemory.prepare(root(), site0());
    var memory = new SiteMemory[1];
    SwingUtilities.invokeAndWait(() -> memory[0] = SiteMemory.open(prepared, PAUSE, feedback));
    return memory[0];
  }

  private Path site0() {
    return temp.resolve("site");
  }

  private SiteMemory open() throws Exception {
    site();
    return open((failure, retry) -> {});
  }

  private static void onEventThread(Runnable task) throws Exception {
    SwingUtilities.invokeAndWait(task);
  }

  private SiteState load() {
    return SiteStateStore.open(root(), site0()).load();
  }

  private void until(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) throw new AssertionError("The condition never held.");
      Thread.sleep(10);
    }
  }

  @Test
  void aChangeBeforeBeginIsIgnoredAndAnUnbegunCloseWritesNothing() throws Exception {
    var memory = open();
    onEventThread(() -> {
      memory.changed();
      memory.update(state -> state.withServer("main"));
    });
    Thread.sleep(PAUSE * 5);
    assertFalse(Files.exists(memory.directory()));
    onEventThread(memory::close);
    assertFalse(Files.exists(memory.directory()));
  }

  @Test
  void aBurstOfChangesIsOneSaveAfterThePause() throws Exception {
    var memory = open();
    var reads = new AtomicInteger();
    onEventThread(() -> {
      memory.begin(state -> {
        reads.incrementAndGet();
        return state.withServer("main");
      });
      for (int i = 0; i < 20; i++) memory.changed();
    });
    until(() -> "main".equals(load().server()));
    Thread.sleep(PAUSE * 4);
    assertEquals(1, reads.get());
    onEventThread(memory::close);
  }

  @Test
  void beginningSavesARestorationMigrationWithoutAnotherUserChange() throws Exception {
    var memory = open();
    try {
      onEventThread(() -> memory.begin(state -> state.withServer("migrated")));
      until(() -> "migrated".equals(load().server()));
    } finally {
      onEventThread(memory::close);
    }
  }

  @Test
  void closingQueuesStateAndReturnsWhileTheWriterIsBlocked() throws Exception {
    var prepared = SiteMemory.prepare(root(), site());
    var entered = new CountDownLatch(1);
    var release = new CompletableFuture<Void>();
    var holder =
        Thread.ofPlatform()
            .daemon()
            .start(() -> {
              synchronized (prepared.store()) {
                entered.countDown();
                release.join();
              }
            });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      var closed = new CompletableFuture<Void>();
      SwingUtilities.invokeLater(() -> {
        var memory = SiteMemory.open(prepared, PAUSE, (failure, retry) -> {});
        memory.begin(state -> state.withServer("late"));
        memory.close();
        closed.complete(null);
      });
      closed.get(2, TimeUnit.SECONDS);
      assertFalse(Files.exists(prepared.store().file()));
      var reopened = new CompletableFuture<SiteMemory.Prepared>();
      SwingUtilities.invokeLater(() -> reopened.complete(SiteMemory.prepare(root(), site0())));
      assertEquals("late", reopened.get(2, TimeUnit.SECONDS).saved().server());
    } finally {
      release.complete(null);
      holder.join();
    }
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertEquals("late", load().server());
  }

  @Test
  void closingWritesNothingWhenNothingChanged() throws Exception {
    site();
    var store = SiteStateStore.open(root(), site0());
    store.save(SiteState.empty().withServer("main"));
    var memory = open((failure, retry) -> {});
    assertEquals("main", memory.saved().server());
    Files.delete(store.file());
    onEventThread(() -> {
      memory.begin(state -> state);
      memory.close();
    });
    assertFalse(Files.exists(store.file()));
  }

  @Test
  void updateKeepsWhatTheWindowDoesNotOwnAndCaptureKeepsTheRest() throws Exception {
    site();
    var store = SiteStateStore.open(root(), site0());
    var region = new SiteState.Region("minecraft:overworld", 1, 2, 3, 4);
    store.save(SiteState.empty().withRegion(region));
    var memory = open((failure, retry) -> {});
    var layers = new SiteState.Layers(false, true, true, true, true);
    onEventThread(() -> {
      memory.begin(state -> state.withLayers(layers));
      memory.update(state -> state.withServer("main"));
      memory.close();
    });
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);
    var read = load();
    assertEquals("main", read.server());
    assertEquals(region, read.region());
    assertEquals(layers, read.layers());
  }

  @Test
  void aCaptureThatFailsLeavesTheStateAsItWas() throws Exception {
    var memory = open();
    onEventThread(() -> {
      memory.update(state -> state.withServer("main"));
      memory.begin(state -> {
        throw new IllegalStateException("cannot say what is shown");
      });
      memory.close();
    });
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertEquals("main", load().server());
  }

  @Test
  void aFailedSaveIsReportedOnceAndRetrySavesTheLatestView() throws Exception {
    site();
    // A file where the folder should go.
    Files.createDirectories(root().getParent());
    Files.writeString(root(), "in the way");
    var problems = new CopyOnWriteArrayList<Throwable>();
    var retry = new AtomicReference<Runnable>();
    var cleared = new CompletableFuture<Void>();
    var memory =
        open((failure, action) -> {
          if (failure == null) {
            cleared.complete(null);
          } else {
            retry.set(action);
            problems.add(failure);
          }
        });
    var choice = new AtomicReference<>("first");
    onEventThread(() -> {
      memory.begin(state -> state.withServer(choice.get()));
      memory.changed();
    });
    until(() -> !problems.isEmpty());
    choice.set("second");
    onEventThread(memory::changed);
    Thread.sleep(PAUSE * 5);
    onEventThread(() -> {});
    assertEquals(1, problems.size());
    assertTrue(problems.getFirst() instanceof IOException);
    Files.delete(root());
    choice.set("latest");
    onEventThread(retry.get());
    cleared.get(5, TimeUnit.SECONDS);
    assertEquals("latest", load().server());
    onEventThread(memory::close);
  }

  /// A window that can't read its own state keeps the last state and records only where it failed,
  /// since the failure's words can name the site's files.
  @Test
  void anUnreadableWindowKeepsTheStateAndLogsWithoutTheMessage() throws Exception {
    var memory = open();
    var logged = new CopyOnWriteArrayList<String>();
    var handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            logged.add(
                record.getMessage()
                    + " "
                    + Arrays.toString(record.getParameters())
                    + " "
                    + record.getThrown());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    var logger = Logger.getLogger(SiteMemory.class.getName());
    logger.addHandler(handler);
    try {
      var before = new AtomicReference<SiteState>();
      onEventThread(() -> {
        before.set(memory.state());
        memory.begin(state -> {
          throw new IllegalStateException("/private/site/secret.ae");
        });
        memory.save();
      });
      onEventThread(() -> assertEquals(before.get(), memory.state()));
      assertFalse(logged.isEmpty());
      assertTrue(logged.getFirst().contains("IllegalStateException"), logged.getFirst());
      assertFalse(logged.getFirst().contains("secret"), logged.getFirst());
      onEventThread(memory::close);
    } finally {
      logger.removeHandler(handler);
    }
  }
}
