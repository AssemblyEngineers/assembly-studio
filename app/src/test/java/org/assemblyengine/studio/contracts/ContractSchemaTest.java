package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class ContractSchemaTest {
  @Test
  void guardedReadersUseThePinnedSolveAndToolShapes() throws IOException {
    for (var file :
        List.of(
            "solve-events",
            "serve-tools",
            "serve-tool-placement",
            "serve-tool-session",
            "serve-job")) {
      var pinned = schema(file);
      var guarded = schema("guarded/" + file);
      assertEquals(pinned, guarded, file);
    }
  }

  private static Map<String, Set<String>> closedShapes(Map<String, Object> schema) {
    var shapes = new LinkedHashMap<String, Set<String>>();
    collectClosedShapes(schema, "", shapes);
    return shapes;
  }

  private static void collectClosedShapes(
      Object node, String path, Map<String, Set<String>> shapes) {
    if (node instanceof Map<?, ?> fields) {
      if (Boolean.FALSE.equals(fields.get("additionalProperties")))
        shapes.put(path, Set.copyOf(Json.object(fields.get("properties")).keySet()));
      fields.forEach((name, child) -> collectClosedShapes(child, path + "/" + name, shapes));
    } else if (node instanceof List<?> list) {
      for (int i = 0; i < list.size(); i++)
        collectClosedShapes(list.get(i), path + "/" + i, shapes);
    }
  }

  @Test
  void newMembersInsideAJobReportOrStopChangeTheComparedShapes() throws IOException {
    var pinned = schema("serve-job");
    var before = closedShapes(pinned);
    var result = Json.object(Json.object(pinned.get("$defs")).get("result"));
    var report = Json.object(Json.object(result.get("properties")).get("report"));
    var stops = Json.object(Json.object(report.get("properties")).get("stops"));
    var stop = Json.object(stops.get("items"));
    for (var object : List.of(report, stop)) {
      var properties = Json.object(object.get("properties"));
      properties.put("newMember", Map.of("type", "string"));
      org.junit.jupiter.api.Assertions.assertNotEquals(before, closedShapes(pinned));
      properties.remove("newMember");
    }
  }

  @Test
  void pendingSolveFindingsMatchThePinnedShape() throws IOException {
    var shapes = closedShapes(schema("serve-pending-solves"));
    assertEquals(
        Set.of("code", "cause", "message", "path", "line", "column", "name", "steps"),
        shapes.get("/$defs/finding"));
    assertEquals(Set.of("text", "example"), shapes.get("/$defs/finding/properties/steps/items"));
    assertEquals(
        Set.of("element", "kind", "component", "solver", "finding"), shapes.get("/$defs/solve"));
    assertEquals(Set.of("snapshot", "pending", "refused"), shapes.get(""));
  }

  private Map<String, Object> schema(String file) throws IOException {
    try (var input =
        getClass()
            .getResourceAsStream(
                "/org/assemblyengine/studio/serve/schemas/" + file + ".schema.json")) {
      return Json.object(Json.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)));
    }
  }

  private static final ContractSchema TOOLS = ContractSchema.named("serve-tools");
  private static final ContractSchema JOB = ContractSchema.named("serve-job");
  private static final ContractSchema MEMBERS = ContractSchema.named("serve-members");
  private static final String ID = "ab".repeat(32);

  @Test
  void aValueOfTheSchemaPassesAndEachKindOfBreakIsNamedWithItsPlace() {
    assertDoesNotThrow(() -> TOOLS.validate(Json.parse("{\"tools\":[]}")));

    var missing =
        assertThrows(ContractSchema.Violation.class, () -> TOOLS.validate(Json.parse("{}")));
    assertTrue(missing.getMessage().contains("lacks tools"), missing.getMessage());
    var extra =
        assertThrows(
            ContractSchema.Violation.class,
            () -> TOOLS.validate(Json.parse("{\"tools\":[],\"more\":1}")));
    assertTrue(extra.getMessage().contains("/more"), extra.getMessage());
    var wrongType =
        assertThrows(
            ContractSchema.Violation.class, () -> TOOLS.validate(Json.parse("{\"tools\":{}}")));
    assertTrue(wrongType.getMessage().contains("/tools"), wrongType.getMessage());
  }

  @Test
  void presentationFactsRespectTypePresenceAndSingleLineText() {
    var optionalNumber =
        """
        {"name":"slope","type":"NUMBER","words":null,"presence":"optional","default":"3/2"}
        """;
    assertDoesNotThrow(() -> MEMBERS.validate(Json.parse(optionalNumber), "field"));
    for (String invalid :
        List.of(
            optionalNumber.replace("\"3/2\"", "1.5"),
            optionalNumber.replace("\"3/2\"", "\"3/2\\n\""),
            optionalNumber.replace(",\"presence\":\"optional\"", ""),
            optionalNumber.replace("\"NUMBER\"", "\"INTEGER\""),
            optionalNumber.replace("\"default\":\"3/2\"", "\"label\":\"Slope\\n\""),
            optionalNumber.replace("\"default\":\"3/2\"", "\"singular\":\"Slope\""))) {
      assertThrows(
          ContractSchema.Violation.class, () -> MEMBERS.validate(Json.parse(invalid), "field"));
    }
  }

  @Test
  void anEffectiveValueAndItsSourceAreOptionalTogether() {
    var settings = ContractSchema.named("serve-settings");
    var member =
        Json.object(
            Json.parse(
                """
                {"name":"height","type":"INTEGER","presence":"optional","words":null,
                 "fields":null,"value":null,"range":null}
                """));
    settings.validate(member, "member");
    member.put("effectiveValue", null);
    assertThrows(ContractSchema.Violation.class, () -> settings.validate(member, "member"));
    member.put("valueSource", "unset");
    settings.validate(member, "member");
    member.remove("effectiveValue");
    assertThrows(ContractSchema.Violation.class, () -> settings.validate(member, "member"));
  }

  @Test
  void anIntegerIsAJsonIntegerAndAWholeDecimalIsNot() {
    var progress = "{\"job\":\"" + ID + "\",\"done\":%s,\"total\":null}";
    assertDoesNotThrow(() -> JOB.validate(Json.parse(progress.formatted("3")), "progress"));
    assertThrows(
        ContractSchema.Violation.class,
        () -> JOB.validate(Json.parse(progress.formatted("3.0")), "progress"));
    assertThrows(
        ContractSchema.Violation.class,
        () -> JOB.validate(Json.parse(progress.formatted("-1")), "progress"));
  }

  @Test
  void aDefinitionIsChosenByName() {
    var started = Map.of("job", ID, "directory", ".ae/jobs/" + ID + "/");
    assertDoesNotThrow(() -> JOB.validate(started, "started"));
    assertThrows(ContractSchema.Violation.class, () -> JOB.validate(started, "progress"));
    assertThrows(IllegalStateException.class, () -> JOB.validate(started, "nothing"));
  }

  @Test
  void onlyAStoppedJobCanSupplyStopPlaces() {
    var result =
        """
        {"job":"%s","outcome":"stopped","files":[],"edit":null,
         "report":{"summary":"Stopped","stops":[]},
         "stopPlaces":[{"index":0,"path":"piece.ae","start":[1,2],"end":[2,4],"hash":"%s"}]}
        """
            .formatted(ID, ID);
    JOB.validate(Json.parse(result), "result");
    var failed = Json.parse(result.replace("stopped", "failed"));
    assertThrows(ContractSchema.Violation.class, () -> JOB.validate(failed, "result"));
  }

  @Test
  void patternsEnumsAndConditionsAreChecked() {
    var result =
        "{\"job\":\""
            + ID
            + "\",\"outcome\":\"%s\",\"files\":[],\"edit\":%s,"
            + "\"report\":{\"summary\":\"\",\"stops\":[]}}";
    assertDoesNotThrow(
        () -> JOB.validate(Json.parse(result.formatted("stopped", "null")), "result"));
    assertThrows(
        ContractSchema.Violation.class,
        () -> JOB.validate(Json.parse(result.formatted("done", "null")), "result"));
    assertThrows(
        ContractSchema.Violation.class,
        () -> JOB.validate(Json.parse(result.formatted("finished", "null")), "result"));
    var edit = "{\"documentChanges\":[]}";
    assertThrows(
        ContractSchema.Violation.class,
        () -> JOB.validate(Json.parse(result.formatted("failed", edit)), "result"));
    assertThrows(
        ContractSchema.Violation.class,
        () -> JOB.validate(Json.parse(result.formatted("done", edit)), "result"));
  }

  @Test
  void containsIsBoundedByItsMinimumAndMaximum() {
    var fingerprint = "sha256:" + "1".repeat(64);
    var solved =
        """
        {"kind":"solvedFile","oldUri":"file:///a","newUri":"file:///b","designUri":"file:///c",
         "version":null,"designFingerprint":"%1$s","previousFingerprint":null,
         "solutionFingerprint":"%1$s"}
        """
            .formatted(fingerprint);
    var store =
        """
        {"kind":"solverStore","directory":"data/stores/fixture","fingerprint":"%1$s",
         "designFingerprint":"%1$s","solutionFingerprint":"%1$s","files":[]}
        """
            .formatted(fingerprint);
    var changes = "[" + solved + "," + solved + "%s]";
    // minContains is 0, so a solve without a store is valid.
    assertDoesNotThrow(() -> JOB.validate(Json.parse(changes.formatted("")), "solveChanges"));
    assertDoesNotThrow(
        () -> JOB.validate(Json.parse(changes.formatted("," + store)), "solveChanges"));
    assertThrows(
        ContractSchema.Violation.class,
        () ->
            JOB.validate(Json.parse(changes.formatted("," + store + "," + store)), "solveChanges"));
  }

  @Test
  void aNumberIsNotAStringAndAStringIsNotANumber() {
    assertThrows(
        ContractSchema.Violation.class,
        () -> TOOLS.validate(Map.of("tools", List.of(Map.of("name", 1L)))));
  }

  @Test
  void everyVendoredSchemaLoadsAndUsesOnlyKeywordsTheCheckUnderstands() {
    for (String name :
        List.of(
            "serve-members",
            "serve-settings",
            "serve-print",
            "serve-tools",
            "serve-jobs",
            "serve-job",
            "serve-tool-session",
            "serve-tool-gestures",
            "serve-tool-placement",
            "scene-cells",
            "scene-results",
            "scene-tile",
            "solve-events",
            "kit",
            "serve-kit-params",
            "serve-kit",
            "serve-kit-heights-params",
            "serve-kit-heights",
            "serve-paint-params",
            "serve-paint",
            "serve-pending-solves")) {
      // Loading vets every keyword, and a keyword the check does not understand fails there.
      assertDoesNotThrow(() -> ContractSchema.named(name), name);
    }
  }
}
