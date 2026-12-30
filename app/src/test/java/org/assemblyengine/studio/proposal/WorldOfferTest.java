package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.GuardedReview;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WorldOfferTest {
  private static final String JOB = "a".repeat(64);
  private static final String GUARD = "sha256:" + "b".repeat(64);
  private static final String TABLE = ".ae-world/bindings/bay.json";
  private static final String JOBS = ".ae-world/jobs/";
  private static final String HASH = StoreDisk.hash(new byte[] {'{', '}'});

  @TempDir Path site;
  private WorldFormat world;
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
        JOB, "test.component", binding, JobClient.Result.ofStandalone(wire()));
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
