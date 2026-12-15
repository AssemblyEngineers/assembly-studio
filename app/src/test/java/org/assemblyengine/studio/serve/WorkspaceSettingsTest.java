package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Jobs.Box;
import org.assemblyengine.studio.api.Jobs.Cell;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer.EngineRestartedException;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceSettingsTest {
  private static final String METHOD = "ae/workspace/settings";
  private static final String SNAPSHOT =
      "036acac3efeacfd7befa86969f039b4e13d00f7842feab060392a69c21a9c4fe";
  private static final Map<String, Object> PLAIN = Map.of("effective", true, "snapshot", SNAPSHOT);
  private static final Map<String, Object> WITH_PROTECTIONS =
      Map.of("effective", true, "snapshot", SNAPSHOT, "protections", true);
  private final Channel channel = new Channel();
  private final WorkspaceClient workspace = new WorkspaceClient(channel);

  @Test
  void requestsEffectiveSettingsAndKeepsInclusiveBoxesInReplyOrder() throws Exception {
    var request = workspace.settings(SNAPSHOT);
    assertEquals(List.of(WITH_PROTECTIONS), channel.params);
    channel
        .answer()
        .complete(
            reply(
                """
                ,"protections":[
                  {"min":[18,-4,9],"max":[18,-4,9]},
                  {"min":[-9223372036854775808,-6,-7],"max":[9223372036854775807,-2,9]}]
                """));
    assertEquals(
        Optional.of(
            List.of(
                new Box(new Cell(18, -4, 9), new Cell(18, -4, 9)),
                new Box(new Cell(Long.MIN_VALUE, -6, -7), new Cell(Long.MAX_VALUE, -2, 9)))),
        request.get(5, TimeUnit.SECONDS).protections());
    assertEquals(List.of(WITH_PROTECTIONS), channel.params);
  }

  @Test
  void omissionAndKnownAbsenceRemainDistinctWithoutRetrying() throws Exception {
    var unknown = workspace.settings();
    channel.answer().complete(reply(""));
    assertEquals(Optional.empty(), unknown.get(5, TimeUnit.SECONDS).protections());

    var absent = workspace.settings(SNAPSHOT);
    channel.answer().complete(reply(",\"protections\":[]"));
    assertEquals(Optional.of(List.of()), absent.get(5, TimeUnit.SECONDS).protections());
    assertEquals(
        List.of(Map.of("effective", true, "protections", true), WITH_PROTECTIONS), channel.params);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "null",
        "{}",
        "[null]",
        "[{\"min\":[0,0,0]}]",
        "[{\"min\":[0,0,0],\"max\":[1,1,1],\"name\":\"extra\"}]",
        "[{\"min\":[0,0],\"max\":[0,0,0]}]",
        "[{\"min\":[0,0,0],\"max\":[0,0,0,0]}]",
        "[{\"min\":[\"0\",0,0],\"max\":[0,0,0]}]",
        "[{\"min\":[0,0.0,0],\"max\":[0,0,0]}]",
        "[{\"min\":[0,0,0],\"max\":[0,0,0e0]}]",
        "[{\"min\":[1,0,0],\"max\":[0,0,0]}]",
        "[{\"min\":[0,1,0],\"max\":[0,0,0]}]",
        "[{\"min\":[0,0,0],\"max\":[0,0,0]},{\"min\":[0,0,1],\"max\":[0,0,0]}]"
      })
  void malformedOrInvertedProtectionsFailTheWholeRead(String protections) {
    var request = workspace.settings(SNAPSHOT);
    channel.answer().complete(reply(",\"protections\":" + protections));
    assertMalformed(request);
  }

  @Test
  void aCoordinateOutsideTheSignedLongDomainIsMalformed() {
    var request = workspace.settings(SNAPSHOT);
    var frame = reply("");
    frame.put(
        "protections",
        List.of(
            Map.of(
                "min", List.of(0L, 0L, 0L),
                "max", List.of(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE), 0L, 0L))));
    channel.answer().complete(frame);
    assertMalformed(request);
  }

  @Test
  void anOlderEngineGetsOnePlainReadOfTheSameSnapshot() throws Exception {
    var request = workspace.settings(SNAPSHOT);
    channel.refuseOption();
    assertEquals(List.of(WITH_PROTECTIONS, PLAIN), channel.params);
    channel.answer().complete(StubChannel.recorded("workspace.jsonl", METHOD, PLAIN));
    var settings = request.get(5, TimeUnit.SECONDS);
    assertEquals(SNAPSHOT, settings.retained().snapshot());
    assertEquals(Optional.empty(), settings.protections());
    assertEquals(
        List.of("corridor"),
        settings.groups().stream().map(WorkspaceClient.SettingsGroup::group).toList());
  }

  @Test
  void theFallbackRefusalIsReturnedWithoutAnotherRead() {
    var request = workspace.settings(SNAPSHOT);
    channel.refuseOption();
    channel.refuseOption();
    assertInstanceOf(ServeError.Rejected.class, failure(request));
    assertEquals(List.of(WITH_PROTECTIONS, PLAIN), channel.params);
  }

  @Test
  void anyOtherRefusalOrTransportFailureEndsTheFirstRead() {
    for (var problem :
        List.of(
            new ServeRefusal(-32602, "Unknown group", Map.of()),
            new ServeRefusal(-32801, "Content modified", Map.of()),
            new ServeRefusal(-32800, "Request cancelled", Map.of()),
            new ServeRefusal(-32603, "Invalid params", Map.of()),
            new IOException("Connection closed"))) {
      var request = workspace.settings(SNAPSHOT);
      channel.answer().completeExceptionally(problem);
      var cause = failure(request);
      assertEquals(problem.getMessage(), cause.getMessage());
    }
    assertEquals(Collections.nCopies(5, WITH_PROTECTIONS), channel.params);
  }

  @Test
  void cancellationBeforeTheRefusalCancelsTheProbeWithoutFallingBack() {
    var request = workspace.settings(SNAPSHOT);
    assertTrue(request.cancel(false));
    assertTrue(channel.answer().isCancelled());
    assertEquals(List.of(WITH_PROTECTIONS), channel.params);
  }

  @Test
  void cancellationAfterTheRefusalCancelsThePlainRead() {
    var request = workspace.settings(SNAPSHOT);
    channel.refuseOption();
    assertTrue(request.cancel(false));
    assertTrue(channel.answer().isCancelled());
    assertEquals(List.of(WITH_PROTECTIONS, PLAIN), channel.params);
  }

  @Test
  void aRefusalFromAReplacedConnectionCannotStartAFallback() {
    var request = workspace.settings(SNAPSHOT);
    channel.generation++;
    channel.refuseOption();
    assertInstanceOf(EngineRestartedException.class, failure(request));
    assertEquals(List.of(WITH_PROTECTIONS), channel.params);
  }

  @Test
  void aLatePlainReplyCannotCrossConnections() throws Exception {
    var request = workspace.settings(SNAPSHOT);
    channel.refuseOption();
    channel.generation++;
    channel.answer().complete(reply(""));
    assertInstanceOf(EngineRestartedException.class, failure(request));

    var replacement = workspace.settings(SNAPSHOT);
    assertEquals(List.of(WITH_PROTECTIONS, PLAIN, WITH_PROTECTIONS), channel.params);
    channel.answer().complete(reply(",\"protections\":[]"));
    assertEquals(Optional.of(List.of()), replacement.get(5, TimeUnit.SECONDS).protections());
  }

  private static Map<String, Object> reply(String extras) {
    return Json.object(
        Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,"groups":[]%s}
            """
                .formatted(SNAPSHOT, extras)));
  }

  private void assertMalformed(CompletableFuture<?> request) {
    assertEquals(METHOD, assertInstanceOf(MalformedReply.class, failure(request)).method());
    assertEquals(List.of(WITH_PROTECTIONS), channel.params);
  }

  private static Throwable failure(CompletableFuture<?> request) {
    return assertThrows(ExecutionException.class, () -> request.get(5, TimeUnit.SECONDS))
        .getCause();
  }

  private static final class Channel implements ServeChannel {
    private final List<Map<String, Object>> params = new ArrayList<>();
    private final List<CompletableFuture<Object>> replies = new ArrayList<>();
    private long generation = 1;

    @Override
    public long generation() {
      return generation;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> fields) {
      assertEquals(METHOD, method);
      params.add(Map.copyOf(fields));
      var reply = new CompletableFuture<Object>();
      replies.add(reply);
      return reply;
    }

    CompletableFuture<Object> answer() {
      return replies.getLast();
    }

    void refuseOption() {
      assertTrue(
          answer().completeExceptionally(new ServeRefusal(-32602, "Invalid params", Map.of())));
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      throw new AssertionError(method);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      throw new AssertionError(method);
    }
  }
}
