package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentContextTest {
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
  void recordedSessionUsesLiveUpdateAndPermissionModels() {
    var messages = new ArrayList<String>();
    var updates = new ArrayList<AgentProtocol.Update>();
    var permissions = new ArrayList<AgentProtocol.PermissionRequest>();
    AgentRecording.replay(
        messages::add,
        updates::add,
        (request, decision) -> {
          permissions.add(request);
          assertEquals("reject", decision.optionId().orElseThrow());
          assertEquals("touch probe.txt", request.tool().command().orElseThrow().code());
          assertTrue(
              request.options().stream()
                  .anyMatch(option ->
                      option.id().equals("reject") && option.kind().equals("reject_once")));
        });
    assertEquals(1, messages.size());
    assertTrue(messages.getFirst().contains("Read the file site.ae"));
    assertEquals(1, permissions.size());
    assertTrue(
        updates.stream()
            .anyMatch(update ->
                update instanceof AgentProtocol.ToolUpdate tool
                    && tool.tool().command().map(AgentSaid::code).orElse("").equals("ls")));
    assertTrue(
        updates.stream()
            .anyMatch(update ->
                update instanceof AgentProtocol.TextUpdate text
                    && text.text().prose().contains("didn't run because you declined")));
  }
}
