package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(15)
class CommandFormReadsTest {
  @TempDir Path site;
  private final List<String> deliveries = new ArrayList<>();
  private final CompletableFuture<Throwable> failure = new CompletableFuture<>();
  private final CompletableFuture<Runnable> retry = new CompletableFuture<>();
  private CommandFormReads reads;

  @AfterEach
  void close() throws Exception {
    if (reads != null) SwingUtilities.invokeAndWait(reads::close);
  }

  private void failed(Throwable cause, Runnable again) {
    failure.complete(cause);
    retry.complete(again);
  }

  @Test
  void aRefreshAndAnotherWindowRetainOnlyTheLatestRequestForEachForm() throws Exception {
    var available = CommandDefaultsTest.defaults(site, Map.of());
    var reading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var done = new CountDownLatch(2);
    var attempt = new AtomicInteger();
    reads =
        new CommandFormReads(
            () -> {
              int n = attempt.incrementAndGet();
              return () -> {
                if (n == 1) {
                  reading.countDown();
                  // The first scan may still produce an answer after cancellation.
                  try {
                    release.await();
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                  }
                }
                return available;
              };
            },
            this::failed);
    SwingUtilities.invokeAndWait(
        () -> reads.request(CommandForm.CHECK, defaults -> deliveries.add("old")));
    try {
      assertTrue(reading.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        reads.request(
            CommandForm.CHECK,
            defaults -> {
              deliveries.add("check");
              done.countDown();
            });
        reads.request(
            CommandForm.RENDER,
            defaults -> {
              deliveries.add("render");
              done.countDown();
            });
        reads.refresh(Map.of(CommandForm.CHECK, defaults -> deliveries.add("refresh")));
      });
    } finally {
      release.countDown();
    }
    assertTrue(done.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(
        () -> assertEquals(List.of("check", "render"), deliveries.stream().sorted().toList()));
  }

  @Test
  void aFailedRequestCannotResumeWhenADifferentFormReadsTheSite() throws Exception {
    var delivered = new CompletableFuture<Void>();
    var scans = firstScanFails();
    SwingUtilities.invokeAndWait(
        () -> reads.request(CommandForm.PLAN, defaults -> deliveries.add("repeat")));
    assertInstanceOf(IOException.class, failure.get(5, TimeUnit.SECONDS));
    var oldRetry = retry.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      reads.request(
          CommandForm.CHECK,
          defaults -> {
            deliveries.add("check");
            delivered.complete(null);
          });
      oldRetry.run();
    });
    delivered.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of("check"), deliveries);
      assertEquals(2, scans.get());
    });
  }

  @Test
  void retryStartsOneFreshReadAndCannotOutliveTheWorkspace() throws Exception {
    var delivered = new CompletableFuture<Void>();
    var scans = firstScanFails();
    SwingUtilities.invokeAndWait(
        () -> reads.request(CommandForm.APPLY, defaults -> delivered.complete(null)));
    var again = retry.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      again.run();
      again.run();
    });
    delivered.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      reads.close();
      again.run();
      reads.request(CommandForm.ROLLBACK, defaults -> deliveries.add("closed"));
      assertEquals(2, scans.get());
    });
  }

  private AtomicInteger firstScanFails() {
    var scans = new AtomicInteger();
    reads =
        new CommandFormReads(
            () -> {
              int n = scans.incrementAndGet();
              return () -> {
                if (n == 1) throw new IOException("Site unavailable");
                return CommandDefaultsTest.defaults(site, Map.of());
              };
            },
            this::failed);
    return scans;
  }

  @Test
  void closingAWindowDuringDeliveryCancelsItsPendingSibling() throws Exception {
    var delivered = new CompletableFuture<Void>();
    reads =
        new CommandFormReads(
            () -> () -> CommandDefaultsTest.defaults(site, Map.of()), this::failed);
    SwingUtilities.invokeAndWait(() -> {
      reads.request(
          CommandForm.PLAN,
          defaults -> {
            reads.cancel(CommandForm.ROLLBACK);
            deliveries.add("plan");
            delivered.complete(null);
          });
      reads.request(CommandForm.ROLLBACK, defaults -> deliveries.add("closed"));
    });
    delivered.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of("plan"), deliveries));
  }
}
