package org.assemblyengine.studio.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CloseWritesTest {
  @TempDir Path directory;

  @Test
  void quitWaitsForAnAcceptedSaveAndTheNextOpenSeesIt() throws Exception {
    var file = directory.resolve("preferences");
    var saveQueue = new SaveQueue("test-quit-writer-");
    var writing = new CountDownLatch(1);
    var release = new CompletableFuture<Void>();
    var saved =
        saveQueue.enqueue(
            file,
            () -> {
              writing.countDown();
              release.join();
              Files.writeString(file, "chosen");
            });
    try {
      assertTrue(writing.await(5, TimeUnit.SECONDS));
      var finished = new CompletableFuture<Void>();
      new CloseWrites(Map.of("preferences", saveQueue.flush()))
          .finishQuit(() -> finished.complete(null));
      var reopened =
          saveQueue
              .forFile(file)
              .thenApply(ignored -> {
                try {
                  return Files.readString(file);
                } catch (java.io.IOException failure) {
                  throw new java.io.UncheckedIOException(failure);
                }
              });
      assertFalse(finished.isDone());
      assertFalse(reopened.isDone());
      assertTrue(saveQueue.forFile(directory.resolve("unrelated")).isDone());
      release.complete(null);
      finished.get(5, TimeUnit.SECONDS);
      assertEquals("chosen", reopened.get(5, TimeUnit.SECONDS));
    } finally {
      release.complete(null);
      saved.get(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void aWritePastTheCloseDeadlineIsReportedByNameAndIsNotCancelled() throws Exception {
    var file = directory.resolve("asset-choice");
    var saveQueue = new SaveQueue("test-window-writer-");
    var writing = new CountDownLatch(1);
    var release = new CompletableFuture<Void>();
    var saved =
        saveQueue.enqueue(
            file,
            () -> {
              writing.countDown();
              release.join();
              Files.writeString(file, "archive.zip");
            });
    try {
      assertTrue(writing.await(5, TimeUnit.SECONDS));
      var log = new ArrayList<String>();
      new CloseWrites(Map.of("asset archive choices", saveQueue.flush()))
          .await(Duration.ZERO, log::add);
      assertEquals(1, log.size());
      assertTrue(log.getFirst().contains("save deadline"));
      assertTrue(log.getFirst().contains("asset archive choices"));
      assertFalse(saved.isDone());
    } finally {
      release.complete(null);
      saved.get(5, TimeUnit.SECONDS);
    }
    assertEquals("archive.zip", Files.readString(file));
  }
}
