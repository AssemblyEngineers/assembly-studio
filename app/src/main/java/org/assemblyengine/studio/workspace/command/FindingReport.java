package org.assemblyengine.studio.workspace.command;

import java.util.List;
import java.util.stream.Collectors;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.FindingCells;

/// The findings a command ended with, as its report words them.
public final class FindingReport {
  private FindingReport() {}

  /// Every finding's message in the engine's order. Cells that a failed change could not put back
  /// are listed under their finding, with how many more the engine left out.
  public static String text(List<EngineFinding> findings) {
    return findings.stream()
        .map(finding ->
            finding.notPutBack() && !finding.cells().isEmpty()
                ? finding.message() + "\n" + cellsLeft(finding.cells())
                : finding.message())
        .collect(Collectors.joining("\n"));
  }

  private static String cellsLeft(FindingCells cells) {
    // The spaces inside a cell don't break, so a line wraps between cells and never through one.
    var listed =
        cells.cells().stream()
            .map(cell ->
                "X\u00a0" + cell.x() + ",\u00a0Y\u00a0" + cell.y() + ",\u00a0Z\u00a0" + cell.z())
            .collect(Collectors.joining("; ", "Cells left: ", "."));
    if (cells.omitted() == 0) return listed;
    return listed
        + (cells.omitted() == 1
            ? " 1 more cell is not listed."
            : String.format(" %,d more cells are not listed.", cells.omitted()));
  }
}
