package org.assemblyengine.studio.artifacts;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// The cells of one request in a few bytes each: a position and the numbers of what the cell must
/// hold and what is written. Two requests are compared by giving both the same numbers.
final class RecordedCells implements RecordReader.Cells {
  private final Map<Object, Integer> contents;
  private long[] positions = new long[3 * 1024];
  private int[] blocks = new int[2 * 1024];
  private int[] ends = new int[1024];
  private int size;
  private int units;

  /// @param contents numbers each distinct content, and is shared by requests compared with each
  ///   other
  RecordedCells(Map<Object, Integer> contents) {
    this.contents = contents;
  }

  static Map<Object, Integer> contents() {
    return new HashMap<>();
  }

  Map<Object, Integer> shared() {
    return contents;
  }

  @Override
  public void cell(Map<?, ?> cell) {
    if (3 * size == positions.length) {
      positions = Arrays.copyOf(positions, 6 * size);
      blocks = Arrays.copyOf(blocks, 4 * size);
    }
    var at = (List<?>) cell.get("at");
    for (int axis = 0; axis < 3; axis++) positions[3 * size + axis] = (Long) at.get(axis);
    blocks[2 * size] = number(cell.get("expect"));
    blocks[2 * size + 1] = number(cell.get("write"));
    size++;
  }

  private int number(Object content) {
    return contents.computeIfAbsent(content, unused -> contents.size());
  }

  @Override
  public void endUnit() {
    if (units == ends.length) ends = Arrays.copyOf(ends, 2 * units);
    ends[units++] = size;
  }

  int units() {
    return units;
  }

  private int start(int unit) {
    return unit == 0 ? 0 : ends[unit - 1];
  }

  /// Marks the units that `left` names every cell of, refusing a unit left in part and a left cell
  /// the request does not have once.
  BitSet unitsLeft(Map<PlanCellPosition, Boolean> left) throws ReceiptStoreInspection.Failure {
    var omitted = new BitSet();
    for (int unit = 0; unit < units; unit++) {
      int count = 0;
      for (int i = start(unit); i < ends[unit]; i++) {
        var position =
            new PlanCellPosition(positions[3 * i], positions[3 * i + 1], positions[3 * i + 2]);
        Boolean seen = left.replace(position, true);
        // Counting repeated positions could hide a recorded left position absent from the Apply.
        if (Boolean.TRUE.equals(seen)) throw malformed("Rollback leaves a repeated apply cell");
        if (seen != null) count++;
      }
      if (count == 0) continue;
      if (count != ends[unit] - start(unit))
        throw malformed("Rollback leaves part of an apply unit");
      omitted.set(unit);
    }
    if (left.containsValue(false)) throw malformed("Rollback leaves an unknown apply cell");
    return omitted;
  }

  /// Whether unit `theirs` of `rollback` puts back what unit `unit` of this request wrote, last
  /// cell first.
  boolean reversedBy(int unit, RecordedCells rollback, int theirs) {
    int first = start(unit);
    int count = ends[unit] - first;
    if (rollback.ends[theirs] - rollback.start(theirs) != count) return false;
    for (int i = 0; i < count; i++) {
      int from = first + i;
      int to = rollback.ends[theirs] - 1 - i;
      if (!Arrays.equals(positions, 3 * from, 3 * from + 3, rollback.positions, 3 * to, 3 * to + 3)
          || blocks[2 * from] != rollback.blocks[2 * to + 1]
          || blocks[2 * from + 1] != rollback.blocks[2 * to]) return false;
    }
    return true;
  }

  private static ReceiptStoreInspection.Failure malformed(String reason) {
    return new ReceiptStoreInspection.Failure(ReceiptStoreInspection.Status.MALFORMED, reason);
  }
}
