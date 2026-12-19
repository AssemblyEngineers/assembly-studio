package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.studio.agent.AgentFields;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.agent.AgentReply;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.agent.AgentToolText;
import org.junit.jupiter.api.Test;

/// An agent's text reaches a component only through [AgentSaid]. The compiler holds most of that:
/// the type gives its characters to other packages only by a method that makes them safe to show.
/// These tests hold the rest, so a later change cannot open a way round it.
class AgentTextBoundaryTest {
  // Strings the protocol's values may hold: ids and the values of choices, which are answered with
  // and shown only through AgentSaid.code, and words that are checked against the ones Studio
  // knows where they are read.
  private static final Set<String> PLAIN =
      Set.of(
          "id",
          "sessionId",
          "kind",
          "stopReason",
          "optionId",
          "value",
          "category",
          "type",
          "currentValue");

  /// No value of the protocol holds an agent's text as a string.
  @Test
  void theProtocolsValuesHoldNoTextOfAnAgentsAsAString() {
    var found = new ArrayList<String>();
    int records = 0;
    for (var type : AgentProtocol.class.getDeclaredClasses()) {
      if (!type.isRecord()) continue;
      records++;
      for (var part : type.getRecordComponents()) {
        var held = part.getGenericType().getTypeName();
        if (held.contains("java.lang.String") && !PLAIN.contains(part.getName()))
          found.add(type.getSimpleName() + "." + part.getName() + ": " + held);
        if (held.contains("java.util.Map") || held.contains("java.lang.Object"))
          found.add(type.getSimpleName() + "." + part.getName() + " holds unread JSON: " + held);
      }
    }
    assertTrue(records >= 9, "the records were read: " + records);
    assertEquals(List.of(), found);
  }

  /// The types that hold an agent's text give a string to other packages only in a mode that is
  /// safe to show, and never the text as it came or the JSON it came in.
  @Test
  void anAgentsTextLeavesItsTypesOnlyInAModeThatIsSafeToShow() {
    assertEquals(
        Set.of("code", "prose", "prosePart", "codeLine", "toString"),
        stringMethods(AgentSaid.class));
    assertEquals(Set.of("prose"), stringMethods(AgentReply.class));
    assertEquals(Set.of("word", "toString"), stringMethods(AgentFields.class));
    // What reads a call gives a string only as Studio's own word for a status, or as lines it has
    // made from an agent's text in code mode.
    assertEquals(Set.of("diff", "uncompared", "status"), stringMethods(AgentToolText.class));
    var hostile =
        AgentToolText.changes(
                AgentFields.of(
                    Map.of(
                        "content",
                        List.of(
                            Map.of(
                                "type",
                                "diff",
                                "path",
                                "a",
                                "oldText",
                                "one\n",
                                "newText",
                                "one \u202Etwo\u0007\n")))))
            .getFirst();
    for (var lines :
        List.of(AgentToolText.diff(hostile), AgentToolText.uncompared(hostile, "Why.")))
      assertTrue(
          lines.contains("\\u202Etwo\\u0007") && !lines.contains("\u202E"),
          "the lines of a write are in code mode: " + lines);
    for (var type : List.of(AgentSaid.class, AgentReply.class, AgentFields.class))
      for (var method : type.getDeclaredMethods()) {
        if (!Modifier.isPublic(method.getModifiers())) continue;
        var gives = method.getGenericReturnType().getTypeName();
        assertTrue(
            !gives.contains("java.util.Map")
                && !gives.contains("java.lang.Object")
                && !gives.contains("char")
                && !gives.contains("StringBuilder"),
            type.getSimpleName() + "." + method.getName() + " gives " + gives);
      }
    for (var type : List.of(AgentSaid.class, AgentReply.class, AgentFields.class))
      for (var field : type.getDeclaredFields())
        assertTrue(
            Modifier.isPrivate(field.getModifiers()),
            type.getSimpleName() + "." + field.getName() + " is not private");
  }

  private static Set<String> stringMethods(Class<?> type) {
    var names = new TreeSet<String>();
    for (var method : type.getDeclaredMethods())
      if (Modifier.isPublic(method.getModifiers()) && method.getReturnType() == String.class)
        names.add(method.getName());
    return names;
  }

  /// The code that draws the conversation reads no JSON of its own and holds no raw fields, and
  /// nothing escapes an agent's text on its own path beside the type.
  @Test
  void theConversationsComponentsReadNoJsonAndEscapeNothingThemselves() throws Exception {
    var root = Path.of("src/main/java/org/assemblyengine/studio");
    var found = new ArrayList<String>();
    int read = 0;
    for (var name :
        List.of(
            "workspace/agent/AgentPanel.java",
            "workspace/agent/AgentPermissionCards.java",
            "workspace/agent/AgentThread.java",
            "workspace/agent/AgentDiffs.java",
            "workspace/agent/AgentMarkdown.java",
            "workspace/agent/AgentWrites.java",
            "workspace/agent/AgentCode.java",
            "workspace/agent/CodeScroll.java",
            "workspace/agent/AgentOptionChips.java",
            "workspace/agent/AgentOptionMenu.java",
            "workspace/agent/AgentOptionRows.java",
            "workspace/agent/AgentOptions.java",
            "workspace/agent/AgentTurnState.java",
            "workspace/agent/AgentHeader.java",
            "workspace/agent/AgentDock.java",
            "workspace/agent/AgentContextChips.java",
            "workspace/agent/AgentStep.java",
            "workspace/agent/AgentGrants.java")) {
      var source = Files.readString(root.resolve(name));
      read++;
      for (var banned :
          List.of(
              "studio.json.Json",
              "Map<String, Object>",
              "Html.literal",
              "AgentWords",
              "String.format(\"\\\\u")) {
        // The context chips read the site details Studio wrote itself, which hold no agent text.
        if (banned.equals("studio.json.Json") && name.endsWith("AgentContextChips.java")) continue;
        if (source.contains(banned)) found.add(name + " has " + banned);
      }
    }
    assertEquals(18, read);
    assertEquals(List.of(), found);
    assertTrue(Files.notExists(root.resolve("agent/AgentWords.java")));
  }
}
