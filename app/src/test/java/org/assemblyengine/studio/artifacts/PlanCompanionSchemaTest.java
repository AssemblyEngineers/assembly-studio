package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlanCompanionSchemaTest {
  @Test
  void acceptsPinnedOrderAndStageShapes() {
    assertDoesNotThrow(
        () -> PlanCompanionSchema.order(Map.of("units", List.of(List.of(List.of(1L, 2L, 3L))))));
    assertDoesNotThrow(() ->
        PlanCompanionSchema.stages(
            Map.of("max_cells", 2_000_000L, "stages", List.of(1L, Long.MAX_VALUE))));
  }

  @Test
  void acceptsPinnedViewsAndDowngrades() {
    Map<String, Object> box = Map.of("max", List.of(3L, 4L, 5L), "min", List.of(0L, 1L, 2L));
    assertDoesNotThrow(() ->
        PlanCompanionSchema.views(
            Map.of(
                "views",
                List.of(
                    Map.of("box", box, "look", "iso", "name", "alpha"),
                    Map.of("box", box, "look", "top", "name", "zeta")))));
    assertDoesNotThrow(() ->
        PlanCompanionSchema.downgrades(
            Map.of(
                "downgrades",
                List.of(
                    Map.of(
                        "cause", "cause_a", "code", "AE1001", "element", "alpha", "reason",
                        "Reason."),
                    Map.of(
                        "cause", "cause_b", "code", "AE2001", "element", "alpha", "reason",
                        "Reason."),
                    Map.of(
                        "cause", "cause_a", "code", "AE1001", "element", "beta", "reason",
                        "Reason.")))));
  }

  @Test
  void rejectsBoundsAndNumericTypeViolations() {
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.order(Map.of("units", List.of(List.of()))));
    List<Long> tooMany = java.util.Collections.nCopies(4097, 1L);
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.order(Map.of("units", List.of(tooMany))));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.order(Map.of("units", List.of(List.of(List.of(1, 2L, 3L))))));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.order(Map.of("units", List.of(List.of(List.of(1L, 2L))))));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.stages(Map.of("max_cells", 2_000_001L, "stages", List.of())));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.stages(Map.of("max_cells", 1, "stages", List.of(1L))));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.stages(Map.of("max_cells", 1L, "stages", List.of(0L))));
  }

  @Test
  void distinguishesUnknownPropertiesAtEveryObjectLevel() {
    assertThrows(
        PlanCompanionSchema.Unsupported.class,
        () -> PlanCompanionSchema.order(Map.of("units", List.of(), "extra", true)));
    assertThrows(
        PlanCompanionSchema.Unsupported.class,
        () ->
            PlanCompanionSchema.views(
                Map.of(
                    "views",
                    List.of(
                        Map.of(
                            "box",
                            Map.of(
                                "max",
                                List.of(0L, 0L, 0L),
                                "min",
                                List.of(0L, 0L, 0L),
                                "extra",
                                1L),
                            "look",
                            "iso",
                            "name",
                            "alpha")))));
    assertThrows(
        PlanCompanionSchema.Unsupported.class,
        () ->
            PlanCompanionSchema.downgrades(
                Map.of(
                    "downgrades",
                    List.of(
                        Map.of(
                            "cause", "cause", "code", "AE1001", "element", "alpha", "reason", "x",
                            "extra", 1L)))));
  }

  @Test
  void rejectsEnumNameAndOrderingViolations() {
    Map<String, Object> box = Map.of("max", List.of(1L, 1L, 1L), "min", List.of(0L, 0L, 0L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PlanCompanionSchema.views(
                Map.of("views", List.of(Map.of("box", box, "look", "side", "name", "alpha")))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PlanCompanionSchema.views(
                Map.of("views", List.of(Map.of("box", box, "look", "iso", "name", "top")))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PlanCompanionSchema.views(
                Map.of(
                    "views",
                    List.of(
                        Map.of("box", box, "look", "iso", "name", "zeta"),
                        Map.of("box", box, "look", "top", "name", "alpha")))));
    List<Map<String, Object>> reversed =
        List.of(
            Map.of("cause", "cause", "code", "AE1001", "element", "beta", "reason", "x"),
            Map.of("cause", "cause", "code", "AE1001", "element", "alpha", "reason", "x"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.downgrades(Map.of("downgrades", reversed)));
    List<Map<String, Object>> codeReversed =
        List.of(
            Map.of("cause", "cause", "code", "AE2001", "element", "alpha", "reason", "x"),
            Map.of("cause", "cause", "code", "AE1001", "element", "alpha", "reason", "x"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlanCompanionSchema.downgrades(Map.of("downgrades", codeReversed)));
  }
}
