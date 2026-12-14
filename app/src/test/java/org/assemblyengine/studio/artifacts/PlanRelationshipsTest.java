package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlanRelationshipsTest {
  private static final Map<String, Object> OWNER = Map.of("element", "floor", "role", "core:base");
  private static final List<Long> AT = List.of(-1L, 0L, -17L);

  @Test
  void acceptsNegativeChunksAndNullOwners() {
    var plan = plan();
    plan.cells("cells/c.-1.-2.json", List.of(cell(AT, OWNER)));
    plan.order(Map.of("units", List.of(List.of(AT))));
    plan.stages(Map.of("max_cells", 1L, "stages", List.of(1L)));
    assertDoesNotThrow(plan::finish);
    var unowned = new PlanRelationships(Map.of("elements", List.of(), "roles", Map.of()));
    unowned.cells("cells/c.-1.-2.json", List.of(Map.of("at", AT, "kind", "clear")));
    unowned.order(Map.of("units", List.of(List.of(AT))));
    assertDoesNotThrow(unowned::finish);
  }

  @Test
  void refusesWrongChunkAndDuplicateOrReversedPositions() {
    rejects("wrong chunk", () -> plan().cells("cells/c.0.-2.json", List.of(cell(AT, OWNER))));
    rejects(
        "wrong chunk",
        () -> plan().cells("cells/c.999999999999999999999.-2.json", List.of(cell(AT, OWNER))));
    rejects(
        "strictly ordered",
        () -> plan().cells("cells/c.-1.-2.json", List.of(cell(AT, OWNER), cell(AT, OWNER))));
    rejects(
        "strictly ordered",
        () ->
            plan()
                .cells(
                    "cells/c.-1.-2.json",
                    List.of(cell(List.of(-1L, 1L, -17L), OWNER), cell(AT, OWNER))));
  }

  @Test
  void refusesUnlistedOwnersCoownersConflictsAndRoles() {
    rejects(
        "unlisted element",
        () ->
            plan()
                .cells(
                    "cells/c.-1.-2.json",
                    List.of(cell(AT, Map.of("element", "other", "role", "core:base")))));
    rejects(
        "unlisted role",
        () ->
            plan()
                .cells(
                    "cells/c.-1.-2.json",
                    List.of(cell(AT, Map.of("element", "floor", "role", "core:other")))));
    for (String field : List.of("co_owners", "elements")) {
      rejects(
          "unlisted element",
          () ->
              plan()
                  .cells(
                      "cells/c.-1.-2.json",
                      List.of(
                          Map.of("at", AT, "kind", "conflict", field, List.of("floor", "other")))));
    }
    var unused = plan();
    unused.order(Map.of("units", List.of()));
    rejects("roles", unused::finish);
  }

  @Test
  void orderCoversExactlyTheWrittenCells() {
    for (List<?> units :
        List.of(
            List.of(), List.of(List.of(AT), List.of(AT)), List.of(List.of(List.of(0L, 0L, 0L))))) {
      var plan = populated();
      plan.order(Map.of("units", units));
      assertThrows(IllegalArgumentException.class, plan::finish);
    }
    for (String kind : List.of("confirm", "conflict")) {
      var plan = plan();
      plan.cells("cells/c.-1.-2.json", List.of(Map.of("at", AT, "kind", kind, "owner", OWNER)));
      plan.order(Map.of("units", List.of(List.of(AT))));
      rejects("non-written", plan::finish);
    }
  }

  @Test
  void stagesCoverUnitsAndRespectCellBudgetWithoutOverflow() {
    for (List<Long> counts : List.of(List.<Long>of(), List.of(2L), List.of(Long.MAX_VALUE))) {
      var plan = populated();
      plan.stages(Map.of("max_cells", 1L, "stages", counts));
      assertThrows(IllegalArgumentException.class, plan::finish);
    }
    var plan = plan();
    var second = List.of(-1L, 1L, -17L);
    plan.cells("cells/c.-1.-2.json", List.of(cell(AT, OWNER), cell(second, OWNER)));
    plan.order(Map.of("units", List.of(List.of(AT, second))));
    plan.stages(Map.of("max_cells", 1L, "stages", List.of(1L)));
    rejects("max_cells", plan::finish);
  }

  private static PlanRelationships populated() {
    var plan = plan();
    plan.cells("cells/c.-1.-2.json", List.of(cell(AT, OWNER)));
    plan.order(Map.of("units", List.of(List.of(AT))));
    return plan;
  }

  private static PlanRelationships plan() {
    return new PlanRelationships(
        Map.of("elements", List.of("floor"), "roles", Map.of("core:base", Map.of())));
  }

  private static Map<String, Object> cell(List<Long> at, Map<String, Object> owner) {
    return Map.of("at", at, "kind", "write", "owner", owner);
  }

  private static void rejects(String reason, org.junit.jupiter.api.function.Executable action) {
    assertTrue(assertThrows(IllegalArgumentException.class, action).getMessage().contains(reason));
  }
}
