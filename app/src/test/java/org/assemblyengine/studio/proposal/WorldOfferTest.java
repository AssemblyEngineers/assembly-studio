package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.cli.CheckSolve;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.GuardedReview;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class WorldOfferTest implements SolverAcceptance.Host {
  private static final String JOB = "a".repeat(64);
  private static final String GUARD = "sha256:" + "b".repeat(64);
  private static final String TABLE = ".ae-world/bindings/bay.json";
  private static final String JOBS = ".ae-world/jobs/";
  private static final String HASH = StoreDisk.hash(new byte[] {'{', '}'});

  @TempDir Path site;
  private WorldFormat world;
  private Proposal proposal;
  private SolverAcceptance acceptance;
  private Invocation check;
  private Path root;
  private Path target;
  private Path solution;
  private Path pending;
  private Runnable onCurrent = () -> {};
  private Map<String, SolverAcceptance.Buffer> buffers = Map.of();
  private final Map<String, Object> table = new LinkedHashMap<>();
  private final Map<String, Object> solved = new LinkedHashMap<>();
  private final List<Object> changes = new ArrayList<>();
  private final List<String> files = new ArrayList<>();

  private String uri(String path) {
    return site.resolve(path).toUri().toString();
  }

  @BeforeEach
  void prepare() throws IOException {
    site = site.toRealPath();
    var format = site.resolve(".ae-world/format.json");
    Files.createDirectories(format.getParent());
    Files.writeString(format, "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    world = WorldFormat.read(site, "hall", "bay");
    var folder = JOBS + JOB + "/";
    Files.createDirectories(site.resolve(folder));
    Files.writeString(site.resolve(folder + "bindings.json"), "{}");
    files.addAll(List.of(folder + "bindings.json", folder + "evidence.json", folder + "solution"));
    solved.put("kind", "solvedFile");
    solved.put("oldUri", uri(folder + "solution"));
    solved.put("newUri", uri("bay/data/solved/front.shape"));
    solved.put("designUri", uri("bay/front.ae"));
    solved.put("designFingerprint", HASH);
    solved.put("solutionFingerprint", HASH);
    solved.put("version", null);
    solved.put("previousFingerprint", null);
    table.put("kind", "solutionBindings");
    table.put("oldUri", uri(folder + "bindings.json"));
    table.put("newUri", uri(TABLE));
    table.put("previousFingerprint", null);
    table.put("fingerprint", HASH);
    changes.add(solved);
    changes.add(table);
    changes.add(Map.of("kind", "solveGuard", "job", JOB, "version", 1L, "fingerprint", GUARD));
  }

  private Object wire() {
    var wire = new LinkedHashMap<String, Object>();
    wire.put("job", JOB);
    wire.put("outcome", "done");
    wire.put("files", files);
    wire.put("report", Map.of("summary", "Reviewed", "stops", List.of()));
    wire.put("refused", null);
    wire.put("edit", Map.of("documentChanges", changes));
    return wire;
  }

  private SolverOffer.Request request() {
    var binding = new JobClient.Binding("bay/front.ae", "bay.front", Set.of("shape"));
    return new SolverOffer.Request(
        JOB, "test.component", binding, JobClient.Result.ofStandalone(wire()), null, check);
  }

  private void publisher(boolean present) throws IOException {
    root = site.resolve("history");
    target = site.resolve(TABLE);
    solution = site.resolve("bay/data/solved/front.shape");
    pending = site.resolve(".ae-world/solver-store-accept.pending");
    Files.createDirectories(site.resolve("bay"));
    Files.writeString(site.resolve("world.ae"), "world hall {\n  language = 1\n}\n");
    Files.writeString(site.resolve("bay/assembly.ae"), "assembly bay {\n}\n");
    Files.writeString(site.resolve("bay/front.ae"), "{}");
    Files.writeString(site.resolve(files.get(1)), "{}");
    Files.writeString(site.resolve(files.get(2)), "{}");
    if (present) {
      Files.createDirectories(solution.getParent());
      Files.createDirectories(target.getParent());
      Files.writeString(solution, "before");
      Files.writeString(target, "before");
      var previous = StoreDisk.hash(Files.readAllBytes(target));
      table.put("previousFingerprint", previous);
      solved.put("previousFingerprint", previous);
    }
    var executable = site.resolve("ae");
    Files.writeString(
        executable,
        """
        #!/bin/sh
        set -eu
        test "$*" = "--json check-solve"
        cat > request
        printf '%s\\n' '{"event":"approved","fingerprint":"%s"}'
        """
            .formatted("%s", GUARD));
    assertTrue(executable.toFile().setExecutable(true));
    check = CheckSolve.invocation(new Engine(executable), site, null, null);
    proposal = Proposal.open(root, world);
    assertFalse(Files.exists(site.resolve(".ae")));
    acceptance = new SolverAcceptance(world);
  }

  @Override
  public Proposal worldProposal() {
    return proposal;
  }

  @Override
  public Invocation checkInvocation() {
    return check;
  }

  @Override
  public Map<String, SolverAcceptance.Buffer> openBuffers() {
    return buffers;
  }

  @Override
  public SolverAcceptance.Buffer buffer(Path design) {
    return buffers.get(design.toString());
  }

  @Override
  public boolean current() {
    onCurrent.run();
    return true;
  }

  @Override
  public String checkpoint() {
    throw new AssertionError();
  }

  @Override
  public void checkpointRolledBack(String before) {
    throw new AssertionError();
  }

  @Override
  public void checkpointAccepted(List<SolverOffer> offers) {
    throw new AssertionError();
  }

  private SolverOffer.Request second() throws IOException {
    var job = "c".repeat(64);
    var folder = Files.createDirectories(site.resolve(JOBS + job));
    for (var file : List.of("bindings.json", "evidence.json", "solution"))
      Files.writeString(folder.resolve(file), "{}");
    Files.writeString(site.resolve("bay/back.ae"), "{}");
    var raw = Json.encode(wire()).replace(JOB, job).replace("front", "back");
    var result = JobClient.Result.ofStandalone(Json.parse(raw));
    var binding = new JobClient.Binding("bay/back.ae", "bay.back", Set.of("shape"));
    return new SolverOffer.Request(job, "test.component", binding, result, null, check);
  }

  @Test
  void aSecondOpenerCannotDiscardTheGuardedCheckpointBeforePublication() throws IOException {
    publisher(true);
    var folder = CheckpointStore.open(root, world, FileWrites.ATOMIC).directory();
    var marker = folder.resolve("proposal-before-guard-1.json");
    var checked = new AtomicBoolean();
    onCurrent =
        () -> {
          if (!Files.exists(marker) || Files.exists(pending)) return;
          assertThrows(SiteWriteLock.Busy.class, () -> Proposal.open(root, world));
          assertThrows(
              SiteWriteLock.Busy.class, () -> CheckpointStore.open(root, world, FileWrites.ATOMIC));
          assertTrue(Files.exists(marker));
          checked.set(true);
        };
    acceptance.accept(request(), this);
    assertTrue(checked.get());
    Proposal.open(root, world).undoSolve();
    assertEquals("before", Files.readString(solution));
  }

  @Test
  void acceptOneTableForTheSetAndUndoBothJobsAfterReopening() throws IOException {
    publisher(false);
    var requests = List.of(request(), second());
    var steps = new ArrayList<String>();
    acceptance.acceptAll(requests, this, steps::add);
    assertEquals(1, steps.stream().filter(TABLE::equals).count());
    assertEquals(
        GuardedReview.request(
            requests.stream().map(SolverOffer.Request::result).toList(), Map.of()),
        Files.readString(site.resolve("request")));
    var back = site.resolve("bay/data/solved/back.shape");
    assertEquals("{}", Files.readString(back));
    assertEquals("{}", Files.readString(target));
    assertEquals("{}", Files.readString(solution));
    proposal = Proposal.open(root, world);
    assertTrue(proposal.canUndoSolve());
    proposal.undoSolve();
    assertFalse(Files.exists(target));
    assertFalse(Files.exists(solution));
    assertFalse(Files.exists(back));
    assertTrue(Files.exists(site.resolve(".ae-world/format.json")));
  }

  @Test
  void changedTableStopsUndoAndCheckpointRestoreBeforeAnySolvedFileChanges() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    Files.writeString(target, "foreign");
    assertThrows(IOException.class, proposal::undoSolve);
    assertEquals("{}", Files.readString(solution));
    var store = CheckpointStore.open(root, world, FileWrites.ATOMIC);
    Files.writeString(solution, "other");
    assertThrows(IOException.class, store::restore);
    assertEquals("other", Files.readString(solution));
    assertEquals("foreign", Files.readString(target));
  }

  @Test
  void undoAndRedoCheckTheTableEvenIfItsBytesWereUnchanged() throws IOException {
    publisher(true);
    Files.writeString(target, "{}");
    table.put("previousFingerprint", HASH);
    acceptance.accept(request(), this);
    var decision = proposal.keepAcceptedSolve();
    Files.delete(target);
    assertThrows(IOException.class, () -> proposal.replayAcceptance(decision, false));
    assertEquals("{}", Files.readString(solution));
    Files.writeString(target, "{}");
    proposal.replayAcceptance(decision, false);
    assertEquals("before", Files.readString(solution));
    Files.writeString(target, "foreign");
    assertThrows(IOException.class, () -> proposal.replayAcceptance(decision, true));
    assertEquals("before", Files.readString(solution));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aCrashAfterTheTableMoveRestoresItsExactPriorState(boolean present) throws IOException {
    publisher(present);
    assertThrows(
        AssertionError.class,
        () ->
            acceptance.accept(
                request(),
                this,
                step -> {
                  if (step.equals(TABLE)) throw new AssertionError();
                }));
    assertEquals("{}", Files.readString(target));
    var manifest = Json.object(Json.read(pending.resolve("manifest")));
    assertEquals(6L, manifest.get("version"));
    var wrong = WorldFormat.read(site, "hall", "other");
    var blocked = assertThrows(IOException.class, () -> Proposal.open(root, wrong));
    assertTrue(blocked.getMessage().contains("assembly bay"));
    assertTrue(blocked.getMessage().contains("Open that assembly"));
    assertEquals("{}", Files.readString(target));
    proposal = Proposal.open(root, world);
    assertFalse(Files.exists(pending));
    assertFalse(proposal.canUndoSolve());
    if (present) {
      assertEquals("before", Files.readString(target));
      assertEquals("before", Files.readString(solution));
    } else {
      assertFalse(Files.exists(target));
      assertFalse(Files.exists(solution));
    }
  }

  @Test
  void aCrashAfterTheCheckpointBeforeTheCommitRestoresBothVersionsAndHistory() throws IOException {
    publisher(true);
    assertThrows(
        AssertionError.class,
        () ->
            acceptance.accept(
                request(),
                this,
                step -> {
                  if (step.equals("checkpointed")) throw new AssertionError();
                }));
    assertEquals("{}", Files.readString(target));
    assertEquals("{}", Files.readString(solution));
    proposal = Proposal.open(root, world);
    assertEquals("before", Files.readString(target));
    assertEquals("before", Files.readString(solution));
    assertFalse(proposal.canUndoSolve());
  }

  @Test
  void aCommittedJournalKeepsBothVersionsAndTheAcceptedCheckpoint() throws IOException {
    publisher(false);
    assertThrows(
        AssertionError.class,
        () ->
            acceptance.accept(
                request(),
                this,
                step -> {
                  if (step.equals("committed")) throw new AssertionError();
                }));
    proposal = Proposal.open(root, world);
    assertEquals("{}", Files.readString(target));
    assertEquals("{}", Files.readString(solution));
    assertTrue(proposal.canUndoSolve());
    proposal.undoSolve();
    assertFalse(Files.exists(target));
    assertFalse(Files.exists(solution));
  }

  @Test
  void aFailedDirectorySyncCannotConfirmTheTableMutation() throws IOException {
    publisher(false);
    acceptance.accept(request(), this);
    var writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path path) throws IOException {
            FileWrites.ATOMIC.put(source, path);
          }

          @Override
          public void delete(Path path) throws IOException {
            FileWrites.ATOMIC.delete(path);
          }

          @Override
          public void forceStep(Path folder) throws IOException {
            if (folder.equals(target.getParent())) throw new IOException("sync failed");
          }
        };
    var store = CheckpointStore.open(root, world, writes);
    assertThrows(
        IOException.class,
        () -> store.restorePreviousSolve(List.of(TABLE, "bay/data/solved/front.shape")));
    assertFalse(Files.exists(target));
    assertEquals("{}", Files.readString(solution));
    var record = Json.object(Json.read(store.directory().resolve("restore.json")));
    assertEquals(Map.of(), record.get("confirmed"));
    proposal = Proposal.open(root, world);
    assertFalse(Files.exists(solution));
    assertFalse(proposal.canUndoSolve());
  }

  @Test
  void worldRestoreRefusesAChangedConfirmedTableAfterAnInterruption() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    interruptBeforeSecondMutation();
    Files.writeString(target, "outside");
    var conflict = assertThrows(RestoreConflict.class, () -> Proposal.open(root, world));
    assertEquals(TABLE, conflict.path());
    assertTrue(conflict.getMessage().contains("Keep a copy"));
    assertThrows(RestoreConflict.class, () -> Proposal.open(root, world));
    assertEquals("outside", Files.readString(target));
    assertEquals("{}", Files.readString(solution));
    Files.writeString(target, "before");
    assertFalse(Proposal.open(root, world).canUndoSolve());
    assertEquals("before", Files.readString(solution));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aStoppedUndoCanKeepACopyOrRestoreTheEarlierVersion(boolean keepCopy) throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    interruptBeforeSecondMutation();
    Files.writeString(solution, "outside");
    var conflict = assertThrows(RestoreConflict.class, () -> Proposal.open(root, world));
    assertEquals("bay/data/solved/front.shape", conflict.path());
    assertTrue(conflict.canResolve());
    var copy = conflict.resolve(keepCopy);
    assertEquals(keepCopy, copy.isPresent());
    if (keepCopy) assertEquals("outside", Files.readString(copy.orElseThrow()));
    assertEquals("before", Files.readString(solution));
    assertEquals("before", Files.readString(target));
    assertFalse(Proposal.open(root, world).canUndoSolve());
  }

  @Test
  void changingTheFileAgainInvalidatesTheChoiceButReturningItsApprovedBytesAllowsRecovery()
      throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    interruptBeforeSecondMutation();
    Files.writeString(solution, "outside");
    var conflict = assertThrows(RestoreConflict.class, () -> Proposal.open(root, world));
    Files.writeString(solution, "newer");
    assertThrows(IOException.class, () -> conflict.resolve(false));
    assertEquals("newer", Files.readString(solution));
    Files.writeString(solution, "{}");
    assertFalse(Proposal.open(root, world).canUndoSolve());
    assertEquals("before", Files.readString(solution));
  }

  @Test
  void aSingleChoiceCoversBothOutsideEditsAndAnyLaterEditInvalidatesIt() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    interruptBeforeSecondMutation();
    Files.writeString(target, "outside table");
    Files.writeString(solution, "outside solve");
    var conflict = assertThrows(RestoreConflict.class, () -> Proposal.open(root, world));
    var solvedPath = "bay/data/solved/front.shape";
    assertEquals(List.of(TABLE, solvedPath), conflict.paths());
    assertTrue(conflict.getMessage().contains(solvedPath));
    assertThrows(IOException.class, () -> conflict.resolve(false));
    Files.writeString(solution, "later");
    assertThrows(IOException.class, () -> conflict.resolveAll(false));
    assertEquals("outside table", Files.readString(target));
    assertEquals("later", Files.readString(solution));
    var fresh = assertThrows(RestoreConflict.class, () -> Proposal.open(root, world));
    var copies = fresh.resolveAll(true);
    assertEquals("outside table", Files.readString(copies.get(TABLE)));
    assertEquals("later", Files.readString(copies.get(solvedPath)));
    assertEquals("before", Files.readString(target));
    assertEquals("before", Files.readString(solution));
    assertFalse(Proposal.open(root, world).canUndoSolve());
  }

  @Test
  void anUnchangedTableEditedAfterTheSolvedFileWasRestoredReportsTheInterruption()
      throws IOException {
    publisher(true);
    Files.writeString(target, "{}");
    table.put("previousFingerprint", HASH);
    acceptance.accept(request(), this);
    var writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path path) throws IOException {
            FileWrites.ATOMIC.put(source, path);
            if (path.equals(solution)) Files.writeString(target, "outside");
          }

          @Override
          public void delete(Path path) throws IOException {
            FileWrites.ATOMIC.delete(path);
          }
        };
    var store = CheckpointStore.open(root, world, writes);
    var failure =
        assertThrows(
            IOException.class,
            () -> store.restorePreviousSolve(List.of(TABLE, "bay/data/solved/front.shape")));
    assertEquals("before", Files.readString(solution));
    assertTrue(failure.getMessage().contains(TABLE));
    assertFalse(failure.getMessage().contains("Nothing was restored"));
    var reopened = assertThrows(IOException.class, () -> Proposal.open(root, world));
    assertFalse(reopened.getMessage().contains("Nothing was restored"));
    Files.writeString(target, "{}");
    assertFalse(Proposal.open(root, world).canUndoSolve());
  }

  @Test
  void aSaveDuringUndoCanBeResolvedOnReopen() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    var writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path path) throws IOException {
            FileWrites.ATOMIC.put(source, path);
            if (path.equals(target)) Files.writeString(solution, "outside");
          }

          @Override
          public void delete(Path path) throws IOException {
            FileWrites.ATOMIC.delete(path);
          }
        };
    var store = CheckpointStore.open(root, world, writes);
    assertThrows(
        RestoreConflict.class,
        () -> store.restorePreviousSolve(List.of(TABLE, "bay/data/solved/front.shape")));
    assertThrows(RestoreConflict.class, () -> Proposal.open(root, world));
    Files.writeString(solution, "{}");
    assertFalse(Proposal.open(root, world).canUndoSolve());
    assertEquals("before", Files.readString(solution));
  }

  @Test
  void aCaseOnlyRenameIsRestoredUnderItsOriginalSpelling() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    var original = site.resolve("bay/front.ae");
    var renamed = site.resolve("bay/Front.ae");
    Files.move(original, site.resolve("bay/temp"));
    Files.move(site.resolve("bay/temp"), renamed);
    var store = CheckpointStore.open(root, world, FileWrites.ATOMIC);
    store.reject(store.pendingRestore());
    assertEquals("front.ae", original.toRealPath().getFileName().toString());
    assertFalse(Files.exists(store.directory().resolve("restore.json")));
    assertTrue(Proposal.open(root, world).canUndoSolve());
  }

  @Test
  void aBusyRestoreOpensForReadingUntilTheSharedLockIsFree() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    interruptBeforeSecondMutation();
    var lockFile = site.resolve(SolverAcceptance.LOCK);
    assertFalse(Files.exists(site.resolve(".ae-world/solver-store-accept.lock")));
    try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
        var lock = channel.lock()) {
      assertTrue(lock.isValid());
      proposal = Proposal.open(root, world);
      assertTrue(proposal.waitingForRestore().orElseThrow().contains("waiting"));
      assertFalse(proposal.retryPendingRestore());
      assertThrows(IOException.class, proposal::checkpointBeforeGuardedSolve);
      assertThrows(IOException.class, () -> acceptance.accept(request(), this));
      assertEquals("{}", Files.readString(solution));
    }
    assertTrue(proposal.retryPendingRestore());
    assertTrue(proposal.waitingForRestore().isEmpty());
    assertEquals("before", Files.readString(solution));
    assertFalse(proposal.canUndoSolve());
  }

  @Test
  void aWaitingOpenerReloadsTheStateAfterAnotherOpenerFinishesUndo() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    interruptBeforeSecondMutation();
    Proposal waiting;
    try (var channel =
            FileChannel.open(site.resolve(SolverAcceptance.LOCK), StandardOpenOption.WRITE);
        var lock = channel.lock()) {
      assertTrue(lock.isValid());
      waiting = Proposal.open(root, world);
      assertTrue(waiting.waitingForRestore().isPresent());
    }
    var finished = Proposal.open(root, world);
    assertFalse(finished.canUndoSolve());
    var fresh = CheckpointStore.open(root, world, FileWrites.ATOMIC);
    var current = fresh.current().orElseThrow();
    assertFalse(Files.exists(fresh.directory().resolve("restore.json")));
    assertTrue(waiting.retryPendingRestore());
    assertFalse(waiting.canUndoSolve());
    assertTrue(Files.isDirectory(current.directory()));
    assertEquals(
        current, CheckpointStore.open(root, world, FileWrites.ATOMIC).current().orElseThrow());
    assertEquals("before", Files.readString(solution));
  }

  @Test
  void undoneAssemblyDataStaysDataWhenReviewReopens() throws IOException {
    publisher(true);
    var kit = site.resolve("bay/data/parts/sample.aekit");
    Files.createDirectories(kit.getParent());
    Files.writeString(kit, "before");
    proposal.startAgentTurn(Optional.empty());
    Files.writeString(kit, "after");
    Files.writeString(site.resolve("bay/front.ae"), "changed");
    var file = proposal.review(Optional.empty(), "").files().getFirst();
    assertEquals("bay/data/parts/sample.aekit", file.path());
    assertTrue(file.data());
    proposal.decide(List.of(file), false, false);
    assertEquals("before", Files.readString(kit));
    var reopened = Proposal.open(root, world).review(Optional.empty(), "").files().getFirst();
    assertEquals(file, reopened);
  }

  @Test
  void aDesignOnlySurveyReopensAndUndoesInAnAssemblyNamedData() throws IOException {
    var design = site.resolve("data/Front-View.ae");
    survey("data/Front-View.ae");
    changes.removeFirst();
    files.removeFirst();
    useDataAssembly();
    acceptance.accept(surveyRequest(), this);
    assertEquals("sample", Files.readString(design));
    var reopened = Proposal.open(root, world);
    assertTrue(reopened.view().lastAcceptedSolve().orElseThrow().survey());
    reopened.undoSolve();
    assertFalse(Files.exists(design));
  }

  private void useDataAssembly() throws IOException {
    world = WorldFormat.read(site, "hall", "data");
    Files.move(site.resolve("bay"), site.resolve("data"));
    proposal = Proposal.open(root, world);
    acceptance = new SolverAcceptance(world);
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/assembly.ae", "data/front.ae"})
  void aChangedInputInAnAssemblyNamedDataRefusesTheStagedSolve(String input) throws IOException {
    publisher(false);
    useDataAssembly();
    target = site.resolve(".ae-world/bindings/data.json");
    solution = site.resolve("data/data/solved/front.shape");
    solved.put("newUri", solution.toUri().toString());
    solved.put("designUri", uri("data/front.ae"));
    table.put("newUri", target.toUri().toString());
    var binding = new JobClient.Binding("data/front.ae", "data.front", Set.of("shape"));
    var request =
        new SolverOffer.Request(
            JOB, "test.component", binding, JobClient.Result.ofStandalone(wire()), null, check);
    var path = Files.writeString(site.resolve(input), "{}");
    var failure =
        assertThrows(
            IOException.class,
            () ->
                acceptance.accept(
                    request,
                    this,
                    step -> {
                      if (step.equals("staged")) Files.writeString(path, "outside");
                    }));
    assertTrue(failure.getMessage().contains(input), failure::getMessage);
    assertEquals("outside", Files.readString(path));
    assertFalse(Files.exists(target));
    assertFalse(Files.exists(solution));
    assertFalse(Files.exists(pending));
  }

  @Test
  void anAssemblyNamedDataUsesItsOwnStoreBoundary() throws IOException {
    var assembly = WorldFormat.read(site, "hall", "data");
    var store = site.resolve("data/data/stores/test.module/state");
    var design = site.resolve("data/stores/part.ae");
    Files.createDirectories(store.getParent());
    Files.createDirectories(design.getParent());
    Files.writeString(site.resolve("world.ae"), "world hall {\n  language = 1\n}\n");
    Files.writeString(site.resolve("data/assembly.ae"), "assembly data {\n}\n");
    Files.writeString(store, "before");
    Files.writeString(design, "before");
    var agent = Proposal.open(site.resolve("history"), assembly);
    agent.startAgentTurn(Optional.empty());
    Files.writeString(store, "after");
    Files.writeString(design, "after");
    var files = agent.review(Optional.empty(), "").files();
    assertEquals(
        List.of("data/data/stores/test.module/state", "data/stores/part.ae"),
        files.stream().map(Review.FileDiff::path).toList());
    assertTrue(files.getFirst().requiresWholeCheckpoint());
    assertFalse(files.getLast().requiresWholeCheckpoint());
  }

  @Test
  void aWorldStoreRequiresAWholeCheckpointEvenIfOnlyADesignIsSelected() throws IOException {
    publisher(true);
    var store = site.resolve("bay/data/stores/test.module/state");
    Files.createDirectories(store.getParent());
    Files.writeString(store, "before");
    proposal.startAgentTurn(Optional.empty());
    Files.writeString(store, "after");
    Files.writeString(site.resolve("bay/front.ae"), "changed");
    var review = proposal.review(Optional.empty(), "");
    var design = review.files().getLast();
    assertEquals("bay/front.ae", design.path());
    assertThrows(
        IOException.class, () -> proposal.keepReviewedFiles(review, List.of(design), false));
    assertThrows(
        IOException.class, () -> proposal.decide(List.of(review.files().getFirst()), false, false));
    assertTrue(proposal.decidedFiles().isEmpty());
    assertEquals("after", Files.readString(store));
    proposal.acceptForHistory(review, Optional.empty());
  }

  @Test
  void aProposalReviewsPrivateStoreChangesAsDataWithTheWholeCheckpoint() throws IOException {
    publisher(true);
    var directory = ".ae-world/studio/bay/test.module";
    var file = site.resolve(directory + "/state.ae");
    Files.createDirectories(file.getParent());
    Files.writeString(file, "before");
    proposal.setCheckpointStores(List.of(directory, "bay/data/stores/test.module"));
    var before =
        proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Update", "Example"));
    proposal.publishDraft(before.id());
    Files.writeString(file, "after");
    var shown = proposal.review(Optional.empty(), "");
    assertEquals(1, shown.files().size());
    assertTrue(shown.files().getFirst().data());
    var accepted = proposal.acceptForHistory(shown, Optional.empty());
    assertTrue(accepted.files().changes().getFirst().data());
    assertEquals("after", accepted.files().after().text(directory + "/state.ae"));
  }

  @Test
  void aRecreatedPrivateFileInvalidatesAReviewedDeletionAfterDeregistration() throws IOException {
    publisher(true);
    var directory = ".ae-world/studio/bay/test.module";
    var file = site.resolve(directory + "/state.bin");
    Files.createDirectories(file.getParent());
    Files.writeString(file, "before");
    proposal.setCheckpointStores(List.of(directory));
    var before =
        proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Update", "Example"));
    proposal.publishDraft(before.id());
    Files.delete(file);
    var shown = proposal.review(Optional.empty(), "");
    assertEquals(1, shown.files().size());
    proposal.setCheckpointStores(List.of());
    Files.writeString(file, "recreated");

    assertThrows(
        CheckpointStore.StaleReview.class,
        () -> proposal.acceptForHistory(shown, Optional.empty()));
    assertEquals("recreated", Files.readString(file));
    Files.delete(file);
    var accepted = proposal.acceptForHistory(shown, Optional.empty());
    assertEquals(List.of(directory), accepted.files().after().storePaths());
  }

  @Test
  void checkpointsCoverAssemblyDataAndKitsWithoutChangingHistoryOrReceipts() throws IOException {
    publisher(true);
    var data = site.resolve("bay/data/notes/line.json");
    var kit = site.resolve("bay/data/parts/sample.aekit");
    var receipt = site.resolve(".ae-world/history/entries/one/receipt.json");
    var owner = site.resolve(".ae-world/ownership/index.json");
    for (var file : List.of(data, kit, receipt, owner)) {
      Files.createDirectories(file.getParent());
      Files.writeString(file, "before");
    }
    acceptance.accept(request(), this);
    for (var file : List.of(data, kit, receipt, owner)) Files.writeString(file, "after");
    var store = CheckpointStore.open(root, world, FileWrites.ATOMIC);
    var review = store.pendingRestore();
    assertEquals(
        List.of("bay/data/notes/line.json", "bay/data/parts/sample.aekit"),
        review.plan().written());
    store.reject(review);
    assertEquals("before", Files.readString(data));
    assertEquals("before", Files.readString(kit));
    assertEquals("after", Files.readString(receipt));
    assertEquals("after", Files.readString(owner));
  }

  @Test
  void equalElementNamesInTwoAssembliesHaveIndependentUndo() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    var bay = proposal;
    var east = WorldFormat.read(site, "hall", "east");
    var other = site.resolve("east/data/solved/front.shape");
    Files.createDirectories(other.getParent());
    Files.writeString(other, "before");
    Files.writeString(site.resolve("east/front.ae"), "{}");
    Files.writeString(site.resolve(".ae-world/bindings/east.json"), "before");
    var raw = Json.encode(wire()).replace("/bay/", "/east/").replace("/bay.json", "/east.json");
    var ask =
        new SolverOffer.Request(
            JOB,
            "test.component",
            new JobClient.Binding("east/front.ae", "east.front", Set.of("shape")),
            JobClient.Result.ofStandalone(Json.parse(raw)),
            null,
            check);
    assertThrows(IOException.class, () -> new SolverAcceptance(east).accept(ask, this));
    proposal = Proposal.open(root, east);
    new SolverAcceptance(WorldFormat.read(site, "hall", "east")).accept(ask, this);
    Proposal.open(root, east).undoSolve();
    assertEquals("before", Files.readString(other));
    assertEquals("{}", Files.readString(solution));
    bay.undoSolve();
    assertEquals("before", Files.readString(solution));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoOfTheSecondSolvePreservesALaterDesignRenameOrDelete(boolean rename) throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    var job = "c".repeat(64);
    var folder = Files.createDirectories(site.resolve(JOBS + job));
    for (var file : List.of("bindings.json", "evidence.json", "solution"))
      Files.writeString(folder.resolve(file), "{\"n\":2}");
    var two = StoreDisk.hash("{\"n\":2}".getBytes(StandardCharsets.UTF_8));
    table.put("previousFingerprint", HASH);
    table.put("fingerprint", two);
    solved.put("previousFingerprint", HASH);
    solved.put("solutionFingerprint", two);
    var raw = Json.encode(wire()).replace(JOB, job);
    acceptance.accept(
        new SolverOffer.Request(
            job,
            "test.component",
            new JobClient.Binding("bay/front.ae", "bay.front", Set.of("shape")),
            JobClient.Result.ofStandalone(Json.parse(raw)),
            null,
            check),
        this);
    var design = site.resolve("bay/front.ae");
    var moved = site.resolve("bay/door.ae");
    if (rename) Files.move(design, moved);
    else Files.delete(design);
    Proposal.open(root, world).undoSolve();
    assertFalse(Files.exists(design));
    assertEquals(rename, Files.exists(moved));
    assertEquals("{}", Files.readString(target));
    assertEquals("{}", Files.readString(solution));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aCrashBeforeTheSecondMutationCanFinishTheRemainingPutOrDelete(boolean present)
      throws IOException {
    publisher(present);
    acceptance.accept(request(), this);
    interruptBeforeSecondMutation();
    assertEquals("{}", Files.readString(solution));
    proposal = Proposal.open(root, world);
    assertFalse(proposal.canUndoSolve());
    if (present) {
      assertEquals("before", Files.readString(target));
      assertEquals("before", Files.readString(solution));
    } else {
      assertFalse(Files.exists(target));
      assertFalse(Files.exists(solution));
    }
  }

  private void interruptBeforeSecondMutation() throws IOException {
    var forced = new ArrayList<Path>();
    var writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path path) throws IOException {
            if (path.equals(solution)) throw new AssertionError("before put");
            FileWrites.ATOMIC.put(source, path);
          }

          @Override
          public void delete(Path path) throws IOException {
            if (path.equals(solution)) throw new AssertionError("before delete");
            FileWrites.ATOMIC.delete(path);
          }

          @Override
          public void forceStep(Path folder) throws IOException {
            FileWrites.super.forceStep(folder);
            forced.add(folder);
          }
        };
    var store = CheckpointStore.open(root, world, writes);
    assertThrows(
        AssertionError.class,
        () -> store.restorePreviousSolve(List.of(TABLE, "bay/data/solved/front.shape")));
    assertTrue(forced.contains(target.getParent()));
    var record = Json.object(Json.read(store.directory().resolve("restore.json")));
    assertEquals(Set.of(TABLE), Json.object(record.get("confirmed")).keySet());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "world.ae",
        "world.lock",
        ".ae-world/components/locked.jar",
        ".ae-world/libraries/locked/data/input",
        ".ae-world/registry/blocks.json",
        ".ae-world/history/entries/one/receipt.json",
        ".ae-world/ownership/index.json",
        ".ae-world/snapshots/ground.json",
        ".ae-world/manifests/ground.json"
      })
  void aChangedWorldInputAtTheStagedBoundaryRefusesPublication(String input) throws IOException {
    publisher(false);
    var path = site.resolve(input);
    Files.createDirectories(path.getParent());
    Files.writeString(path, "before");
    var failure =
        assertThrows(
            IOException.class,
            () ->
                acceptance.accept(
                    request(),
                    this,
                    step -> {
                      if (step.equals("staged")) Files.writeString(path, "outside");
                    }));
    assertTrue(failure.getMessage().contains(input), failure::getMessage);
    assertEquals("outside", Files.readString(path));
    assertFalse(Files.exists(target));
    assertFalse(Files.exists(solution));
    assertFalse(Files.exists(pending));
  }

  @Test
  void aCrashBetweenRestoringTheTableAndTheSolvedFileFinishesOnReopen() throws IOException {
    publisher(true);
    acceptance.accept(request(), this);
    var writes =
        new FileWrites() {
          @Override
          public void put(SitePath.Observation source, Path path) throws IOException {
            FileWrites.ATOMIC.put(source, path);
            if (path.equals(target)) throw new AssertionError();
          }

          @Override
          public void delete(Path path) throws IOException {
            FileWrites.ATOMIC.delete(path);
          }
        };
    var store = CheckpointStore.open(root, world, writes);
    assertThrows(
        AssertionError.class,
        () -> store.restorePreviousSolve(List.of(TABLE, "bay/data/solved/front.shape")));
    assertEquals("before", Files.readString(target));
    assertEquals("{}", Files.readString(solution));
    proposal = Proposal.open(root, world);
    assertEquals("before", Files.readString(solution));
    assertFalse(proposal.canUndoSolve());
  }

  @Test
  void anOutsideCreationAtPublicationIsPreservedAndRefusesTheSet() throws IOException {
    publisher(false);
    var failure =
        assertThrows(
            IOException.class,
            () ->
                acceptance.accept(
                    request(),
                    this,
                    step -> {
                      if (step.equals("staged")) {
                        Files.createDirectories(target.getParent());
                        Files.writeString(target, "outside");
                      }
                    }));
    assertTrue(failure.getMessage().contains(TABLE));
    assertTrue(failure.getMessage().contains("Solve again"));
    assertEquals("outside", Files.readString(target));
    assertFalse(Files.exists(solution));
    assertFalse(Files.exists(pending));
  }

  @Test
  void theSecondCopyCannotBeChangedOrNameDifferentBytes() throws IOException {
    publisher(false);
    var requests = List.of(request(), second());
    var staged = site.resolve(JOBS + requests.getLast().job() + "/bindings.json");
    Files.writeString(staged, "other");
    assertThrows(IOException.class, () -> acceptance.acceptSet(requests, this));
    table.put("fingerprint", StoreDisk.hash(Files.readAllBytes(staged)));
    Files.writeString(site.resolve(files.getFirst()), "other");
    assertThrows(
        IOException.class,
        () -> acceptance.acceptSet(List.of(request(), requests.getLast()), this));
    assertFalse(Files.exists(target));
    assertFalse(Files.exists(solution));
  }

  @Test
  void inspectionDoesNotCreateTheSharedLock() throws IOException {
    publisher(false);
    acceptance.inspect(request(), () -> true, this::checkpointRolledBack);
    assertFalse(Files.exists(site.resolve(".ae")));
  }

  @Test
  void conversionUndoAndAcceptanceExcludeOneAnotherAndRecheckTheLayout() throws IOException {
    publisher(false);
    var lock = new SiteWriteLock(site, world);
    lock.locked(() -> {
      assertThrows(SiteWriteLock.Busy.class, () -> acceptance.accept(request(), this));
      assertFalse(Files.exists(target));
      return null;
    });
    var inode =
        Files.readAttributes(
                site.resolve(SolverAcceptance.LOCK),
                java.nio.file.attribute.BasicFileAttributes.class)
            .fileKey();
    acceptance.accept(
        request(),
        this,
        step -> {
          if (step.equals(TABLE))
            assertThrows(SiteWriteLock.Busy.class, () -> lock.locked(() -> null));
        });
    proposal.undoSolve();
    assertEquals(
        inode,
        Files.readAttributes(
                site.resolve(SolverAcceptance.LOCK),
                java.nio.file.attribute.BasicFileAttributes.class)
            .fileKey());
    lock.locked(() -> {
      Files.move(site.resolve(".ae-world"), site.resolve("archive"));
      Files.writeString(site.resolve("site.ae"), "site hall {}");
      return null;
    });
    assertThrows(IOException.class, () -> acceptance.accept(request(), this));
    assertFalse(Files.exists(solution));
    assertFalse(Files.exists(pending));
  }

  @Test
  void aLinkedMetadataDirectoryCannotReceiveTheSharedLock() throws IOException {
    publisher(false);
    var other = Files.createDirectory(site.resolve("other"));
    Files.createSymbolicLink(site.resolve(".ae"), other);
    assertThrows(IOException.class, () -> acceptance.accept(request(), this));
    assertFalse(Files.exists(other.resolve(SolverAcceptance.LOCK.getFileName())));
    assertFalse(Files.exists(target));
  }

  @Test
  void aConvertedWorldWithAnOldJournalRefusesBeforeCreatingALockOrReplayingIt() throws IOException {
    var old = Files.createDirectories(site.resolve(SolverAcceptance.PENDING));
    Files.writeString(old.resolve("manifest"), "unreadable");
    var failure =
        assertThrows(IOException.class, () -> Proposal.open(site.resolve("history"), world));
    assertTrue(failure.getMessage().contains(SolverAcceptance.PENDING.toString()));
    assertThrows(IOException.class, () -> Proposal.open(site.resolve("history"), site));
    assertThrows(IOException.class, () -> new SolverAcceptance(world).accept(request(), this));
    assertEquals("unreadable", Files.readString(old.resolve("manifest")));
    assertFalse(Files.exists(site.resolve(SolverAcceptance.LOCK)));
    assertFalse(Files.exists(site.resolve(".ae-world/solver-store-accept.lock")));
    assertFalse(Files.exists(site.resolve("history")));
  }

  @Test
  void anInterruptedConversionRefusesAnOldSiteAcceptanceBeforeCreatingALock() throws IOException {
    Files.move(site.resolve(".ae-world"), site.resolve(".ae-conversion"));
    Files.createDirectory(site.resolve(".ae"));
    var old = new SolverAcceptance(site);
    assertThrows(IOException.class, () -> old.accept(request(), this));
    assertFalse(Files.exists(site.resolve(SolverAcceptance.LOCK)));
    assertFalse(Files.exists(site.resolve(SolverAcceptance.PENDING)));
  }

  @Test
  void theWorldRequiresAnAssemblyCheckpointAndTheEngineCheck() throws IOException {
    publisher(false);
    proposal = null;
    assertThrows(IOException.class, () -> acceptance.accept(request(), this));
    proposal = Proposal.open(root, world);
    check = null;
    assertThrows(IOException.class, () -> acceptance.accept(request(), this));
    assertFalse(Files.exists(target));
    assertFalse(Files.exists(solution));
  }

  private SolverOffer decode() throws IOException {
    return SolverOffer.decode(world, request());
  }

  @Test
  void theGuardCoversTheOriginalTableOperationAndTheOfferIncludesItsDestination()
      throws IOException {
    var offer = decode();
    assertEquals(
        List.of(Path.of("bay/data/solved/front.shape"), Path.of(TABLE)), offer.destinations());
    assertNull(offer.bindings().previousFingerprint());
    assertEquals(Path.of(files.getFirst()), offer.bindings().file().from());
    assertThrows(IOException.class, () -> SolverOffer.decode(site, request()));
    var request = GuardedReview.request(List.of(request().result()), Map.of());
    assertEquals(List.of(wire()), Json.object(Json.parse(request)).get("offers"));
  }

  @Test
  void anAbsentTableAndAnExistingEmptyTableHaveDifferentConditions() throws IOException {
    var target = site.resolve(TABLE);
    Files.createDirectories(target.getParent());
    Files.writeString(target, "{}");
    assertThrows(IOException.class, this::decode);
    table.put("previousFingerprint", HASH);
    assertEquals(HASH, decode().bindings().previousFingerprint());
    Files.delete(target);
    assertThrows(IOException.class, this::decode);
  }

  @Test
  void theJobMustStageTheExactBytesAndListThemOnce() throws IOException {
    var staged = site.resolve(files.getFirst());
    Files.writeString(staged, "{}\n");
    assertThrows(IOException.class, this::decode);
    Files.writeString(staged, "{}");
    files.addFirst(files.getFirst());
    assertThrows(IOException.class, this::decode);
    files.removeFirst();
    files.removeFirst();
    assertThrows(IOException.class, this::decode);
  }

  @Test
  void aLinkedTableIsRefusedEvenWithTheRightHash() throws IOException {
    var staged = site.resolve(files.getFirst());
    var other = Files.move(staged, site.resolve("other"));
    Files.createSymbolicLink(staged, other);
    assertThrows(IOException.class, this::decode);
  }

  @ParameterizedTest
  @ValueSource(strings = {"oldUri", "newUri", "previousFingerprint", "fingerprint", "kind"})
  void everyFieldIsRequired(String field) {
    table.remove(field);
    assertThrows(IllegalArgumentException.class, this::request);
  }

  @Test
  void inlineContentAndMalformedFingerprintsAreRefused() {
    table.put("contents", "{}");
    assertThrows(IllegalArgumentException.class, this::request);
    table.remove("contents");
    table.put("previousFingerprint", "sha256:" + "A".repeat(64));
    assertThrows(IllegalArgumentException.class, this::request);
    table.put("previousFingerprint", null);
    table.put("fingerprint", "sha256:short");
    assertThrows(IllegalArgumentException.class, this::request);
  }

  @Test
  void theTableMustAppearExactlyOnceImmediatelyBeforeTheFinalGuard() {
    changes.remove(1);
    assertThrows(IllegalArgumentException.class, this::request);
    changes.addFirst(table);
    assertThrows(IllegalArgumentException.class, this::request);
    changes.removeFirst();
    changes.add(1, table);
    changes.add(1, table);
    assertThrows(IllegalArgumentException.class, this::request);
    changes.remove(1);
    changes.removeLast();
    assertThrows(IllegalArgumentException.class, this::request);
  }

  @Test
  void onlyTheOpenAssemblyAndTheMembersOwnJobCanSupplyPaths() {
    table.put("newUri", uri(".ae-world/bindings/other.json"));
    assertThrows(IOException.class, this::decode);
    table.put("newUri", uri(TABLE));
    table.put("oldUri", uri(JOBS + "c".repeat(64) + "/bindings.json"));
    assertThrows(IOException.class, this::decode);
    table.put("oldUri", uri(files.getFirst()));
    solved.put("newUri", uri("other/data/solved/front.shape"));
    assertThrows(IOException.class, this::decode);
    solved.put("newUri", uri("bay/data/solved/front.shape"));
    solved.put("designUri", uri("bay/assembly.ae"));
    assertThrows(IOException.class, this::decode);
  }

  private SolverOffer.Request surveyRequest() {
    var result = JobClient.Result.ofStandalone(wire());
    return new SolverOffer.Request(JOB, "test.component", null, result, "sample", check);
  }

  private void survey(String path) throws IOException {
    publisher(false);
    var folder = JOBS + JOB + "/";
    files.clear();
    files.addAll(List.of(folder + "data-0", folder + "survey.json"));
    Files.writeString(site.resolve(files.getLast()), "{}");
    var bytes = new byte[] {0, -1, 5};
    Files.write(site.resolve(files.getFirst()), bytes);
    changes.clear();
    changes.add(
        Map.of(
            "kind",
            "dataFile",
            "oldUri",
            uri(files.getFirst()),
            "newUri",
            uri("bay/data/sample.bin"),
            "fingerprint",
            StoreDisk.hash(bytes)));
    var pos = Map.of("line", 0L, "character", 0L);
    var design = new LinkedHashMap<String, Object>();
    design.put("kind", "designFile");
    design.put("uri", uri(path));
    design.put("version", null);
    design.put("fingerprint", null);
    design.put(
        "edits", List.of(Map.of("range", Map.of("start", pos, "end", pos), "newText", "sample")));
    changes.add(design);
    changes.add(Map.of("kind", "surveyGuard", "job", JOB, "version", 1L, "fingerprint", GUARD));
  }

  @Test
  void aWorldSurveyChecksTheWholeResultAndUndoesBothNewFilesAfterReopening() throws IOException {
    survey("bay/world.ae");
    var request = surveyRequest();
    var data = site.resolve("bay/data/sample.bin");
    var design = site.resolve("bay/world.ae");
    Files.writeString(site.resolve("bay/front.ae"), "unrelated");
    var offer = acceptance.accept(request, this);
    assertEquals(List.of(site.relativize(data), site.relativize(design)), offer.destinations());
    assertNull(offer.bindings());
    assertFalse(Files.exists(target));
    assertEquals("sample", Files.readString(design));
    assertTrue(Files.mismatch(data, site.resolve(files.getFirst())) == -1);
    assertEquals(
        List.of(wire()),
        Json.object(Json.parse(Files.readString(site.resolve("request")))).get("offers"));
    var reopened = Proposal.open(root, world);
    assertTrue(reopened.view().lastAcceptedSolve().orElseThrow().survey());
    reopened.undoSolve();
    assertFalse(Files.exists(data));
    assertFalse(Files.exists(design));
    assertEquals("unrelated", Files.readString(site.resolve("bay/front.ae")));
  }

  private void followUp(Path design) throws IOException {
    var draft =
        proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Update", "Example"));
    Files.writeString(design, "follow-up");
    proposal.publishDraft(draft.id());
    var edit = proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    proposal.replayAcceptanceForHistory(edit, false, null, null);
    assertTrue(proposal.reopened());
    assertEquals("sample", Files.readString(design));
    proposal.reject();
    assertFalse(proposal.isOpen());
    proposal.releaseAcceptance(edit);
  }

  @Test
  void rejectingTheUndoneFollowUpLeavesTheSurveyAvailableForItsOwnUndo() throws IOException {
    survey("bay/new.ae");
    var design = site.resolve("bay/new.ae");
    var data = site.resolve("bay/data/sample.aekit");
    var change = new LinkedHashMap<>(Json.object(changes.getFirst()));
    change.put("newUri", data.toUri().toString());
    changes.set(0, change);
    acceptance.accept(surveyRequest(), this);
    var survey = proposal.keepAcceptedSolve();
    followUp(design);
    assertTrue(Files.exists(data));
    var other = Files.writeString(site.resolve("bay/front.ae"), "outside edit");
    Files.writeString(design, "changed");
    assertThrows(
        IOException.class, () -> proposal.replayAcceptanceForHistory(survey, false, null, null));
    assertTrue(Files.exists(data));
    assertEquals("changed", Files.readString(design));
    Files.writeString(design, "sample");
    proposal.replayAcceptanceForHistory(survey, false, null, null);
    assertFalse(Files.exists(data));
    assertFalse(Files.exists(design));
    assertEquals("outside edit", Files.readString(other));
  }

  /// What the accepts in these tests write, by path, so that each undo and redo can be compared.
  private Map<String, String> siteBytes() throws IOException {
    var found = new java.util.TreeMap<String, String>();
    for (var top : List.of(site.resolve("bay"), site.resolve(".ae-world/bindings"))) {
      if (!Files.isDirectory(top)) continue;
      try (var walk = Files.walk(top)) {
        for (var file : walk.filter(Files::isRegularFile).toList())
          found.put(
              site.relativize(file).toString(), HexFormat.of().formatHex(Files.readAllBytes(file)));
      }
    }
    return found;
  }

  private Proposal.Acceptance acceptOffer(String design, String text, String kit)
      throws IOException {
    var draft = proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Tool", "Example"));
    Files.writeString(site.resolve(design), text);
    var file = site.resolve("bay/data/kits/" + kit);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
    proposal.publishDraft(draft.id());
    return proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
  }

  private Proposal.Acceptance acceptSolve() throws IOException {
    acceptance.accept(request(), this);
    return proposal.keepAcceptedSolve();
  }

  private void replay(Proposal.Acceptance decision, boolean redo) throws IOException {
    proposal.replayAcceptanceForHistory(decision, redo, null, null);
  }

  /// Undoes every decision from the last one and redoes them from the first. `states` holds the
  /// site before the first accept and after each one.
  private void undoAllAndRedo(List<Map<String, String>> states, Proposal.Acceptance... decisions)
      throws IOException {
    for (int i = decisions.length - 1; i >= 0; i--) {
      replay(decisions[i], false);
      assertEquals(states.get(i), siteBytes(), "undo " + i);
    }
    for (int i = 0; i < decisions.length; i++) {
      replay(decisions[i], true);
      assertEquals(states.get(i + 1), siteBytes(), "redo " + i);
    }
  }

  @Test
  void anOfferAndThenASolveAreUndoneAndRedoneInOrder() throws IOException {
    publisher(false);
    var start = siteBytes();
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    var offered = siteBytes();
    var solve = acceptSolve();
    undoAllAndRedo(List.of(start, offered, siteBytes()), offer, solve);
  }

  @Test
  void anOfferAndASolveAreUndoneAndRedoneAfterARejectedOffer() throws IOException {
    publisher(false);
    var start = siteBytes();
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    var offered = siteBytes();
    var solve = acceptSolve();
    var solved = siteBytes();
    var draft = proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Tool", "Example"));
    Files.writeString(site.resolve("bay/extra.ae"), "offered again");
    Files.writeString(site.resolve("bay/later.ae"), "later");
    proposal.publishDraft(draft.id());
    proposal.reject();
    assertEquals(solved, siteBytes());
    undoAllAndRedo(List.of(start, offered, solved), offer, solve);
  }

  @Test
  void aSurveyAndThenASolveAreUndoneAndRedoneInOrder() throws IOException {
    var solveFiles = List.copyOf(files);
    var solveChanges = List.copyOf(changes);
    survey("bay/new.ae");
    var change = new LinkedHashMap<>(Json.object(changes.getFirst()));
    change.put("newUri", uri("bay/data/kits/sample.aekit"));
    changes.set(0, change);
    var start = siteBytes();
    acceptance.accept(surveyRequest(), this);
    var survey = proposal.keepAcceptedSolve();
    var surveyed = siteBytes();
    files.clear();
    files.addAll(solveFiles);
    changes.clear();
    changes.addAll(solveChanges);
    var solve = acceptSolve();
    undoAllAndRedo(List.of(start, surveyed, siteBytes()), survey, solve);
  }

  @Test
  void threeAcceptsAreAllUndoneAndRedone() throws IOException {
    publisher(false);
    Files.writeString(site.resolve("bay/back.ae"), "{}");
    var start = siteBytes();
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    var offered = siteBytes();
    var front = acceptSolve();
    var solved = siteBytes();
    table.put("previousFingerprint", HASH);
    acceptance.accept(second(), this);
    var back = proposal.keepAcceptedSolve();
    undoAllAndRedo(List.of(start, offered, solved, siteBytes()), offer, front, back);
  }

  @Test
  void aSolveAcceptedAgainAfterItsUndoLeadsBackToTheOffer() throws IOException {
    publisher(false);
    var start = siteBytes();
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    var offered = siteBytes();
    var first = acceptSolve();
    replay(first, false);
    proposal.releaseAcceptance(first);
    var again = acceptSolve();
    undoAllAndRedo(List.of(start, offered, siteBytes()), offer, again);
  }

  @Test
  void aCheckpointSavedWithNothingChangedDoesNotSeparateTwoAccepts() throws IOException {
    publisher(false);
    var start = siteBytes();
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    var offered = siteBytes();
    proposal.saveCheckpoint(Optional.empty());
    var solve = acceptSolve();
    undoAllAndRedo(List.of(start, offered, siteBytes()), offer, solve);
  }

  @Test
  void anOfferAcceptedAfterASolveReturnsToItsOwnCheckpointAndThenTheSolves() throws IOException {
    publisher(false);
    var start = siteBytes();
    var solve = acceptSolve();
    var solved = siteBytes();
    var draft = proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Tool", "Example"));
    var drafted = proposal.checkpoint().orElseThrow().id();
    Files.writeString(site.resolve("bay/extra.ae"), "offered");
    proposal.publishDraft(draft.id());
    var offer = proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
    replay(offer, false);
    // The reopened review shows the preview that was captured for its own checkpoint.
    assertEquals(drafted, proposal.checkpoint().orElseThrow().id());
    proposal.reject();
    proposal.releaseAcceptance(offer);
    assertEquals(solved, siteBytes());
    replay(solve, false);
    assertEquals(start, siteBytes());
  }

  @Test
  void aChangeSavedBetweenTheAcceptsStillRefusesTheEarlierUndo() throws IOException {
    publisher(false);
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    Files.writeString(site.resolve("bay/extra.ae"), "edited by hand");
    var edited = siteBytes();
    var solve = acceptSolve();
    replay(solve, false);
    assertEquals(edited, siteBytes());
    var refused = assertThrows(IOException.class, () -> replay(offer, false));
    assertEquals(
        "The checkpoint changed. This acceptance cannot be replayed.", refused.getMessage());
    assertEquals(edited, siteBytes());
  }

  @Test
  void anUnrelatedChangeBetweenTheUndosStays() throws IOException {
    publisher(false);
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    replay(acceptSolve(), false);
    var other = Files.writeString(site.resolve("bay/other.ae"), "made by hand");
    replay(offer, false);
    assertEquals("made by hand", Files.readString(other));
    assertFalse(Files.exists(site.resolve("bay/extra.ae")));
    assertFalse(Files.exists(site.resolve("bay/data/kits/sample.aekit")));
  }

  @ParameterizedTest
  @CsvSource({
    "bay/extra.ae,changed",
    "bay/extra.ae,",
    "bay/data/kits/sample.aekit,changed",
    "bay/data/kits/sample.aekit,"
  })
  void aWrittenFileChangedBetweenTheUndosRefusesTheEarlierOneByName(String path, String text)
      throws IOException {
    publisher(false);
    var offer = acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    replay(acceptSolve(), false);
    var file = site.resolve(path);
    if (text == null) Files.delete(file);
    else Files.writeString(file, text);
    var outside = siteBytes();
    var refused = assertThrows(IOException.class, () -> replay(offer, false));
    assertTrue(refused.getMessage().contains(path), refused::getMessage);
    assertEquals(outside, siteBytes());
  }

  @Test
  void onlyTheLastAcceptStaysInHistoryWhenStudioClosesBetweenTheUndos() throws IOException {
    publisher(false);
    acceptOffer("bay/extra.ae", "offered", "sample.aekit");
    var offered = siteBytes();
    replay(acceptSolve(), false);
    var reopened = Proposal.open(root, world);
    assertTrue(reopened.lastAcceptedSolve().isEmpty());
    assertTrue(reopened.keepReopenedAcceptance().isEmpty());
    assertThrows(IllegalStateException.class, reopened::undoAccept);
    assertEquals(offered, siteBytes());
  }

  @Test
  void anUnrelatedChangeBeforeTheFollowUpStillBlocksTheEarlierUndo() throws IOException {
    survey("bay/new.ae");
    acceptance.accept(surveyRequest(), this);
    var survey = proposal.keepAcceptedSolve();
    var design = site.resolve("bay/new.ae");
    var other = Files.writeString(site.resolve("bay/front.ae"), "outside edit");
    followUp(design);
    assertThrows(
        IOException.class, () -> proposal.replayAcceptanceForHistory(survey, false, null, null));
    assertEquals("outside edit", Files.readString(other));
    assertEquals("sample", Files.readString(design));
    assertTrue(Files.exists(site.resolve("bay/data/sample.bin")));
  }

  @Test
  void interruptedPublicationRecoversAFullSurveyWithTwoDesigns() throws IOException {
    survey("bay/new.ae");
    var data = Files.readAllBytes(site.resolve(files.removeFirst()));
    changes.removeFirst();
    var second = new LinkedHashMap<>(Json.object(changes.getFirst()));
    second.put("uri", uri("bay/other.ae"));
    changes.add(1, second);
    var folder = JOBS + JOB + "/";
    for (int i = 0; i < 1024; i++) {
      var name = "sample_%04d".formatted(i);
      var source = folder + name;
      Files.write(site.resolve(source), data);
      files.add(i, source);
      changes.add(
          i,
          Map.of(
              "kind",
              "dataFile",
              "oldUri",
              uri(source),
              "newUri",
              uri("bay/data/" + name),
              "fingerprint",
              StoreDisk.hash(data)));
    }
    assertThrows(
        InterruptedPublication.class,
        () ->
            acceptance.accept(
                surveyRequest(),
                this,
                step -> {
                  if (step.equals("bay/new.ae")) throw new InterruptedPublication();
                }));
    assertTrue(Files.exists(pending));
    assertTrue(Files.exists(site.resolve("bay/data/sample_1023")));
    Proposal.open(root, world);
    assertFalse(Files.exists(pending));
    assertFalse(Files.exists(site.resolve("bay/data")));
    assertFalse(Files.exists(site.resolve("bay/new.ae")));
    assertFalse(Files.exists(site.resolve("bay/other.ae")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"staged", "synced", "checkpointed"})
  void aNestedWorldDuringPublicationRefusesTheWholeSurvey(String at) throws IOException {
    survey("bay/new.ae");
    var marker = site.resolve("bay/.ae-world");
    assertThrows(
        IOException.class,
        () ->
            acceptance.accept(
                surveyRequest(),
                this,
                step -> {
                  if (step.equals(at)) Files.createDirectory(marker);
                }));
    assertTrue(Files.isDirectory(marker));
    assertFalse(Files.exists(site.resolve("bay/data/sample.bin")));
    assertFalse(Files.exists(site.resolve("bay/new.ae")));
    assertFalse(Files.exists(pending));
    assertFalse(proposal.canUndoSolve());
  }

  @Test
  void aLinkedStagedFileAtPublicationRefusesTheSurveyEvenWithIdenticalBytes() throws IOException {
    survey("bay/new.ae");
    var staged = site.resolve(files.getFirst());
    assertThrows(
        IOException.class,
        () ->
            acceptance.accept(
                surveyRequest(),
                this,
                step -> {
                  if (step.equals("staged")) Files.createLink(site.resolve("copy"), staged);
                }));
    assertFalse(Files.exists(site.resolve("bay/data/sample.bin")));
    assertFalse(Files.exists(site.resolve("bay/new.ae")));
    assertFalse(Files.exists(pending));
  }

  @Test
  void undoAndRedoCheckTheAssemblyBoundaryAndLinksBeforeChangingEitherFile() throws IOException {
    survey("bay/new.ae");
    acceptance.accept(surveyRequest(), this);
    var decision = proposal.keepAcceptedSolve();
    var marker = site.resolve("bay/.ae-world");
    var data = site.resolve("bay/data/sample.bin");
    var design = site.resolve("bay/new.ae");
    var link = site.resolve("copy");
    Files.createLink(link, design);
    assertThrows(IOException.class, () -> proposal.replayAcceptance(decision, false));
    Files.delete(link);
    Files.createDirectory(marker);
    assertThrows(IOException.class, proposal::undoSolve);
    assertThrows(IOException.class, () -> proposal.replayAcceptance(decision, false));
    assertTrue(Files.exists(data));
    assertTrue(Files.exists(design));
    Files.delete(marker);
    proposal.replayAcceptance(decision, false);
    Files.createDirectory(marker);
    assertThrows(IOException.class, () -> proposal.replayAcceptance(decision, true));
    assertFalse(Files.exists(data));
    assertFalse(Files.exists(design));
    Files.delete(marker);
    proposal.replayAcceptance(decision, true);
    assertTrue(Files.exists(data));
    assertTrue(Files.exists(design));
  }

  @Test
  void aStoppedSurveyPublicationRecoversWithoutABindingTable() throws IOException {
    survey("bay/new.ae");
    assertThrows(
        InterruptedPublication.class,
        () ->
            acceptance.accept(
                surveyRequest(),
                this,
                step -> {
                  if (step.equals("bay/data/sample.bin")) throw new InterruptedPublication();
                }));
    assertTrue(Files.exists(pending));
    Proposal.open(root, world);
    assertFalse(Files.exists(pending));
    assertFalse(Files.exists(site.resolve("bay/data/sample.bin")));
    assertFalse(Files.exists(site.resolve("bay/new.ae")));
  }

  private static final class InterruptedPublication extends Error {}

  @Test
  void designOnlySurveyChecksTheOpenTextAndUndoRedoPreserveTheOtherDesign() throws IOException {
    survey("bay/front.ae");
    changes.removeFirst();
    files.removeFirst();
    var edited = new LinkedHashMap<>(Json.object(changes.getFirst()));
    edited.put("version", 7L);
    edited.put("fingerprint", HASH);
    changes.set(0, edited);
    var request = surveyRequest();
    var front = site.resolve("bay/front.ae");
    buffers = Map.of("bay/front.ae", new SolverAcceptance.Buffer("{}", 8L));
    assertThrows(IOException.class, () -> acceptance.accept(request, this));
    assertEquals("{}", Files.readString(front));
    buffers = Map.of("bay/front.ae", new SolverAcceptance.Buffer("{}", 7L));
    var other = Files.writeString(site.resolve("bay/other.ae"), "before");
    acceptance.accept(
        request,
        this,
        step -> {
          if (step.equals("staged")) {
            Files.writeString(other, "unrelated");
            buffers =
                Map.of(
                    "bay/front.ae",
                    new SolverAcceptance.Buffer("{}", 7L),
                    "bay/other.ae",
                    new SolverAcceptance.Buffer("unrelated", 2L));
          }
        });
    assertEquals("sample{}", Files.readString(front));
    var decision = proposal.keepAcceptedSolve();
    proposal.replayAcceptance(decision, false);
    assertEquals("{}", Files.readString(front));
    proposal.replayAcceptance(decision, true);
    assertEquals("sample{}", Files.readString(front));
    assertEquals("unrelated", Files.readString(other));
  }

  @Test
  void aChangedProofAfterTheEngineCheckStopsPublication() throws IOException {
    survey("bay/new.ae");
    var request = surveyRequest();
    assertThrows(
        IOException.class,
        () ->
            acceptance.accept(
                request,
                this,
                step -> {
                  if (step.equals("staged"))
                    Files.writeString(site.resolve(files.getLast()), "changed");
                }));
    assertFalse(Files.exists(site.resolve("bay/new.ae")));
    assertFalse(Files.exists(site.resolve("bay/data/sample.bin")));
    assertFalse(Files.exists(pending));
    assertFalse(proposal.canUndoSolve());
  }

  @Test
  void theSurveyGuardIsRequiredExactlyOnceAndLast() throws IOException {
    survey("bay/new.ae");
    var guard = changes.removeLast();
    assertThrows(IllegalArgumentException.class, this::surveyRequest);
    changes.addFirst(guard);
    assertThrows(IllegalArgumentException.class, this::surveyRequest);
    changes.add(guard);
    assertThrows(IllegalArgumentException.class, this::surveyRequest);
    changes.removeFirst();
    changes.addFirst(table);
    assertThrows(IllegalArgumentException.class, this::surveyRequest);
    changes.removeFirst();
    changes.set(
        2,
        Map.of("kind", "surveyGuard", "job", "c".repeat(64), "version", 1L, "fingerprint", GUARD));
    assertThrows(IllegalArgumentException.class, this::surveyRequest);
    changes.set(2, Map.of("kind", "unknown"));
    assertThrows(IllegalArgumentException.class, this::surveyRequest);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"world.ae", "bay/assembly.ae", "other/new.ae", "bay/data/new.ae", "bay/site.ae"})
  void aWorldSurveyCannotWriteHeadersOrForeignDesigns(String path) throws IOException {
    survey(path);
    assertThrows(IOException.class, () -> SolverOffer.decode(world, surveyRequest()));
  }

  @Test
  void theSurveyCannotMixWithSolvesOrNameAnotherJobOrPrivateData() throws IOException {
    var solve = request();
    survey("bay/new.ae");
    var survey = surveyRequest();
    assertThrows(IOException.class, () -> SolverOffer.decodeSet(world, List.of(solve, survey)));
    assertThrows(IOException.class, () -> SolverOffer.decode(site, survey));
    var data = new LinkedHashMap<>(Json.object(changes.getFirst()));
    changes.set(0, data);
    for (var destination :
        List.of(
            "other/data/sample.bin",
            "bay/data/solved/front.shape",
            "bay/data/stores/notes/a",
            "bay/data/solved",
            "bay/data/stores",
            ".ae-world/sample.bin")) {
      data.put("newUri", uri(destination));
      assertThrows(IOException.class, () -> SolverOffer.decode(world, surveyRequest()));
    }
    data.put("newUri", uri("bay/data/sample.bin"));
    data.put("oldUri", uri(JOBS + "c".repeat(64) + "/data-0"));
    assertThrows(IOException.class, () -> SolverOffer.decode(world, surveyRequest()));
    data.put("oldUri", uri(files.getFirst()));
    changes.addFirst(data);
    assertThrows(IOException.class, () -> SolverOffer.decode(world, surveyRequest()));
  }

  @Test
  void aRefusedSurveyKeepsItsOfferAndWritesNothing() throws IOException {
    survey("bay/new.ae");
    var request = surveyRequest();
    var engine = site.resolve("ae");
    var approval = Files.readString(engine);
    Files.writeString(
        engine,
        """
        #!/bin/sh
        cat > request
        printf '%s\\n' '{"event":"refused","reason":"The survey changed."}'
        exit 1
        """);
    assertThrows(IOException.class, () -> acceptance.accept(request, this));
    assertFalse(Files.exists(site.resolve("bay/data/sample.bin")));
    assertFalse(Files.exists(site.resolve("bay/new.ae")));
    assertFalse(proposal.canUndoSolve());
    Files.writeString(engine, approval);
    acceptance.accept(request, this);
    assertTrue(proposal.canUndoSolve());
  }

  @Test
  void changedStagedBytesAndOutsideEditsRefuseTheWholeSurvey() throws IOException {
    survey("bay/new.ae");
    var request = surveyRequest();
    var staged = site.resolve(files.getFirst());
    var original = Files.readAllBytes(staged);
    Files.writeString(staged, "changed");
    assertThrows(IOException.class, () -> acceptance.accept(request, this));
    var design = site.resolve("bay/new.ae");
    var data = site.resolve("bay/data/sample.bin");
    assertFalse(Files.exists(design));
    assertFalse(Files.exists(data));
    Files.write(staged, original);
    acceptance.accept(request, this);
    Files.writeString(design, "outside edit");
    assertThrows(IOException.class, proposal::undoSolve);
    assertTrue(Files.exists(data));
    assertEquals("outside edit", Files.readString(design));
  }

  private StaleSolveEvents.Outcome review(String second) {
    var events = new ArrayList<String>();
    events.add(Json.encode(Map.of("event", "started", "command", "solve", "stale", true)));
    for (var job : List.of(JOB, "c".repeat(64)))
      events.add(
          Json.encode(
              Map.of(
                  "event",
                  "job",
                  "element",
                  "bay.front",
                  "component",
                  "test",
                  "solver",
                  "test",
                  "job",
                  job)));
    events.add(
        Json.encode(Map.of("event", "finished", "review", List.of(wire(), Json.parse(second)))));
    return StaleSolveEvents.parse(String.join("\n", events) + "\n", 0);
  }

  @Test
  void theSecondJobMustStageItsOwnMatchingCopy() throws IOException {
    var second = "c".repeat(64);
    var path = site.resolve(JOBS + second + "/bindings.json");
    Files.createDirectories(path.getParent());
    Files.writeString(path, "{}");
    var raw = Json.encode(wire()).replace(JOB, second).replace("front", "back");
    var result = JobClient.Result.ofStandalone(Json.parse(raw));
    var binding = new JobClient.Binding("bay/back.ae", "bay.back", Set.of("shape"));
    var requests =
        List.of(request(), new SolverOffer.Request(second, "test.component", binding, result));
    assertEquals(2, SolverOffer.decodeSet(world, requests).size());
    Files.writeString(path, "{}\n");
    assertThrows(IOException.class, () -> SolverOffer.decodeSet(world, requests));
  }

  @Test
  void everyMemberMustAgreeOnTheDestinationAndBothFingerprints() {
    var second = Json.encode(wire()).replace(JOB, "c".repeat(64));
    assertInstanceOf(StaleSolveEvents.ReviewSet.class, review(second));
    assertInstanceOf(
        StaleSolveEvents.Invalid.class, review(second.replace("bay.json", "other.json")));
    assertInstanceOf(StaleSolveEvents.Invalid.class, review(second.replace(HASH, GUARD)));
    table.put("previousFingerprint", HASH);
    assertInstanceOf(StaleSolveEvents.Invalid.class, review(second));
  }
}
