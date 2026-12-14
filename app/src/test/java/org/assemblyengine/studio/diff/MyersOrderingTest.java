package org.assemblyengine.studio.diff;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.assemblyengine.studio.diff.Myers.Edit;
import org.assemblyengine.studio.diff.Myers.Op;
import org.junit.jupiter.api.Test;

class MyersOrderingTest {
  @Test
  void anEvenEditPathKeepsTheForwardEndpointAtTheMeeting() {
    assertEquals(
        List.of(new Edit(Op.DELETE, 0, -1), new Edit(Op.EQUAL, 1, 0), new Edit(Op.INSERT, -1, 1)),
        Myers.diff(new int[] {1, 2}, new int[] {2, 1}));
  }

  @Test
  void anOddEditPathKeepsTheForwardEndpointAtTheMeeting() {
    assertEquals(
        List.of(
            new Edit(Op.INSERT, -1, 0),
            new Edit(Op.EQUAL, 0, 1),
            new Edit(Op.INSERT, -1, 2),
            new Edit(Op.DELETE, 1, -1)),
        Myers.diff(new int[] {1, 2}, new int[] {2, 1, 3}));
  }
}
