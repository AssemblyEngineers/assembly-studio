package org.assemblyengine.studio.agent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// Replays a scrubbed, reduced agent transcript through real process pipes, never running tools.
public final class FakeAgent {
  private FakeAgent() {}

  public static void main(String[] arguments) throws Exception {
    if (arguments[0].equals("version")) {
      System.out.println(arguments[1]);
      return;
    }
    try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
      for (var line : Files.readAllLines(Path.of(arguments[0]), StandardCharsets.UTF_8)) {
        var entry = Json.object(Json.parse(line));
        if (entry.containsKey("exit")) {
          System.err.println("Fixture exit");
          System.exit(((Long) entry.get("exit")).intValue());
        }
        if (entry.get("stderr") instanceof Map<?, ?> flood) {
          // Lines on the error stream, for the limits on what is kept of it.
          var filler = "e".repeat(((Long) flood.get("length")).intValue());
          for (long at = 0; at < (Long) flood.get("lines"); at++)
            System.err.println(at + " " + filler);
          System.err.flush();
          continue;
        }
        if (entry.get("environment") instanceof Map<?, ?> expected) {
          // The process's own environment, which is what Studio gave it. The Java launcher may add
          // a variable of its own, so what is checked is what must be there and what must not.
          var actual = System.getenv();
          for (var has : ((Map<?, ?>) expected.get("has")).entrySet())
            if (!has.getValue().equals(actual.get(has.getKey().toString())))
              throw new AssertionError("Expected " + has + " in the environment: " + actual);
          for (var name : (java.util.List<?>) expected.get("absent"))
            if (actual.containsKey(name.toString()))
              throw new AssertionError(name + " reached the agent: " + actual.keySet());
          continue;
        }
        if (entry.get("files") instanceof Map<?, ?> files) {
          for (var file : files.entrySet()) {
            var path = Path.of(file.getKey().toString());
            if (!Files.readString(path).equals(file.getValue()))
              throw new AssertionError("Open tab was not saved before the prompt: " + path);
          }
          continue;
        }
        if (entry.get("write") instanceof Map<?, ?> files) {
          for (var file : files.entrySet()) {
            var path = Path.of(file.getKey().toString()).toAbsolutePath();
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue().toString());
          }
          continue;
        }
        if (entry.get("checkpoint") instanceof Map<?, ?> expected) {
          var found = false;
          try (var paths = Files.walk(Path.of(expected.get("root").toString()))) {
            for (var path :
                paths.filter(file -> file.endsWith(Path.of("files", "site.ae"))).toList()) {
              if (Files.readString(path).equals(expected.get("text"))) found = true;
            }
          }
          if (!found) throw new AssertionError("No checkpoint preceded the prompt");
          continue;
        }
        if (entry.get("expectPrompt") instanceof Map<?, ?> expected) {
          var lineIn = input.readLine();
          if (lineIn == null) throw new AssertionError("No review prompt arrived");
          var request = Json.object(Json.parse(lineIn));
          if (!"session/prompt".equals(request.get("method"))
              || !expected.get("id").equals(request.get("id")))
            throw new AssertionError("Expected a review prompt but received " + lineIn);
          var params = Json.object(request.get("params"));
          var blocks = (java.util.List<?>) params.get("prompt");
          if (blocks.size() != 2
              || !Json.object(blocks.getFirst()).get("text").equals(expected.get("context")))
            throw new AssertionError("Review prompt omitted current context: " + lineIn);
          var text = Json.object(blocks.getLast()).get("text").toString();
          for (var fragment : (java.util.List<?>) expected.get("contains")) {
            if (!text.contains(fragment.toString()))
              throw new AssertionError("Review prompt omitted " + fragment + ": " + text);
          }
          continue;
        }
        if (entry.containsKey("send")) {
          System.out.println(Json.encode(entry.get("send")));
          System.out.flush();
        } else {
          var received = input.readLine();
          if (received == null) return;
          if (!Json.parse(received).equals(entry.get("expect")))
            throw new AssertionError(
                "Expected " + Json.encode(entry.get("expect")) + " but received " + received);
        }
      }
      System.err.println("Recorded adapter diagnostics");
      System.err.flush();
      String line;
      while ((line = input.readLine()) != null) {
        var request = Json.object(Json.parse(line));
        if ("session/prompt".equals(request.get("method"))) {
          if (arguments.length > 1 && arguments[1].equals("crash")) System.exit(23);
          // A held prompt lets tests close or supersede it before its late answer.
          var next = input.readLine();
          if (next == null) return;
          var incoming = Json.object(Json.parse(next));
          if ("session/new".equals(incoming.get("method"))) {
            send(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    incoming.get("id"),
                    "result",
                    Map.of("sessionId", "replacement")));
            send(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    request.get("id"),
                    "result",
                    Map.of("stopReason", "end_turn")));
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
        }
      }
    }
  }

  private static void send(Object message) {
    System.out.println(Json.encode(message));
    System.out.flush();
  }
}
