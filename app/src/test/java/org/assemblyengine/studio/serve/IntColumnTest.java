package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IntColumnTest {
  @Test
  void holdsWhatWasAddedAcrossChunksInOrder() {
    int n = 3 * (1 << 15) + 17;
    var column = new IntColumn(n);
    for (int i = 0; i < n; i++) column.add(7 * i - 100);
    assertEquals(n, column.length());
    for (int i = 0; i < n; i++) assertEquals(7 * i - 100, column.get(i));
  }

  @Test
  void takesNoMoreThanItsLimit() {
    var column = new IntColumn(3);
    for (int i = 0; i < 3; i++) {
      assertTrue(column.hasRoom());
      column.add(i);
    }
    assertFalse(column.hasRoom());
    assertThrows(IllegalStateException.class, () -> column.add(9));
    assertThrows(IndexOutOfBoundsException.class, () -> column.get(3));
    assertThrows(IndexOutOfBoundsException.class, () -> column.get(-1));
  }

  @Test
  void aColumnOfNothingHasNoRoom() {
    assertEquals(0, IntColumn.EMPTY.length());
    assertFalse(IntColumn.EMPTY.hasRoom());
  }
}
