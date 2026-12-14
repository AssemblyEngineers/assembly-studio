package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.agent.AgentProtocol.OtherUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.TextUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class AgentProtocolTest {
  @Test
  void usesTheSameTypedParserForRecordedAndLiveMessages() {
    var update =
        AgentProtocol.update(
            Json.parse(
                """
                {"sessionId":"s","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"hello"}}}
                """));
    assertEquals(new TextUpdate("s", "agent_message_chunk", AgentSaid.of("hello")), update);
    var unknown =
        AgentProtocol.update(
            Json.parse(
                """
                {"sessionId":"s","update":{"sessionUpdate":"future_update","extra":[null,{"count":2}]}}
                """));
    var other = assertInstanceOf(OtherUpdate.class, unknown);
    assertEquals("future_update", other.kind().code());
    assertEquals(
        "{\"sessionUpdate\":\"future_update\",\"extra\":[null,{\"count\":2}]}",
        other.details().json().code());
  }

  @Test
  void modelsTakeDefensiveSnapshotsOfNestedAgentData() {
    var input = new LinkedHashMap<String, Object>();
    input.put("command", "ls");
    var list = new ArrayList<>(List.of("a"));
    input.put("items", list);
    var details = new LinkedHashMap<String, Object>();
    details.put("toolCallId", "t");
    details.put("rawInput", input);
    var tool = ToolCall.of(details);
    input.put("command", "changed");
    list.add("b");
    assertEquals("ls", tool.command().orElseThrow().code());
    assertEquals(
        // The fields Studio reads come first, whatever order the agent sent them in.
        "{\"rawInput\":{\"command\":\"ls\",\"items\":[\"a\"]},\"toolCallId\":\"t\"}",
        tool.fields().json().code());
  }

  @Test
  void rejectsUnsupportedVersionsMalformedUpdatesAndAmbiguousPermissionOptions() {
    assertThrows(
        IllegalArgumentException.class,
        () -> AgentProtocol.initialized(Map.of("protocolVersion", 2L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> AgentProtocol.initialized(Map.of("protocolVersion", "1")));
    assertThrows(
        IllegalArgumentException.class, () -> AgentProtocol.update(Map.of("sessionId", "s")));
    var same =
        AgentProtocol.permission(
            Json.parse(
                """
                {"sessionId":"s","toolCall":{"toolCallId":"t"},"options":[
                  {"optionId":"same","name":"Yes","kind":"allow_once"},
                  {"optionId":"same","name":"No","kind":"reject_once"}]}
                """));
    assertTrue(same.sameIds(), "the request is taken in, to be refused where the builder sees it");
    assertEquals(List.of(), same.options(), "and none of its choices can be taken");
    assertThrows(
        IllegalArgumentException.class,
        () -> AgentProtocol.permission(Map.of("sessionId", "s", "options", "not an array")));
  }
}
