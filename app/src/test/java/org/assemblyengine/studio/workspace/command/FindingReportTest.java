package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.FindingCells;
import org.junit.jupiter.api.Test;

class FindingReportTest {
  private static EngineFinding finding(String code, String message, int omitted) {
    var cells = new FindingCells(List.of(new FindingCells.Cell(1, -2, 3)), omitted);
    return new EngineFinding(code, "changed", message, null, null, null, null, cells);
  }

  @Test
  void everyMessageIsGivenAndOnlyCellsLeftAreListed() {
    assertEquals(
        "Failed.\nLeft.\nCells left: X\u00a01,\u00a0Y\u00a0-2,\u00a0Z\u00a03.",
        FindingReport.text(
            List.of(finding("AE6007", "Failed.", 0), finding("AE6019", "Left.", 0))));
  }

  @Test
  void theCellsTheEngineLeftOutAreCounted() {
    assertEquals(
        "Left.\nCells left: X\u00a01,\u00a0Y\u00a0-2,\u00a0Z\u00a03. 1 more cell is not listed.",
        FindingReport.text(List.of(finding("AE6019", "Left.", 1))));
    assertEquals(
        "Left.\nCells left: X\u00a01,\u00a0Y\u00a0-2,\u00a0Z\u00a03. 1,234 more cells are not listed.",
        FindingReport.text(List.of(finding("AE6019", "Left.", 1234))));
  }
}
