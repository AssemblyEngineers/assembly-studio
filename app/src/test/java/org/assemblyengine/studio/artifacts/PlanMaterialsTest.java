package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlanMaterialsTest {
  private PlanCells.Cell cell(PlanCells.Kind kind, PlanCells.Content to) {
    return new PlanCells.Cell(0, 0, 0, kind, null, List.of(), List.of(), null, to);
  }

  private PlanCells.Content content(String block, Map<String, String> properties, String payload) {
    return new PlanCells.Content(block, properties, payload);
  }

  private PlanCells.Result available(List<PlanCells.Cell> cells) {
    return new PlanCells.Result(PlanCells.Status.AVAILABLE, "Available.", cells);
  }

  @Test
  void aggregatesWriteDestinationsAndCountsEveryCellKind() {
    var summary =
        PlanMaterials.summarize(
            available(
                List.of(
                    cell(
                        PlanCells.Kind.WRITE,
                        content("mod:wood", Map.of("grain", "side"), "first")),
                    cell(PlanCells.Kind.WRITE, content("base:stone", Map.of(), "same")),
                    cell(
                        PlanCells.Kind.WRITE,
                        content("mod:wood", Map.of("grain", "end"), "second")),
                    cell(PlanCells.Kind.CLEAR, null),
                    cell(PlanCells.Kind.CONFIRM, null),
                    cell(PlanCells.Kind.CONFLICT, null))));

    assertEquals(
        List.of(new PlanMaterials.Count("base:stone", 1), new PlanMaterials.Count("mod:wood", 2)),
        summary.rows());
    assertEquals(3, summary.writes());
    assertEquals(1, summary.clears());
    assertEquals(1, summary.confirms());
    assertEquals(1, summary.conflicts());
    assertFalse(summary.truncated());
  }

  @Test
  void availableEmptyPlanIsAValidEmptySummary() {
    var summary = PlanMaterials.summarize(available(List.of()));

    assertEquals(PlanCells.Status.AVAILABLE, summary.status());
    assertTrue(summary.rows().isEmpty());
    assertEquals(0, summary.writes());
    assertEquals(0, summary.clears());
    assertEquals(0, summary.confirms());
    assertEquals(0, summary.conflicts());
    assertFalse(summary.truncated());
  }

  @Test
  void unavailableAndRefusedPlansDoNotExposePartialCounts() {
    for (PlanCells.Status status :
        List.of(
            PlanCells.Status.UNAVAILABLE,
            PlanCells.Status.LIMIT_EXCEEDED,
            PlanCells.Status.UNSUPPORTED_COORDINATE)) {
      var summary =
          PlanMaterials.summarize(new PlanCells.Result(status, "Not available.", List.of()));

      assertEquals(status, summary.status());
      assertTrue(summary.rows().isEmpty());
      assertEquals(0, summary.writes());
      assertEquals(0, summary.clears());
      assertEquals(0, summary.confirms());
      assertEquals(0, summary.conflicts());
      assertEquals(0, summary.omittedBlockIds());
    }
  }

  @Test
  void boundsRowsAndReportsOmittedUniqueBlockIds() {
    var cells = new ArrayList<PlanCells.Cell>();
    for (int i = 0; i <= PlanMaterials.MAX_ROWS; i++) {
      cells.add(
          cell(PlanCells.Kind.WRITE, content("block:" + String.format("%04d", i), Map.of(), null)));
    }

    var summary = PlanMaterials.summarize(available(cells));

    assertEquals(PlanMaterials.MAX_ROWS, summary.rows().size());
    assertEquals("block:0000", summary.rows().getFirst().block());
    assertEquals("block:0999", summary.rows().getLast().block());
    assertEquals(PlanMaterials.MAX_ROWS + 1L, summary.writes());
    assertEquals(1, summary.omittedBlockIds());
    assertTrue(summary.truncated());
  }
}
