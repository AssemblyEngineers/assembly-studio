package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.cli.CheckSolve;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.JobClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Run the real acceptance transaction and CLI transport with a small stand-in for the Engine.
@Timeout(20)
class GuardedAcceptanceTest implements SolverAcceptance.Host {
  private static final String FINGERPRINT = "sha256:" + "d".repeat(64);
  private static final String APPROVAL =
      "{\"event\":\"approved\",\"fingerprint\":\"" + FINGERPRINT + "\"}";

  @TempDir Path temp;
  private Path site;
  private Invocation check;
  private SolverAcceptance acceptance;
  private final Map<String, SolverAcceptance.Buffer> buffers = new LinkedHashMap<>();
  private int accepted;
  private boolean savedFiles;
  private Proposal proposal;

  @BeforeEach
  void prepare() throws IOException {
    site = Files.createDirectory(temp.resolve("site")).toRealPath();
    var engine = new Engine(temp.resolve("ae"));
    var solve = StaleSolve.invocation(engine.executable(), site, "12", "34", null).with(engine);
    check = CheckSolve.forBatch(solve);
    acceptance = new SolverAcceptance(site);
    launcher("printf '%s\\n' '" + APPROVAL + "'");
  }

  private void launcher(String verdict) throws IOException {
    var executable = check.executable();
    Files.writeString(
        executable,
        """
        #!/bin/sh
        set -eu
        test "$*" = "--json check-solve --snapshot 12 --registry 34"
        test ! -e ../request
        cat > ../request
        """
            + verdict
            + "\n");
    assertTrue(executable.toFile().setExecutable(true));
  }

  private SolverOffer.Request offer(String name, String id, boolean guarded) throws IOException {
    return offer(name, id, guarded, false);
  }

  private SolverOffer.Request offer(String name, String id, boolean guarded, boolean withStore)
      throws IOException {
    var job = id.repeat(64);
    var design = site.resolve(name + ".ae");
    Files.writeString(design, "design");
    var path = ".ae/jobs/" + job + "/";
    var source = site.resolve(path + "solution");
    Files.createDirectories(source.getParent());
    Files.writeString(source, "answer");
    var solved = new LinkedHashMap<String, Object>();
    solved.put("kind", "solvedFile");
    solved.put("oldUri", source.toUri().toString());
    solved.put("newUri", site.resolve("data/solved/" + name + ".answer").toUri().toString());
    solved.put("designUri", design.toUri().toString());
    solved.put("designFingerprint", StoreDisk.hash(Files.readAllBytes(design)));
    solved.put("previousFingerprint", null);
    solved.put("solutionFingerprint", StoreDisk.hash(Files.readAllBytes(source)));
    solved.put("version", null);
    var changes = new java.util.ArrayList<Object>();
    changes.add(solved);
    var files = List.of(path + "solution");
    if (guarded) {
      Files.writeString(site.resolve(path + "evidence.json"), "{}");
      files = List.of(path + "evidence.json", path + "solution");
      if (withStore) {
        var staged = site.resolve(path + "store/ground.bin");
        Files.createDirectories(staged.getParent());
        Files.writeString(staged, "updated ground");
        var directory = "data/stores/test.component";
        var target = site.resolve(directory + "/ground.bin");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "previous ground");
        var entry =
            Map.of(
                "path",
                "ground.bin",
                "oldUri",
                staged.toUri().toString(),
                "newUri",
                target.toUri().toString(),
                "fingerprint",
                StoreDisk.hash(Files.readAllBytes(staged)));
        changes.add(
            Map.of(
                "kind",
                "solverStore",
                "directory",
                directory,
                "files",
                List.of(entry),
                "fingerprint",
                acceptance.capture(Path.of(directory)).fingerprint(),
                "designFingerprint",
                solved.get("designFingerprint"),
                "solutionFingerprint",
                solved.get("solutionFingerprint")));
        files = List.of(path + "evidence.json", path + "solution", path + "store/ground.bin");
      }
      changes.add(
          Map.of("kind", "solveGuard", "job", job, "version", 1L, "fingerprint", FINGERPRINT));
    }
    var wire = new LinkedHashMap<String, Object>();
    wire.put("job", job);
    wire.put("outcome", "done");
    wire.put("files", files);
    wire.put("report", Map.of("summary", "Reviewed", "stops", List.of()));
    wire.put("refused", null);
    wire.put("edit", Map.of("documentChanges", changes));
    var result = JobClient.Result.ofStandalone(wire);
    var binding = new JobClient.Binding(name + ".ae", name, Set.of("answer"));
    return new SolverOffer.Request(job, "test.component", binding, result, null, check);
  }

  @Override
  public Invocation checkInvocation() {
    return check;
  }

  @Override
  public Map<String, SolverAcceptance.Buffer> openBuffers() {
    return Map.copyOf(buffers);
  }

  @Override
  public SolverAcceptance.Buffer buffer(Path design) {
    return buffers.get(design.toString());
  }

  @Override
  public boolean solvedSavedFiles() {
    return savedFiles;
  }

  @Override
  public boolean current() {
    return true;
  }

  @Override
  public String checkpoint() throws IOException {
    return proposal == null ? StoreDisk.hash(new byte[0]) : proposal.checkpointBeforeSolve();
  }

  @Override
  public String guardedCheckpoint() throws IOException {
    return proposal == null ? checkpoint() : proposal.checkpointBeforeGuardedSolve();
  }

  @Override
  public void guardedCommitted() throws IOException {
    if (proposal != null) proposal.keepGuardedCheckpoint();
  }

  @Override
  public void checkpointRolledBack(String before) throws IOException {
    if (proposal != null) proposal.checkpointRolledBack(before);
  }

  @Override
  public void checkpointAccepted(List<SolverOffer> offers) throws IOException {
    if (proposal != null) proposal.checkpointAcceptedSolve(offers);
    accepted++;
  }

  @Test
  void aWorldTableCannotBeDroppedByTheLegacyPublisher() throws IOException {
    var first = offer("first", "a", true);
    var wire = new LinkedHashMap<>(Json.object(Json.parse(first.result().guardedResult())));
    var changes =
        new java.util.ArrayList<>(Json.array(Json.object(wire.get("edit")).get("documentChanges")));
    var folder = ".ae-world/jobs/" + first.job() + "/";
    changes.add(
        1,
        Map.of(
            "kind",
            "solutionBindings",
            "oldUri",
            site.resolve(folder + "bindings.json").toUri().toString(),
            "newUri",
            site.resolve(".ae-world/bindings/bay.json").toUri().toString(),
            "previousFingerprint",
            FINGERPRINT,
            "fingerprint",
            FINGERPRINT));
    wire.put("edit", Map.of("documentChanges", changes));
    wire.put(
        "files", List.of(folder + "bindings.json", folder + "evidence.json", folder + "solution"));
    var result = JobClient.Result.ofStandalone(wire);
    var world =
        new SolverOffer.Request(
            first.job(), first.component(), first.binding(), result, null, check);
    var error =
        assertThrows(IOException.class, () -> acceptance.acceptSet(List.of(first, world), this));
    assertTrue(error.getMessage().contains("solution bindings"));
    assertFalse(Files.exists(site.resolve("data/solved/first.answer")));
    assertFalse(Files.exists(temp.resolve("request")));
    assertEquals(0, accepted);
  }

  @Test
  void aWholeSetUsesOneCheckWithAllOriginalResultsAndOpenText() throws IOException {
    var first = offer("first", "a", true);
    var second = offer("second", "b", true);
    buffers.put("new.ae", new SolverAcceptance.Buffer("unsaved \n𐌰", 3L));
    buffers.put("kits/path.aekit", new SolverAcceptance.Buffer("a".repeat(150000), 4L));
    acceptance.acceptSet(List.of(first, second), this);
    var request = Json.object(Json.read(temp.resolve("request")));
    assertEquals(
        List.of(
            Json.parse(first.result().guardedResult()),
            Json.parse(second.result().guardedResult())),
        request.get("offers"));
    assertEquals(
        Map.of(
            "new.ae",
            Map.of("version", 3L, "text", "unsaved \n𐌰"),
            "kits/path.aekit",
            Map.of("version", 4L, "text", "a".repeat(150000))),
        request.get("open"));
    assertEquals(1, accepted);
    assertEquals("answer", Files.readString(site.resolve("data/solved/first.answer")));
    assertEquals("answer", Files.readString(site.resolve("data/solved/second.answer")));
  }

  @ParameterizedTest
  @CsvSource({"east,first unused name east is taken", "oak,oak already covers the gap"})
  void newDesignFilesRefuseTheWholeSet(String name, String conflict) throws IOException {
    var first = offer("first", "a", true);
    var second = offer("second", "b", true);
    var added = site.resolve(name + ".ae");
    var reason = "solve second again. " + conflict;
    launcher(
        "test -f "
            + name
            + ".ae\nprintf '%s\\n' '"
            + Json.encode(Map.of("event", "refused", "reason", reason))
            + "'\nexit 1");
    Files.writeString(added, "intervening edit");
    var error =
        assertThrows(
            IOException.class,
            () -> acceptance.acceptAll(List.of(first, second), this, step -> {}));
    assertTrue(error.getMessage().contains(reason), error.getMessage());
    assertTrue(error.getMessage().contains("Solve again."));
    assertEquals("intervening edit", Files.readString(added));
    assertUnchanged();
  }

  private void assertUnchanged() {
    assertEquals(0, accepted);
    assertFalse(Files.exists(site.resolve("data/solved")));
    assertFalse(Files.exists(site.resolve(SolverAcceptance.PENDING)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"wrong", "missing", "duplicate", "failure", "unsupported", "noEvidence", "array"})
  void onlyAnExactSuccessfulApprovalCanWrite(String mode) throws IOException {
    var request = offer("first", "a", true);
    var approval = "printf '%s\\n' '" + APPROVAL + "'";
    launcher(
        switch (mode) {
          case "wrong" -> approval.replace(FINGERPRINT, "sha256:" + "e".repeat(64));
          case "missing" -> "exit 0";
          case "duplicate" -> approval + "\n" + approval;
          case "failure" -> approval + "\nexit 1";
          case "unsupported" -> "exit 2";
          case "array" -> "printf '[]\\n'";
          case "noEvidence" -> "test -f .ae/jobs/" + "a".repeat(64) + "/evidence.json\n" + approval;
          default -> throw new IllegalArgumentException(mode);
        });
    if (mode.equals("noEvidence"))
      Files.delete(site.resolve(".ae/jobs/" + "a".repeat(64) + "/evidence.json"));
    var error = assertThrows(IOException.class, () -> acceptance.accept(request, this));
    assertTrue(error.getMessage().contains("Solve again"), error.getMessage());
    assertUnchanged();
  }

  @Test
  void refusingTheNextReviewPreservesUndoAcrossReopening() throws IOException {
    var root = temp.resolve("checkpoints");
    var prior = offer("first", "a", false);
    var next = offer("second", "b", true);
    proposal = Proposal.open(root, site);
    acceptance.accept(prior, this);
    assertTrue(proposal.canUndoSolve());
    launcher("printf '%s\\n' '{\"event\":\"refused\",\"reason\":\"east is taken\"}'\nexit 1");
    assertThrows(IOException.class, () -> acceptance.accept(next, this));
    assertTrue(proposal.canUndoSolve());
    var reopened = Proposal.open(root, site);
    assertTrue(reopened.canUndoSolve());
    reopened.undoSolve();
    assertFalse(Files.exists(site.resolve("data/solved/first.answer")));
    assertFalse(Files.exists(site.resolve("data/solved/second.answer")));
  }

  @Test
  void aCompetingNameDuringApprovalRefusesBeforeCheckpointing() throws IOException {
    var request = offer("first", "a", true);
    launcher("printf 'competing name' > east.ae\nprintf '%s\\n' '" + APPROVAL + "'");
    var error = assertThrows(IOException.class, () -> acceptance.accept(request, this));
    assertTrue(error.getMessage().contains("east.ae"), error.getMessage());
    assertEquals("competing name", Files.readString(site.resolve("east.ae")));
    assertUnchanged();
  }

  @ParameterizedTest
  @ValueSource(strings = {"synced", "checkpointed"})
  void aLateRefusalPreservesTheEarlierUndoAcrossReopening(String conflict) throws IOException {
    var prior = offer("first", "a", false);
    var next = offer("second", "b", true);
    var root = temp.resolve("checkpoints");
    proposal = Proposal.open(root, site);
    acceptance.accept(prior, this);
    assertThrows(
        IOException.class,
        () ->
            acceptance.accept(
                next,
                this,
                step -> {
                  if (step.equals(conflict))
                    check = CheckSolve.invocation(check.engine(), site, "12", "35");
                }));
    assertTrue(proposal.canUndoSolve());
    var reopened = Proposal.open(root, site);
    assertTrue(reopened.canUndoSolve());
    reopened.undoSolve();
    assertFalse(Files.exists(site.resolve("data/solved/first.answer")));
    assertFalse(Files.exists(site.resolve("data/solved/second.answer")));
  }

  @Test
  void failureAfterPublishingTheFirstApprovedJobRollsBackTheWholeSet() throws IOException {
    var prior = offer("prior", "c", false);
    var first = offer("first", "a", true, true);
    var second = offer("second", "b", true);
    var root = temp.resolve("checkpoints");
    proposal = Proposal.open(root, site);
    acceptance.accept(prior, this);

    var solved = site.resolve("data/solved");
    var store = Path.of("data/stores/test.component/ground.bin");
    var failure = new IOException("Publication interrupted");
    var error =
        assertThrows(
            IOException.class,
            () ->
                acceptance.acceptAll(
                    List.of(first, second),
                    this,
                    step -> {
                      if (step.equals(store.toString())) {
                        assertEquals("answer", Files.readString(solved.resolve("first.answer")));
                        assertEquals("updated ground", Files.readString(site.resolve(store)));
                        assertFalse(Files.exists(solved.resolve("second.answer")));
                        throw failure;
                      }
                    }));
    assertEquals(failure, error);
    assertEquals(1, accepted);
    assertFalse(Files.exists(solved.resolve("first.answer")));
    assertFalse(Files.exists(solved.resolve("second.answer")));
    assertEquals("previous ground", Files.readString(site.resolve(store)));
    assertFalse(Files.exists(site.resolve(SolverAcceptance.PENDING)));
    assertEquals("answer", Files.readString(solved.resolve("prior.answer")));
    var reopened = Proposal.open(root, site);
    assertTrue(reopened.canUndoSolve());
    reopened.undoSolve();
    assertFalse(Files.exists(solved.resolve("prior.answer")));
  }

  @Test
  void anApprovedGuardReplacesThePreviousUndoOnlyAtCommit() throws IOException {
    var prior = offer("first", "a", false);
    var next = offer("second", "b", true);
    var root = temp.resolve("checkpoints");
    proposal = Proposal.open(root, site);
    acceptance.accept(prior, this);
    acceptance.accept(next, this);
    var reopened = Proposal.open(root, site);
    assertTrue(reopened.canUndoSolve());
    reopened.undoSolve();
    assertTrue(Files.exists(site.resolve("data/solved/first.answer")));
    assertFalse(Files.exists(site.resolve("data/solved/second.answer")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "data/stores/test.component/ground",
        "ae.lock",
        ".ae/registry/34.json",
        ".ae/snapshots/12.json",
        "data/solved/other.answer",
        ".ae/jobs/evidence"
      })
  void aChangedInputAtPublicationRefusesTheWholeReview(String name) throws IOException {
    var request = offer("first", "a", true);
    var input =
        site.resolve(
            name.equals(".ae/jobs/evidence")
                ? ".ae/jobs/" + request.job() + "/evidence.json"
                : name);
    Files.createDirectories(input.getParent());
    Files.writeString(input, "before");
    assertThrows(
        IOException.class,
        () ->
            acceptance.accept(
                request,
                this,
                step -> {
                  if (step.equals("staged")) Files.writeString(input, "other writer");
                }));
    assertEquals("other writer", Files.readString(input));
    assertEquals(0, accepted);
    assertFalse(Files.exists(site.resolve("data/solved/first.answer")));
    assertFalse(Files.exists(site.resolve(SolverAcceptance.PENDING)));
  }

  @Test
  void competingDestinationsDuringStagingStayUntouched() throws IOException {
    var request = offer("first", "a", true, true);
    var solved = site.resolve("data/solved/first.answer");
    var store = site.resolve("data/stores/test.component/ground.bin");
    assertThrows(
        IOException.class,
        () ->
            acceptance.accept(
                request,
                this,
                step -> {
                  if (step.equals("staged")) {
                    Files.createDirectories(solved.getParent());
                    Files.writeString(solved, "other answer");
                    Files.writeString(store, "other ground");
                  }
                }));
    assertEquals("other answer", Files.readString(solved));
    assertEquals("other ground", Files.readString(store));
    assertEquals(0, accepted);
    assertFalse(Files.exists(site.resolve(SolverAcceptance.PENDING)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/solved/first.answer", "data/stores/test.component/ground.bin"})
  void recoveryKeepsForeignBytesAfterPublication(String path) throws IOException {
    var request = offer("first", "a", true, true);
    var target = site.resolve(path);
    var failure =
        assertThrows(
            IOException.class,
            () ->
                acceptance.accept(
                    request,
                    this,
                    step -> {
                      if (step.equals("synced")) Files.writeString(target, "other writer");
                    }));
    assertTrue(failure.getMessage().contains(path), failure.getMessage());
    assertEquals("other writer", Files.readString(target));
    assertEquals(0, accepted);
    assertTrue(Files.exists(site.resolve(SolverAcceptance.PENDING)));
    assertThrows(
        IOException.class, () -> new SolverAcceptance(site).recover(this::checkpointRolledBack));
    assertEquals("other writer", Files.readString(target));
  }

  @Test
  void changingTheSelectionDuringPublicationRollsBackTheWrite() throws IOException {
    var request = offer("first", "a", true);
    assertThrows(
        IOException.class,
        () ->
            acceptance.accept(
                request,
                this,
                step -> {
                  if (step.equals("synced"))
                    check = CheckSolve.invocation(check.engine(), site, "12", "35");
                }));
    assertUnchanged();
  }

  @Test
  void aMixedSetAndAChangedSelectionCannotUseAnApproval() throws IOException {
    var first = offer("first", "a", true);
    var second = offer("second", "b", false);
    assertThrows(IOException.class, () -> acceptance.acceptSet(List.of(first, second), this));
    check = CheckSolve.invocation(check.engine(), site, "12", "35");
    assertThrows(IOException.class, () -> acceptance.accept(first, this));
    assertFalse(Files.exists(temp.resolve("request")));
    assertUnchanged();
  }

  @Test
  void aSingleOfferIsCheckedAgainAtAcceptance() throws IOException {
    var offer = offer("first", "a", true);
    acceptance.inspect(offer, () -> true, this::checkpointRolledBack);
    assertFalse(Files.exists(temp.resolve("request")));
    acceptance.accept(offer, this);
    assertEquals(1, accepted);
    assertEquals("answer", Files.readString(site.resolve("data/solved/first.answer")));
  }

  @Test
  void staleVersionsAndUnverifiableOpenTextCannotBeApproved() throws IOException {
    var offer = offer("first", "a", true);
    buffers.put("first.ae", new SolverAcceptance.Buffer("design", 4L));
    assertThrows(IOException.class, () -> acceptance.accept(offer, this));
    buffers.clear();
    buffers.put("new.ae", new SolverAcceptance.Buffer("new text", null));
    assertThrows(IOException.class, () -> acceptance.accept(offer, this));
    assertFalse(Files.exists(temp.resolve("request")));
    assertUnchanged();
  }

  // Plants: sending every open text, whose version the offers of a set solved from the saved files
  // can't name; leaving out the unsaved text too, which the Engine then never sees.
  @Test
  void aSetOfSavedFilesSendsOnlyTheOpenTextThatIsNotSaved() throws IOException {
    savedFiles = true;
    var first = offer("first", "a", true);
    var second = offer("second", "b", true);
    buffers.put(
        "first.ae", new SolverAcceptance.Buffer(Files.readString(site.resolve("first.ae")), 4L));
    Files.writeString(site.resolve("other.ae"), "saved");
    buffers.put("other.ae", new SolverAcceptance.Buffer("unsaved", 5L));
    buffers.put("new.ae", new SolverAcceptance.Buffer("never saved", 6L));
    acceptance.acceptSet(List.of(first, second), this);
    assertEquals(
        Map.of(
            "other.ae",
            Map.of("version", 5L, "text", "unsaved"),
            "new.ae",
            Map.of("version", 6L, "text", "never saved")),
        Json.object(Json.read(temp.resolve("request"))).get("open"));
    assertEquals(1, accepted);
  }

  @Test
  void theOpenTextOfADeletedFileIsStillSent() throws IOException {
    savedFiles = true;
    var first = offer("first", "a", true);
    var other = site.resolve("other.ae");
    Files.writeString(other, "saved");
    Files.delete(other);
    buffers.put("other.ae", new SolverAcceptance.Buffer("saved", 5L));
    acceptance.acceptSet(List.of(first), this);
    assertEquals(
        Map.of("other.ae", Map.of("version", 5L, "text", "saved")),
        Json.object(Json.read(temp.resolve("request"))).get("open"));
  }

  // Plants: comparing the tab with the disk only once, before the Engine reads the same file.
  @Test
  void aDesignThatChangesOnDiskDuringTheCheckRefusesASetOfSavedFiles() throws IOException {
    savedFiles = true;
    var first = offer("first", "a", true);
    var design = site.resolve("first.ae");
    buffers.put("first.ae", new SolverAcceptance.Buffer(Files.readString(design), 4L));
    launcher("printf 'changed' > '" + design + "'\nprintf '%s\\n' '" + APPROVAL + "'");
    assertThrows(IOException.class, () -> acceptance.acceptSet(List.of(first), this));
    assertFalse(Files.exists(site.resolve("data/solved/first.answer")));
    assertEquals(0, accepted);
  }

  @Test
  void aSetOfSavedFilesIsRefusedWhileItsOwnDesignHasUnsavedText() throws IOException {
    savedFiles = true;
    var first = offer("first", "a", true);
    buffers.put("first.ae", new SolverAcceptance.Buffer("unsaved", 4L));
    assertThrows(IOException.class, () -> acceptance.acceptSet(List.of(first), this));
    assertUnchanged();
  }

  @Test
  void unguardedOffersNeverCallTheNewCommand() throws IOException {
    acceptance.accept(offer("first", "a", false), this);
    assertEquals(1, accepted);
    assertFalse(Files.exists(temp.resolve("request")));
  }
}
