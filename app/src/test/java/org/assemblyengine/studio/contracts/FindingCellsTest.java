package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.junit.jupiter.api.Test;

class FindingCellsTest {
  private static List<Object> at(long x, long y, long z) {
    return List.of(x, y, z);
  }

  @Test
  void readsCellsInTheContractsOrderAndTheCountItLeftOut() {
    var cells = FindingCells.parse(List.of(at(5, 1, 0), at(2, 1, 1), at(0, 3, 0)), 4L);

    assertEquals(
        List.of(
            new FindingCells.Cell(5, 1, 0),
            new FindingCells.Cell(2, 1, 1),
            new FindingCells.Cell(0, 3, 0)),
        cells.cells());
    assertEquals(4, cells.omitted());
  }

  @Test
  void aFindingWithNeitherMemberHasNoCells() {
    assertTrue(FindingCells.parse(null, null).isEmpty());
    assertEquals(0, FindingCells.none().omitted());
  }

  @Test
  void refusesCellsOutOfOrderRepeatedOrTooMany() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FindingCells.parse(List.of(at(0, 2, 0), at(0, 1, 0)), null));
    assertThrows(
        IllegalArgumentException.class,
        () -> FindingCells.parse(List.of(at(0, 1, 0), at(0, 1, 0)), null));
    var many = new ArrayList<Object>();
    for (int x = 0; x < 17; x++) many.add(at(x, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> FindingCells.parse(many, null));
  }

  @Test
  void refusesMalformedCellsAndCounts() {
    assertThrows(IllegalArgumentException.class, () -> FindingCells.parse("cells", null));
    assertThrows(
        IllegalArgumentException.class, () -> FindingCells.parse(List.of(List.of(1L, 2L)), null));
    assertThrows(
        IllegalArgumentException.class,
        () -> FindingCells.parse(List.of(List.of(1L, "2", 3L)), null));
    assertThrows(
        IllegalArgumentException.class,
        () -> FindingCells.parse(List.of(at(99_999_999_999L, 0, 0)), null));
    assertThrows(
        IllegalArgumentException.class, () -> FindingCells.parse(List.of(at(0, 0, 0)), -1L));
    assertThrows(IllegalArgumentException.class, () -> FindingCells.parse(List.of(), 3L));
  }

  @Test
  void anEventFindingKeepsItsCells() {
    var finding =
        EngineFinding.parse(
            Map.of(
                "code",
                "AE4090",
                "cause",
                "floating",
                "message",
                "A component floats.",
                "cells",
                List.of(at(1, 2, 3)),
                "cells_omitted",
                2L));

    assertEquals(List.of(new FindingCells.Cell(1, 2, 3)), finding.cells().cells());
    assertEquals(2, finding.cells().omitted());
    assertEquals(
        finding.cells(),
        Findings.fromEngine(List.of(finding)).getFirst().cells(),
        "the list's row");
  }

  @Test
  void anEventFindingWithoutCellsHasNone() {
    var finding =
        EngineFinding.parse(Map.of("code", "AE3004", "cause", "structure", "message", "Conflict."));

    assertTrue(finding.cells().isEmpty());
  }

  @Test
  void aDiagnosticsCellsReachItsFindingInTheList() {
    var cells = new FindingCells(List.of(new FindingCells.Cell(4, 5, 6)), 0);
    var diagnostic =
        new Diagnostic("plots/a.ae", 1, 0, 3, 1, "AE4090", "x", "floating", "Floats.", cells);

    var finding =
        new Findings.Finding(
            "plots/a.ae", "error", "AE4090", "x", "floating", "Floats.", "", diagnostic);

    assertEquals(cells, finding.cells());
  }

  @Test
  void theDemoSitesRecordedFindingsCarryTheirCells() {
    var site =
        org.assemblyengine.studio.demo.DemoSite.open(
            java.nio.file.Path.of("..", "demo", "sites", "neotrains-east"));

    var all = Findings.of(site, Findings.Source.LIVE_AND_PLAN);

    // AE4090 is one of the codes the contract gives cells: a fence line of 56 cells, 16 listed.
    var floating = all.stream().filter(f -> f.code().equals("AE4090")).findFirst().orElseThrow();
    assertEquals(16, floating.cells().cells().size());
    assertEquals(40, floating.cells().omitted());
    assertEquals(new FindingCells.Cell(92, 65, -42), floating.cells().cells().getFirst());
    // AE3004 is not, so the recorded conflict has none.
    assertTrue(
        all.stream().filter(f -> f.code().equals("AE3004")).allMatch(f -> f.cells().isEmpty()));
    assertTrue(
        all.stream().filter(f -> f.code().equals("AE7001")).allMatch(f -> f.cells().isEmpty()));
  }
}
