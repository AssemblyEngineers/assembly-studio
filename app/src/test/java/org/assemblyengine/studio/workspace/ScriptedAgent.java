package org.assemblyengine.studio.workspace;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.FakeAgent;
import org.assemblyengine.studio.json.Json;

/// The ACP handshake shared by panel and workspace tests using the scripted adapter.
public final class ScriptedAgent {
  private ScriptedAgent() {}

  public static List<String> command(Path script) {
    return List.of(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp",
        location(FakeAgent.class) + File.pathSeparator + location(Json.class),
        FakeAgent.class.getName(),
        script.toString());
  }

  public static String commandLine(Path script) {
    return command(script).stream().map(arg -> "\"" + arg + "\"").collect(Collectors.joining(" "));
  }

  private static String location(Class<?> type) {
    return Path.of(
            URI.create(type.getProtectionDomain().getCodeSource().getLocation().toExternalForm()))
        .toString();
  }

  public static void writeScript(Path script, AgentPolicy policy, List<Map<String, Object>> turns)
      throws IOException {
    writeScript(script, policy, Map.of("sessionId", "s"), turns);
  }

  /// @param opened what the agent answers to session/new
  public static void writeScript(
      Path script, AgentPolicy policy, Map<String, Object> opened, List<Map<String, Object>> turns)
      throws IOException {
    writeScript(script, policy, opened, List.of(), turns);
  }

  /// @param opened what the agent answers to session/new
  /// @param settingMode what the agent sends after Studio sets the session's mode and before it
  ///   answers, as the Claude adapter sends the mode it changed to
  public static void writeScript(
      Path script,
      AgentPolicy policy,
      Map<String, Object> opened,
      List<Map<String, Object>> settingMode,
      List<Map<String, Object>> turns)
      throws IOException {
    var entries = new ArrayList<Map<String, Object>>();
    entries.add(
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
    entries.add(reply(1, Map.of("protocolVersion", 1)));
    entries.add(
        expect(
            2,
            "session/new",
            Map.of(
                "cwd", policy.site().toString(), "mcpServers", List.of(), "_meta", policy.meta())));
    entries.add(reply(2, opened));
    entries.add(expect(3, "session/set_mode", Map.of("sessionId", "s", "modeId", "default")));
    entries.addAll(settingMode);
    entries.add(reply(3, Map.of()));
    entries.add(instructions(policy));
    entries.addAll(turns);
    Files.write(script, entries.stream().map(Json::encode).toList());
  }

  /// The site instructions the session's first prompt opens with, checked by [FakeAgent] before the
  /// prompt is compared with what a test expects.
  public static Map<String, Object> instructions(AgentPolicy policy) {
    return Map.of("instructions", policy.instructionsBlock());
  }

  public static Map<String, Object> expect(int id, String method, Map<String, Object> params) {
    return Map.of("expect", Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
  }

  public static Map<String, Object> reply(int id, Map<String, Object> result) {
    return Map.of("send", Map.of("jsonrpc", "2.0", "id", id, "result", result));
  }

  public static Map<String, Object> prompt(String context, String message) {
    return Map.of(
        "sessionId",
        "s",
        "prompt",
        List.of(Map.of("type", "text", "text", context), Map.of("type", "text", "text", message)));
  }

  public static Map<String, Object> text(String text) {
    return update(
        Map.of(
            "sessionUpdate",
            "agent_message_chunk",
            "content",
            Map.of("type", "text", "text", text)));
  }

  public static Map<String, Object> update(Map<String, Object> update) {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session/update",
            "params",
            Map.of("sessionId", "s", "update", update)));
  }
}
