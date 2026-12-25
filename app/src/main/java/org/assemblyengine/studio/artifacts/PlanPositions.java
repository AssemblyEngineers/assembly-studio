package org.assemblyengine.studio.artifacts;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Set;

/// Millions of plan positions in eight bytes each. Positions are added first, then sorted once by
/// [#seal] and checked off.
final class PlanPositions {
  private record Position(long x, long y, long z) {}

  // The ranges of the Minecraft packed position. A position outside them is kept as an object.
  private static final long HORIZONTAL = 1L << 25;
  private static final long VERTICAL = 1L << 11;

  private final Set<Position> far = new HashSet<>();
  private final BitSet taken = new BitSet();
  private long[] packed = new long[16];
  private int size;
  private boolean repeated;

  void add(long x, long y, long z) {
    if (!fits(x, y, z)) {
      repeated |= !far.add(new Position(x, y, z));
      return;
    }
    if (size == packed.length) packed = Arrays.copyOf(packed, size * 2);
    packed[size++] = key(x, y, z);
  }

  /// Sorts what was added, and returns whether any position was added twice. Every position is then
  /// unchecked.
  boolean seal() {
    taken.clear();
    Arrays.sort(packed, 0, size);
    int kept = 0;
    for (int i = 0; i < size; i++) {
      if (kept > 0 && packed[kept - 1] == packed[i]) repeated = true;
      else packed[kept++] = packed[i];
    }
    size = kept;
    return repeated;
  }

  /// Checks a position off, or returns false when it was never added or is already checked off.
  boolean take(long x, long y, long z) {
    if (!fits(x, y, z)) return far.remove(new Position(x, y, z));
    int at = Arrays.binarySearch(packed, 0, size, key(x, y, z));
    if (at < 0 || taken.get(at)) return false;
    taken.set(at);
    return true;
  }

  boolean allTaken() {
    return far.isEmpty() && taken.cardinality() == size;
  }

  private static boolean fits(long x, long y, long z) {
    return x >= -HORIZONTAL
        && x < HORIZONTAL
        && z >= -HORIZONTAL
        && z < HORIZONTAL
        && y >= -VERTICAL
        && y < VERTICAL;
  }

  private static long key(long x, long y, long z) {
    long across = 2 * HORIZONTAL - 1;
    return (x & across) << 38 | (z & across) << 12 | (y & (2 * VERTICAL - 1));
  }
}
