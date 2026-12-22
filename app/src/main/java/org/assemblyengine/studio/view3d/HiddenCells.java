package org.assemblyengine.studio.view3d;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;

/// The cells of the world a comparison leaves out, so the block a cell would hold can be drawn
/// where the world's own block was.
///
/// The cells are kept as bricks of eight by eight by eight, one bit to a cell, found through a hash
/// table. [GlScene] sends both arrays to the graphics card as they are and its shader looks a cell
/// up the way [#contains] does, so keep the two in step.
///
/// Immutable, and safe from any thread.
public final class HiddenCells {
  static final HiddenCells NONE = new HiddenCells(List.of());

  /// The words of bits in a brick, and the numbers in a table entry: the brick's place on each axis
  /// and its index, or -1 for an entry not in use.
  static final int BRICK_WORDS = 16;

  static final int ENTRY = 4;
  private static final int BRICK_SHIFT = 3;
  private static final int IN_BRICK = 7;

  private record Brick(int x, int y, int z) {}

  private final int[] table;
  private final int[] bits;
  private final int[] low = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
  private final int[] high = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};

  private HiddenCells(List<Run> runs) {
    var bricks = new HashMap<Brick, int[]>();
    for (var run : runs) {
      for (int x = run.x(); x <= run.lastX(); x++) {
        var brick = new Brick(x >> BRICK_SHIFT, run.y() >> BRICK_SHIFT, run.z() >> BRICK_SHIFT);
        int bit = bit(x, run.y(), run.z());
        bricks.computeIfAbsent(brick, b -> new int[BRICK_WORDS])[bit >> 5] |= 1 << (bit & 31);
      }
      widen(run.x(), run.y(), run.z());
      widen(run.lastX(), run.y(), run.z());
    }
    // At most half full, so a cell that is not in the table is known after a step or two.
    int slots = bricks.isEmpty() ? 0 : Integer.highestOneBit(bricks.size()) << 2;
    table = new int[slots * ENTRY];
    Arrays.fill(table, -1);
    bits = new int[bricks.size() * BRICK_WORDS];
    int index = 0;
    for (var entry : bricks.entrySet()) {
      var at = entry.getKey();
      int slot = hash(at.x(), at.y(), at.z()) & (slots - 1);
      while (table[slot * ENTRY + 3] >= 0) slot = (slot + 1) & (slots - 1);
      table[slot * ENTRY] = at.x();
      table[slot * ENTRY + 1] = at.y();
      table[slot * ENTRY + 2] = at.z();
      table[slot * ENTRY + 3] = index;
      System.arraycopy(entry.getValue(), 0, bits, index * BRICK_WORDS, BRICK_WORDS);
      index++;
    }
  }

  /// The cells the runs cover, whatever the runs say of them.
  static HiddenCells of(List<Run> runs) {
    return runs.isEmpty() ? NONE : new HiddenCells(runs);
  }

  private void widen(int x, int y, int z) {
    int[] at = {x, y, z};
    for (int axis = 0; axis < at.length; axis++) {
      low[axis] = Math.min(low[axis], at[axis]);
      high[axis] = Math.max(high[axis], at[axis]);
    }
  }

  private static int bit(int x, int y, int z) {
    return (x & IN_BRICK) + 8 * (z & IN_BRICK) + 64 * (y & IN_BRICK);
  }

  private static int hash(int x, int y, int z) {
    int mixed = x * 73856093 ^ y * 19349663 ^ z * 83492791;
    mixed ^= mixed >>> 15;
    mixed *= 0x2c1b3c6d;
    return mixed ^ mixed >>> 12;
  }

  public boolean isEmpty() {
    return table.length == 0;
  }

  public boolean contains(int x, int y, int z) {
    if (isEmpty()) return false;
    int bx = x >> BRICK_SHIFT;
    int by = y >> BRICK_SHIFT;
    int bz = z >> BRICK_SHIFT;
    int slot = hash(bx, by, bz) & (slots() - 1);
    while (table[slot * ENTRY + 3] >= 0) {
      int at = slot * ENTRY;
      if (table[at] == bx && table[at + 1] == by && table[at + 2] == bz) {
        int bit = bit(x, y, z);
        return (bits[table[at + 3] * BRICK_WORDS + (bit >> 5)] >>> (bit & 31) & 1) != 0;
      }
      slot = (slot + 1) & (slots() - 1);
    }
    return false;
  }

  /// The entries of the table, a power of two, or 0 when no cell is hidden.
  int slots() {
    return table.length / ENTRY;
  }

  /// The table, which the caller must not write to.
  int[] table() {
    return table;
  }

  /// The bricks' bits, which the caller must not write to.
  int[] bits() {
    return bits;
  }

  /// The lowest hidden cell on each axis.
  int low(int axis) {
    return low[axis];
  }

  /// The highest hidden cell on each axis.
  int high(int axis) {
    return high[axis];
  }
}
