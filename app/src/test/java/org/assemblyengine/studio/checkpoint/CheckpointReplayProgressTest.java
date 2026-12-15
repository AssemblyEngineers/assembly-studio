package org.assemblyengine.studio.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.checkpoint.CheckpointStore.PendingReplay;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Replay;
import org.assemblyengine.studio.checkpoint.CheckpointStore.ReplayKind;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CheckpointReplayProgressTest {
  private static final String GATE = "gate.ae";
  private static final String SHED = "shed.ae";
  private static final String WALL = "wall.ae";
  private static final List<String> PATHS = List.of(GATE, SHED, WALL);

  @TempDir Path temp;
  private Path site;
  private Path cache;
  private Path record;
  private Faults faults;
  private CheckpointStore store;

  @BeforeEach
  void openStore() throws IOException {
    site = Files.createDirectory(temp.resolve("station")).toRealPath();
    cache = temp.resolve("cache");
    save("site.ae", "site station { language = 1 }\n");
    for (var path : PATHS) save(path, original(path));
    faults = new Faults();
    store = CheckpointStore.open(cache, site, faults);
    store.create(Optional.empty());
    record = store.directory().resolve("restore.json");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aSecondInterruptionKeepsTheFirstConfirmedWrite(boolean reopen) throws IOException {
    var replay = acceptWrites();
    injectFailure(SHED);
    var first = assertThrows(PendingReplay.class, () -> redo(replay, null));
    var firstRecord = RestoreJournal.read(record);
    assertEquals(Map.of(GATE, replay.after().digests().get(GATE)), firstRecord.confirmedFiles());
    assertEquals(
        List.of(GATE),
        assertInstanceOf(RestoreInterrupted.class, first.failure()).completed().written());

    injectFailure(WALL);
    var second = assertThrows(PendingReplay.class, () -> redo(replay, first));
    var secondRecord = RestoreJournal.read(record);
    assertEquals(firstRecord.approved(), secondRecord.approved());
    assertEquals(
        Map.of(GATE, replay.after().digests().get(GATE), SHED, replay.after().digests().get(SHED)),
        secondRecord.confirmedFiles());
    assertFalse(secondRecord.applying());
    assertEquals(List.of(SHED, WALL), faults.attempted);

    save(GATE, original(GATE));
    assertRefuses(replay, second, GATE, reopen);

    assertEquals(original(GATE), read(GATE));
    assertEquals(kept(SHED), read(SHED));
    assertEquals(original(WALL), read(WALL));
    assertEquals(secondRecord.confirmedFiles(), RestoreJournal.read(record).confirmedFiles());
  }

  @ParameterizedTest(name = "reopen={0}, overwrite gate={1}")
  @CsvSource({"false, false", "false, true", "true, false", "true, true"})
  void aRetryReportsVerifiedWritesWhenALaterTargetChanges(boolean reopen, boolean overwriteGate)
      throws IOException {
    var replay = acceptWrites();
    injectFailure(SHED);
    var pending = assertThrows(PendingReplay.class, () -> redo(replay, null));
    assertEquals(
        List.of(GATE),
        assertInstanceOf(RestoreInterrupted.class, pending.failure()).completed().written());

    var outside = "# Saved outside Studio\n";
    faults.attempted.clear();
    faults.target = site.resolve(SHED);
    faults.afterWrite = true;
    faults.onTarget =
        () -> {
          save(WALL, outside);
          if (overwriteGate) save(GATE, outside);
        };

    var resumed = reopen ? CheckpointStore.open(cache, site, faults) : store;
    var stopped =
        reopen
            ? resumed.interruptedRestore().orElseThrow()
            : assertThrows(RestoreConflict.class, () -> redo(replay, pending));

    assertEquals(List.of(SHED, WALL), faults.attempted);
    assertEquals(WALL, stopped.path());
    var expected = overwriteGate ? List.of(SHED) : List.of(GATE, SHED);
    assertEquals(expected, stopped.completed().written());
    var applied = stopped.applied().orElseThrow();
    assertEquals(replay.after(), applied.source());
    assertEquals(expected, applied.plan().written());
    assertSame(stopped, resumed.interruptedRestore().orElseThrow());
    assertEquals(replay.before(), resumed.current().orElseThrow());
    var journal = RestoreJournal.read(record);
    assertEquals(
        Map.of(GATE, replay.after().digests().get(GATE), SHED, replay.after().digests().get(SHED)),
        journal.confirmedFiles());
    assertFalse(journal.applying());
    assertEquals(WALL, journal.conflict().path());
    assertEquals(stopped.completed(), journal.conflict().completed());

    faults.attempted.clear();
    var reopened = CheckpointStore.open(cache, site, faults);
    var report = reopened.interruptedRestore().orElseThrow();
    assertEquals(WALL, report.path());
    assertEquals(expected, report.completed().written());
    assertTrue(report.applied().isEmpty());
    assertTrue(faults.attempted.isEmpty());
    assertEquals(replay.before(), reopened.current().orElseThrow());
    assertEquals(overwriteGate ? outside : kept(GATE), read(GATE));
    assertEquals(kept(SHED), read(SHED));
    assertEquals(outside, read(WALL));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void redoRefusesToDeleteAnOutsideRecreationOfAConfirmedDeletion(boolean reopen)
      throws IOException {
    Files.delete(site.resolve(GATE));
    Files.delete(site.resolve(SHED));
    var replay = acceptAndUndo();
    injectFailure(SHED);
    var pending = assertThrows(PendingReplay.class, () -> redo(replay, null));
    var interrupted = assertInstanceOf(RestoreInterrupted.class, pending.failure());
    assertEquals(List.of(GATE), interrupted.completed().deleted());
    assertEquals(
        Map.of(GATE, CheckpointStore.MISSING_FILE), RestoreJournal.read(record).confirmedFiles());
    assertFalse(Files.exists(site.resolve(GATE)));
    assertEquals(original(SHED), read(SHED));

    save(GATE, original(GATE));
    var conflict = assertRefuses(replay, pending, GATE, reopen);

    assertEquals(original(GATE), read(GATE));
    assertEquals(original(SHED), read(SHED));
    assertTrue(conflict.completed().deleted().isEmpty());
  }

  @Test
  void observingTheOutputOfAThrowingWriteDoesNotConfirmIt() throws IOException {
    var replay = acceptWrites();
    injectFailure(SHED);
    faults.afterWrite = true;
    var first = assertThrows(PendingReplay.class, () -> redo(replay, null));
    assertEquals(kept(SHED), read(SHED));
    assertEquals(
        List.of(GATE),
        assertInstanceOf(RestoreInterrupted.class, first.failure()).completed().written());

    injectFailure(WALL);
    var second = assertThrows(PendingReplay.class, () -> redo(replay, first));
    assertSame(faults.failure, second.failure());
    assertEquals(List.of(WALL), faults.attempted);
    assertEquals(
        Map.of(GATE, replay.after().digests().get(GATE)),
        RestoreJournal.read(record).confirmedFiles());
    assertEquals(replay.before(), store.current().orElseThrow());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anUnpublishedProgressRecordStillProtectsAnOutsideSave(boolean reopen) throws IOException {
    var replay = acceptWrites();
    var pending = interruptWithBlockedRecord(replay);

    save(GATE, original(GATE));
    assertRefuses(replay, pending, GATE, reopen);

    assertEquals(original(GATE), read(GATE));
    assertEquals(original(SHED), read(SHED));
    assertEquals(original(WALL), read(WALL));
  }

  @Test
  void theLiveContinuationCanPublishItsProgressAndFinishAfterTheRecordIsWritable()
      throws IOException {
    var replay = acceptWrites();
    var pending = interruptWithBlockedRecord(replay);
    faults.attempted.clear();

    assertEquals(PATHS, redo(replay, pending).written());

    assertEquals(List.of(SHED, WALL), faults.attempted);
    assertEquals(replay.after(), store.current().orElseThrow());
    for (var path : PATHS) assertEquals(kept(path), read(path));
    assertFalse(Files.exists(record));
  }

  @Test
  void stoppingAReplacementApprovalKeepsUnpublishedConfirmation() throws IOException {
    var replay = acceptWrites();
    var pending = interruptWithBlockedRecord(replay);
    var replacement = Json.object(Json.read(record));
    var outside = "# Saved outside Studio\n";
    save(SHED, outside);
    Json.object(replacement.get("was")).put(SHED, SiteFiles.digest(site, Path.of(SHED)));
    Files.writeString(record, Json.encode(replacement));

    var stopped = assertThrows(RestoreConflict.class, () -> redo(replay, pending));

    assertEquals(SHED, stopped.path());
    assertEquals(List.of(GATE), stopped.completed().written());
    var journal = RestoreJournal.read(record);
    assertEquals(Map.of(GATE, replay.after().digests().get(GATE)), journal.confirmedFiles());
    assertFalse(journal.applying());
    var reopened = CheckpointStore.open(cache, site);
    assertEquals(stopped.completed(), reopened.interruptedRestore().orElseThrow().completed());
    assertEquals(replay.before(), reopened.current().orElseThrow());
    assertEquals(outside, read(SHED));
    assertEquals(original(WALL), read(WALL));
  }

  @Test
  void aLegacyRecordCanResumeWithAFileAlreadyAtTheRestoreVersion() throws IOException {
    var replay = acceptWrites();
    injectFailure(SHED);
    assertThrows(PendingReplay.class, () -> redo(replay, null));
    var legacy = Json.object(Json.read(record));
    legacy.remove("confirmed");
    Files.writeString(record, Json.encode(legacy));

    var reopened = CheckpointStore.open(cache, site);

    assertEquals(replay.after(), reopened.current().orElseThrow());
    assertEquals(PATHS, reopened.recovered().orElseThrow().plan().written());
    for (var path : PATHS) assertEquals(kept(path), read(path));
    assertFalse(Files.exists(record));
  }

  private PendingReplay interruptWithBlockedRecord(Replay replay) throws IOException {
    var directory = record.getParent();
    assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
    var permissions = Files.getPosixFilePermissions(directory);
    var readOnly = PosixFilePermissions.fromString("r-x------");
    try {
      Files.setPosixFilePermissions(directory, readOnly);
      assumeFalse(Files.isWritable(directory), "The test needs to deny journal writes.");
    } finally {
      Files.setPosixFilePermissions(directory, permissions);
    }
    var beforeFailure = new AtomicReference<String>();
    injectFailure(SHED);
    faults.onTarget =
        () -> {
          beforeFailure.set(Files.readString(record));
          Files.setPosixFilePermissions(directory, readOnly);
          throw faults.failure;
        };

    try {
      var pending = assertThrows(PendingReplay.class, () -> redo(replay, null));
      var interrupted = assertInstanceOf(RestoreInterrupted.class, pending.failure());
      assertSame(faults.failure, interrupted.getCause());
      assertEquals(List.of(GATE), interrupted.completed().written());
      assertEquals(1, interrupted.getSuppressed().length);
      assertInstanceOf(AccessDeniedException.class, interrupted.getSuppressed()[0]);
      assertEquals(kept(GATE), read(GATE));
      assertEquals(original(SHED), read(SHED));
      assertEquals(replay.before(), store.current().orElseThrow());
      assertEquals(beforeFailure.get(), Files.readString(record));
      var readable = RestoreJournal.read(record);
      assertTrue(readable.applying());
      assertTrue(readable.confirmedFiles().isEmpty());
      assertEquals(replay.before().digests().get(GATE), readable.approved().get(GATE));
      return pending;
    } finally {
      Files.setPosixFilePermissions(directory, permissions);
    }
  }

  private RestoreConflict assertRefuses(
      Replay replay, PendingReplay pending, String path, boolean reopen) throws IOException {
    faults.attempted.clear();
    var reviewing = reopen ? CheckpointStore.open(cache, site, faults) : store;
    if (!reopen) assertThrows(RestoreConflict.class, () -> redo(replay, pending));
    var stopped = reviewing.interruptedRestore().orElseThrow();
    assertEquals(path, stopped.path());
    assertEquals(replay.before(), reviewing.current().orElseThrow());
    assertEquals(Optional.of(replay), reviewing.heldReview());
    assertTrue(faults.attempted.isEmpty());
    assertEquals(path, RestoreJournal.read(record).conflict().path());
    return stopped;
  }

  private Replay acceptWrites() throws IOException {
    for (var path : PATHS) save(path, kept(path));
    return acceptAndUndo();
  }

  private Replay acceptAndUndo() throws IOException {
    store.accept(Optional.empty());
    var replay = store.retainAcceptance(PATHS);
    store.replayHistory(replay, false, null, ReplayKind.REVIEW, null);
    return replay;
  }

  private CheckpointStore.Restoration redo(Replay replay, PendingReplay retry) throws IOException {
    return store.replayHistory(replay, true, null, ReplayKind.REVIEW, retry);
  }

  private void injectFailure(String path) {
    faults.attempted.clear();
    faults.target = site.resolve(path);
    faults.onTarget =
        () -> {
          throw faults.failure;
        };
  }

  private void save(String path, String content) throws IOException {
    Files.writeString(site.resolve(path), content);
  }

  private String read(String path) throws IOException {
    return Files.readString(site.resolve(path));
  }

  private static String original(String path) {
    return "# Original " + path + "\n";
  }

  private static String kept(String path) {
    return "# Kept " + path + "\n";
  }

  private static final class Faults implements FileWrites {
    private final IOException failure = new IOException("Could not finish the restore");
    private final List<String> attempted = new ArrayList<>();
    private Path target;
    private boolean afterWrite;
    private MutationCheck onTarget = () -> {};

    @Override
    public void put(SitePath.Observation source, Path file, MutationCheck check)
        throws IOException {
      attempted.add(file.getFileName().toString());
      ATOMIC.put(
          source,
          file,
          () -> {
            check.verify();
            if (!afterWrite) runFault(file);
          });
      if (afterWrite) runFault(file);
    }

    @Override
    public void put(SitePath.Observation source, Path file) throws IOException {
      put(source, file, () -> {});
    }

    @Override
    public void delete(Path file) throws IOException {
      attempted.add(file.getFileName().toString());
      runFault(file);
      ATOMIC.delete(file);
    }

    private void runFault(Path file) throws IOException {
      if (!file.equals(target)) return;
      target = null;
      onTarget.verify();
    }
  }
}
