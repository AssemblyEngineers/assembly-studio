package org.assemblyengine.studio.capture;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// A stand-in agent that starts a turn and never ends it, so the agent pane can be captured while
/// it works. It speaks the agent protocol over its pipes, runs nothing and writes no files.
public final class CaptureAgent {
  /// What the agent waits on once it has read the design file.
  enum Pause {
    /// A step of its own that is still running.
    WORKING,
    /// The builder's answer to a permission card.
    ASKING
  }

  private static final String SESSION = "capture";
  private static final Map<String, Object> READ =
      Map.of("toolCallId", "read", "title", "Read pavilion.ae", "kind", "read");
  private static final Map<String, Object> EDIT =
      Map.of(
          "toolCallId",
          "raise-pillars",
          "title",
          "Edit pavilion.ae",
          "kind",
          "edit",
          "rawInput",
          Map.of("file_path", "pavilion.ae"),
          "content",
          List.of(
              Map.of(
                  "type",
                  "diff",
                  "path",
                  "pavilion.ae",
                  "oldText",
                  "  box = { min = [4, 2, 5] max = [4, 5, 5] }",
                  "newText",
                  "  box = { min = [4, 2, 5] max = [4, 6, 5] }")));

  // Studio answers for edits inside the site itself, so only a command makes it ask.
  private static final Map<String, Object> MEASURE =
      Map.of(
          "toolCallId",
          "measure",
          "title",
          "python3 tools/headroom.py pavilion.ae",
          "kind",
          "execute",
          "rawInput",
          Map.of("command", "python3 tools/headroom.py pavilion.ae"));

  private CaptureAgent() {}

  /// The command line Studio starts this agent with.
  static String command(Pause pause) {
    var java = Path.of(System.getProperty("java.home"), "bin", "java");
    return String.join(
        " ",
        quoted(java.toString()),
        "-cp",
        quoted(System.getProperty("java.class.path")),
        CaptureAgent.class.getName(),
        pause.name());
  }

  private static String quoted(String word) {
    return '"' + word + '"';
  }

  public static void main(String[] arguments) throws IOException {
    var pause = Pause.valueOf(arguments[0]);
    try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
      String line;
      while ((line = input.readLine()) != null) {
        var message = Json.object(Json.parse(line));
        switch (String.valueOf(message.get("method"))) {
          case "initialize" ->
              answer(
                  message,
                  Map.of(
                      "protocolVersion",
                      1,
                      "agentInfo",
                      Map.of("name", "sample-agent", "title", "Sample agent", "version", "1.0")));
          case "session/new" ->
              answer(message, Map.of("sessionId", SESSION, "configOptions", options()));
          case "session/set_mode" -> answer(message, Map.of());
          case "session/prompt" -> startTurn(pause);
          default -> {
            // Studio's other messages need no reply for a turn to stay open.
          }
        }
      }
    }
  }

  private static List<Object> options() {
    return List.of(
        option("mode", "Mode", "mode", "Ask before edits"),
        option("model", "Model", "model", "Balanced"));
  }

  private static Map<String, Object> option(
      String id, String name, String category, String choice) {
    return Map.of(
        "id",
        id,
        "name",
        name,
        "category",
        category,
        "type",
        "select",
        "currentValue",
        "first",
        "options",
        List.of(Map.of("value", "first", "name", choice)));
  }

  private static void startTurn(Pause pause) {
    update("tool_call", READ, "completed");
    update(
        "agent_message_chunk",
        Map.of(
            "content",
            Map.of(
                "type",
                "text",
                "text",
                "The pillars rise from y 2 to y 5 and the eaves sit at y 6. Raising the pillars one"
                    + " block gives the headroom you asked for, so I'll start with those.")));
    if (pause == Pause.WORKING) {
      update("tool_call", EDIT, "in_progress");
    } else {
      update("tool_call", MEASURE, "pending");
      send(
          Map.of(
              "id",
              "permission",
              "method",
              "session/request_permission",
              "params",
              Map.of(
                  "sessionId",
                  SESSION,
                  "toolCall",
                  MEASURE,
                  "options",
                  List.of(
                      Map.of("optionId", "allow", "name", "Allow", "kind", "allow_once"),
                      Map.of("optionId", "deny", "name", "Deny", "kind", "reject_once")))));
    }
  }

  private static void update(String kind, Map<String, Object> fields, String status) {
    var all = new HashMap<>(fields);
    all.put("status", status);
    update(kind, all);
  }

  private static void update(String kind, Map<String, Object> fields) {
    var all = new HashMap<>(fields);
    all.put("sessionUpdate", kind);
    send(Map.of("method", "session/update", "params", Map.of("sessionId", SESSION, "update", all)));
  }

  private static void answer(Map<String, Object> request, Map<String, Object> result) {
    send(Map.of("id", request.get("id"), "result", result));
  }

  private static void send(Map<String, Object> message) {
    var all = new HashMap<>(message);
    all.put("jsonrpc", "2.0");
    System.out.println(Json.encode(all));
    System.out.flush();
  }
}
