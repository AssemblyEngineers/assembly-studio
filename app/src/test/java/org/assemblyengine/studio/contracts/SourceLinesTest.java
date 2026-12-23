package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SourceLinesTest {
  @Test
  void aLineEndsAtALineFeedAPairOrACarriageReturnAlone() {
    var text = "a\rb\r\nc\nd";

    assertEquals(0, SourceLines.offset(text, 0, 0));
    assertEquals(2, SourceLines.offset(text, 1, 0));
    assertEquals(5, SourceLines.offset(text, 2, 0));
    assertEquals(7, SourceLines.offset(text, 3, 0));
    assertEquals(-1, SourceLines.offset(text, 4, 0), "past the last line");
    assertEquals(-1, SourceLines.offset(text, 1, 2), "into the break");
    assertTrue(SourceLines.endsLine(text, 1));
    assertFalse(SourceLines.endsLine(text, 3), "the pair ends at its line feed");
    assertTrue(SourceLines.endsLine(text, 4));
  }

  @Test
  void aPositionInsideASurrogatePairIsNoPlace() {
    var text = "\ud83d\ude00x";

    assertEquals(-1, SourceLines.offset(text, 0, 1));
    assertEquals(2, SourceLines.offset(text, 0, 2));
    assertEquals(-1, SourceLines.offset(text, 0, -1));
    assertEquals(-1, SourceLines.offset(text, -1, 0));
  }
}
