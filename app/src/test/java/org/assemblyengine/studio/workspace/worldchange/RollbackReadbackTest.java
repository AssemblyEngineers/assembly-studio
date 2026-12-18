package org.assemblyengine.studio.workspace.worldchange;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ComparisonFailure;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ReadResult;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

final class RollbackReadbackTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final String PLAN = "p-1234567890abcdef";
  private static final Receipt REVERSAL =
      new Receipt("r-000000000002", "r-000000000001", Optional.empty());
  private static final Map<String, Integer> BOX =
      Map.of("cx", 0, "cz", 0, "count_x", 1, "count_z", 1);
  private static final int TICK = 80;
  private final List<ReadResult> published = new CopyOnWriteArrayList<>();
  private Fixture fixture;

  @BeforeEach
  void install(@TempDir Path directory) throws Exception {
    fixture = Fixture.create(directory.toRealPath());
  }

  @AfterEach
  void waitForEngineExit() throws Exception {
    assertTrue(LiveLanguageServer.awaitClosed(Duration.ofSeconds(10)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"live", "sandbox"})
  void automaticReadbackUsesFreshSamplesFromTheReviewedServer(String server) throws Exception {
    assertNotEquals(fixture.digest("live"), fixture.digest("sandbox"));
    try (var session = new LanguageServerSession()) {
      connect(session, fixture.site());
      var follow = follow(session);
      var operation = fixture.operation(server);
      var result = complete(follow, operation, Phase.ROLLED_BACK);

      assertCompared(result, server);
      assertEquals(argumentLists(operation.reads()), fixture.calls("fetch-calls"));
      assertEquals(List.of(fixture.request(server)), fixture.calls("comparison-calls"));
      assertEquals(List.of(fixture.pair(server)), published);
    }
  }

  @ParameterizedTest
  @CsvSource({
    DIMENSION + ", minecraft:the_nether",
    "overworld, minecraft:the_nether",
    "overworld, custom:overworld"
  })
  void comparisonRejectsAMatchInAnotherDimensionAndRetriesTheSameSnapshot(
      String dimension, String reportedDimension) throws Exception {
    String server = "sandbox";
    var reads =
        FetchWorld.invocations(
            fixture.engine(), fixture.site(), fixture.config(), server, dimension, "0,0,1,1");
    var operation = fixture.operation(fixture.site(), server, reads);
    try (var session = new LanguageServerSession()) {
      connect(session, fixture.site());
      fixture.mode("comparison-dimension", reportedDimension);
      var follow = follow(session);
      SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
      awaitState(
          () -> {
            var phase = follow.state().phase();
            return phase == Phase.COMPARISON_FAILED || phase == Phase.ROLLED_BACK;
          },
          "rollback comparison finished",
          10);

      var failed = state(follow);
      assertEquals(Phase.COMPARISON_FAILED, failed.phase());
      assertTrue(failed.restoration().isEmpty());
      assertTrue(failed.text().contains("comparison Studio couldn’t validate"));
      assertEquals(fixture.digest(server), failed.snapshot());
      assertEquals(List.of(fixture.request(server)), fixture.calls("comparison-calls"));

      fixture.mode("comparison-dimension", "");
      assertCompared(resume(restore(session, checkpoint(failed)), Phase.ROLLED_BACK), server);
      assertEquals(argumentLists(reads), fixture.calls("fetch-calls"));
      assertEquals(
          List.of(fixture.request(server), fixture.request(server)),
          fixture.calls("comparison-calls"));
      assertEquals(List.of(fixture.pair(server)), published);
    }
  }

  @Test
  void restoredRegistryAndComparisonRetriesKeepTheSameObservation() throws Exception {
    try (var session = new LanguageServerSession()) {
      connect(session, fixture.site());
      var operation = fixture.operation("sandbox");
      fixture.mode("registry", "fail");
      var partial = complete(follow(session), operation, Phase.READ_FAILED);
      assertEquals(fixture.digest("sandbox"), partial.snapshot());
      assertTrue(published.isEmpty());

      var restoredRead = restore(session, checkpoint(partial));
      assertEquals(List.of(operation.reads().getLast()), state(restoredRead).outstandingReads());
      assertEquals(argumentLists(operation.reads()), fixture.calls("fetch-calls"));
      assertTrue(fixture.calls("comparison-calls").isEmpty());
      fixture.mode("registry", "");
      fixture.mode("comparison", "switch-snapshot");
      var failed = resume(restoredRead, Phase.COMPARISON_FAILED);
      assertTrue(failed.text().contains("comparison Studio couldn’t validate"));
      assertEquals(fixture.digest("sandbox"), failed.snapshot());
      assertEquals(List.of(fixture.pair("sandbox")), published);

      var retry = restore(session, checkpoint(failed));
      assertTrue(state(retry).outstandingReads().isEmpty());
      assertEquals(List.of(fixture.request("sandbox")), fixture.calls("comparison-calls"));
      fixture.mode("comparison", "");
      assertCompared(resume(retry, Phase.ROLLED_BACK), "sandbox");
      assertEquals(
          argumentLists(
              List.of(
                  operation.reads().getFirst(),
                  operation.reads().getLast(),
                  operation.reads().getLast())),
          fixture.calls("fetch-calls"));
      assertEquals(
          List.of(fixture.request("sandbox"), fixture.request("sandbox")),
          fixture.calls("comparison-calls"));
      assertEquals(List.of(fixture.pair("sandbox")), published);
    }
  }

  @Test
  void restoredComparisonRefusesSwappedAndLegacyUnboundDigests() throws Exception {
    try (var session = new LanguageServerSession()) {
      connect(session, fixture.site());
      fixture.mode("comparison", "switch-snapshot");
      var failed = complete(follow(session), fixture.operation("sandbox"), Phase.COMPARISON_FAILED);
      assertEquals(failed.snapshot(), checkpoint(failed).snapshot());
      var record = Json.object(Json.read(fixture.pendingFile()));

      record.put("snapshot", fixture.digest("live"));
      Files.writeString(fixture.pendingFile(), Json.encode(record));
      assertCannotResume(restore(session, loadPending()));

      record.put("snapshot", fixture.digest("sandbox"));
      record.remove("snapshot_binding");
      Files.writeString(fixture.pendingFile(), Json.encode(record));
      assertCannotResume(restore(session, loadPending()));
      assertEquals(argumentLists(failed.operation().reads()), fixture.calls("fetch-calls"));
      assertEquals(List.of(fixture.request("sandbox")), fixture.calls("comparison-calls"));
    }
  }

  @Test
  void followThroughRefusesWrongServerAndResumedTiles() throws Exception {
    try (var session = new LanguageServerSession()) {
      connect(session, fixture.site());
      var operation = fixture.operation("sandbox");
      var differentServer = fixture.reads(fixture.site(), "live");
      complete(
          follow(session),
          fixture.operation(fixture.site(), "sandbox", differentServer),
          Phase.INCOMPLETE);
      var reads = new ArrayList<>(operation.reads());
      var snapshot = reads.getFirst();
      var arguments = new ArrayList<>(snapshot.arguments());
      arguments.add("--resume");
      reads.set(
          0,
          new Invocation(
              snapshot.executable(), snapshot.directory(), arguments, snapshot.engine()));
      complete(
          follow(session), fixture.operation(fixture.site(), "sandbox", reads), Phase.INCOMPLETE);
      assertTrue(fixture.calls("fetch-calls").isEmpty());

      fixture.mode("snapshot", "reuse");
      var follow = follow(session);
      var refused = complete(follow, operation, Phase.READ_FAILED);
      assertNull(refused.snapshot());
      assertEquals(operation.reads(), refused.outstandingReads());
      assertEquals(argumentLists(List.of(snapshot)), fixture.calls("fetch-calls"));
      assertTrue(fixture.calls("comparison-calls").isEmpty());
      assertTrue(published.isEmpty());

      fixture.mode("snapshot", "");
      assertCompared(resume(follow, Phase.ROLLED_BACK), "sandbox");
      assertEquals(List.of(fixture.request("sandbox")), fixture.calls("comparison-calls"));
    }
  }

  @Test
  void changesToTheReviewedConfigurationBlockReadbackAndRegistryResume() throws Exception {
    try (var session = new LanguageServerSession()) {
      connect(session, fixture.site());
      var operation = fixture.operation("sandbox");
      var config = Files.readString(fixture.config());
      fixture.mode("snapshot", "change-config");
      var follow = follow(session);
      var changed = complete(follow, operation, Phase.READ_FAILED);
      assertNull(changed.snapshot(), "A fetch run across a configuration change cannot stage data");
      assertEquals(
          argumentLists(List.of(operation.reads().getFirst())), fixture.calls("fetch-calls"));

      Files.writeString(fixture.config(), config);
      fixture.mode("snapshot", "");
      fixture.mode("registry", "fail");
      var partial = resume(follow, Phase.READ_FAILED);
      assertTrue(partial.waitingForRegistry());
      var restored = restore(session, checkpoint(partial));
      var before = fixture.calls("fetch-calls");

      Files.writeString(fixture.config(), config + "\n");
      fixture.mode("registry", "");
      var refused = resume(restored, Phase.INCOMPLETE);
      assertTrue(refused.text().contains("engine or servers file has changed"));
      assertEquals(before, fixture.calls("fetch-calls"));
      assertTrue(fixture.calls("comparison-calls").isEmpty());
      assertTrue(published.isEmpty());
    }
  }

  @Test
  void comparisonRefusesAnotherSiteAndAcceptsAnAliasOfTheReviewedSite() throws Exception {
    var otherSite = Fixture.site(fixture.root(), "empty-site");
    var alias = Files.createSymbolicLink(fixture.root().resolve("site-alias"), fixture.site());
    try (var session = new LanguageServerSession()) {
      connect(session, alias);
      var empty = fixture.operation(otherSite, "sandbox", fixture.reads(otherSite, "sandbox"));
      var query = fixture.query("sandbox");
      assertEquals(new Reply(null, ComparisonFailure.CONNECTION), compare(session, empty, query));
      assertTrue(fixture.calls("comparison-calls").isEmpty());

      Files.delete(alias);
      Files.createSymbolicLink(alias, otherSite);
      var result = compare(session, fixture.operation("sandbox"), query);
      assertNull(result.failure());
      assertInstanceOf(Compared.class, result.result());
      assertEquals(List.of(fixture.site().toUri().toString()), fixture.calls("roots"));
      assertEquals(List.of(fixture.request("sandbox")), fixture.calls("comparison-calls"));
    }
  }

  @Test
  void reconnectDuringValidationCannotReceiveThePinnedRequest() throws Exception {
    var alias = Files.createSymbolicLink(fixture.root().resolve("site-alias"), fixture.site());
    try (var session = new LanguageServerSession()) {
      connect(session, fixture.site());
      var operation = fixture.operation("live");
      var query = fixture.query("live");
      var changedReceipts =
          new Query(
              PLAN,
              "live",
              query.snapshot(),
              List.of(new Receipt(REVERSAL.id(), "r-000000000003", Optional.empty())));
      assertEquals(
          new Reply(null, ComparisonFailure.TARGET), compare(session, operation, changedReceipts));

      var reader = runner(session);
      var reply =
          compare(
              reader,
              operation,
              query,
              () -> {
                session.connect(fixture.command(), alias, fixture.engine().environment());
                return true;
              });
      assertEquals(new Reply(null, ComparisonFailure.CONNECTION), reply);
      awaitState(() -> EngineReadiness.accepts(session.state()), "replacement ready", 10);
      assertTrue(fixture.calls("comparison-calls").isEmpty());

      assertInstanceOf(Compared.class, compare(session, operation, query).result());
      assertEquals(List.of(fixture.request("live")), fixture.calls("comparison-calls"));
    }
  }

  private void connect(LanguageServerSession session, Path site) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> session.connect(fixture.command(), site, fixture.engine().environment()));
    awaitState(() -> EngineReadiness.accepts(session.state()), "fake engine ready", 10);
  }

  private OperationReadRunner runner(LanguageServerSession session) {
    return new OperationReadRunner(
        new LocalCommandRuns(),
        (snapshot, registry) -> published.add(new ReadResult(snapshot, true, registry)),
        session);
  }

  private OperationFollowThrough follow(LanguageServerSession session) {
    return new OperationFollowThrough(runner(session), state -> {});
  }

  private OperationFollowThrough restore(LanguageServerSession session, State saved)
      throws Exception {
    assertNotNull(saved);
    var follow = follow(session);
    SwingUtilities.invokeAndWait(() -> follow.restore(saved));
    return follow;
  }

  private State checkpoint(State state) throws Exception {
    PendingOperationStore.save(fixture.pendingFile(), state).get(10, TimeUnit.SECONDS);
    return loadPending();
  }

  private State loadPending() throws Exception {
    return PendingOperationStore.load(fixture.pendingFile(), fixture.site())
        .get(10, TimeUnit.SECONDS);
  }

  private static State complete(OperationFollowThrough follow, Operation operation, Phase phase)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
    return awaitPhase(follow, phase);
  }

  private static State resume(OperationFollowThrough follow, Phase phase) throws Exception {
    assertNull(onEdt(follow::unavailableReason));
    SwingUtilities.invokeAndWait(follow::resume);
    return awaitPhase(follow, phase);
  }

  private static State awaitPhase(OperationFollowThrough follow, Phase phase) throws Exception {
    awaitState(() -> follow.state().phase() == phase, phase.name(), 10);
    return state(follow);
  }

  private static State state(OperationFollowThrough follow) throws Exception {
    return onEdt(follow::state);
  }

  private static void assertCannotResume(OperationFollowThrough follow) throws Exception {
    var state = state(follow);
    assertEquals(Phase.INCOMPLETE, state.phase());
    assertNull(state.snapshot());
    assertNotNull(onEdt(follow::unavailableReason));
    SwingUtilities.invokeAndWait(follow::resume);
  }

  private static List<List<String>> argumentLists(List<Invocation> reads) {
    return reads.stream().map(Invocation::arguments).toList();
  }

  private void assertCompared(State state, String server) {
    assertEquals(fixture.digest(server), state.snapshot());
    var compared = assertInstanceOf(Compared.class, state.restoration().orElseThrow());
    assertEquals(new Compared(DIMENSION, TICK, 1, 0, 0, List.of()), compared);
  }

  private record Reply(RollbackComparison result, ComparisonFailure failure) {}

  private Reply compare(LanguageServerSession session, Operation operation, Query query)
      throws Exception {
    return compare(runner(session), operation, query, () -> true);
  }

  private static Reply compare(
      OperationReadRunner reader, Operation operation, Query query, BooleanSupplier current)
      throws Exception {
    var replied = new CompletableFuture<Reply>();
    SwingUtilities.invokeAndWait(() ->
        reader.compare(
            operation,
            query,
            current,
            (result, failure) -> replied.complete(new Reply(result, failure))));
    return replied.get(10, TimeUnit.SECONDS);
  }

  private record Fixture(
      Path root, Path site, Engine engine, Path config, Map<String, String> stored) {
    static Fixture create(Path root) throws Exception {
      var site = site(root, "site");
      try (var source =
          Objects.requireNonNull(
              RollbackReadbackTest.class.getResourceAsStream("rollback-readback-ae.py"))) {
        Files.copy(source, root.resolve("fake_ae.py"));
      }
      var executable =
          Files.writeString(
              root.resolve("ae"),
              """
              #!/bin/sh
              exec python3 "${0%/*}/fake_ae.py" "$@"
              """);
      assertTrue(executable.toFile().setExecutable(true));
      var config =
          Files.writeString(
              root.resolve("servers.json"),
              Json.encode(
                  Map.of(
                      "live",
                      Map.of(
                          "port",
                          1,
                          "sandbox",
                          false,
                          "key",
                          "fixture-only",
                          "sites",
                          List.of(site.toString())),
                      "sandbox",
                      Map.of(
                          "port",
                          2,
                          "sandbox",
                          true,
                          "key",
                          "fixture-only",
                          "sites",
                          List.of(site.toString())))));
      var stored =
          Map.of(
              "live", saveSnapshot(site, "minecraft:stone"),
              "sandbox", saveSnapshot(site, "minecraft:air"),
              "registry",
                  save(
                      site,
                      "registry",
                      Map.of(
                          "blocks",
                          Map.of(),
                          "game",
                          "1.20.1",
                          "mods",
                          Map.of("minecraft", "1.20.1"))));
      Files.writeString(root.resolve("stored"), Json.encode(stored));
      return new Fixture(root, site, new Engine(executable), config, stored);
    }

    private static Path site(Path root, String name) throws IOException {
      var site = Files.createDirectory(root.resolve(name));
      Files.writeString(site.resolve("site.ae"), "site = {}\n");
      return site;
    }

    private static String saveSnapshot(Path site, String block) throws Exception {
      var chunk =
          new TreeMap<>(
              Map.of(
                  "chunk",
                  List.of(0, 0),
                  "status",
                  "ok",
                  "runs",
                  List.of(0, 98_304),
                  "palette",
                  List.of(new TreeMap<>(Map.of("block", block, "properties", Map.of())))));
      var snapshot =
          new TreeMap<String, Object>(
              Map.of("dimension", DIMENSION, "tick", TICK, "height", 384, "min_y", -64));
      snapshot.put("box", new TreeMap<>(BOX));
      snapshot.put("chunks", List.of(chunk));
      var tile = save(site, "snapshots", snapshot);
      snapshot.remove("chunks");
      snapshot.remove("box");
      snapshot.put(
          "tiles", List.of(new TreeMap<>(Map.of("box", new TreeMap<>(BOX), "digest", tile))));
      return save(site, "manifests", snapshot);
    }

    private static String save(Path site, String store, Map<String, ?> value) throws Exception {
      var bytes = Json.encode(value).getBytes(StandardCharsets.UTF_8);
      var digest = hash(bytes);
      var directory = Files.createDirectories(site.resolve(".ae").resolve(store));
      Files.write(directory.resolve(digest + ".json"), bytes);
      return digest;
    }

    List<String> command() {
      return List.of(engine.executable().toString(), "serve");
    }

    Path pendingFile() {
      return PendingOperationStore.file(root.resolve("prefs"), site, "Readback");
    }

    String digest(String server) {
      return stored.get(server);
    }

    ReadResult pair(String server) {
      return new ReadResult(digest(server), true, stored.get("registry"));
    }

    Query query(String server) {
      return new Query(PLAN, server, digest(server), List.of(REVERSAL));
    }

    Map<String, Object> request(String server) {
      var query = query(server);
      return Map.of(
          "plan_id",
          query.planId(),
          "server",
          query.server(),
          "snapshot",
          query.snapshot(),
          "receipts",
          List.of(Map.of("receipt_id", REVERSAL.id(), "rolls_back", REVERSAL.rollsBack())));
    }

    List<Invocation> reads(Path site, String server) {
      return FetchWorld.invocations(engine, site, config, server, DIMENSION, "0,0,1,1");
    }

    Operation operation(String server) throws Exception {
      return operation(site, server, reads(site, server));
    }

    Operation operation(Path site, String server, List<Invocation> reads) throws Exception {
      var executable = engine.executable();
      var target =
          new ReadTarget(hash(Files.readAllBytes(executable)), hash(Files.readAllBytes(config)));
      return new Operation(
          false,
          server,
          reads,
          List.of(REVERSAL.id()),
          executable,
          site,
          PLAN,
          null,
          target,
          List.of(REVERSAL));
    }

    void mode(String kind, String mode) throws IOException {
      Files.writeString(root.resolve(kind), mode);
    }

    List<Object> calls(String name) throws IOException {
      var path = root.resolve(name);
      if (Files.notExists(path)) return List.of();
      return Files.readAllLines(path).stream().map(Json::parse).toList();
    }
  }

  private static String hash(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }
}
