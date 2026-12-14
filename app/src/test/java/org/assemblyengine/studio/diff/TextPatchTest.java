package org.assemblyengine.studio.diff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TextPatchTest {
  @Test
  void rebasesIndependentEditsOnTheSameLineAcrossAnInsertedLine() {
    String base = "box = { min = [10, 0, 0] max = [2, 3, 4] }\r\n";
    String inverse = base.replace("[10,", "[8,");
    String typed = "# 🧱\r\n" + base.replace("[2, 3,", "[2, 15,");
    var merged = TextPatch.rebase(base, inverse, typed).orElseThrow();
    assertEquals(typed.replace("[10,", "[8,"), TextPatch.apply(typed, merged));
  }

  @Test
  void refusesOverlappingEditsToTheSameNumber() {
    assertTrue(TextPatch.rebase("x = 12", "x = 22", "x = 13").isEmpty());
  }

  @Test
  void refusesToRemoveAnAddedRowThatWasEditedLater() {
    String row = "  { box = { min = [0, 0, 0] max = [2, 3, 4] } }\n";
    String base = "areas = [\n" + row + "]\n";
    String inverse = base.replace(row, "");
    assertTrue(TextPatch.rebase(base, inverse, base.replace("[2, 3,", "[2, 5,")).isEmpty());
  }

  @Test
  void insertsAndRemovesRowsWithoutChangingIndependentText() {
    String before = "area=1\nlevel=10\n";
    String after = "area=1\narea=2\nlevel=10\n";
    String typed = "# notes\n" + after.replace("level=10", "level=13");
    var inverse = TextPatch.rebase(after, before, typed).orElseThrow();
    String undone = TextPatch.apply(typed, inverse);
    assertEquals("# notes\narea=1\nlevel=13\n", undone);
    assertEquals(
        typed, TextPatch.apply(undone, TextPatch.rebase(before, after, undone).orElseThrow()));
  }
}
