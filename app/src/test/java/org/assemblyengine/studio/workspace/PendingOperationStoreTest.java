package org.assemblyengine.studio.workspace;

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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.OperationFollowThrough.State;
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
    assertNull(
        PendingOperationStore.load(file, directory.resolve("other")).get(5, TimeUnit.SECONDS));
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
  void reopeningIgnoresMalformedRecordsAndLimitsRecordSize() throws Exception {
    var file = file();
    Files.createDirectories(file.getParent());
    Files.writeString(file, "{invalid");
    assertNull(PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));

    var pending = state(Phase.CHECK_FAILED, List.of(RECEIPT));
    var text = OperationFollowThrough.encode(pending);
    var atLimit = text + " ".repeat(1024 * 1024 - text.getBytes(StandardCharsets.UTF_8).length);
    Files.writeString(file, atLimit);
    assertEquals(pending, PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));

    Files.writeString(file, atLimit + " ");
    assertNull(PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));
  }

  @Test
  void reopeningDoesNotFollowASymbolicLink() throws Exception {
    var valid = directory.resolve("valid.json");
    Files.writeString(
        valid, OperationFollowThrough.encode(state(Phase.CHECK_FAILED, List.of(RECEIPT))));
    var file = file();
    Files.createDirectories(file.getParent());
    Files.createSymbolicLink(file, valid);

    assertNull(PendingOperationStore.load(file, site()).get(5, TimeUnit.SECONDS));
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
}
