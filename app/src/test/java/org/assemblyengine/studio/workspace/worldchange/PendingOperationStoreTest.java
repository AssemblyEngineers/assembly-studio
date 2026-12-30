package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PendingOperationStoreTest {
  private static final String RECEIPT = "r-000000000001";
  private static final String SNAPSHOT = "ab".repeat(32);

  @TempDir Path directory;

  private Path site() {
    return directory.resolve("site");
  }

  private Path file() {
    return PendingOperationStore.file(directory, site(), "Rail yard");
  }

  private State state(Phase phase, List<String> unchecked) {
    var operation =
        new Operation(
            true, "sandbox", List.of(), List.of(RECEIPT), directory.resolve("ae"), site());
    return new State(operation, phase, SNAPSHOT, unchecked, "");
  }

  @Test
  void conversionChecksPendingVerificationUnderEveryNameForTheRoot() throws Exception {
    assertEquals(List.of(), PendingOperationStore.unfinished(directory, site()));
    var older = PendingOperationStore.file(directory, site(), "Before conversion");
    PendingOperationStore.save(older, state(Phase.VERIFYING, List.of(RECEIPT))).join();
    assertEquals(List.of(older), PendingOperationStore.unfinished(directory, site()));
    assertEquals(
        List.of(), PendingOperationStore.unfinished(directory, directory.resolve("other")));
    PendingOperationStore.save(older, state(Phase.MATCH, List.of())).join();
    assertEquals(List.of(), PendingOperationStore.unfinished(directory, site()));
    Files.writeString(older, "invalid");
    assertThrows(
        CompletionException.class, () -> PendingOperationStore.unfinished(directory, site()));
  }

  @Test
  void reopeningReadsTheLatestQueuedStateFromPreferences() throws Exception {
    var file = file();
    assertEquals(directory.resolve("operations"), file.getParent());
    assertEquals(LayoutStore.stem(site(), "Rail yard") + ".json", file.getFileName().toString());

    var older = PendingOperationStore.save(file, state(Phase.VERIFYING, List.of(RECEIPT)));
    var latest = state(Phase.CHECK_FAILED, List.of(RECEIPT));
    var newer = PendingOperationStore.save(file, latest);

    assertEquals(latest, PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));
    older.get(5, TimeUnit.SECONDS);
    newer.get(5, TimeUnit.SECONDS);
    assertEquals(OperationFollowThrough.encode(latest), Files.readString(file));
    assertUnreadable(file, directory.resolve("other"));
  }

  @Test
  void reopeningWaitsForQueuedProgressOfItsOwnFile() throws Exception {
    var file = file();
    var older = state(Phase.VERIFYING, List.of(RECEIPT));
    var latest = state(Phase.CHECK_FAILED, List.of(RECEIPT));
    PendingOperationStore.save(file, older).get(5, TimeUnit.SECONDS);
    var unrelated = file.resolveSibling("unrelated.json");
    PendingOperationStore.save(unrelated, older).get(5, TimeUnit.SECONDS);

    var release = new CompletableFuture<Void>();
    try {
      PendingOperationStore.WRITES.enqueue(file, release::join);
      var save = PendingOperationStore.save(file, latest);
      var opening =
          PendingOperationStore.load(
              file.getParent().resolve(".").resolve(file.getFileName()), site());
      assertEquals(older, PendingOperationStore.load(unrelated, site()).get(5, TimeUnit.SECONDS));
      assertFalse(opening.isDone());
      release.complete(null);
      assertEquals(latest, opening.get(5, TimeUnit.SECONDS));
      save.get(5, TimeUnit.SECONDS);
    } finally {
      release.complete(null);
    }
  }

  @Test
  void completedVerificationRemovesThePendingRecord() throws Exception {
    var file = file();
    PendingOperationStore.save(file, state(Phase.CHECK_FAILED, List.of(RECEIPT)))
        .get(5, TimeUnit.SECONDS);

    var deletion = PendingOperationStore.save(file, state(Phase.MATCH, List.of()));

    assertNull(PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));
    deletion.get(5, TimeUnit.SECONDS);
    assertFalse(Files.exists(file));
  }

  @Test
  void reopeningDistinguishesMissingAndUnreadableRecords() throws Exception {
    var file = file();
    assertNull(PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));
    Files.createDirectories(file.getParent());
    Files.writeString(file, "{invalid");
    assertUnreadable(file, site());
    Files.write(file, new byte[] {(byte) 0xff});
    assertUnreadable(file, site());
  }

  @Test
  void reopeningLimitsRecordSize() throws Exception {
    var file = file();
    Files.createDirectories(file.getParent());
    var pending = state(Phase.CHECK_FAILED, List.of(RECEIPT));
    var text = OperationFollowThrough.encode(pending);
    var atLimit = text + " ".repeat(1024 * 1024 - text.getBytes(StandardCharsets.UTF_8).length);
    Files.writeString(file, atLimit);
    assertEquals(pending, PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));

    Files.writeString(file, atLimit + " ");
    assertUnreadable(file, site());
  }

  @Test
  void reopeningDoesNotFollowASymbolicLink() throws Exception {
    var valid = directory.resolve("valid.json");
    Files.writeString(
        valid, OperationFollowThrough.encode(state(Phase.CHECK_FAILED, List.of(RECEIPT))));
    var file = file();
    Files.createDirectories(file.getParent());
    Files.createSymbolicLink(file, valid);

    assertUnreadable(file, site());
  }

  @Test
  void failedReplacementReportsTheErrorAndRemovesTheTemporaryFile() throws Exception {
    var file = file();
    Files.createDirectories(file);
    var existing = Files.writeString(file.resolve("existing.txt"), "keep");

    var save = PendingOperationStore.save(file, state(Phase.CHECK_FAILED, List.of(RECEIPT)));

    var error = assertThrows(ExecutionException.class, () -> save.get(5, TimeUnit.SECONDS));
    assertInstanceOf(IOException.class, error.getCause());
    assertEquals("keep", Files.readString(existing));
    try (var files = Files.list(file.getParent())) {
      assertEquals(List.of(file), files.toList());
    }
  }

  @Test
  void rejectedStagesLeaveTheLastReadableProgressOnDisk() throws Exception {
    var file = file();
    var readable = state(Phase.VERIFYING, List.of(RECEIPT));
    PendingOperationStore.save(file, readable).get(5, TimeUnit.SECONDS);
    var operation = readable.operation();
    var oversizedOperation =
        new Operation(
            true,
            operation.server(),
            operation.reads(),
            operation.receipts(),
            operation.executable(),
            operation.site(),
            "p-1111111111111111",
            "é".repeat(600_000),
            null);
    var oversized =
        new State(oversizedOperation, Phase.CHECK_FAILED, SNAPSHOT, List.of(RECEIPT), "");
    assertSaveFailed(file, oversized);
    var invalid = new State(operation, Phase.CHECK_FAILED, "partial", List.of(RECEIPT), "");
    assertSaveFailed(file, invalid);

    assertEquals(readable, PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));
  }

  private static void assertSaveFailed(Path file, State state) {
    var error =
        assertThrows(
            ExecutionException.class,
            () -> PendingOperationStore.save(file, state).get(5, TimeUnit.SECONDS));
    assertInstanceOf(IOException.class, error.getCause());
  }

  private static void assertUnreadable(Path file, Path site) {
    var error =
        assertThrows(
            ExecutionException.class,
            () -> PendingOperationStore.load(file, site).get(5, TimeUnit.SECONDS));
    assertInstanceOf(IOException.class, error.getCause());
  }
}
