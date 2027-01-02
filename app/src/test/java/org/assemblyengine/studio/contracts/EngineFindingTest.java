package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class EngineFindingTest {
  private static final Map<String, Object> STEP =
      Map.of("text", "Solve trunk with lay.", "example", "ae solve trunk --solver lay");

  private static EngineFinding with(Object steps) {
    var finding = new HashMap<String, Object>();
    finding.put("code", "AE8029");
    finding.put("cause", "ambiguous_solver");
    finding.put("message", "The pending solves cannot run.");
    finding.put("name", "trunk");
    finding.put("steps", steps);
    return EngineFinding.parse(finding);
  }

  @Test
  void findingMembersMatchThePinnedSolveContract() throws IOException {
    try (var input =
        getClass()
            .getResourceAsStream(
                "/org/assemblyengine/studio/serve/schemas/solve-events.schema.json")) {
      var schema =
          Json.object(Json.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)));
      var finding = Json.object(Json.object(schema.get("$defs")).get("finding"));
      assertEquals(false, finding.get("additionalProperties"));
      assertEquals(Json.object(finding.get("properties")).keySet(), EngineFinding.MEMBERS);
    }
  }

  @Test
  void rejectsMalformedExplanationsIncludingNestedEdits() {
    var finding =
        new HashMap<String, Object>(Map.of("code", "AE4091", "cause", "floating", "message", "m"));
    var explanation =
        """
        {"standing":"warning","category":"source","summary":"s","source":null,
         "facts":[],"details":[],"steps":[],"related":[],"root":null,"references":[],
         "fixes":[{"title":"t","effect":"e","preferred":false,
           "edits":[{"path":"a.ae","start":[1,1],"end":[1,2],"text":"x"}]}]}
        """;
    finding.put("explanation", Json.parse(explanation));
    assertEquals("m", EngineFinding.parse(finding).message());
    var current = explanation.replace("\"related\"", "\"primary\":null,\"related\"");
    finding.put("explanation", Json.parse(current));
    assertEquals("m", EngineFinding.parse(finding).message());
    for (var invalid :
        List.of(
            current.replace("\"primary\":null", "\"primary\":{}"),
            "null",
            "[]",
            "{}",
            explanation.replace("warning", "info"),
            explanation.replace("[1,1]", "[0,1]"),
            explanation.replace("\"root\":null", "\"root\":{}"),
            explanation.replace("\"effect\"", "\"extra\":1,\"effect\""))) {
      finding.put("explanation", Json.parse(invalid));
      assertThrows(IllegalArgumentException.class, () -> EngineFinding.parse(finding), invalid);
    }
  }

  @Test
  void readsAFindingThatOffersCommands() {
    assertEquals("trunk", with(List.of(STEP, STEP)).name());
  }

  @Test
  void refusesCommandsThatTheContractDoesNotAllow() {
    for (Object steps :
        List.of(
            "steps",
            List.of(STEP),
            List.of(STEP, "step"),
            List.of(STEP, Map.of("text", "Solve trunk.")),
            List.of(STEP, Map.of("text", "", "example", "ae solve trunk")),
            List.of(STEP, Map.of("text", "Solve", "example", "ae solve", "more", "x"))))
      assertThrows(IllegalArgumentException.class, () -> with(steps), steps.toString());
  }
}
