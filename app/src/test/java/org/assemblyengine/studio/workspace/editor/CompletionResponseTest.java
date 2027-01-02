package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CompletionResponseTest {
  @Test
  void keepsDeclarationOrderAndShowsEngineGuidanceOnce() {
    String doc = "Required\nLimits: 1/2 to 10 (m).\nDefault: 2\nFirst <line>\nSecond & last";
    var field =
        Map.of(
            "label",
            "zig",
            "detail",
            "NUMBER",
            "documentation",
            doc,
            "data",
            Map.of(
                "required",
                true,
                "minimum",
                "1/2",
                "maximum",
                10,
                "unit",
                "m",
                "default",
                2,
                "description",
                "First <line>\nSecond & last"));
    var optional = Map.of("label", "angle", "data", Map.of("required", false));
    var items = CompletionResponse.decode(Map.of("items", List.of(field, optional))).items();
    assertEquals(List.of("zig", "angle"), items.stream().map(item -> item.label()).toList());
    assertTrue(items.get(0).required());
    assertEquals(doc, items.get(0).doc());
    assertFalse(items.get(1).required());
    assertEquals("Optional", items.get(1).doc());
  }

  @Test
  void suppliesOnlyMissingFactsAndDistinguishesAChoiceDefault() {
    var field =
        Map.of(
            "label", "span",
            "documentation", "Limits: up to 10.",
            "data", Map.of("minimum", 1, "maximum", 10, "unit", "m", "default", 0));
    var choice = Map.of("label", "small", "data", Map.of("default", true, "description", "Short"));
    var items = CompletionResponse.decode(List.of(field, choice)).items();
    assertEquals("Limits: up to 10.\nMinimum: 1\nUnit: m\nDefault: 0", items.get(0).doc());
    assertEquals("Default\nShort", items.get(1).doc());
    assertFalse(items.get(1).required());
  }

  @Test
  void theDenominatorOfAnUpperBoundDoesNotSupplyTheLowerBound() {
    var field =
        Map.of(
            "label",
            "span",
            "documentation",
            "Limits: up to 5/2.",
            "data",
            Map.of("minimum", 2, "maximum", "5/2"));
    assertEquals(
        "Limits: up to 5/2.\nMinimum: 2",
        CompletionResponse.decode(List.of(field)).items().getFirst().doc());
  }

  @Test
  void aDefaultOrDescriptionAloneDoesNotStandInForTheRange() {
    var field =
        Map.of(
            "label", "step",
            "documentation", "Default: 0\nRepeat 5 times.",
            "data",
                Map.of("minimum", 0, "maximum", 5, "default", 0, "description", "Repeat 5 times."));
    var item = CompletionResponse.decode(List.of(field)).items().get(0);
    assertEquals("Default: 0\nRepeat 5 times.\nMinimum: 0\nMaximum: 5", item.doc());
  }

  @Test
  void acceptsOlderItemsAndKeepsDisplayTextSeparateFromInsertion() {
    var old = Map.of("label", "name", "detail", "TEXT");
    var named = Map.of("label", "Name", "insertText", "name", "data", Map.of("required", "true"));
    var items = CompletionResponse.decode(List.of(old, Map.of("detail", "bad"), named)).items();
    assertEquals(2, items.size());
    assertEquals("name", items.get(0).insert());
    assertEquals("TEXT", items.get(0).detail());
    assertEquals("", items.get(0).doc());
    assertEquals("Name", items.get(1).label());
    assertEquals("name", items.get(1).insert());
    assertFalse(items.get(1).required());
    assertTrue(CompletionResponse.decode(null).items().isEmpty());
  }
}
