package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.serve.ColumnProbeClient.Answer;
import org.assemblyengine.studio.serve.ColumnProbeClient.Block;
import org.assemblyengine.studio.serve.ColumnProbeClient.Column;
import org.assemblyengine.studio.serve.ColumnProbeClient.Hit;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ColumnProbeClient.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ColumnProbeClientTest {
  private static final String METHOD = "ae/scene/probeColumns";
  private static final String SNAPSHOT = "sha256:" + "ab".repeat(32);
  private static final String REGISTRY = "sha256:" + "cd".repeat(32);
  private static final String DIMENSION = "minecraft:overworld";
  private static final String STONE = "minecraft:stone";
  private static final String FERN = "minecraft:fern";
  private static final String ABSENT = "building:absent";
  private static final List<Column> COLUMNS =
      List.of(
          new Column(17, -8, -424, 87),
          new Column(17, -8, 88, 88),
          new Column(18, -8, 87, 88),
          new Column(19, -8, 88, 88));
  private static final List<String> IDS = List.of(STONE, ABSENT);
  private static final Query QUERY = new Query(SNAPSHOT, REGISTRY, COLUMNS, IDS);
  private static final List<Map<String, Object>> REQUEST_COLUMNS =
      List.of(
          Map.of("x", 17L, "z", -8L, "minY", -424L, "maxY", 87L),
          Map.of("x", 17L, "z", -8L, "minY", 88L, "maxY", 88L),
          Map.of("x", 18L, "z", -8L, "minY", 87L, "maxY", 88L),
          Map.of("x", 19L, "z", -8L, "minY", 88L, "maxY", 88L));
  private static final List<Map<String, Object>> REPLY_COLUMNS =
      List.of(
          observation(REQUEST_COLUMNS.get(0), Map.of("status", "sturdy", "y", 87L, "block", STONE)),
          observation(REQUEST_COLUMNS.get(1), Map.of("status", "clear")),
          observation(REQUEST_COLUMNS.get(2), Map.of("status", "blocked", "y", 87L, "block", FERN)),
          observation(REQUEST_COLUMNS.get(3), Map.of("status", "unknown")));
  private static final List<Map<String, Object>> REPLY_BLOCKS =
      List.of(Map.of("id", STONE, "listed", true), Map.of("id", ABSENT, "listed", false));
  private static final Result EXPECTED =
      new Result(
          SNAPSHOT,
          REGISTRY,
          DIMENSION,
          List.of(
              new Answer(COLUMNS.get(0), Status.STURDY, Optional.of(new Hit(87, STONE))),
              new Answer(COLUMNS.get(1), Status.CLEAR, Optional.empty()),
              new Answer(COLUMNS.get(2), Status.BLOCKED, Optional.of(new Hit(87, FERN))),
              new Answer(COLUMNS.get(3), Status.UNKNOWN, Optional.empty())),
          List.of(new Block(STONE, true), new Block(ABSENT, false)));

  @Test
  void sendsOnlyTheExactQueryAndReadsAllFourStatusesInOrder() throws Exception {
    var columns = new ArrayList<>(COLUMNS);
    var ids = new ArrayList<>(IDS);
    var query = new Query(SNAPSHOT, REGISTRY, columns, ids);
    columns.clear();
    ids.clear();

    var channel = StubChannel.answering(reply());
    var result = new ColumnProbeClient(channel).probe(query).get(5, TimeUnit.SECONDS);

    assertEquals(EXPECTED, result);
    assertEquals(
        List.of(
            new StubChannel.Sent(
                METHOD,
                Map.of(
                    "snapshot", SNAPSHOT,
                    "registry", REGISTRY,
                    "columns", REQUEST_COLUMNS,
                    "blockIds", IDS))),
        channel.requests);
    assertTrue(channel.notifications.isEmpty());
    assertThrows(UnsupportedOperationException.class, () -> result.columns().clear());
    assertThrows(UnsupportedOperationException.class, () -> result.blocks().clear());
  }

  @Test
  void allowsSixteenEntriesAndRepeatsAtTheCoordinateLimits() throws Exception {
    long low = Long.MIN_VALUE;
    long high = Long.MAX_VALUE;
    var column = new Column(low, high, high, high);
    var query =
        new Query(
            SNAPSHOT, REGISTRY, Collections.nCopies(16, column), Collections.nCopies(16, STONE));
    var row = Map.of("x", low, "z", high, "minY", high, "maxY", high, "status", "clear");
    var reply = reply();
    reply.put("columns", Collections.nCopies(16, row));
    reply.put("blocks", Collections.nCopies(16, REPLY_BLOCKS.getFirst()));

    var result =
        new ColumnProbeClient(StubChannel.answering(reply)).probe(query).get(5, TimeUnit.SECONDS);
    assertEquals(
        Collections.nCopies(16, new Answer(column, Status.CLEAR, Optional.empty())),
        result.columns());
    assertEquals(Collections.nCopies(16, new Block(STONE, true)), result.blocks());
  }

  @Test
  void carriesExactSigned64EndpointsAndHitsThroughJson() throws Exception {
    long min = Long.MIN_VALUE;
    long max = Long.MAX_VALUE;
    var floor = new Column(max, min, min, min + 511);
    var ceiling = new Column(min, max, max - 511, max);
    var query = new Query(SNAPSHOT, REGISTRY, List.of(floor, ceiling), List.of());
    var floorCoordinates =
        Map.<String, Object>of("x", max, "z", min, "minY", min, "maxY", min + 511);
    var ceilingCoordinates =
        Map.<String, Object>of("x", min, "z", max, "minY", max - 511, "maxY", max);
    var reply = reply();
    reply.put(
        "columns",
        List.of(
            observation(floorCoordinates, Map.of("status", "sturdy", "y", min, "block", STONE)),
            observation(ceilingCoordinates, Map.of("status", "blocked", "y", max, "block", FERN))));
    reply.put("blocks", List.of());
    var channel = StubChannel.answering(Json.parse(Json.encode(reply)));

    var result = new ColumnProbeClient(channel).probe(query).get(5, TimeUnit.SECONDS);

    var params = Json.object(Json.parse(Json.encode(channel.requests.getFirst().params())));
    assertEquals(List.of(floorCoordinates, ceilingCoordinates), params.get("columns"));
    assertEquals(
        List.of(
            new Answer(floor, Status.STURDY, Optional.of(new Hit(min, STONE))),
            new Answer(ceiling, Status.BLOCKED, Optional.of(new Hit(max, FERN)))),
        result.columns());
  }

  @Test
  void anEmptyMembershipRequestHasAnEmptyMembershipReply() throws Exception {
    var query = new Query(SNAPSHOT, REGISTRY, COLUMNS, List.of());
    var reply = reply();
    reply.put("blocks", List.of());
    var channel = StubChannel.answering(reply);
    var result = new ColumnProbeClient(channel).probe(query).get(5, TimeUnit.SECONDS);
    assertEquals(List.of(), channel.requests.getFirst().params().get("blockIds"));
    assertEquals(List.of(), result.blocks());
  }

  /// The other clients read their replies through [Calls], which this one stands for.
  @Test
  void aReplyThatRunsOutOfMemoryFailsTheCallAsStudiosOwn() {
    Map<String, Object> reply =
        new AbstractMap<>() {
          @Override
          public Set<Map.Entry<String, Object>> entrySet() {
            throw new OutOfMemoryError("Java heap space");
          }
        };

    var failure = failure(new ColumnProbeClient(StubChannel.answering(reply)).probe(QUERY));

    assertInstanceOf(UnreadReply.class, failure);
    assertEquals("Studio ran out of memory reading the engine’s reply.", failure.getMessage());
  }

  @ParameterizedTest
  @MethodSource("invalidQueries")
  void rejectsInvalidQueriesBeforeSending(Query query) {
    var channel = StubChannel.answering(reply());
    assertInstanceOf(
        IllegalArgumentException.class, failure(new ColumnProbeClient(channel).probe(query)));
    assertTrue(channel.requests.isEmpty());
  }

  private static Stream<Query> invalidQueries() {
    return Stream.of(
        new Query(SNAPSHOT.substring(7), REGISTRY, COLUMNS, IDS),
        new Query(SNAPSHOT, "sha256:" + "CD".repeat(32), COLUMNS, IDS),
        new Query(SNAPSHOT + "\n", REGISTRY, COLUMNS, IDS),
        new Query(SNAPSHOT, REGISTRY, List.of(), IDS),
        new Query(SNAPSHOT, REGISTRY, Collections.nCopies(17, COLUMNS.getFirst()), IDS),
        new Query(SNAPSHOT, REGISTRY, COLUMNS, Collections.nCopies(17, STONE)),
        new Query(SNAPSHOT, REGISTRY, COLUMNS, List.of("stone")),
        new Query(SNAPSHOT, REGISTRY, COLUMNS, List.of(STONE + "\n")),
        new Query(SNAPSHOT, REGISTRY, COLUMNS, List.of("minecraft:" + "a".repeat(247))),
        queryFor(new Column(17, -8, 88, 87)),
        queryFor(new Column(17, -8, -425, 87)),
        queryFor(new Column(17, -8, Long.MIN_VALUE, Long.MIN_VALUE + 512)),
        queryFor(new Column(17, -8, Long.MAX_VALUE - 512, Long.MAX_VALUE)),
        queryFor(new Column(17, -8, Long.MIN_VALUE + 1, Long.MIN_VALUE)),
        queryFor(new Column(17, -8, Long.MAX_VALUE, Long.MAX_VALUE - 1)),
        queryFor(new Column(17, -8, Long.MIN_VALUE, Long.MAX_VALUE)),
        queryFor(new Column(17, -8, Long.MAX_VALUE, Long.MIN_VALUE)));
  }

  @ParameterizedTest(name = "{0} = {1}")
  @MethodSource("malformedResultFields")
  void rejectsInvalidResultShapeOrCorrelation(String member, Object value) {
    var reply = reply();
    reply.put(member, value);
    assertMalformed(reply);
  }

  private static Stream<Arguments> malformedResultFields() {
    return Stream.of(
        Arguments.of("snapshot", REGISTRY),
        Arguments.of("registry", SNAPSHOT),
        Arguments.of("registry", REGISTRY + "\n"),
        Arguments.of("dimension", "Overworld"),
        Arguments.of("dimension", (Object) null),
        Arguments.of("compile", "unexpected"),
        Arguments.of("columns", REPLY_COLUMNS.reversed()),
        Arguments.of("columns", REPLY_COLUMNS.subList(0, 3)),
        Arguments.of("columns", Collections.nCopies(5, REPLY_COLUMNS.getFirst())),
        Arguments.of("blocks", REPLY_BLOCKS.reversed()),
        Arguments.of("blocks", List.of(REPLY_BLOCKS.getFirst())),
        Arguments.of("blocks", Collections.nCopies(17, REPLY_BLOCKS.getFirst())),
        Arguments.of("blocks", List.of(Map.of("id", STONE, "listed", 1L), REPLY_BLOCKS.getLast())),
        Arguments.of("blocks", List.of(Map.of("id", FERN, "listed", true), REPLY_BLOCKS.getLast())),
        Arguments.of(
            "blocks",
            List.of(Map.of("id", STONE, "listed", true, "extra", 0L), REPLY_BLOCKS.getLast())));
  }

  @ParameterizedTest(name = "column {0}, {1} = {2}")
  @MethodSource("malformedObservationFields")
  void rejectsInvalidObservationFields(int index, String member, Object value) {
    var columns = new ArrayList<>(REPLY_COLUMNS);
    var column = new LinkedHashMap<>(columns.get(index));
    column.put(member, value);
    columns.set(index, column);
    var reply = reply();
    reply.put("columns", columns);
    assertMalformed(reply);
  }

  private static Stream<Arguments> malformedObservationFields() {
    return Stream.of(
        Arguments.of(0, "x", 16L),
        Arguments.of(0, "z", -7L),
        Arguments.of(0, "minY", -423L),
        Arguments.of(0, "maxY", 88L),
        Arguments.of(0, "x", Json.parse("17.0")),
        Arguments.of(0, "z", Json.parse("-8e0")),
        Arguments.of(0, "maxY", Long.MAX_VALUE),
        Arguments.of(0, "y", 88L),
        Arguments.of(0, "y", -425L),
        Arguments.of(0, "y", Long.MIN_VALUE),
        Arguments.of(0, "y", Long.MAX_VALUE),
        Arguments.of(0, "y", Json.parse("87.0")),
        Arguments.of(0, "block", "minecraft:Stone"),
        Arguments.of(0, "block", "minecraft:stone\n"),
        Arguments.of(0, "block", (Object) null),
        Arguments.of(0, "status", "Sturdy"),
        Arguments.of(0, "extra", 0L),
        Arguments.of(1, "y", 88L),
        Arguments.of(1, "block", (Object) null),
        Arguments.of(3, "block", STONE),
        Arguments.of(3, "y", (Object) null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"x", "z", "minY", "maxY", "status", "y", "block"})
  void anOccupiedObservationRequiresEveryField(String member) {
    var columns = new ArrayList<>(REPLY_COLUMNS);
    var column = new LinkedHashMap<>(columns.getFirst());
    column.remove(member);
    columns.set(0, column);
    var reply = reply();
    reply.put("columns", columns);
    assertMalformed(reply);
  }

  @Test
  void preservesEngineRefusalsAndTheChannelDeadline() {
    var missingMethod = new ServeRefusal(-32601, "Method not found", Map.of());
    var refused =
        assertInstanceOf(
            ServeError.class,
            failure(new ColumnProbeClient(StubChannel.failing(missingMethod)).probe(QUERY)));
    assertSame(missingMethod, refused.refusal());

    var deadline = new TimeoutException("Request timed out");
    assertSame(
        deadline, failure(new ColumnProbeClient(StubChannel.failing(deadline)).probe(QUERY)));
  }

  @Test
  void preservesTheStoredFileFindingFromARefusal() {
    var finding = Map.<String, Object>of("code", "AE7006");
    var wire = new ServeRefusal(-32602, "Invalid params", Map.of("finding", finding));
    var client = new ColumnProbeClient(StubChannel.failing(wire));

    var refused = assertInstanceOf(ServeError.Rejected.class, failure(client.probe(QUERY)));
    assertEquals(Optional.of(finding), refused.finding());
  }

  @Test
  void aReplacementBeforeDispatchRefusesTheRequestUnsent() {
    var channel = new PendingChannel();
    channel.replaceOnDispatch = true;
    var probe = new ColumnProbeClient(channel).probe(QUERY);
    assertInstanceOf(LanguageServer.EngineRestartedException.class, failure(probe));
    assertFalse(channel.sent);
  }

  @Test
  void aReplyFromAReplacedConnectionFailsTheProbe() {
    var channel = new PendingChannel();
    var probe = new ColumnProbeClient(channel).probe(QUERY);
    assertTrue(channel.sent);
    channel.generation++;
    channel.wire.complete(reply());
    assertInstanceOf(LanguageServer.EngineRestartedException.class, failure(probe));
  }

  @Test
  void cancellationReachesTheRequestOnTheWire() {
    var channel = new PendingChannel();
    var probe = new ColumnProbeClient(channel).probe(QUERY);
    assertTrue(probe.cancel(false));
    assertTrue(channel.wire.isCancelled());
    assertFalse(channel.wire.complete(reply()));
  }

  private static Query queryFor(Column column) {
    return new Query(SNAPSHOT, REGISTRY, List.of(column), IDS);
  }

  private static Map<String, Object> reply() {
    return new LinkedHashMap<>(
        Map.of(
            "snapshot",
            SNAPSHOT,
            "registry",
            REGISTRY,
            "dimension",
            DIMENSION,
            "columns",
            REPLY_COLUMNS,
            "blocks",
            REPLY_BLOCKS));
  }

  private static Map<String, Object> observation(
      Map<String, Object> column, Map<String, Object> fields) {
    var row = new LinkedHashMap<>(column);
    row.putAll(fields);
    return Map.copyOf(row);
  }

  private static void assertMalformed(Object reply) {
    var error =
        assertInstanceOf(
            MalformedReply.class,
            failure(new ColumnProbeClient(StubChannel.answering(reply)).probe(QUERY)));
    assertEquals(METHOD, error.method());
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS)).getCause();
  }

  private static final class PendingChannel implements ServeChannel {
    private long generation = 1;
    private boolean replaceOnDispatch;
    private boolean sent;
    private final CompletableFuture<Object> wire = new CompletableFuture<>();

    @Override
    public long generation() {
      return generation;
    }

    @Override
    public CompletableFuture<Object> request(
        String method, Map<String, Object> params, long expected) {
      if (replaceOnDispatch) generation++;
      if (generation != expected) {
        return CompletableFuture.failedFuture(new LanguageServer.EngineRestartedException());
      }
      sent = true;
      return wire;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      throw new AssertionError("Expected a pinned request");
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      throw new AssertionError("Unexpected notification " + method);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      throw new AssertionError("Unexpected subscription " + method);
    }
  }
}
