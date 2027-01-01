package org.assemblyengine.studio.proposal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.StaleSetSite;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MalformedReply;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SolverAcceptanceTest {
  private static final String JOB = "a".repeat(64);
  private static final String COMPONENT = "org.example.solver";
  private static final String SOLUTION = ".ae/jobs/" + JOB + "/solution";
  private static final String COMPANION = ".ae/jobs/" + JOB + "/store/ground.bin";
  private static final String DATA = "data/solved/hill.answer";
  private static final String STORE = "data/stores/" + COMPONENT;
  private static final String GROUND = STORE + "/ground.bin";
  private static final JobClient.Binding BINDING =
      new JobClient.Binding("design.ae", "hill", Set.of("answer"));
  @TempDir Path temp;
  private Path site;
  private Proposal proposal;
  private SolverAcceptance accept;
  private SolverOffer.Request offer;
  private SolverAcceptance.Buffer buffer;
  private boolean retired;
  private int checkpoints;
  private String editDuringCheckpoint;
  private boolean savedSolve;
  private final SolverAcceptance.Host host =
      new SolverAcceptance.Host() {
        public boolean current() {
          return !retired;
        }

        public SolverAcceptance.Buffer buffer(Path path) {
          assertEquals(Path.of("design.ae"), path);
          return buffer;
        }

        public boolean solvedSavedFiles() {
          return savedSolve;
        }

        public String checkpoint() throws IOException {
          checkpoints++;
          var before = proposal.checkpointBeforeSolve();
          if (editDuringCheckpoint != null) put("design.ae", editDuringCheckpoint);
          return before;
        }

        public void checkpointRolledBack(String before) throws IOException {
          proposal.checkpointRolledBack(before);
        }

        public void checkpointAccepted(List<SolverOffer> accepted) throws IOException {
          proposal.checkpointAcceptedSolve(accepted);
          checkpoints++;
        }
      };

  @BeforeEach
  void prepare() throws Exception {
    site = Files.createDirectory(temp.resolve("site")).toRealPath();
    put("design.ae", "old design");
    put(SOLUTION, "new solved");
    put(COMPANION, "new store");
    put(GROUND, "old store");
    put(SolverAcceptance.LOCK.toString(), "");
    put("data/unrelated.bin", "leave alone");
    proposal = Proposal.open(temp.resolve("checkpoints"), site);
    accept = new SolverAcceptance(site);
  }

  private void put(String path, String text) throws IOException {
    var file = site.resolve(path);
    if (text == null) {
      Files.deleteIfExists(file);
      return;
    }
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private static String hash(String text) {
    return StoreDisk.hash(text.getBytes(UTF_8));
  }

  static Stream<Arguments> traces() throws IOException {
    try (var input =
            SolverAcceptanceTest.class.getResourceAsStream(
                "/contracts/solver-private-store-acceptance.jsonl");
        var reader =
            new BufferedReader(new InputStreamReader(Objects.requireNonNull(input), UTF_8))) {
      return reader
          .lines()
          .map(Json::parse)
          .map(Json::object)
          .map(row -> Arguments.of(row.get("id"), row))
          .toList()
          .stream();
    }
  }

  private static List<Map<String, Object>> companions(Map<String, Object> row) {
    if (row.containsKey("companions"))
      return Json.array(row.get("companions")).stream().map(Json::object).toList();
    var file = new HashMap<>(row);
    file.putIfAbsent("path", "ground.bin");
    file.put("bytes", "new store");
    return List.of(file);
  }

  private static String staged(String path) {
    return ".ae/jobs/" + JOB + "/store/" + path;
  }

  private String uri(Map<String, Object> row, String key, String path) {
    return row.get(key) instanceof String override
        ? override.replace("file:///site/", site.toUri().toString())
        : site.resolve(path).toUri().toString();
  }

  private Map<String, Object> solvedChange(Map<String, Object> row) {
    var solved = new LinkedHashMap<String, Object>();
    solved.put("kind", "solvedFile");
    solved.put("oldUri", uri(row, "solvedSource", SOLUTION));
    solved.put("newUri", uri(row, "solvedDestination", DATA));
    solved.put("designUri", uri(row, "designUri", "design.ae"));
    solved.put(
        "version",
        row.containsKey("openBuffer")
            ? Json.object(row.get("openBuffer")).get("offeredVersion")
            : null);
    solved.put(
        "previousFingerprint",
        row.containsKey("previous") ? hash((String) row.get("previous")) : null);
    solved.put("designFingerprint", hash("old design"));
    solved.put("solutionFingerprint", hash("new solved"));
    return solved;
  }

  private SolverOffer.Request offer(Map<String, Object> row) throws IOException {
    var changes = new ArrayList<Object>();
    changes.add(solvedChange(row));
    var files = new ArrayList<String>();
    files.add(SOLUTION);
    if (!Boolean.TRUE.equals(row.get("noStore"))) {
      var companions = new ArrayList<Object>();
      for (var file : companions(row)) {
        var path = (String) file.get("path");
        files.add(staged(path));
        companions.add(
            Map.of(
                "oldUri",
                uri(file, "source", staged(path)),
                "path",
                path,
                "newUri",
                uri(file, "destination", STORE + "/" + path),
                "fingerprint",
                hash((String) file.get("bytes"))));
      }
      var captured =
          Boolean.TRUE.equals(row.get("emptyCapture"))
              ? List.of()
              : List.of(List.of("ground.bin", hash("old store")));
      changes.add(
          Map.of(
              "kind",
              "solverStore",
              "directory",
              STORE,
              "files",
              companions,
              "designFingerprint",
              hash((String) row.getOrDefault("storeDesign", "old design")),
              "solutionFingerprint",
              hash((String) row.getOrDefault("storeSolution", "new solved")),
              "fingerprint",
              row.getOrDefault("capture", hash(Json.encode(captured)))));
    }
    if (Boolean.TRUE.equals(row.get("unsupported"))) changes.add(Map.of("kind", "other"));
    var result =
        Map.of(
            "job",
            JOB,
            "outcome",
            "done",
            "files",
            files,
            "report",
            Map.of("summary", "solved", "stops", List.of()),
            "edit",
            Map.of("documentChanges", changes));
    var directory = Files.createDirectories(temp.resolve("wire"));
    Files.writeString(
        directory.resolve("job.jsonl"),
        Json.encode(
            Map.of("method", "ae/job/result", "params", Map.of("job", JOB), "result", result)));
    try {
      var reply = new JobClient(new RecordedServe(directory)).result(JOB).join();
      return new SolverOffer.Request(JOB, COMPONENT, BINDING, reply);
    } catch (CompletionException e) {
      assertInstanceOf(MalformedReply.class, e.getCause());
      return new SolverOffer.Request(JOB, COMPONENT, BINDING, null);
    }
  }

  private void arrange(Map<String, Object> row) throws Exception {
    if (Boolean.TRUE.equals(row.get("emptyCapture"))) put(GROUND, null);
    for (var file : companions(row))
      put(
          staged((String) file.get("path")),
          (String) file.getOrDefault("staged", file.get("bytes")));
    if (row.containsKey("previous")) put(DATA, (String) row.get("previous"));
    if (row.containsKey("partialData")) put(DATA, (String) row.get("partialData"));
    if (row.containsKey("pending")) {
      for (var e : Json.object(Json.object(row.get("pending")).get("files")).entrySet())
        put(SolverAcceptance.PENDING + "/" + e.getKey(), (String) e.getValue());
    }
    if (row.containsKey("openBuffer")) {
      var b = Json.object(row.get("openBuffer"));
      buffer = new SolverAcceptance.Buffer((String) b.get("text"), (Long) b.get("version"));
    }
    retired = Boolean.TRUE.equals(row.get("retired"));
    if (row.containsKey("solution")) put(SOLUTION, (String) row.get("solution"));
    if (row.containsKey("link")) link("source".equals(row.get("link")) ? COMPANION : GROUND);
    if (Boolean.TRUE.equals(row.get("solvedDestinationLink"))) {
      put(DATA, "new solved");
      link(DATA);
    }
  }

  private void link(String name) throws IOException {
    var file = site.resolve(name);
    Files.createSymbolicLink(file, Files.move(file, temp.resolve("outside")));
  }

  /// Compare the entire tree, including missing directories, untouched files and links themselves.
  private Map<String, String> snapshot() throws IOException {
    var state = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (var p : paths.toList())
        state.put(
            site.relativize(p).toString(),
            Files.isSymbolicLink(p)
                ? "link:" + Files.readSymbolicLink(p)
                : Files.isDirectory(p) ? "directory" : StoreDisk.hash(Files.readAllBytes(p)));
    }
    return state;
  }

  private static final class Crash extends Error {}

  @ParameterizedTest(name = "{0}")
  @MethodSource("traces")
  void replay(String id, Map<String, Object> row) throws Exception {
    switch ((String) row.get("phase")) {
      case "entry" -> replayEntry(row);
      case "read" -> replayRead(row);
      case "overlay" -> replayOverlay(row);
      case "accept" -> replayAcceptance(row);
      default -> throw new AssertionError("Unsupported fixture phase: " + row.get("phase"));
    }
  }

  private void replayAcceptance(Map<String, Object> row) throws Exception {
    var steps = Json.array(row.get("steps")).stream().map(String.class::cast).toList();
    var expected = Json.array(row.get("expected"));
    var outcome = (String) expected.getFirst();
    arrange(row);
    offer = offer(row);
    var listed = (String) row.get("listedDirectory");
    if (listed != null) {
      Files.delete(site.resolve(STORE));
      Files.delete(site.resolve("data/stores"));
      Files.delete(site.resolve("data/unrelated.bin"));
      Files.delete(site.resolve("data"));
      Files.createDirectories(site.resolve(listed));
    }
    for (int i = 0; i < steps.size(); i++) {
      switch (steps.get(i)) {
        case "accept" -> replayAcceptStep(steps.subList(i, steps.size()), outcome);
        case "discard" -> {
          put(SOLUTION, null);
          for (var file : companions(row)) put(staged((String) file.get("path")), null);
        }
        case "modify-design" -> put("design.ae", "external");
        case "modify-data" -> put(DATA, "external");
        case "modify-store" -> put(STORE + "/" + row.get("modifiedPath"), "external");
        case "replace-store-root" -> {
          Files.delete(site.resolve(STORE));
          put(STORE, "external");
        }
        case "restore-data" -> put(DATA, (String) row.get("previous"));
        case "recover" -> proposal = Proposal.open(temp.resolve("checkpoints"), site);
        case "undo" -> Proposal.open(temp.resolve("checkpoints"), site).undoSolve();
        case "data", "store", "compete", "sync", "commit", "crash", "fail" -> {
          /* Progress hook. */
        }
        default -> throw new AssertionError(steps.get(i));
      }
    }
    assertEquals(Json.object(expected.get(1)), acceptanceFiles(listed));
    if (listed == null)
      assertEquals("leave alone", Files.readString(site.resolve("data/unrelated.bin")));
  }

  private void replayAcceptStep(List<String> remaining, String outcome) throws IOException {
    var before = snapshot();
    SolverAcceptance.Progress trace = durable -> replayDurableStep(remaining, durable);
    if (remaining.contains("crash"))
      assertThrows(Crash.class, () -> accept.accept(offer, host, trace));
    else if (remaining.contains("fail")) {
      assertThrows(IOException.class, () -> accept.accept(offer, host, trace));
      assertEquals(before, snapshot());
    } else if (remaining.contains("commit")) {
      accept.accept(offer, host, trace);
      assertEquals(2, checkpoints);
    } else {
      int prior = checkpoints;
      var refused = assertThrows(SolverAcceptance.Refusal.class, () -> accept.accept(offer, host));
      assertEquals(outcome, refused.check.name().toLowerCase(Locale.ROOT), refused.getMessage());
      assertEquals(prior, checkpoints);
      assertEquals(before, snapshot());
    }
  }

  private void replayDurableStep(List<String> remaining, String durable) throws IOException {
    String event =
        switch (durable) {
          case "staged" -> "accept";
          case DATA -> "data";
          case "synced" -> "sync";
          case "checkpointed" -> "after checkpoint";
          case "committed" -> "commit";
          default -> {
            assertTrue(durable.startsWith(STORE + "/"), durable);
            yield "store";
          }
        };
    int at = remaining.indexOf(event);
    if (at < 0 || at + 1 == remaining.size()) return;
    switch (remaining.get(at + 1)) {
      case "compete" ->
          assertThrows(IOException.class, () -> new SolverAcceptance(site).accept(offer, host));
      case "fail" -> throw new IOException("simulated write failure");
      case "crash" -> throw new Crash();
    }
  }

  private Map<String, String> acceptanceFiles(String listed) throws IOException {
    var finalFiles = new TreeMap<String, String>();
    finalFiles.put("design.ae", Files.readString(site.resolve("design.ae")));
    if (Files.exists(site.resolve(DATA)))
      finalFiles.put(
          DATA,
          (Files.isSymbolicLink(site.resolve(DATA)) ? "link to " : "")
              + Files.readString(site.resolve(DATA)));
    if (Files.exists(site.resolve(STORE), LinkOption.NOFOLLOW_LINKS)) {
      try (var store = Files.walk(site.resolve(STORE))) {
        for (var path : store.toList()) {
          var key = site.relativize(path).toString();
          if (Files.isDirectory(path)) {
            if (!key.equals(STORE)) finalFiles.put(key + "/", "directory");
          } else finalFiles.put(key, Files.readString(path));
        }
      }
    }
    if (listed != null) {
      assertEquals("directory", snapshot().get(listed));
      finalFiles.put(listed + "/", "directory");
    }
    var pending = site.resolve(SolverAcceptance.PENDING);
    if (Files.isDirectory(pending))
      try (var list = Files.list(pending)) {
        for (var p : list.toList())
          finalFiles.put(site.relativize(p).toString(), Files.readString(p));
      }
    return finalFiles;
  }

  private void replayEntry(Map<String, Object> row) throws IOException {
    put(GROUND, null);
    var dirs = Json.array(row.get("ancestors"));
    var parent = dirs.size() == 4 ? STORE + "/hill" : STORE;
    var entry = parent + "/entry";
    if (row.get("entry").equals("directory")) Files.createDirectories(site.resolve(entry));
    else put(entry, "contents");
    if (row.get("entry").equals("link")) link(entry);
    for (int i = 0; i < dirs.size(); i++)
      if (dirs.get(i).equals("link"))
        link(site.relativize(site.resolve(parent)).subpath(0, i + 1).toString());
    if (Boolean.TRUE.equals(row.get("expected"))) assertNotNull(accept.capture(Path.of(STORE)));
    else assertThrows(IOException.class, () -> accept.capture(Path.of(STORE)));
  }

  private void replayRead(Map<String, Object> row) throws IOException {
    put(GROUND, null);
    var capture = Json.object(row.get("capture"));
    for (var entry : capture.entrySet())
      put(STORE + "/" + entry.getKey(), (String) entry.getValue());
    var snapshot = accept.capture(Path.of(STORE));
    for (var name : capture.keySet()) put(STORE + "/" + name, null);
    for (var entry : Json.object(row.get("live")).entrySet())
      put(STORE + "/" + entry.getKey(), (String) entry.getValue());
    if (row.get("read").equals("names"))
      assertEquals(row.get("expected"), List.copyOf(snapshot.hashes().keySet()));
    else {
      var expected = (String) row.get("expected");
      assertEquals(
          expected == null ? null : hash(expected), snapshot.hashes().get(row.get("name")));
    }
  }

  private static void replayOverlay(Map<String, Object> row) throws IOException {
    var sizes = new HashMap<String, Long>();
    for (int i = 0; i < (long) row.get("count"); i++)
      sizes.put("n" + i, (Long) row.get("bytesEach"));
    Json.object(row.get("writes")).forEach((path, size) -> sizes.put(path, (Long) size));
    if (Boolean.TRUE.equals(row.get("expected"))) SolverAcceptance.limits(sizes);
    else assertThrows(IOException.class, () -> SolverAcceptance.limits(sizes));
  }

  @Test
  void goldenTerminalOfferReplacesExactlyTheFilesFromTheFixture() throws Exception {
    String job = "0123456789abcdef".repeat(4);
    String input = ".ae/jobs/" + job + "/";
    put("design.ae", "fixture design");
    put(input + "solution", "fixture envelope");
    put(STORE + "/index", "");
    put(GROUND, "old");
    put(STORE + "/rail/ground.bin", "old owned");
    var writes = Map.of("rail/ground.bin", "new", "ground.bin", "replacement", "a.bin", "");
    for (var e : writes.entrySet()) put(input + "store/" + e.getKey(), e.getValue());
    // The demo records the terminal event's result; only the local file URI root changes.
    var recording =
        new RecordedServe(Path.of(System.getProperty("studio.root", "."), "demo/serve"));
    var json = recording.request("ae/job/result", Map.of("job", job)).join();
    var wire = Files.createDirectories(temp.resolve("golden"));
    Files.writeString(
        wire.resolve("job.jsonl"),
        Json.encode(Map.of("method", "ae/job/result", "params", Map.of("job", job), "result", json))
            .replace("file:///site/", site.toUri() + "./"));
    var result = new JobClient(new RecordedServe(wire)).result(job).join();
    var alias = Files.createSymbolicLink(temp.resolve("alias"), site);
    offer =
        new SolverOffer.Request(
            job, COMPONENT, new JobClient.Binding("design.ae", "rail", Set.of("answer")), result);
    new SolverAcceptance(alias).accept(offer, host);
    assertEquals("fixture envelope", Files.readString(site.resolve("data/solved/rail.answer")));
    try (var saved = Files.list(site.resolve(STORE))) {
      assertEquals(
          List.of("a.bin", "ground.bin", "index", "rail"),
          saved.map(p -> p.getFileName().toString()).sorted().toList());
    }
    for (var e : writes.entrySet())
      assertEquals(e.getValue(), Files.readString(site.resolve(STORE).resolve(e.getKey())));
    assertEquals("", Files.readString(site.resolve(STORE + "/index")));
    assertEquals("fixture design", Files.readString(site.resolve("design.ae")));
    assertEquals("leave alone", Files.readString(site.resolve("data/unrelated.bin")));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void undoRestoresPresenceOrAbsenceOfTheOwnedDirectory(boolean existed) throws Exception {
    String path = "hill/ground.bin";
    var owner = site.resolve(STORE + "/hill");
    if (existed) Files.createDirectory(owner);
    Files.createDirectory(site.resolve(STORE + "/other"));
    var capture = accept.capture(Path.of(STORE));
    var expected = new ArrayList<Object>();
    expected.add(List.of("ground.bin", hash("old store")));
    if (existed) expected.add(Arrays.asList("hill/", null));
    expected.add(Arrays.asList("other/", null));
    assertEquals(hash(Json.encode(expected)), capture.fingerprint());
    put(staged(path), "new store");
    offer = offer(Map.of("path", path, "capture", capture.fingerprint()));
    accept.accept(offer, host);
    assertEquals("new store", Files.readString(owner.resolve("ground.bin")));
    var reopened = Proposal.open(temp.resolve("checkpoints"), site);
    put("design.ae", "builder saved after accepting");
    reopened.undoSolve();
    assertEquals("builder saved after accepting", Files.readString(site.resolve("design.ae")));
    assertFalse(Files.exists(owner.resolve("ground.bin")));
    assertEquals(existed, Files.isDirectory(owner));
    assertTrue(Files.isDirectory(site.resolve(STORE + "/other")));
    // The after checkpoint also restores empty owners, even with no companion at that path.
    Files.delete(site.resolve(STORE + "/other"));
    reopened.compareCheckpoint();
    reopened.reject();
    assertTrue(Files.isDirectory(site.resolve(STORE + "/other")));
    assertEquals("new store", Files.readString(owner.resolve("ground.bin")));
  }

  /// `ae solve --stale` reads the saved files, so an offer of it has no version of an open design.
  @Test
  void aSolveOfTheSavedFilesTakesAnOpenDesignOnlyWhileItHoldsThem() throws Exception {
    var request = offer(Map.of("noStore", true, "emptyCapture", true, "companions", List.of()));
    savedSolve = true;
    buffer = new SolverAcceptance.Buffer("typed since", 2L);
    var before = snapshot();
    assertEquals(
        SolverAcceptance.Check.BUFFER_MODIFIED,
        assertThrows(SolverAcceptance.Refusal.class, () -> accept.accept(request, host)).check);
    assertEquals(before, snapshot());

    buffer = new SolverAcceptance.Buffer("old design", 2L);
    accept.accept(request, host);
    assertEquals("new solved", Files.readString(site.resolve(DATA)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Data", "data/Solved", "data/Stores"})
  void aWrongCaseReservedDirectoryPrecedesTheVersionGuard(String variant) throws Exception {
    var canonical = site.resolve(variant.toLowerCase(Locale.ROOT));
    var wrongCase = site.resolve(variant);
    Files.createDirectories(canonical);
    put(GROUND, null);
    var request =
        offer(
            Map.of(
                "noStore", !variant.endsWith("Stores"),
                "emptyCapture", true,
                "companions", List.of()));
    buffer = new SolverAcceptance.Buffer("old design", 1L);
    var before = snapshot();
    assertEquals(
        SolverAcceptance.Check.VERSION_MODIFIED,
        assertThrows(SolverAcceptance.Refusal.class, () -> accept.accept(request, host)).check);
    assertEquals(before, snapshot());

    // On a case-sensitive volume, run the full host check with both entries present.
    if (!Files.exists(wrongCase)) {
      Files.createDirectory(wrongCase);
      assertReservedSpellingRefusal(request, variant);
      assertEquals("directory", snapshot().get(site.relativize(canonical).toString()));
      Files.delete(wrongCase);
    }
    var renamed = Files.move(canonical, temp.resolve("rename"));
    Files.move(renamed, wrongCase);
    assertFalse(snapshot().containsKey(site.relativize(canonical).toString()));
    assertReservedSpellingRefusal(request, variant);
  }

  private void assertReservedSpellingRefusal(SolverOffer.Request request, String variant)
      throws IOException {
    var before = snapshot();
    assertEquals("directory", before.get(variant));
    assertEquals(
        SolverAcceptance.Check.INVALID_SOURCE,
        assertThrows(SolverAcceptance.Refusal.class, () -> accept.accept(request, host)).check);
    assertEquals(
        SolverAcceptance.Check.INVALID_SOURCE,
        assertThrows(
                SolverAcceptance.Refusal.class,
                () -> accept.inspect(request, host::current, host::checkpointRolledBack))
            .check);
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  @ParameterizedTest
  @CsvSource({"data,DaTa", "data/solved,data/SoLvEd", "data/stores,data/StOrEs"})
  void theSpellingCheckRefusesBothListedNamesOnAnyVolume(String exact, String variant)
      throws IOException {
    // ZIP listings can contain both spellings regardless of the host volume's case sensitivity.
    try (var zip = FileSystems.newFileSystem(temp.resolve("names.zip"), Map.of("create", "true"))) {
      var root = zip.getPath("/");
      Files.createDirectories(root.resolve(exact));
      Files.createDirectories(root.resolve(variant));
      var expected = zip.getPath(exact);
      var failure = assertThrows(IOException.class, () -> SitePath.requireWritable(root, expected));
      assertTrue(failure.getMessage().startsWith(zip.getPath(variant).getFileName() + " "));
    }
  }

  @Test
  void nonAsciiLettersAreNotCaseVariants() {
    assertFalse(SitePath.caseVariant(Path.of("data/\u017Folved")));
    assertFalse(SitePath.caseVariant(Path.of("data/\u017Ftores")));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void onlyAnOfferWithAStoreOperationChecksItsSpelling(boolean storeOperation) throws Exception {
    put(GROUND, null);
    Files.delete(site.resolve(STORE));
    Files.delete(site.resolve("data/stores"));
    if (!storeOperation) put("data/Stores/keep", "not a dependency");
    var request =
        offer(Map.of("noStore", !storeOperation, "emptyCapture", true, "companions", List.of()));
    var expected = snapshot();
    expected.put("data/solved", "directory");
    expected.put(DATA, hash("new solved"));
    accept.accept(request, host);
    assertEquals(expected, snapshot());
    assertEquals(2, checkpoints);
  }

  @ParameterizedTest
  @ValueSource(strings = {".", "data", "data/solved", "data/stores", STORE, STORE + "/hill"})
  void unreadableOfferDirectoriesFailBeforeTheVersionGuard(String directory) throws Exception {
    Files.createDirectories(site.resolve(directory));
    if (directory.equals("data")) {
      // The same misspelling on a searchable folder normally produces a spelling refusal.
      var moved = Files.move(site.resolve("data/stores"), temp.resolve("stores"));
      Files.move(moved, site.resolve("data/STORES"));
    }
    var companions =
        directory.equals(STORE + "/hill")
            ? List.of(Map.of("path", "hill/ground.bin", "bytes", "new store"))
            : List.of();
    var request = offer(Map.of("companions", companions));
    buffer = new SolverAcceptance.Buffer("old design", 1L);
    assertUnreadableRefusal(request, directory, true, SolverAcceptance.Check.INVALID_SOURCE);
  }

  @ParameterizedTest
  @MethodSource("unreadableFiles")
  void unreadableFilesReportTheGuardThatReadsTheirBytes(String file, SolverAcceptance.Check check)
      throws Exception {
    put(DATA, "earlier");
    assertUnreadableRefusal(offer(Map.of("previous", "earlier")), file, false, check);
  }

  private static Stream<Arguments> unreadableFiles() {
    return Stream.of(
        Arguments.of("design.ae", SolverAcceptance.Check.DESIGN_MODIFIED),
        Arguments.of(DATA, SolverAcceptance.Check.DESTINATION_MODIFIED),
        Arguments.of(GROUND, SolverAcceptance.Check.STORE_MODIFIED),
        Arguments.of(SOLUTION, SolverAcceptance.Check.STAGED_MODIFIED),
        Arguments.of(COMPANION, SolverAcceptance.Check.STAGED_MODIFIED));
  }

  @Test
  void anUnreadableOwnerOutsideTheOfferFailsTheStoreFingerprint() throws Exception {
    var owner = STORE + "/other";
    Files.createDirectory(site.resolve(owner));
    assertUnreadableRefusal(offer(Map.of()), owner, true, SolverAcceptance.Check.STORE_MODIFIED);
  }

  private void assertUnreadableRefusal(
      SolverOffer.Request request, String relative, boolean folder, SolverAcceptance.Check check)
      throws IOException {
    var target = site.resolve(relative);
    assumeTrue(Files.getFileStore(target).supportsFileAttributeView("posix"));
    var before = snapshot();
    var original = Files.getPosixFilePermissions(target);
    var restricted = PosixFilePermissions.fromString(folder ? "--x------" : "---------");
    Files.setPosixFilePermissions(target, restricted);
    try {
      assumeFalse(Files.isReadable(target), "The test process can bypass file permissions.");
      var refusal =
          assertThrows(SolverAcceptance.Refusal.class, () -> accept.accept(request, host));
      assertEquals(check, refusal.check);
      var location = relative.equals(".") ? "the site folder" : relative;
      var kind = folder ? "folder" : "file";
      assertEquals(
          "Studio can’t read "
              + location
              + ". Check the "
              + kind
              + "'s permissions, then solve again.",
          refusal.getMessage());
      assertEquals(restricted, Files.getPosixFilePermissions(target));
    } finally {
      Files.setPosixFilePermissions(target, original);
    }
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  @Test
  void anEmptyOwnerAddedAfterASolveSupersedesTheOffer() throws Exception {
    offer = offer(Map.of());
    Files.createDirectory(site.resolve(STORE + "/other"));
    var before = snapshot();
    assertThrows(IOException.class, () -> accept.accept(offer, host));
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void recoveryUnwindsCreatedOwnersAndPreservesExistingEmptyOwners(boolean existed)
      throws Exception {
    String path = "hill/ground.bin";
    var owner = site.resolve(STORE + "/hill");
    if (existed) Files.createDirectory(owner);
    put(staged(path), "new store");
    offer = offer(Map.of("path", path, "capture", accept.capture(Path.of(STORE)).fingerprint()));
    var before = snapshot();
    assertThrows(
        Crash.class,
        () ->
            accept.accept(
                offer,
                host,
                step -> {
                  if (step.equals(STORE + "/" + path)) throw new Crash();
                }));
    put("design.ae", "builder saved before recovery");
    before.put("design.ae", hash("builder saved before recovery"));
    Proposal.open(temp.resolve("checkpoints"), site);
    assertEquals(before, snapshot());
  }

  @Test
  void anEditWhileCheckpointingRefusesPublicationAndPreservesTheEdit() throws Exception {
    put(DATA, "earlier solution");
    var request = offer(Map.of("previous", "earlier solution"));
    var expected = snapshot();
    editDuringCheckpoint = "builder saved while checkpointing";
    expected.put("design.ae", hash(editDuringCheckpoint));

    var steps = new ArrayList<String>();
    var refusal =
        assertThrows(
            SolverAcceptance.Refusal.class, () -> accept.accept(request, host, steps::add));
    assertEquals(SolverAcceptance.Check.DESIGN_MODIFIED, refusal.check);
    assertTrue(steps.isEmpty(), "no pending transaction was published");
    assertEquals(1, checkpoints);
    assertEquals(expected, snapshot());
    assertFalse(Proposal.open(temp.resolve("checkpoints"), site).canUndoSolve());
  }

  @Test
  void crashAfterTheAfterCheckpointDoesNotOfferUndoOfARolledBackSolve() throws Exception {
    offer = offer(Map.of());
    assertThrows(
        Crash.class,
        () ->
            accept.accept(
                offer,
                host,
                step -> {
                  if (step.equals("checkpointed")) throw new Crash();
                }));
    var reopened = Proposal.open(temp.resolve("checkpoints"), site);
    assertFalse(reopened.canUndoAccept());
    assertFalse(Files.exists(site.resolve(DATA)));
    assertEquals("old store", Files.readString(site.resolve(GROUND)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"checkpointed", "committed"})
  void theCommitMarkerDeterminesWhetherReopeningKeepsTheWholeSet(String interruptedAt)
      throws Exception {
    var elements = List.of("trunk", "bridge", "cut");
    var fixture = StaleSetSite.create(site, elements);
    var set =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class, StaleSolveEvents.parse(fixture.stdout(), 0));
    var requests =
        set.jobs().stream()
            .map(job ->
                new SolverOffer.Request(
                    job.id(),
                    job.component(),
                    new JobClient.Binding("design.ae", job.element(), Set.of("solved")),
                    job.result().orElseThrow()))
            .toList();
    var before = snapshot();

    assertThrows(
        Crash.class,
        () ->
            accept.acceptAll(
                requests,
                host,
                step -> {
                  if (step.equals(interruptedAt)) throw new Crash();
                }));
    var reopened = Proposal.open(temp.resolve("checkpoints"), site);

    if (interruptedAt.equals("committed")) {
      assertTrue(reopened.canUndoSolve());
      for (var element : elements)
        assertEquals(
            "solved " + element, Files.readString(site.resolve(StaleSetSite.data(element))));
      assertEquals("ground after cut", Files.readString(site.resolve(StaleSetSite.GROUND)));
      reopened.undoSolve();
    } else {
      assertFalse(reopened.canUndoSolve());
    }
    assertEquals(before, snapshot());
  }

  @Test
  void theAfterCheckpointCanRestoreTheAcceptedFilesAfterUndo() throws Exception {
    offer = offer(Map.of());
    accept.accept(offer, host);
    proposal.undoSolve();
    var reopened = Proposal.open(temp.resolve("checkpoints"), site);
    reopened.compareCheckpoint();
    reopened.reject();
    assertEquals("new solved", Files.readString(site.resolve(DATA)));
    assertEquals("new store", Files.readString(site.resolve(GROUND)));
    assertEquals("old design", Files.readString(site.resolve("design.ae")));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void interruptedSolveHistoryRestoresItsReceiptAndOwnedFiles(boolean redo) throws Exception {
    put(DATA, "old solved");
    offer = offer(Map.of("previous", "old solved"));
    accept.accept(offer, host);
    put("design.ae", "builder edit");
    var cache = temp.resolve("checkpoints");
    var fail = new AtomicBoolean();
    var replaying =
        Proposal.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                if (fail.get() && target.endsWith(Path.of(GROUND)))
                  throw new IOException("Interrupted solve replay");
                FileWrites.ATOMIC.put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                FileWrites.ATOMIC.delete(target);
              }
            });
    var decision = replaying.keepAcceptedSolve();
    if (redo) replaying.replayAcceptance(decision, false);
    fail.set(true);
    assertThrows(IOException.class, () -> replaying.replayAcceptance(decision, redo));
    assertEquals(redo ? "new solved" : "old solved", Files.readString(site.resolve(DATA)));
    assertEquals(redo ? "old store" : "new store", Files.readString(site.resolve(GROUND)));

    var reopened = Proposal.open(cache, site);
    assertTrue(reopened.recovered().isPresent());
    assertFalse(reopened.isOpen());
    assertTrue(reopened.manualCheckpoint());
    assertEquals(redo, reopened.canUndoSolve());
    assertEquals(
        redo ? List.of(Path.of(DATA)) : List.of(),
        reopened.lastAcceptedSolve().stream().map(Proposal.AcceptedSolve::file).toList());
    assertEquals(redo ? "new store" : "old store", Files.readString(site.resolve(GROUND)));
    assertEquals("builder edit", Files.readString(site.resolve("design.ae")));
  }

  private Proposal.Acceptance acceptToolOffer() throws IOException {
    var draft = proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Tool", "Example"));
    put("extra.ae", "offered");
    put("data/kits/sample.aekit", "offered");
    proposal.publishDraft(draft.id());
    return proposal.acceptForHistory(proposal.review(Optional.empty(), ""), Optional.empty());
  }

  private Proposal.Acceptance acceptSolve() throws Exception {
    accept.accept(offer(Map.of()), host);
    return proposal.keepAcceptedSolve();
  }

  /// Undoes every decision from the last one and redoes them from the first. `states` holds the
  /// site before the first accept and after each one.
  private void undoAllAndRedo(List<Map<String, String>> states, Proposal.Acceptance... decisions)
      throws IOException {
    for (int i = decisions.length - 1; i >= 0; i--) {
      proposal.replayAcceptance(decisions[i], false);
      assertEquals(states.get(i), snapshot(), "undo " + i);
    }
    for (int i = 0; i < decisions.length; i++) {
      proposal.replayAcceptance(decisions[i], true);
      assertEquals(states.get(i + 1), snapshot(), "redo " + i);
    }
  }

  @Test
  void anOfferAndThenASolveAreUndoneAndRedoneInOrderInAnOldSite() throws Exception {
    var start = snapshot();
    var first = acceptToolOffer();
    var offered = snapshot();
    var solve = acceptSolve();
    undoAllAndRedo(List.of(start, offered, snapshot()), first, solve);
  }

  @Test
  void anOfferAndASolveAreUndoneAndRedoneAfterARejectedOfferInAnOldSite() throws Exception {
    var start = snapshot();
    var first = acceptToolOffer();
    var offered = snapshot();
    var solve = acceptSolve();
    var solved = snapshot();
    var draft = proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Tool", "Example"));
    put("extra.ae", "offered again");
    put("later.ae", "later");
    proposal.publishDraft(draft.id());
    proposal.reject();
    assertEquals(solved, snapshot());
    undoAllAndRedo(List.of(start, offered, solved), first, solve);

    // An offer rejected between a solve's undo and its redo leaves the redo too.
    proposal.replayAcceptance(solve, false);
    draft = proposal.startNamed(Optional.empty(), new Proposal.NamedSource("Tool", "Example"));
    put("later.ae", "later");
    proposal.publishDraft(draft.id());
    proposal.reject();
    proposal.replayAcceptance(solve, true);
    assertEquals(solved, snapshot());
  }

  @Test
  void threeAcceptsAreAllUndoneAndRedoneInAnOldSite() throws Exception {
    var start = snapshot();
    var first = acceptToolOffer();
    var offered = snapshot();
    var solve = acceptSolve();
    var solved = snapshot();
    put(SOLUTION, "new solved");
    put(COMPANION, "newer store");
    var capture = List.of(List.of("ground.bin", hash("new store")));
    accept.accept(
        offer(
            Map.of(
                "previous",
                "new solved",
                "capture",
                hash(Json.encode(capture)),
                "companions",
                List.of(Map.of("path", "ground.bin", "bytes", "newer store")))),
        host);
    var next = proposal.keepAcceptedSolve();
    assertEquals("newer store", Files.readString(site.resolve(GROUND)));
    // The staged file belongs to the job, so no undo puts it back.
    put(COMPANION, "new store");
    undoAllAndRedo(List.of(start, offered, solved, snapshot()), first, solve, next);
  }

  @Test
  void aSolveAcceptedAgainAfterItsUndoLeadsBackToTheOfferInAnOldSite() throws Exception {
    var start = snapshot();
    var first = acceptToolOffer();
    var offered = snapshot();
    var solve = acceptSolve();
    proposal.replayAcceptance(solve, false);
    proposal.releaseAcceptance(solve);
    put(SOLUTION, "new solved");
    put(COMPANION, "new store");
    var again = acceptSolve();
    undoAllAndRedo(List.of(start, offered, snapshot()), first, again);
  }

  @Test
  void aChangeSavedBetweenTheAcceptsStillRefusesTheEarlierUndoInAnOldSite() throws Exception {
    var first = acceptToolOffer();
    put("extra.ae", "edited by hand");
    var edited = snapshot();
    proposal.replayAcceptance(acceptSolve(), false);
    assertEquals(edited, snapshot());
    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(first, false));
    assertEquals(
        "The checkpoint changed. This acceptance cannot be replayed.", refused.getMessage());
    assertEquals(edited, snapshot());
  }

  @ParameterizedTest
  @CsvSource({
    "extra.ae,changed",
    "extra.ae,",
    "data/kits/sample.aekit,changed",
    "data/kits/sample.aekit,"
  })
  void aWrittenFileChangedBetweenTheUndosRefusesByNameInAnOldSite(String path, String text)
      throws Exception {
    var first = acceptToolOffer();
    proposal.replayAcceptance(acceptSolve(), false);
    put(path, text);
    var outside = snapshot();
    var refused = assertThrows(IOException.class, () -> proposal.replayAcceptance(first, false));
    assertTrue(refused.getMessage().contains(path), refused::getMessage);
    assertEquals(outside, snapshot());
  }

  @Test
  void onlyTheLastAcceptStaysInHistoryAfterClosingInAnOldSite() throws Exception {
    acceptToolOffer();
    var offered = snapshot();
    proposal.replayAcceptance(acceptSolve(), false);
    var reopened = Proposal.open(temp.resolve("checkpoints"), site);
    assertTrue(reopened.lastAcceptedSolve().isEmpty());
    assertTrue(reopened.keepReopenedAcceptance().isEmpty());
    assertThrows(IllegalStateException.class, reopened::undoAccept);
    assertEquals(offered, snapshot());
  }

  /// An old site can't verify an offer's undo that stopped after its first change, and refuses it.
  /// That holds with no solve after the offer too.
  @ParameterizedTest
  @CsvSource({"1,false", "2,true"})
  void anInterruptedSecondUndoIsFinishedOrRefusedOnTheNextStartInAnOldSite(
      int changes, boolean finished) throws Exception {
    var crash = new AtomicReference<FileWrites>(FileWrites.ATOMIC);
    var cache = temp.resolve("checkpoints");
    proposal =
        Proposal.open(
            cache,
            site,
            new FileWrites() {
              @Override
              public void put(SitePath.Observation source, Path target) throws IOException {
                crash.get().put(source, target);
              }

              @Override
              public void delete(Path target) throws IOException {
                crash.get().delete(target);
              }
            });
    var start = snapshot();
    var first = acceptToolOffer();
    proposal.replayAcceptance(acceptSolve(), false);
    crash.set(new Crashing(changes));
    assertThrows(Crashing.Crash.class, () -> proposal.replayAcceptance(first, false));

    var stopped = snapshot();

    var reopened = Proposal.open(cache, site);
    assertEquals(finished, reopened.recovered().isPresent());
    assertEquals(!finished, reopened.interruptedRestore().isPresent());
    assertEquals(finished ? start : stopped, snapshot());
  }

  @Test
  void countsChangedAndUnchangedFilesWithoutWriting() throws Exception {
    offer = offer(Map.of());
    assertEquals(
        List.of(
            new SolverAcceptance.FileSummary(Path.of(DATA), "New", null, 10L),
            new SolverAcceptance.FileSummary(Path.of(GROUND), "Changed", 9L, 9L)),
        accept.preview(accept.inspect(offer, host::current, host::checkpointRolledBack)));
    put(GROUND, "new store");
    put(DATA, "earlier");
    assertEquals(
        List.of(
            new SolverAcceptance.FileSummary(Path.of(DATA), "Replaces earlier result", 7L, 10L),
            new SolverAcceptance.FileSummary(Path.of(GROUND), "Unchanged", 9L, 9L)),
        accept.preview(accept.inspect(offer, host::current, host::checkpointRolledBack)));
  }

  @Test
  void verifiedCopiesOutliveTheirStagedSources() throws Exception {
    offer = offer(Map.of());
    accept.accept(
        offer,
        host,
        step -> {
          if (step.equals("staged")) {
            put(SOLUTION, null);
            put(COMPANION, null);
          }
        });
    assertEquals("new store", Files.readString(site.resolve(GROUND)));
    assertEquals("new solved", Files.readString(site.resolve(DATA)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"manifest", "backup", "marker", "extra", "link"})
  void damagedJournalsBlockAnotherAcceptWithoutChangingAnyFile(String damage) throws Exception {
    offer = offer(Map.of());
    assertThrows(
        Crash.class,
        () ->
            accept.accept(
                offer,
                host,
                step -> {
                  if (step.equals(GROUND)) throw new Crash();
                }));
    var pending = SolverAcceptance.PENDING.toString();
    switch (damage) {
      case "manifest" -> put(pending + "/manifest", null);
      case "backup" -> put(pending + "/old-1", "damaged");
      case "marker" -> put(pending + "/committed", "invalid");
      case "extra" -> put(pending + "/unknown", "keep");
      case "link" -> link(pending);
      default -> throw new AssertionError(damage);
    }
    var before = snapshot();
    assertThrows(IOException.class, () -> Proposal.open(temp.resolve("checkpoints"), site));
    assertThrows(IOException.class, () -> accept.accept(offer, host));
    assertEquals(before, snapshot());
    assertEquals(1, checkpoints);
  }

  @ParameterizedTest(name = "{0} is a {1}")
  @CsvSource({
    "data,file",
    "data,link",
    "data/stores,file",
    "data/stores,link",
    STORE + ",file",
    STORE + ",link",
    STORE + "/hill,file",
    STORE + "/hill,link"
  })
  void unsafeStoreDirectoryPrecedesTheVersionGuard(String directory, String kind) throws Exception {
    put(GROUND, null);
    boolean owner = directory.equals(STORE + "/hill");
    var companions = owner ? List.of(Map.of("path", "hill/sample", "bytes", "sample")) : List.of();
    var request = offer(Map.of("emptyCapture", true, "companions", companions));
    var path = site.resolve(directory);
    Files.createDirectories(path);
    if (kind.equals("link")) link(directory);
    else {
      Files.move(path, temp.resolve("original"));
      Files.writeString(path, "not a directory");
    }
    // An open document also fails this closed-document offer. The path must be refused first.
    buffer = new SolverAcceptance.Buffer("old design", 1L);
    var before = snapshot();
    var refusal = assertThrows(SolverAcceptance.Refusal.class, () -> accept.accept(request, host));
    assertEquals(SolverAcceptance.Check.INVALID_SOURCE, refusal.check);
    assertEquals(0, checkpoints);
    if (owner && kind.equals("file")) {
      // A shared file named hill is legal by itself, but not as the parent of hill/sample.
      assertEquals(
          Map.of("hill", hash("not a directory")), accept.capture(Path.of(STORE)).hashes());
    } else {
      assertThrows(IOException.class, () -> accept.capture(Path.of(STORE)));
    }
    assertEquals(before, snapshot());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "store",
        "stage",
        "directory",
        "invalid name",
        "lock",
        "design",
        "solution",
        "missing previous",
        "replaced previous",
        "open after offer",
        "closed after offer"
      })
  void refusesInvalidFilesystemAndBufferStates(String kind) throws Exception {
    var row = Map.<String, Object>of();
    if (kind.endsWith("previous")) row = Map.of("previous", "earlier");
    if (kind.equals("closed after offer")) row = Map.of("openBuffer", Map.of("offeredVersion", 1));
    offer = offer(row);
    switch (kind) {
      case "store" -> link(STORE);
      case "stage" -> link(Path.of(COMPANION).getParent().toString());
      case "directory" -> Files.createDirectory(site.resolve(STORE + "/folder"));
      case "invalid name" -> put(STORE + "/.hidden", "hidden");
      case "lock" -> link(SolverAcceptance.LOCK.toString());
      case "design" -> link("design.ae");
      case "solution" -> link(SOLUTION);
      case "replaced previous" -> put(DATA, "different");
      case "open after offer" -> buffer = new SolverAcceptance.Buffer("old design", 1L);
      case "closed after offer", "missing previous" -> {
        /* The default state is closed and absent. */
      }
      default -> throw new AssertionError(kind);
    }
    var before = snapshot();
    assertThrows(IOException.class, () -> accept.accept(offer, host));
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  @Test
  void closedDesignVersionIsNotAWildcardEvenIfTheOpenFileIsUnchanged() throws Exception {
    offer = offer(Map.of());
    var before = snapshot();
    buffer = new SolverAcceptance.Buffer(Files.readString(site.resolve("design.ae")), 1L);
    var refused = assertThrows(IOException.class, () -> accept.accept(offer, host));
    assertTrue(refused.getMessage().contains("Solve again"));
    assertEquals(before, snapshot());
    buffer = null;
    accept.accept(offer, host);
    assertEquals("new solved", Files.readString(site.resolve(DATA)));
  }

  @Test
  void currentAndProspectiveStoresCannotExceedTheFileCountLimit() throws Exception {
    put(GROUND, null);
    var pairs = new TreeMap<String, String>();
    String empty = hash("");
    for (int i = 0; i < 1024; i++) {
      String name = "f" + i;
      put(STORE + "/" + name, "");
      pairs.put(name, empty);
    }
    offer =
        offer(
            Map.of(
                "capture",
                hash(
                    Json.encode(
                        pairs.entrySet().stream()
                            .map(e -> List.of(e.getKey(), e.getValue()))
                            .toList()))));
    assertTrue(
        assertThrows(IOException.class, () -> accept.accept(offer, host))
            .getMessage()
            .contains("store limit"));
    put(STORE + "/extra", "");
    assertTrue(
        assertThrows(IOException.class, () -> accept.accept(offer, host))
            .getMessage()
            .contains("store limit"));
    assertEquals(0, checkpoints);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void oversizedFilesAreRefusedBeforeCheckpoint(boolean staged) throws Exception {
    var path = staged ? COMPANION : GROUND;
    offer = offer(Map.of());
    try (var file = new RandomAccessFile(site.resolve(path).toFile(), "rw")) {
      file.setLength(67_108_865L);
    }
    assertTrue(
        assertThrows(IOException.class, () -> accept.accept(offer, host))
            .getMessage()
            .contains("too large"));
    assertEquals(0, checkpoints);
  }

  @Test
  void aStoreOfferCannotNameTheSameEntryAsAFileAndAnOwnerDirectory() throws Exception {
    var request =
        offer(
            Map.of(
                "companions",
                List.of(
                    Map.of("path", "hill", "bytes", "shared"),
                    Map.of("path", "hill/ground.bin", "bytes", "owned"))));
    var before = snapshot();
    var refusal = assertThrows(SolverAcceptance.Refusal.class, () -> accept.accept(request, host));
    assertEquals(SolverAcceptance.Check.INVALID_SOURCE, refusal.check);
    assertTrue(refusal.getMessage().contains("hill would be both a file and a directory (hill/)"));
    assertEquals(before, snapshot());
    assertEquals(0, checkpoints);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "../store/ground.bin",
        "ground.bin/",
        "/ground.bin",
        "%2e%2e/store/ground.bin",
        "ground%2fbin"
      })
  void nonCanonicalSourceCannotAuthorizeARead(String suffix) throws Exception {
    String source = "file:///site/.ae/jobs/" + JOB + "/store/" + suffix;
    var request = offer(Map.of("source", source));
    assertThrows(IOException.class, () -> accept.accept(request, host));
  }

  @Test
  void aSolveIsNotAcceptedIntoAFolderThatWasConverted() throws Exception {
    offer = offer(Map.of());
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    var refused = assertThrows(IOException.class, () -> accept.accept(offer, host));

    assertEquals(NewerWorld.SENTENCE, refused.getMessage());
    assertEquals(before, TreeSnapshot.of(site));
  }

  @Test
  void theSolverDiskChangesNothingInAConvertedFolder() throws IOException {
    var disk = new StoreDisk(site);
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    assertThrows(NewerWorld.Refused.class, () -> disk.write(Path.of("new"), new byte[0]));
    assertThrows(NewerWorld.Refused.class, disk::temporaryDirectory);
    assertThrows(NewerWorld.Refused.class, () -> disk.delete(Path.of("world.ae"), false));
    assertThrows(
        NewerWorld.Refused.class, () -> disk.move(Path.of("world.ae"), Path.of("gone.ae")));

    assertEquals(before, TreeSnapshot.of(site));
  }
}
