package org.assemblyengine.studio.view3d;

import java.util.List;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.jspecify.annotations.Nullable;

/// A run of design cells as the plan and elevation modes draw it: cells `x` through `x + length -
/// 1` at one `y` and `z`.
///
/// The modes read their runs from the design layer's cells (`ae/scene/designCells`) or, for the
/// demo, from the recorded cells of its elements, so this is the one shape both are brought to.
///
/// @param elements the owner of an owned run, alone, or the contenders of a conflict
/// @param block the block id the cells get, or null for cells that are kept as found and for a
///   conflict, which has no content
public record CellRun(
    int x, int y, int z, int length, Kind kind, List<String> elements, @Nullable String block) {
  /// What a run does to its cells, which is how it is styled.
  public enum Kind {
    /// The element places blocks.
    WRITE,

    /// The element clears blocks to air.
    CLEAR,

    /// The element owns the cells and sets nothing in them.
    ADOPT,

    /// The element's cells were held out of the changes.
    HELD,

    /// A later element in the same file took the cells from the element that owns this run.
    TAKEN,

    /// Two or more elements claim the cells.
    CONFLICT
  }

  public CellRun {
    elements = List.copyOf(elements);
    if (elements.isEmpty()) throw new IllegalArgumentException("A run has an element.");
  }

  /// The last x of the run, inclusive.
  public int lastX() {
    return x + length - 1;
  }

  /// The element a click on these cells selects: the owner, or the first contender.
  public String owner() {
    return elements.getFirst();
  }

  /// Keeps the engine's held and in-place flags separate because the preview filters them
  /// independently, even though neither changes the world.
  static CellRun of(DesignCellsFile.Run run) {
    var kind =
        switch (run.role()) {
          case CONFLICT -> Kind.CONFLICT;
          case CLEAR -> run.held() ? Kind.HELD : run.inPlace() ? Kind.ADOPT : Kind.CLEAR;
          case WRITE -> run.held() ? Kind.HELD : run.inPlace() ? Kind.ADOPT : Kind.WRITE;
        };
    return new CellRun(
        run.x(),
        run.y(),
        run.z(),
        run.length(),
        kind,
        run.elements(),
        kind == Kind.CLEAR || kind == Kind.WRITE ? run.block() : null);
  }
}
