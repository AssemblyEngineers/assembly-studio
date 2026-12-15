package org.assemblyengine.studio.checkpoint;

import static java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE;
import static java.nio.file.attribute.PosixFilePermission.OWNER_READ;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.studio.checkpoint.CheckpointStore.PendingReplay;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Replay;
import org.assemblyengine.studio.checkpoint.CheckpointStore.ReplayKind;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CheckpointReplayPreconditionsTest {
  private static final String FIRST = "gate.ae";
  private static final String SECOND = "route.ae";
  private static final String INPUT = "data/route.txt";
  private static final String FIRST_BEFORE = "# Earlier gate\n";
  private static final String FIRST_KEPT = "# Kept gate\n";
  private static final String SECOND_BEFORE = "# Earlier route\n";
  private static final String SECOND_KEPT = "road route {\n  source = \"route.txt\"\n}\n";
  private static final String INPUT_BEFORE = "Reviewed route\n";

  @TempDir Path temp;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void reopeningStopsRedoIfAReferencedInputChangedOrWentMissing(boolean missing) throws Exception {
    var redo = interruptedRedo("harbor");
    var input = redo.site().resolve(INPUT);
    var outside = "Route saved outside Studio\n";
    if (missing) Files.delete(input);
    else Files.writeString(input, outside);

    var reopened = CheckpointStore.open(cache(), redo.site());

    assertStoppedRedoOnReopen(redo, reopened);
    if (missing) assertFalse(Files.exists(input));
    else assertEquals(outside, Files.readString(input));
  }

  @Test
  void reopeningCompletesRedoWithUnchangedReferencedInputs() throws Exception {
    var redo = interruptedRedo("harbor");

    var reopened = CheckpointStore.open(cache(), redo.site());

    assertTrue(reopened.interruptedRestore().isEmpty());
    assertTrue(reopened.recoveredHistory());
    assertEquals(List.of(FIRST, SECOND), reopened.recovered().orElseThrow().plan().written());
    assertEquals(Optional.of(redo.decision().after()), reopened.current());
    assertEquals(Optional.of(redo.decision().before()), reopened.previous());
    assertTrue(reopened.heldReview().isEmpty());
    assertFalse(Files.exists(redo.journal()));
    assertEquals(FIRST_KEPT, Files.readString(redo.site().resolve(FIRST)));
    assertEquals(SECOND_KEPT, Files.readString(redo.site().resolve(SECOND)));
    assertEquals(INPUT_BEFORE, Files.readString(redo.site().resolve(INPUT)));
  }

  @Test
  void reopeningWithAnUnreadableInputLeavesRedoPending() throws Exception {
    var redo = interruptedRedo("harbor");
    var record = Files.readString(redo.journal());
    var input = redo.site().resolve(INPUT);
    assumeTrue(Files.getFileStore(input).supportsFileAttributeView("posix"));
    var permissions = Files.getPosixFilePermissions(input);
    try {
      Files.setPosixFilePermissions(input, Set.of());
      assumeFalse(Files.isReadable(input), "The test process can bypass file permissions.");
      assertThrows(AccessDeniedException.class, () -> CheckpointStore.open(cache(), redo.site()));
    } finally {
      Files.setPosixFilePermissions(input, permissions);
    }

    assertEquals(record, Files.readString(redo.journal()));
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
    assertTrue(CheckpointStore.open(cache(), redo.site()).recoveredHistory());
    assertEquals(SECOND_KEPT, Files.readString(redo.site().resolve(SECOND)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aChangedOrMissingReferencedInputStopsRedoAcrossReopen(boolean missing) throws Exception {
    var redo = interruptedRedo("harbor");
    var input = redo.site().resolve(INPUT);
    var outside = "Route saved outside Studio\n";
    if (missing) Files.delete(input);
    else Files.writeString(input, outside);

    var stopped = assertThrows(RestoreConflict.class, redo::retry);

    assertEquals(INPUT, stopped.path());
    assertEquals(List.of(FIRST), stopped.completed().written());
    assertEquals(FIRST_KEPT, Files.readString(redo.site().resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
    assertEquals(redo.decision().before(), redo.store().current().orElseThrow());

    var reopened = CheckpointStore.open(cache(), redo.site());
    var report = reopened.interruptedRestore().orElseThrow();
    assertEquals(INPUT, report.path());
    assertEquals(stopped.completed(), report.completed());
    assertTrue(report.applied().isEmpty());
    assertTrue(reopened.recovered().isEmpty());
    assertEquals(redo.decision().before(), reopened.current().orElseThrow());
    assertEquals(FIRST_KEPT, Files.readString(redo.site().resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
    if (missing) assertFalse(Files.exists(input));
    else assertEquals(outside, Files.readString(input));

    reopened.dropHeldReview();
    assertTrue(reopened.heldReview().isEmpty());
    assertFalse(Files.exists(redo.journal()));
  }

  @Test
  void wrongStoreAndUnrelatedStepLeaveBothApprovalsAvailable() throws Exception {
    var harbor = interruptedRedo("harbor");
    var quarry = interruptedRedo("quarry");
    var harborRecord = Files.readString(harbor.journal());
    var quarryRecord = Files.readString(quarry.journal());

    assertThrowsExactly(
        IOException.class,
        () ->
            quarry
                .store()
                .replayHistory(
                    quarry.decision(), true, null, ReplayKind.REVIEW, harbor.approval()));
    assertThrowsExactly(
        IOException.class,
        () ->
            harbor
                .store()
                .replayHistory(
                    harbor.decision(), false, null, ReplayKind.REVIEW, harbor.approval()));
    assertThrowsExactly(
        IOException.class,
        () ->
            harbor
                .store()
                .replayHistory(
                    harbor.decision(), true, null, ReplayKind.CHECKPOINT, harbor.approval()));

    assertEquals(harborRecord, Files.readString(harbor.journal()));
    assertEquals(quarryRecord, Files.readString(quarry.journal()));
    assertTrue(harbor.store().interruptedRestore().isEmpty());
    assertTrue(quarry.store().interruptedRestore().isEmpty());
    assertEquals(SECOND_BEFORE, Files.readString(harbor.site().resolve(SECOND)));
    assertEquals(SECOND_BEFORE, Files.readString(quarry.site().resolve(SECOND)));
    assertEquals(List.of(FIRST, SECOND), harbor.retry().written());
    assertEquals(List.of(FIRST, SECOND), quarry.retry().written());
    assertEquals(SECOND_KEPT, Files.readString(harbor.site().resolve(SECOND)));
    assertEquals(SECOND_KEPT, Files.readString(quarry.site().resolve(SECOND)));
    assertFalse(Files.exists(harbor.journal()));
    assertFalse(Files.exists(quarry.journal()));
  }

  @Test
  void anInputThatCannotBeReadKeepsTheOriginalApprovalAvailable() throws Exception {
    var redo = interruptedRedo("harbor");
    var record = Files.readString(redo.journal());
    var input = redo.site().resolve(INPUT);
    assumeTrue(Files.getFileStore(input).supportsFileAttributeView("posix"));
    var permissions = Files.getPosixFilePermissions(input);
    PendingReplay retry;
    try {
      Files.setPosixFilePermissions(input, Set.of());
      assumeFalse(Files.isReadable(input), "The test process can bypass file permissions.");
      retry = assertThrows(PendingReplay.class, redo::retry);
    } finally {
      Files.setPosixFilePermissions(input, permissions);
    }

    assertEquals(record, Files.readString(redo.journal()));
    assertTrue(redo.store().interruptedRestore().isEmpty());
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));

    assertThrowsExactly(IOException.class, redo::retry);
    assertEquals(record, Files.readString(redo.journal()));
    assertEquals(
        List.of(FIRST, SECOND),
        redo.store()
            .replayHistory(redo.decision(), true, null, ReplayKind.REVIEW, retry)
            .written());
    assertEquals(SECOND_KEPT, Files.readString(redo.site().resolve(SECOND)));
    assertFalse(Files.exists(redo.journal()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aStopThatCannotBeSavedKeepsTheRedoPending(boolean reopen) throws Exception {
    var redo = interruptedRedo("harbor");
    var input = redo.site().resolve(INPUT);
    Files.writeString(input, "Changed route\n");
    var record = Files.readString(redo.journal());
    var directory = redo.store().directory();
    assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
    var permissions = Files.getPosixFilePermissions(directory);
    PendingReplay retry;
    try {
      Files.setPosixFilePermissions(directory, Set.of(OWNER_READ, OWNER_EXECUTE));
      assumeFalse(Files.isWritable(directory), "The test process can bypass file permissions.");
      retry = assertThrows(PendingReplay.class, redo::retry);
    } finally {
      Files.setPosixFilePermissions(directory, permissions);
    }

    assertEquals(record, Files.readString(redo.journal()));
    assertTrue(redo.store().interruptedRestore().isEmpty());
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
    if (reopen) {
      assertStoppedRedoOnReopen(redo, CheckpointStore.open(cache(), redo.site()));
      return;
    }
    Files.writeString(input, INPUT_BEFORE);
    var stopped =
        assertThrows(
            RestoreConflict.class,
            () ->
                redo.store().replayHistory(redo.decision(), true, null, ReplayKind.REVIEW, retry));
    assertEquals(INPUT, stopped.path());
    assertEquals(List.of(FIRST), stopped.completed().written());
    assertEquals(
        INPUT,
        CheckpointStore.open(cache(), redo.site()).interruptedRestore().orElseThrow().path());
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"confirmed", "applying"})
  void changedJournalProgressCannotBeSettledByTheRetry(String field) throws Exception {
    var redo = interruptedRedo("harbor");
    var record = Json.object(Json.read(redo.journal()));
    record.put(field, field.equals("applying") ? true : Map.of());
    var changedRecord = Json.encode(record);
    Files.writeString(redo.journal(), changedRecord);
    Files.writeString(redo.site().resolve(INPUT), "Changed route\n");

    assertThrowsExactly(IOException.class, redo::retry);

    assertEquals(changedRecord, Files.readString(redo.journal()));
    assertTrue(redo.store().interruptedRestore().isEmpty());
    assertEquals(FIRST_KEPT, Files.readString(redo.site().resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
  }

  @Test
  void aStoppedApprovalCannotContinueANewerAttemptForTheSameStep() throws Exception {
    var redo = interruptedRedo("harbor");
    var input = redo.site().resolve(INPUT);
    Files.writeString(input, "Changed route\n");
    assertThrows(RestoreConflict.class, redo::retry);
    Files.writeString(input, INPUT_BEFORE);
    Files.writeString(redo.site().resolve(FIRST), FIRST_BEFORE);
    redo.armed().set(true);
    var newer =
        assertThrows(
            PendingReplay.class,
            () -> redo.store().replayHistory(redo.decision(), true, null, ReplayKind.REVIEW, null));
    var newerRecord = Files.readString(redo.journal());

    assertThrowsExactly(IOException.class, redo::retry);

    assertEquals(newerRecord, Files.readString(redo.journal()));
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
    assertEquals(
        List.of(FIRST, SECOND),
        redo.store()
            .replayHistory(redo.decision(), true, null, ReplayKind.REVIEW, newer)
            .written());
    assertEquals(SECOND_KEPT, Files.readString(redo.site().resolve(SECOND)));
  }

  @Test
  void aFreshRestoreRevokesTheOldHistoryHandleEvenIfItsRecordReturns() throws Exception {
    var redo = interruptedRedo("harbor");
    var record = Files.readString(redo.journal());
    Files.delete(redo.journal());
    redo.store().restore();
    assertEquals(FIRST_BEFORE, Files.readString(redo.site().resolve(FIRST)));
    Files.writeString(redo.journal(), record);

    assertThrowsExactly(IOException.class, redo::retry);

    assertEquals(record, Files.readString(redo.journal()));
    assertEquals(FIRST_BEFORE, Files.readString(redo.site().resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
  }

  private static void assertStoppedRedoOnReopen(InterruptedRedo redo, CheckpointStore reopened)
      throws IOException {
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
    var report = reopened.interruptedRestore().orElseThrow();
    assertEquals(INPUT, report.path());
    assertEquals(new Restoration(List.of(FIRST), List.of()), report.completed());
    assertEquals(redo.decision().after(), report.applied().orElseThrow().source());
    assertEquals(report.completed(), RestoreJournal.read(redo.journal()).conflict().completed());
    assertTrue(reopened.recovered().isEmpty());
    assertEquals(Optional.of(redo.decision().before()), reopened.current());
    assertEquals(Optional.of(redo.decision()), reopened.heldReview());

    reopened.dropHeldReview();

    assertTrue(reopened.heldReview().isEmpty());
    assertFalse(Files.exists(redo.journal()));
    assertEquals(FIRST_KEPT, Files.readString(redo.site().resolve(FIRST)));
    assertEquals(SECOND_BEFORE, Files.readString(redo.site().resolve(SECOND)));
  }

  private InterruptedRedo interruptedRedo(String name) throws IOException {
    var site = Files.createDirectory(temp.resolve(name)).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site " + name + " { language = 1 }\n");
    Files.writeString(site.resolve(FIRST), FIRST_BEFORE);
    Files.writeString(site.resolve(SECOND), SECOND_BEFORE);
    Files.createDirectory(site.resolve("data"));
    Files.writeString(site.resolve(INPUT), INPUT_BEFORE);
    var armed = new AtomicBoolean();
    var store = CheckpointStore.open(cache(), site, interruptSecondWrite(armed));
    store.create(Optional.empty());
    Files.writeString(site.resolve(FIRST), FIRST_KEPT);
    Files.writeString(site.resolve(SECOND), SECOND_KEPT);
    store.accept(Optional.empty());
    var decision = store.retainAcceptance(List.of());
    assertEquals(Set.of(INPUT), decision.referencedData().keySet());
    assertEquals(
        List.of(FIRST, SECOND), decision.changes().stream().map(FileChange::path).toList());
    store.replayReview(decision, false, null);
    armed.set(true);
    var approval =
        assertThrows(
            PendingReplay.class,
            () -> store.replayHistory(decision, true, null, ReplayKind.REVIEW, null));
    return new InterruptedRedo(site, store, decision, approval, armed);
  }

  private Path cache() {
    return temp.resolve("checkpoints");
  }

  private static FileWrites interruptSecondWrite(AtomicBoolean armed) {
    return new FileWrites() {
      @Override
      public void put(SitePath.Observation source, Path target) throws IOException {
        if (target.getFileName().toString().equals(SECOND) && armed.getAndSet(false))
          throw new IOException("The second write failed.");
        FileWrites.ATOMIC.put(source, target);
      }

      @Override
      public void delete(Path target) throws IOException {
        FileWrites.ATOMIC.delete(target);
      }
    };
  }

  private record InterruptedRedo(
      Path site,
      CheckpointStore store,
      Replay decision,
      PendingReplay approval,
      AtomicBoolean armed) {
    Restoration retry() throws IOException {
      return store.replayHistory(decision, true, null, ReplayKind.REVIEW, approval);
    }

    Path journal() {
      return store.directory().resolve("restore.json");
    }
  }
}
