package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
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
    return Map.of();
  }

  @Override
  public SolverAcceptance.Buffer buffer(Path design) {
    return null;
  }

  @Override
  public boolean current() {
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
    assertThrows(IOException.class, () -> Proposal.open(root, wrong));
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
    assertThrows(IOException.class, () -> Proposal.open(root, world));
    assertEquals("outside", Files.readString(target));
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
    assertTrue(failure.getMessage().contains(input));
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
  void aConvertedWorldWithAnOldJournalRefusesBeforeCreatingALockOrReplayingIt() throws IOException {
    var old = Files.createDirectories(site.resolve(SolverAcceptance.PENDING));
    Files.writeString(old.resolve("manifest"), "unreadable");
    var failure =
        assertThrows(IOException.class, () -> Proposal.open(site.resolve("history"), world));
    assertTrue(failure.getMessage().contains(SolverAcceptance.PENDING.toString()));
    assertThrows(IOException.class, () -> Proposal.open(site.resolve("history"), site));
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
