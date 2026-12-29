package org.assemblyengine.studio.contracts;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Cells the Engine records as left during a rollback, in receipt order. An empty value represents
/// an omitted `left` member.
public record RollbackLeft(List<Cell> cells) {
  // The left cells are a subset of one apply request, even during a staged rollback.
  private static final int MAX_CELLS = 2_000_000;
  private static final Set<String> CELL_MEMBERS = Set.of("at", "cause");
  private static final Comparator<Cell> ORDER =
      Comparator.comparingLong(Cell::y).thenComparingLong(Cell::z).thenComparingLong(Cell::x);
  public static final RollbackLeft NONE = new RollbackLeft(List.of());

  public enum Cause {
    /// The cell's content differed from the Apply's write when rollback read it.
    CHANGED,

    /// Writing back this cell would remove support for another block.
    SUPPORT,

    /// Another cell in the same unit was left.
    UNIT
  }

  public record Cell(long x, long y, long z, Cause cause) {
    public Cell {
      Objects.requireNonNull(cause);
    }
  }

  public RollbackLeft {
    requireBounded(cells);
    cells = List.copyOf(cells);
    Cell previous = null;
    for (Cell cell : cells) {
      // Comparing positions alone also rejects a repeated position with a different cause.
      if (previous != null && ORDER.compare(previous, cell) >= 0)
        throw new IllegalArgumentException("Left cells must be in ascending y, z, x order");
      previous = cell;
    }
  }

  public boolean isEmpty() {
    return cells.isEmpty();
  }

  /// Reads an optional `left` member from a receipt or the event that reports it. A present member
  /// always contains at least one cell.
  public static RollbackLeft fromJson(Map<?, ?> object) {
    if (!object.containsKey("left")) return NONE;
    if (!(object.get("left") instanceof List<?> entries) || entries.isEmpty())
      throw new IllegalArgumentException("Expected a nonempty left array");
    requireBounded(entries);
    var parsed = new ArrayList<Cell>(entries.size());
    for (Object entry : entries) parsed.add(cell(entry));
    return new RollbackLeft(parsed);
  }

  /// Receipt inspection distinguishes unknown fields from malformed known fields.
  public static final class UnsupportedMember extends IllegalArgumentException {
    private UnsupportedMember() {
      super("Unknown left cell member");
    }
  }

  private static void requireBounded(List<?> cells) {
    if (cells.size() > MAX_CELLS) throw new IllegalArgumentException("Too many left cells");
  }

  /// Reads one entry of a `left` member.
  public static Cell cell(Object entry) {
    if (!(entry instanceof Map<?, ?> cell) || !cell.keySet().containsAll(CELL_MEMBERS))
      throw new IllegalArgumentException("Left cell needs at and cause");
    if (cell.size() != CELL_MEMBERS.size()) throw new UnsupportedMember();
    if (!(cell.get("at") instanceof List<?> at) || at.size() != 3)
      throw new IllegalArgumentException("Expected a left cell position");
    return new Cell(
        coordinate(at.get(0)),
        coordinate(at.get(1)),
        coordinate(at.get(2)),
        cause(cell.get("cause")));
  }

  private static long coordinate(Object value) {
    if (value instanceof Long coordinate) return coordinate;
    throw new IllegalArgumentException("Expected a left cell integer coordinate");
  }

  private static Cause cause(@Nullable Object value) {
    if (!(value instanceof String text))
      throw new IllegalArgumentException("Expected a left cell cause");
    return switch (text) {
      case "changed" -> Cause.CHANGED;
      case "support" -> Cause.SUPPORT;
      case "unit" -> Cause.UNIT;
      default -> throw new IllegalArgumentException("Unknown left cell cause");
    };
  }
}
