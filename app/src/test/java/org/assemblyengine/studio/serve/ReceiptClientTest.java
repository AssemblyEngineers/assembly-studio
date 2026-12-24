package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.serve.RollbackComparison.At;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.RollbackComparison.Reason;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ReceiptClientTest {
  private static final String METHOD = "ae/receipts/compareRollback";
  private static final String PLAN = "p-0123456789abcdef";
  private static final String SERVER = "sandbox";
  private static final String SNAPSHOT = "ab".repeat(32);
  private static final String REQUEST = "sha256:" + "cd".repeat(32);
  private static final Query QUERY =
      new Query(
          PLAN,
          SERVER,
          SNAPSHOT,
          List.of(
              new Receipt("r-000000000004", "r-000000000002", Optional.of(REQUEST)),
              new Receipt("r-000000000003", "r-000000000001", Optional.empty())));
  private static final List<Map<String, String>> RECEIPTS =
      List.of(
          Map.of(
              "receipt_id", "r-000000000004", "rolls_back", "r-000000000002", "request", REQUEST),
          Map.of("receipt_id", "r-000000000003", "rolls_back", "r-000000000001"));
  private static final Map<String, Object> PARAMS =
      Map.of("plan_id", PLAN, "server", SERVER, "snapshot", SNAPSHOT, "receipts", RECEIPTS);
  private static final Compared COMPARED =
      new Compared(
          "minecraft:overworld",
          42,
          12,
          3,
          7,
          List.of(new At(8, -64, 1), new At(Integer.MIN_VALUE, 2, Integer.MAX_VALUE)));

  @Test
  void bindsTheExactQueryAndReadsTheEngineSample() throws Exception {
    var channel = StubChannel.answering(comparedReply());
    assertEquals(COMPARED, get(new ReceiptClient(channel).compareRollback(QUERY)));
    assertEquals(List.of(new StubChannel.Sent(METHOD, PARAMS)), channel.requests);
    assertTrue(channel.notifications.isEmpty());
  }

  /// Checking and reading a reply run inside the call's future, which keeps an `Error` to itself.
  @Test
  void aReplyThatRunsOutOfMemoryFailsTheCallAsStudiosOwn() {
    Map<String, Object> reply =
        new AbstractMap<>() {
          @Override
          public Set<Map.Entry<String, Object>> entrySet() {
            throw new OutOfMemoryError("Java heap space");
          }
        };
    var call = new ReceiptClient(StubChannel.answering(reply)).compareRollback(QUERY);

    var failure = assertThrows(ExecutionException.class, () -> get(call));

    assertInstanceOf(UnreadReply.class, failure.getCause());
    assertEquals(
        "Studio ran out of memory reading the engine’s reply.", failure.getCause().getMessage());
  }

  @Test
  void zeroComparedStillReportsPositionsLeftAlone() throws Exception {
    var result = comparedReply();
    result.put("compared", 0L);
    result.put("different", 0L);
    result.put("examples", List.of());
    assertEquals(
        new Compared("minecraft:overworld", 42, 0, 0, 7, List.of()),
        get(new ReceiptClient(StubChannel.answering(result)).compareRollback(QUERY)));
  }

  @ParameterizedTest
  @CsvSource({
    "receipts, RECEIPTS",
    "snapshot, SNAPSHOT",
    "dimension, DIMENSION",
    "early, EARLY",
    "coverage, COVERAGE",
    "overlap, OVERLAP",
    "limit, LIMIT",
    "unreadable, UNREADABLE"
  })
  void anUnavailableReplyCarriesItsExactReason(String wireReason, Reason reason) throws Exception {
    var channel = StubChannel.answering(unavailableReply(wireReason));
    assertEquals(new Unavailable(reason), get(new ReceiptClient(channel).compareRollback(QUERY)));
    assertEquals(List.of(new StubChannel.Sent(METHOD, PARAMS)), channel.requests);
    assertTrue(channel.notifications.isEmpty());
  }

  @Test
  void onlyMethodNotFoundBecomesUnsupported() throws Exception {
    var olderEngine = StubChannel.failing(new ServeRefusal(-32601, "Unknown method", Map.of()));
    assertEquals(
        new Unavailable(Reason.UNSUPPORTED),
        get(new ReceiptClient(olderEngine).compareRollback(QUERY)));
    assertEquals(List.of(new StubChannel.Sent(METHOD, PARAMS)), olderEngine.requests);

    var other = StubChannel.failing(new ServeRefusal(-32602, "Unknown method", Map.of()));
    var refusal =
        assertInstanceOf(
            ServeError.class, failure(new ReceiptClient(other).compareRollback(QUERY)));
    assertEquals(-32602, refusal.code());
  }

  @ParameterizedTest(name = "{0} = {1}")
  @MethodSource("malformedComparedFields")
  void rejectsMalformedComparedReplies(String name, Object value) {
    var result = comparedReply();
    result.put(name, value);
    assertMalformed(result);
  }

  private static Stream<Arguments> malformedComparedFields() {
    return Stream.of(
        Arguments.of("plan_id", "p-0123456789abcdee"),
        Arguments.of("server", "other"),
        Arguments.of("snapshot", "ba".repeat(32)),
        Arguments.of("receipts", RECEIPTS.reversed()),
        Arguments.of("receipts", List.of(RECEIPTS.getFirst())),
        Arguments.of("receipts", withReceiptField(0, "receipt_id", "r-000000000005")),
        Arguments.of("receipts", withReceiptField(0, "rolls_back", "r-000000000005")),
        Arguments.of("receipts", withReceiptField(0, "request", "sha256:" + SNAPSHOT)),
        Arguments.of("receipts", withReceiptField(1, "request", null)),
        Arguments.of("receipts", withReceiptField(1, "path", "receipts")),
        Arguments.of("outcome", "Compared"),
        Arguments.of("reason", "receipts"),
        Arguments.of("dimension", null),
        Arguments.of("dimension", "  "),
        Arguments.of("dimension", "minecraft:"),
        Arguments.of("tick", Json.parse("42.0")),
        Arguments.of("tick", -1L),
        Arguments.of("compared", "12"),
        Arguments.of("compared", (long) Integer.MAX_VALUE),
        Arguments.of("different", 13L),
        Arguments.of("left", -1L),
        Arguments.of("examples", List.of()),
        Arguments.of("examples", Json.parse("[[8,-64,1],[8,-64,1]]")),
        Arguments.of("examples", Json.parse("[[8,-64,1,0]]")),
        Arguments.of("examples", Json.parse("[[8,-64]]")),
        Arguments.of("examples", Json.parse("[[8,-64,2147483648]]")),
        Arguments.of("examples", Json.parse("[[8.0,-64,1]]")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"dimension", "left", "outcome", "receipts", "examples"})
  void requiredReplyFieldsCannotBeOmitted(String name) {
    var result = comparedReply();
    result.remove(name);
    assertMalformed(result);
  }

  @Test
  void unavailableMustEchoTheQueryAndCarryOnlyAWireReason() {
    assertMalformed(unavailableReply("unsupported"));
    var extra = unavailableReply("early");
    extra.put("compared", 0L);
    assertMalformed(extra);
    var mismatch = unavailableReply("early");
    mismatch.put("receipts", RECEIPTS.reversed());
    assertMalformed(mismatch);
    assertMalformed(null);
    assertMalformed(List.of());
  }

  @Test
  void preservesTransportFailures() {
    var problem = new IOException("Connection lost");
    assertSame(
        problem, failure(new ReceiptClient(StubChannel.failing(problem)).compareRollback(QUERY)));
  }

  @Test
  void cancellationReachesTheWireAndALateReplyCannotCompleteTheComparison() throws Exception {
    var channel = new ReplaceableChannel();
    var client = new ReceiptClient(channel);
    var cancelled = client.compareRollback(QUERY);
    var wire = channel.replies.getFirst();
    assertTrue(cancelled.cancel(false));
    assertTrue(wire.isCancelled());
    assertFalse(wire.complete(comparedReply()));
    assertTrue(cancelled.isCancelled());

    var next = client.compareRollback(QUERY);
    channel.replies.getLast().complete(comparedReply());
    assertEquals(COMPARED, get(next));
  }

  @Test
  void replacementBeforeDispatchRefusesTheRequestUnsent() throws Exception {
    var channel = new ReplaceableChannel();
    channel.replaceOnDispatch = true;
    var client = new ReceiptClient(channel);
    assertInstanceOf(
        LanguageServer.EngineRestartedException.class, failure(client.compareRollback(QUERY)));
    assertTrue(channel.replies.isEmpty());

    var current = client.compareRollback(QUERY);
    channel.replies.getFirst().complete(comparedReply());
    assertEquals(COMPARED, get(current));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void replacementDiscardsLateResultsAndRefusals(boolean refusal) throws Exception {
    var channel = new ReplaceableChannel();
    var client = new ReceiptClient(channel);
    var stale = client.compareRollback(QUERY);
    var oldWire = channel.replies.getFirst();
    channel.generation++;

    var current = client.compareRollback(QUERY);
    if (refusal)
      oldWire.completeExceptionally(new ServeRefusal(-32601, "Unknown method", Map.of()));
    else oldWire.complete(comparedReply());
    assertInstanceOf(LanguageServer.EngineRestartedException.class, failure(stale));
    assertFalse(current.isDone());
    channel.replies.getLast().complete(comparedReply());
    assertEquals(COMPARED, get(current));
    assertEquals(List.of(1L, 2L), channel.sentOn);
  }

  private static Map<String, Object> comparedReply() {
    var result = new LinkedHashMap<>(PARAMS);
    result.putAll(
        Json.object(
            Json.parse(
                """
                {"outcome":"compared","dimension":"minecraft:overworld","tick":42,"compared":12,
                 "different":3,"left":7,"examples":[[8,-64,1],[-2147483648,2,2147483647]]}
                """)));
    return result;
  }

  private static Map<String, Object> unavailableReply(String reason) {
    var result = new LinkedHashMap<>(PARAMS);
    result.put("outcome", "unavailable");
    result.put("reason", reason);
    return result;
  }

  private static List<Map<String, String>> withReceiptField(int index, String name, String value) {
    var receipts = new ArrayList<>(RECEIPTS);
    var receipt = new LinkedHashMap<>(receipts.get(index));
    receipt.put(name, value);
    receipts.set(index, receipt);
    return receipts;
  }

  private static void assertMalformed(Object result) {
    var client = new ReceiptClient(StubChannel.answering(result));
    var error = assertInstanceOf(MalformedReply.class, failure(client.compareRollback(QUERY)));
    assertEquals(METHOD, error.method());
  }

  private static <T> T get(CompletableFuture<T> future) throws Exception {
    return future.get(5, TimeUnit.SECONDS);
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS)).getCause();
  }

  /// Lets a reply arrive after the active connection changes, without relying on thread timing.
  private static final class ReplaceableChannel implements ServeChannel {
    private long generation = 1;
    private boolean replaceOnDispatch;
    private final List<Long> sentOn = new ArrayList<>();
    private final List<CompletableFuture<Object>> replies = new ArrayList<>();

    @Override
    public long generation() {
      return generation;
    }

    @Override
    public CompletableFuture<Object> request(
        String method, Map<String, Object> params, long expectedGeneration) {
      if (replaceOnDispatch) {
        generation++;
        replaceOnDispatch = false;
      }
      if (generation != expectedGeneration) {
        return CompletableFuture.failedFuture(new LanguageServer.EngineRestartedException());
      }
      sentOn.add(generation);
      var reply = new CompletableFuture<Object>();
      replies.add(reply);
      return reply;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      throw new AssertionError("Expected a request pinned to the active connection");
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      throw new AssertionError("Unexpected notification " + method);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      throw new AssertionError("Unexpected subscription " + method);
    }
  }
}
