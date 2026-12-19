package org.assemblyengine.studio.agent;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// Replays a scrubbed, reduced agent transcript through real process pipes, never running tools.
public final class FakeAgent {
  /// The site instructions the next prompt must open with, from an `instructions` entry. A
  /// session's first prompt carries them ahead of what the test expects, so the expected prompts
  /// stay as they read without them.
  private static String instructions;

  private FakeAgent() {}

  public static void main(String[] arguments) throws Exception {
    if (arguments[0].equals("version")) {
      System.out.println(arguments[1]);
      return;
    }
    try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
      for (var line : Files.readAllLines(Path.of(arguments[0]), StandardCharsets.UTF_8)) {
        if (!replay(Json.object(Json.parse(line)), input)) return;
      }
      System.err.println("Recorded adapter diagnostics");
      System.err.flush();
      holdPrompts(input, arguments.length > 1 && arguments[1].equals("crash"));
    }
  }

  private static boolean replay(Map<String, Object> entry, BufferedReader input)
      throws IOException, InterruptedException {
    if (entry.containsKey("exit")) {
      System.err.println("Fixture exit");
      System.exit(((Long) entry.get("exit")).intValue());
    } else if (entry.get("stderr") instanceof Map<?, ?> flood) {
      floodStderr(flood);
    } else if (entry.get("environment") instanceof Map<?, ?> expected) {
      expectEnvironment(expected);
    } else if (entry.get("files") instanceof Map<?, ?> files) {
      expectSavedFiles(files);
    } else if (entry.get("write") instanceof Map<?, ?> files) {
      writeFiles(files);
    } else if (entry.get("checkpoint") instanceof Map<?, ?> expected) {
      expectCheckpoint(expected);
    } else if (entry.get("instructions") instanceof String text) {
      instructions = text;
    } else if (entry.get("expectPrompt") instanceof Map<?, ?> expected) {
      expectReviewPrompt(expected, input);
    } else if (entry.get("stdout") instanceof String fragment) {
      // A frame can arrive in pieces, with other transcript steps between writes to the pipe.
      System.out.print(fragment);
      System.out.flush();
    } else if (entry.get("awaitFile") instanceof String gate) {
      awaitFile(Path.of(gate));
    } else if (entry.get("closeStdoutUntil") instanceof String gate) {
      System.out.close();
      awaitFile(Path.of(gate));
    } else if (entry.containsKey("send")) {
      send(entry.get("send"));
    } else {
      return expectMessage(entry.get("expect"), input);
    }
    return true;
  }

  private static void awaitFile(Path gate) throws IOException, InterruptedException {
    try (var watch = gate.getFileSystem().newWatchService()) {
      gate.getParent().register(watch, ENTRY_CREATE);
      while (Files.notExists(gate)) {
        if (!watch.take().reset()) throw new IOException("Fixture gate directory was removed");
      }
    }
  }

  private static void floodStderr(Map<?, ?> flood) {
    var filler = "e".repeat(((Long) flood.get("length")).intValue());
    for (long at = 0; at < (Long) flood.get("lines"); at++) System.err.println(at + " " + filler);
    System.err.flush();
  }

  private static void expectEnvironment(Map<?, ?> expected) {
    // The Java launcher may add variables, so check the required and forbidden ones.
    var actual = System.getenv();
    for (var has : ((Map<?, ?>) expected.get("has")).entrySet())
      if (!has.getValue().equals(actual.get(has.getKey().toString())))
        throw new AssertionError("Expected " + has + " in the environment: " + actual);
    for (var name : (List<?>) expected.get("absent"))
      if (actual.containsKey(name.toString()))
        throw new AssertionError(name + " reached the agent: " + actual.keySet());
  }

  private static void expectSavedFiles(Map<?, ?> files) throws IOException {
    for (var file : files.entrySet()) {
      var path = Path.of(file.getKey().toString());
      if (!Files.readString(path).equals(file.getValue()))
        throw new AssertionError("Open tab was not saved before the prompt: " + path);
    }
  }

  private static void writeFiles(Map<?, ?> files) throws IOException {
    for (var file : files.entrySet()) {
      var path = Path.of(file.getKey().toString()).toAbsolutePath();
      Files.createDirectories(path.getParent());
      Files.writeString(path, file.getValue().toString());
    }
  }

  private static void expectCheckpoint(Map<?, ?> expected) throws IOException {
    boolean found = false;
    try (var paths = Files.walk(Path.of(expected.get("root").toString()))) {
      for (var path : paths.filter(file -> file.endsWith(Path.of("files", "site.ae"))).toList()) {
        if (Files.readString(path).equals(expected.get("text"))) found = true;
      }
    }
    if (!found) throw new AssertionError("No checkpoint preceded the prompt");
  }

  private static void expectReviewPrompt(Map<?, ?> expected, BufferedReader input)
      throws IOException {
    var line = input.readLine();
    if (line == null) throw new AssertionError("No review prompt arrived");
    var request = withoutInstructions(Json.object(Json.parse(line)));
    if (!"session/prompt".equals(request.get("method"))
        || !expected.get("id").equals(request.get("id")))
      throw new AssertionError("Expected a review prompt but received " + line);
    var params = Json.object(request.get("params"));
    var blocks = (List<?>) params.get("prompt");
    if (blocks.size() != 2
        || !Json.object(blocks.getFirst()).get("text").equals(expected.get("context")))
      throw new AssertionError("Review prompt omitted current context: " + line);
    var text = Json.object(blocks.getLast()).get("text").toString();
    for (var fragment : (List<?>) expected.get("contains"))
      if (!text.contains(fragment.toString()))
        throw new AssertionError("Review prompt omitted " + fragment + ": " + text);
  }

  private static boolean expectMessage(Object expected, BufferedReader input) throws IOException {
    var received = input.readLine();
    if (received == null) return false;
    var message = Json.parse(received);
    if (message instanceof Map<?, ?> request) message = withoutInstructions(Json.object(request));
    if (!message.equals(expected))
      throw new AssertionError("Expected " + Json.encode(expected) + " but received " + received);
    return true;
  }

  /// `request` with the owed site instructions taken from the front of its prompt, after checking
  /// they are there word for word. Any other message is returned as it is.
  private static Map<String, Object> withoutInstructions(Map<String, Object> request) {
    if (instructions == null || !"session/prompt".equals(request.get("method"))) return request;
    var params = new LinkedHashMap<>(Json.object(request.get("params")));
    var blocks = new ArrayList<>((List<?>) params.get("prompt"));
    if (blocks.isEmpty() || !instructions.equals(Json.object(blocks.getFirst()).get("text")))
      throw new AssertionError("First prompt did not open with the site instructions: " + request);
    instructions = null;
    blocks.removeFirst();
    params.put("prompt", blocks);
    var stripped = new LinkedHashMap<>(request);
    stripped.put("params", params);
    return stripped;
  }

  private static void holdPrompts(BufferedReader input, boolean crash) throws IOException {
    String line;
    while ((line = input.readLine()) != null) {
      var request = Json.object(Json.parse(line));
      if (!"session/prompt".equals(request.get("method"))) continue;
      if (crash) System.exit(23);
      // A held prompt lets tests close or supersede it before its late answer.
      var next = input.readLine();
      if (next == null) return;
      var incoming = Json.object(Json.parse(next));
      if ("session/new".equals(incoming.get("method"))) answerReplacement(incoming, request);
    }
  }

  private static void answerReplacement(
      Map<String, Object> replacement, Map<String, Object> prompt) {
    send(
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            replacement.get("id"),
            "result",
            Map.of("sessionId", "replacement")));
    send(
        Map.of(
            "jsonrpc", "2.0", "id", prompt.get("id"), "result", Map.of("stopReason", "end_turn")));
    send(
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session/update",
            "params",
            Map.of(
                "sessionId",
                "recorded-session",
                "update",
                Map.of(
                    "sessionUpdate",
                    "agent_message_chunk",
                    "content",
                    Map.of("type", "text", "text", "late")))));
  }

  private static void send(Object message) {
    System.out.println(Json.encode(message));
    System.out.flush();
  }
}
