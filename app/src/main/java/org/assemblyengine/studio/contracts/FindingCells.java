package org.assemblyengine.studio.contracts;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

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
  public static FindingCells parse(@Nullable Object cells, @Nullable Object omitted) {
    if (cells == null && omitted == null) return NONE;
    return new FindingCells(readCells(cells), readOmitted(omitted));
  }

  private static List<Cell> readCells(@Nullable Object cells) {
    if (cells == null) return List.of();
    if (!(cells instanceof List<?> list)) throw new IllegalArgumentException("invalid cells");
    var read = new ArrayList<Cell>();
    for (Object item : list) read.add(readCell(item));
    return read;
  }

  private static Cell readCell(Object item) {
    if (!(item instanceof List<?> at) || at.size() != 3)
      throw new IllegalArgumentException("invalid cell");
    return new Cell(
        readCoordinate(at.get(0)), readCoordinate(at.get(1)), readCoordinate(at.get(2)));
  }

  private static int readCoordinate(Object value) {
    if (!(value instanceof Long coordinate)
        || coordinate < Integer.MIN_VALUE
        || coordinate > Integer.MAX_VALUE) throw new IllegalArgumentException("invalid cell");
    return coordinate.intValue();
  }

  private static int readOmitted(@Nullable Object value) {
    if (value == null) return 0;
    if (!(value instanceof Long count) || count < 0 || count > Integer.MAX_VALUE)
      throw new IllegalArgumentException("invalid count of omitted cells");
    return count.intValue();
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

  /// How many more cells the engine found than are listed, as a sentence, or empty for none.
  public String unlisted() {
    if (omitted == 0) return "";
    return omitted == 1
        ? "1 more cell is not listed."
        : String.format(Locale.ROOT, "%,d more cells are not listed.", omitted);
  }
}
