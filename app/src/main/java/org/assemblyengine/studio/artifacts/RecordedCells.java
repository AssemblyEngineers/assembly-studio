package org.assemblyengine.studio.artifacts;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The cells of one request in a few bytes each: a position, and what the cell must hold and what
/// is written, each distinct content kept once.
final class RecordedCells implements RecordReader.Cells {
  private final Map<Object, Object> contents = new HashMap<>();
  private long[] positions = new long[3 * 1024];
  private Object[] blocks = new Object[2 * 1024];
  private int[] ends = new int[1024];
  private int size;
  private int units;
  private long bytes;
  private boolean referencesOriginal;

  @Override
  public void cell(Map<?, ?> cell) {
    referencesOriginal |= cell.containsKey("running_water_of");
    if (3 * size == positions.length) {
      positions = Arrays.copyOf(positions, 6 * size);
      blocks = Arrays.copyOf(blocks, 4 * size);
    }
    // The reader checks each cell before it hands it on.
    var at = (List<?>) Objects.requireNonNull(cell.get("at"));
    for (int axis = 0; axis < 3; axis++) positions[3 * size + axis] = (Long) at.get(axis);
    blocks[2 * size] = kept(Objects.requireNonNull(cell.get("expect")));
    blocks[2 * size + 1] = kept(Objects.requireNonNull(cell.get("write")));
    size++;
    // Its position and two references, in arrays that double.
    bytes += 64;
  }

  private Object kept(Object content) {
    var known = contents.putIfAbsent(content, content);
    if (known != null) return known;
    bytes += ListedSize.parsed(content);
    return content;
  }

  @Override
  public void endUnit() {
    if (units == ends.length) ends = Arrays.copyOf(ends, 2 * units);
    ends[units++] = size;
  }

  int units() {
    return units;
  }

  int size() {
    return size;
  }

  /// About the bytes of memory these cells keep.
  long bytes() {
    return bytes;
  }

  private int start(int unit) {
    return unit == 0 ? 0 : ends[unit - 1];
  }

  /// The unit boundary and every position must agree with the checked plan's order.
  boolean matchesUnit(int unit, List<?> ordered) {
    int first = start(unit);
    if (ordered.size() != ends[unit] - first) return false;
    for (int i = 0; i < ordered.size(); i++) {
      var position = (List<?>) ordered.get(i);
      for (int axis = 0; axis < 3; axis++) {
        if (positions[3 * (first + i) + axis] != (Long) position.get(axis)) return false;
      }
    }
    return true;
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
  boolean reversedBy(int unit, RecordedCells rollback, int theirs, BitSet runningWater) {
    int first = start(unit);
    int count = ends[unit] - first;
    if (rollback.ends[theirs] - rollback.start(theirs) != count) return false;
    for (int i = 0; i < count; i++) {
      int from = first + i;
      int to = rollback.ends[theirs] - 1 - i;
      if (!Arrays.equals(positions, 3 * from, 3 * from + 3, rollback.positions, 3 * to, 3 * to + 3)
          || !blocks[2 * from].equals(rollback.blocks[2 * to + 1])) return false;
      var expect = (Map<?, ?>) rollback.blocks[2 * to];
      var written = (Map<?, ?>) blocks[2 * from + 1];
      if (written.equals(expect)) continue;
      // A request naming the original transaction must use its exact writes throughout.
      if (rollback.referencesOriginal) return false;
      if (ReceiptRequestSchema.turningSoil(written) && ReceiptRequestSchema.turningSoil(expect))
        continue;
      // Older rollbacks can record the observed water at a marked air write.
      if (!runningWater.get(from) || !ReceiptRequestSchema.runningWater(expect)) return false;
    }
    return true;
  }

  private static ReceiptStoreInspection.Failure malformed(String reason) {
    return new ReceiptStoreInspection.Failure(ReceiptStoreInspection.Status.MALFORMED, reason);
  }
}
