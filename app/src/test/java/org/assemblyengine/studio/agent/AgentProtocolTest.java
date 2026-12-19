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

  static List<AgentProtocol.ConfigOption> ompOptions() throws Exception {
    try (var input = AgentProtocolTest.class.getResourceAsStream("omp-config-options.json")) {
      return AgentProtocol.configOptions(
          Json.parse(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
    }
  }

  @Test
  void readsTheOptionsOmpAdvertises() throws Exception {
    var options = ompOptions();
    assertEquals(List.of("mode", "model", "thinking"), options.stream().map(o -> o.id()).toList());
    assertEquals(
        List.of("mode", "model", "thought_level"),
        options.stream().map(o -> o.category()).toList());
    var model = options.get(1);
    assertEquals("select", model.type());
    assertEquals("anthropic/claude-opus-5-5", model.currentValue());
    assertEquals(26, model.choices().size());
    assertEquals("Claude Opus 5.5", model.current().orElseThrow().name().code());
    assertEquals(0, model.moreChoices());
    assertEquals(7, options.get(2).choices().size());
  }

  @Test
  void keepsOnlyTheCategoriesAndTypesStudioKnows() {
    var options =
        AgentProtocol.configOptions(
            Json.parse(
                """
                [{"id":"a","name":"A","category":"mode","type":"select","currentValue":"x","options":[{"value":"x","name":"X"}]},
                 {"id":"b","name":"B","category":"_vendor","type":"select","currentValue":"x","options":[{"value":"x","name":"X"}]},
                 {"id":"c","name":"C","type":"number","currentValue":3},
                 {"id":"d","name":"D","category":"model_config","type":"boolean","currentValue":true},
                 {"id":"e","name":"E","type":"boolean","currentValue":"yes"},
                 {"id":"a","name":"Again","type":"boolean","currentValue":false},
                 "not an option", 4]
                """));
    assertEquals(List.of("a", "b", "d"), options.stream().map(o -> o.id()).toList());
    assertEquals("mode", options.get(0).category());
    assertEquals("", options.get(1).category(), "a word Studio does not know is dropped");
    assertEquals("boolean", options.get(2).type());
    assertEquals("true", options.get(2).currentValue());
    assertEquals(List.of(), options.get(2).choices());
  }

  @Test
  void flattensGroupsAndKeepsTheirNames() {
    var option =
        AgentProtocol.configOptions(
                Json.parse(
                    """
                    [{"id":"m","name":"Model","type":"select","currentValue":"a/1","options":[
                      {"group":"Alpha","name":"ignored","options":[{"value":"a/1","name":"One"},{"value":"a/2","name":"Two"}]},
                      {"name":"Beta","options":[{"value":"b/1","name":"Three"}]},
                      {"value":"loose","name":"Loose"},
                      {"group":"Nested","options":[{"group":"Inner","options":[{"value":"deep","name":"Deep"}]}]},
                      {"value":"a/1","name":"Duplicate"}]}]
                    """))
            .getFirst();
    assertEquals(
        List.of("a/1", "a/2", "b/1", "loose"),
        option.choices().stream().map(c -> c.value()).toList());
    assertEquals(
        List.of("Alpha", "Alpha", "Beta", ""),
        option.choices().stream().map(c -> c.group().code()).toList());
    assertEquals("One", option.choices().getFirst().name().code(), "the first of a repeat holds");
  }

  @Test
  void limitsWhatAnAgentCanOffer() {
    var options = new ArrayList<Object>();
    for (int at = 0; at < AgentLimits.CONFIG_OPTIONS + 3; at++)
      options.add(Map.of("id", "o" + at, "type", "boolean", "currentValue", false));
    assertEquals(AgentLimits.CONFIG_OPTIONS, AgentProtocol.configOptions(options).size());

    var choices = new ArrayList<Object>();
    for (int at = 0; at < AgentLimits.CONFIG_CHOICES + 5; at++)
      choices.add(Map.of("value", "v" + at, "name", "n".repeat(AgentLimits.TITLE + 10)));
    choices.add(Map.of("value", "x".repeat(AgentLimits.ID + 1), "name", "Too long to answer with"));
    var option =
        AgentProtocol.configOptions(
                List.of(
                    Map.of("id", "m", "type", "select", "currentValue", "v0", "options", choices)))
            .getFirst();
    assertEquals(AgentLimits.CONFIG_CHOICES, option.choices().size());
    assertEquals(5, option.moreChoices(), "the values past the limit are counted, not offered");
    assertTrue(option.choices().getFirst().name().isCut(), "a label is cut at the title limit");

    var tooLong = "i".repeat(AgentLimits.ID + 1);
    assertEquals(
        List.of(),
        AgentProtocol.configOptions(
            List.of(Map.of("id", tooLong, "type", "boolean", "currentValue", true))),
        "an id is taken whole or not at all");
  }

  @Test
  void aMissingOrMalformedListMeansNoOptions() {
    assertEquals(List.of(), AgentProtocol.configOptions(null));
    assertEquals(List.of(), AgentProtocol.configOptions("none"));
    assertEquals(List.of(), AgentProtocol.configOptions(Map.of("id", "x")));
    assertEquals(List.of(), AgentProtocol.configOptions(List.of(List.of(), "x", 3L)));
  }

  @Test
  void readsAConfigOptionUpdateAndLeavesOtherShapesAlone() {
    var update =
        AgentProtocol.update(
            Json.parse(
                """
                {"sessionId":"s","update":{"sessionUpdate":"config_option_update","configOptions":[
                  {"id":"thinking","name":"Thinking","type":"select","currentValue":"high","options":[{"value":"high","name":"High"}]}]}}
                """));
    var config = assertInstanceOf(AgentProtocol.ConfigUpdate.class, update);
    assertEquals("s", config.sessionId());
    assertEquals("high", config.options().getFirst().currentValue());
    var empty =
        AgentProtocol.update(
            Json.parse(
                """
                {"sessionId":"s","update":{"sessionUpdate":"config_option_update","configOptions":"none"}}
                """));
    assertInstanceOf(OtherUpdate.class, empty, "an update with no list does not clear the options");
  }
}
