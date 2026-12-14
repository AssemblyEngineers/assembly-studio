package org.assemblyengine.studio.serve;

import java.util.Objects;

/// A sequence of ints held in chunks, so that no single array is large.
///
/// G1 allocates an object of half a region or more as humongous, straight into old space, and a
/// tile's quad arrays are megabytes, so reading a tile as plain `int[]`s, grown by copying, started
/// concurrent cycles whose pauses stopped the render thread. A chunk is 128 KiB, under half of the
/// smallest region G1 uses, and the sequence never copies what it holds: it adds chunks.
final class IntColumn {
  private static final int SHIFT = 15;
  private static final int CHUNK = 1 << SHIFT;
  private static final int MASK = CHUNK - 1;

  /// A sequence with nothing in it.
  static final IntColumn EMPTY = new IntColumn(0);

  private final int limit;
  private final int[][] chunks;
  private int size;

  /// A sequence that takes at most `limit` ints.
  IntColumn(int limit) {
    this.limit = limit;
    chunks = new int[(int) (((long) limit + MASK) >>> SHIFT)][];
  }

  int length() {
    return size;
  }

  /// Whether another int fits.
  boolean hasRoom() {
    return size < limit;
  }

  void add(int value) {
    if (size >= limit) throw new IllegalStateException("The column is full.");
    int chunk = size >>> SHIFT;
    // The only chunk of a short column is as short, so a small tile costs what it holds.
    if (chunks[chunk] == null) chunks[chunk] = new int[Math.min(CHUNK, limit - (chunk << SHIFT))];
    chunks[chunk][size & MASK] = value;
    size++;
  }

  int get(int index) {
    Objects.checkIndex(index, size);
    return chunks[index >>> SHIFT][index & MASK];
  }
}
