package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(15)
class CommandFormReadsTest {
  private static final String APPLY = "r-000000000001";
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

  private void request(CommandForm form, Consumer<CommandDefaults> use) {
    reads.request(form, null, selection -> use.accept(selection.choices()));
  }

  @Test
  void aRefreshAndAnotherWindowRetainOnlyTheLatestRequestForEachForm() throws Exception {
    var available = CommandDefaultsTest.defaults(site, Map.of());
    var reading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var done = new CountDownLatch(3);
    var attempt = new AtomicInteger();
    var scopes = new ArrayList<Set<CommandForm>>();
    reads =
        new CommandFormReads(
            forms -> {
              scopes.add(forms);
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
        () -> request(CommandForm.CHECK, defaults -> deliveries.add("old")));
    try {
      assertTrue(reading.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        request(
            CommandForm.CHECK,
            defaults -> {
              deliveries.add("check");
              done.countDown();
            });
        request(
            CommandForm.RENDER,
            defaults -> {
              deliveries.add("render");
              done.countDown();
            });
        reads.refresh(
            Map.of(
                CommandForm.CHECK, defaults -> deliveries.add("refresh"),
                CommandForm.NOTE,
                    defaults -> {
                      deliveries.add("note");
                      done.countDown();
                    }));
      });
    } finally {
      release.countDown();
    }
    assertTrue(done.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of("render", "check", "note"), deliveries);
      assertEquals(
          List.of(
              Set.of(CommandForm.CHECK),
              Set.of(CommandForm.CHECK, CommandForm.RENDER),
              Set.of(CommandForm.NOTE)),
          scopes);
    });
  }

  @Test
  void watcherRefreshesDoNotRestartAHeldReadOrDelayItsRequest() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var refreshing = new CountDownLatch(1);
    var releaseRefresh = new CountDownLatch(1);
    var delivered = new CompletableFuture<CommandForm.Selection>();
    var updated = new CompletableFuture<Integer>();
    var scans = new AtomicInteger();
    var scopes = new ArrayList<Set<CommandForm>>();
    var choices = CommandDefaultsTest.defaults(site, Map.of());
    var target = new CommandTarget(site, APPLY, null);
    saveReceipt("sandbox");
    reads =
        new CommandFormReads(
            forms -> {
              scopes.add(forms);
              int number = scans.incrementAndGet();
              return () -> {
                if (number == 1) {
                  entered.countDown();
                  release.await();
                } else {
                  refreshing.countDown();
                  releaseRefresh.await();
                }
                return choices;
              };
            },
            this::failed);
    SwingUtilities.invokeAndWait(
        () -> reads.request(CommandForm.CHECK, target, delivered::complete));
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      for (int change = 0; change < 40; change++) {
        int latest = change;
        var file = Files.writeString(site.resolve("watcher-input"), String.valueOf(change));
        SwingUtilities.invokeAndWait(() -> {
          reads.artifactsChanged(List.of(file));
          reads.refresh(Map.of(CommandForm.RENDER, ignored -> updated.complete(latest)));
        });
      }
      assertEquals(1, scans.get(), "watcher changes must leave the held read in flight");
      release.countDown();
      assertTrue(refreshing.await(5, TimeUnit.SECONDS));
      var selection = delivered.get(5, TimeUnit.SECONDS);
      assertNull(selection.refusal());
      assertEquals(APPLY, selection.choices().receipt());
      releaseRefresh.countDown();
      assertEquals(39, updated.get(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() ->
          assertEquals(List.of(Set.of(CommandForm.CHECK), Set.of(CommandForm.RENDER)), scopes));
    } finally {
      release.countDown();
      releaseRefresh.countDown();
    }
  }

  @Test
  void aWatcherCanRetireATargetReadBeforeItReachesTheForm() throws Exception {
    var receipt = saveReceipt("sandbox");
    var target = new CommandTarget(site, APPLY, ReceiptInspection.inspect(site, APPLY).version());
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var delivered = new CompletableFuture<CommandForm.Selection>();
    var calls = new AtomicInteger();
    var choices = CommandDefaultsTest.defaults(site, Map.of());
    reads =
        new CommandFormReads(
            forms -> {
              int scan = calls.incrementAndGet();
              return () -> {
                if (scan == 1) {
                  entered.countDown();
                  release.await();
                }
                return choices;
              };
            },
            this::failed);
    SwingUtilities.invokeAndWait(() -> request(CommandForm.FETCH, ignored -> {}));
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        request(
            CommandForm.PLAN,
            ignored -> {
              try {
                saveReceipt("other");
              } catch (IOException error) {
                throw new UncheckedIOException(error);
              }
              reads.artifactsChanged(List.of(receipt));
            });
        reads.request(CommandForm.CHECK, target, delivered::complete);
      });
    } finally {
      release.countDown();
    }
    assertEquals(
        "This receipt changed. Read it again before opening the command.",
        delivered.get(5, TimeUnit.SECONDS).refusal());
    assertEquals(3, calls.get());
  }

  private Path saveReceipt(String server) throws IOException {
    var directory = Files.createDirectories(site.resolve("receipts").resolve(APPLY));
    return Files.writeString(
        directory.resolve("receipt.json"),
        """
        {"dimension":"minecraft:overworld","kind":"apply","plan_id":"p-0000000000000000","receipt_id":"%s","server":"%s","state":"done"}
        """
            .strip()
            .formatted(APPLY, server));
  }

  @Test
  void aFailedRequestCannotResumeWhenADifferentFormReadsTheSite() throws Exception {
    var delivered = new CompletableFuture<Void>();
    var scans = firstScanFails();
    SwingUtilities.invokeAndWait(
        () -> request(CommandForm.PLAN, defaults -> deliveries.add("repeat")));
    assertInstanceOf(IOException.class, failure.get(5, TimeUnit.SECONDS));
    var oldRetry = retry.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      request(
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
        () -> request(CommandForm.APPLY, defaults -> delivered.complete(null)));
    var again = retry.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      again.run();
      again.run();
    });
    delivered.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      reads.close();
      again.run();
      request(CommandForm.ROLLBACK, defaults -> deliveries.add("closed"));
      assertEquals(2, scans.get());
    });
  }

  private AtomicInteger firstScanFails() {
    var scans = new AtomicInteger();
    reads =
        new CommandFormReads(
            forms -> {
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
            forms -> () -> CommandDefaultsTest.defaults(site, Map.of()), this::failed);
    SwingUtilities.invokeAndWait(() -> {
      request(
          CommandForm.PLAN,
          defaults -> {
            reads.cancel(CommandForm.ROLLBACK);
            deliveries.add("plan");
            delivered.complete(null);
          });
      request(CommandForm.ROLLBACK, defaults -> deliveries.add("closed"));
    });
    delivered.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of("plan"), deliveries));
  }
}
