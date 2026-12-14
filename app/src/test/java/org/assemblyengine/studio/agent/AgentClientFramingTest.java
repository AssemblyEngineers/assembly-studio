package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentProtocol.TextUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.Update;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AgentClientFramingTest {
  private static final int LIMIT = 8 * 1024 * 1024;
  private static final String SESSION = "current";

  @TempDir Path site;
  private final ChildProcesses children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);

  @AfterEach
  void stopChildren() {
    children.stopAll();
  }

  @Test
  void aPartialUpdateRemainsInOrderAcrossCancellationAndListenerFailure() throws Exception {
    var frame = Json.encode(update(SESSION, "first"));
    int split = frame.indexOf("first") + 2;
    try (var client =
        start(
            List.of(
                expectPrompt(),
                Map.of("stdout", frame.substring(0, split)),
                Map.of(
                    "expect",
                    Map.of(
                        "jsonrpc",
                        "2.0",
                        "method",
                        "session/cancel",
                        "params",
                        Map.of("sessionId", SESSION))),
                Map.of("stdout", frame.substring(split) + "\n"),
                Map.of("send", update("old", "stale")),
                Map.of("send", update(SESSION, "second")),
                reply(3, Map.of("stopReason", "cancelled"))))) {
      var session = openSession(client);
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(update -> {
        throw new IllegalStateException("Disposed view");
      });
      client.subscribe(updates::add);

      var result = client.prompt(session, "Inspect");
      client.cancel(session);

      assertText(updates.poll(5, TimeUnit.SECONDS), "first");
      assertText(updates.poll(5, TimeUnit.SECONDS), "second");
      assertEquals("cancelled", result.get(5, TimeUnit.SECONDS).stopReason());
    }
  }

  @Test
  void anInvalidErrorEnvelopeFailsEvenWhenItsRequestIsUnknown() throws Exception {
    var invalid =
        Map.of(
            "jsonrpc", "2.0", "id", 99, "error", Map.of("code", "invalid", "message", "Refused"));
    try (var client = start(List.of(expectPrompt(), Map.of("send", invalid)))) {
      var session = openSession(client);

      assertFailure(
          client.prompt(session, "Inspect"),
          IllegalArgumentException.class,
          "Invalid ACP error code");
    }
  }

  @Test
  void anOverlongUnterminatedInputFrameFailsThePendingPrompt() throws Exception {
    try (var client = start(List.of(expectPrompt(), Map.of("stdout", " ".repeat(LIMIT + 1))))) {
      var session = openSession(client);

      assertFailure(
          client.prompt(session, "Inspect"), IOException.class, "ACP line exceeds the 8 MiB limit");
    }
  }

  @Test
  void theOutputLimitCountsUtf8Bytes() throws Exception {
    try (var client = start(List.of())) {
      var session = openSession(client);

      assertFailure(
          client.prompt(session, "é".repeat(LIMIT / 2)),
          IOException.class,
          "ACP message exceeds the 8 MiB limit");
    }
  }

  private static void assertText(Update update, String expected) {
    var text = assertInstanceOf(TextUpdate.class, update);
    assertEquals(SESSION, text.sessionId());
    assertEquals(expected, text.text().prose());
  }

  private static void assertFailure(
      CompletableFuture<?> result, Class<? extends Throwable> type, String message) {
    var failure = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
    assertEquals(message, assertInstanceOf(type, failure.getCause()).getMessage());
  }

  private static Session openSession(AgentClient client) throws Exception {
    client.initialize().get(5, TimeUnit.SECONDS);
    return client.newSession().get(5, TimeUnit.SECONDS);
  }

  private AgentClient start(List<Map<String, Object>> tail) throws Exception {
    var policy = new AgentPolicy(site, site.resolve("ae"), Map.of());
    var transcript = new ArrayList<Map<String, Object>>();
    transcript.add(
        expect(
            1,
            "initialize",
            Map.of(
                "protocolVersion",
                1,
                "clientCapabilities",
                Map.of(
                    "fs", Map.of("readTextFile", false, "writeTextFile", false), "terminal", false),
                "clientInfo",
                Map.of("name", "assembly-studio", "title", "Assembly Studio", "version", "1"))));
    transcript.add(reply(1, Map.of("protocolVersion", 1)));
    transcript.add(
        expect(
            2,
            "session/new",
            Map.of("cwd", site.toString(), "mcpServers", List.of(), "_meta", policy.meta())));
    transcript.add(reply(2, Map.of("sessionId", SESSION)));
    transcript.addAll(tail);
    var script = Files.createTempFile(site, "framing-", ".jsonl");
    Files.write(script, transcript.stream().map(Json::encode).toList());
    return AgentClient.start(
            AgentClientTest.command(script),
            policy,
            AgentClient.SYSTEM,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()))
        .get(5, TimeUnit.SECONDS);
  }

  private static Map<String, Object> expectPrompt() {
    return expect(
        3,
        "session/prompt",
        Map.of("sessionId", SESSION, "prompt", List.of(Map.of("type", "text", "text", "Inspect"))));
  }

  private static Map<String, Object> expect(int id, String method, Map<String, Object> params) {
    return Map.of("expect", Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
  }

  private static Map<String, Object> reply(int id, Map<String, Object> result) {
    return Map.of("send", Map.of("jsonrpc", "2.0", "id", id, "result", result));
  }

  private static Map<String, Object> update(String session, String text) {
    return Map.of(
        "jsonrpc",
        "2.0",
        "method",
        "session/update",
        "params",
        Map.of(
            "sessionId",
            session,
            "update",
            Map.of(
                "sessionUpdate",
                "agent_message_chunk",
                "content",
                Map.of("type", "text", "text", text))));
  }
}
