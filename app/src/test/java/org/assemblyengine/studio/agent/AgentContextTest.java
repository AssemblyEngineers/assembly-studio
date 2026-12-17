package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class AgentContextTest {
  // What ACP's text content block may hold.
  private static final Set<String> TEXT_BLOCK = Set.of("type", "text", "annotations", "_meta");

  /// The recording's messages are what Studio sends: every prompt block is plain ACP text, and the
  /// note an attachment block came from is kept beside the message, not inside it.
  @Test
  void recordedPromptsHoldOnlyWhatACPTextBlocksHave() throws Exception {
    try (var input = AgentRecording.class.getResourceAsStream("demo-session.jsonl");
        var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
      int prompts = 0;
      for (var line = lines.readLine(); line != null; line = lines.readLine()) {
        var message = Json.object(Json.object(Json.parse(line)).get("msg"));
        if (!"session/prompt".equals(message.get("method"))) continue;
        prompts++;
        for (var block : (List<?>) Json.object(message.get("params")).get("prompt")) {
          var fields = Json.object(block);
          assertEquals("text", fields.get("type"));
          assertTrue(TEXT_BLOCK.containsAll(fields.keySet()), fields.keySet().toString());
        }
      }
      assertEquals(1, prompts);
    }
  }

  @Test
  void contextHasDeterministicEscapedFieldsAndSnapshotsItsLists() {
    var camera = new ArrayList<>(List.of(1d, 2d, 3d, 4d, 5d, 6d));
    var findings = new ArrayList<>(List.of("error E001: Conflict\nInspect cells"));
    var context =
        new AgentContext(
            "east_approach",
            "plots/east.ae",
            camera,
            findings,
            "/sites/example/.ae/studio/annotations.json",
            "a4bbaa74",
            "48098cc5");
    camera.clear();
    findings.clear();
    assertEquals(
        "Site details (camera: x, y, z, yaw, pitch, distance; snapshot and registry: the world"
            + " snapshot and block list the site uses now)\n"
            + "{\"selection\":\"east_approach\",\"openFile\":\"plots/east.ae\","
            + "\"camera\":[1.0,2.0,3.0,4.0,5.0,6.0],"
            + "\"findings\":[\"error E001: Conflict\\nInspect cells\"],"
            + "\"annotations\":\"/sites/example/.ae/studio/annotations.json\","
            + "\"snapshot\":\"a4bbaa74\",\"registry\":\"48098cc5\"}",
        context.text());
    assertEquals(context.text(), context.text());
  }

  /// Which engine to run, and what not to run, is said once as the session starts, so nothing sent
  /// with a message can say otherwise.
  @Test
  void contextNamesNoEngineAndNoCommand() {
    var text = new AgentContext("", "", List.of(), List.of(), "/s/annotations.json").text();
    for (var word : List.of("engine", "servers", "check", "plan", "apply"))
      assertFalse(text.contains(word), word);
  }

  @Test
  void recordedSessionIsAboutThePavilionAndAttachesItsNote() {
    var messages = new ArrayList<String>();
    var attachments = new ArrayList<String>();
    var updates = new ArrayList<AgentProtocol.Update>();
    var permissions = new ArrayList<AgentProtocol.PermissionRequest>();
    AgentRecording.replay(
        messages::add,
        attachments::add,
        updates::add,
        (request, decision) -> {
          permissions.add(request);
          assertEquals("allow-once", decision.optionId().orElseThrow());
          assertEquals(
              "pavilion.ae",
              request.tool().fields().tree().get("rawInput") instanceof Map<?, ?> input
                  ? ((AgentSaid) input.get("file_path")).code()
                  : "");
        });
    assertEquals(1, messages.size());
    assertTrue(messages.getFirst().contains("northwest pillar"));
    assertEquals(1, attachments.size());
    assertTrue(attachments.getFirst().startsWith("Note at 4, 5, 5 ·"), attachments.getFirst());
    assertEquals(1, permissions.size());
    assertTrue(
        updates.stream()
            .anyMatch(update ->
                update instanceof AgentProtocol.TextUpdate text
                    && text.text().prose().contains("I'll ask before I write it")));
  }
}
