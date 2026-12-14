package org.assemblyengine.studio.contracts;

import java.util.ArrayList;
import java.util.List;

/// The world cells a finding points at, as the finding positions contract gives them: up to 16
/// distinct cells in ascending order of y, then z, then x, and how many more the engine found and
/// left out.
///
/// Most findings have none. A finding names a place in a design file, never a place in the world,
/// except for the few codes that count cells (a floating component, a block that loses its support,
/// a falling block, a decaying leaf, an extension rule's positions).
///
/// @param cells the listed cells, at most [#LIMIT]
/// @param omitted how many cells the engine found beyond the listed ones, 0 when it left none out
public record FindingCells(List<Cell> cells, int omitted) {
  /// The most cells one finding lists.
  public static final int LIMIT = 16;

  /// A cell of the world.
  public record Cell(int x, int y, int z) {}

  private static final FindingCells NONE = new FindingCells(List.of(), 0);

  public FindingCells {
    cells = List.copyOf(cells);
    if (cells.size() > LIMIT)
      throw new IllegalArgumentException("A finding lists at most 16 cells");
    if (omitted < 0 || (omitted > 0 && cells.isEmpty()))
      throw new IllegalArgumentException("Invalid count of omitted cells");
    for (int i = 1; i < cells.size(); i++) {
      if (order(cells.get(i - 1), cells.get(i)) >= 0)
        throw new IllegalArgumentException("Finding cells are not distinct and in order");
    }
  }

  /// A finding with no cells.
  public static FindingCells none() {
    return NONE;
  }

  /// Reads the `cells` array of an event or of a diagnostic's `data`, and the count it leaves out.
  ///
  /// @param cells an array of `[x, y, z]` integer arrays, or null when absent
  /// @param omitted an integer, or null when absent
  /// @throws IllegalArgumentException for anything the contract does not allow
  public static FindingCells parse(Object cells, Object omitted) {
    if (cells == null && omitted == null) return NONE;
    var read = new ArrayList<Cell>();
    if (cells != null) {
      if (!(cells instanceof List<?> list)) throw new IllegalArgumentException("invalid cells");
      for (Object item : list) {
        if (!(item instanceof List<?> at)
            || at.size() != 3
            || !(at.get(0) instanceof Long x)
            || !(at.get(1) instanceof Long y)
            || !(at.get(2) instanceof Long z)
            || !fits(x)
            || !fits(y)
            || !fits(z)) throw new IllegalArgumentException("invalid cell");
        read.add(new Cell(x.intValue(), y.intValue(), z.intValue()));
      }
    }
    int left = 0;
    if (omitted != null) {
      if (!(omitted instanceof Long count) || count < 0 || count > Integer.MAX_VALUE)
        throw new IllegalArgumentException("invalid count of omitted cells");
      left = count.intValue();
    }
    return new FindingCells(read, left);
  }

  private static boolean fits(long value) {
    return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
  }

  private static int order(Cell a, Cell b) {
    int byY = Integer.compare(a.y(), b.y());
    if (byY != 0) return byY;
    int byZ = Integer.compare(a.z(), b.z());
    return byZ != 0 ? byZ : Integer.compare(a.x(), b.x());
  }

  public boolean isEmpty() {
    return cells.isEmpty();
  }
}
