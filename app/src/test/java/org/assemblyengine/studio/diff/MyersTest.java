package org.assemblyengine.studio.diff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

final class MyersTest {
  @Test
  void identicalSequencesAreAllEqual() {
    var script = Myers.diff(new int[] {1, 2, 3}, new int[] {1, 2, 3});
    assertEquals(3, script.size());
    assertTrue(script.stream().allMatch(edit -> edit.op() == Myers.Op.EQUAL));
  }

  @Test
  void anEmptySideIsAllInsertsOrDeletes() {
    assertEquals(
        List.of(new Myers.Edit(Myers.Op.INSERT, -1, 0), new Myers.Edit(Myers.Op.INSERT, -1, 1)),
        Myers.diff(new int[0], new int[] {7, 8}));
    assertEquals(
        List.of(new Myers.Edit(Myers.Op.DELETE, 0, -1)), Myers.diff(new int[] {7}, new int[0]));
    assertEquals(List.of(), Myers.diff(new int[0], new int[0]));
  }

  @Test
  void sequencesWithNothingInCommonAreReplaced() {
    var script = Myers.diff(new int[] {1, 2}, new int[] {3, 4, 5});
    assertEquals(5, script.size());
    assertTrue(script.stream().noneMatch(edit -> edit.op() == Myers.Op.EQUAL));
  }

  @Test
  void theScriptIsAShortestOneForRandomSequences() {
    var random = new Random(151);
    for (int round = 0; round < 2000; round++) {
      var a = sequence(random, random.nextInt(30));
      var b = sequence(random, random.nextInt(30));
      var script = Myers.diff(a, b);

      assertScriptRebuilds(a, b, script);
      long edits = script.stream().filter(edit -> edit.op() != Myers.Op.EQUAL).count();
      assertEquals(a.length + b.length - 2 * commonLength(a, b), edits, "round " + round);
    }
  }

  @Test
  void aLongInputWithFewDifferencesIsQuickAndExact() {
    var a = new int[200_000];
    for (int i = 0; i < a.length; i++) {
      a[i] = i;
    }
    var b = a.clone();
    b[100_000] = -1;
    b[150_000] = -2;

    var script = Myers.diff(a, b);

    assertScriptRebuilds(a, b, script);
    assertEquals(4, script.stream().filter(edit -> edit.op() != Myers.Op.EQUAL).count());
  }

  private static int[] sequence(Random random, int length) {
    var values = new int[length];
    for (int i = 0; i < length; i++) {
      // A small alphabet makes repeats, which are what trips a diff up.
      values[i] = random.nextInt(4);
    }
    return values;
  }

  /// Every element of both sequences appears once and in order, and equal entries match.
  private static void assertScriptRebuilds(int[] a, int[] b, List<Myers.Edit> script) {
    int nextA = 0;
    int nextB = 0;
    for (var edit : script) {
      switch (edit.op()) {
        case EQUAL -> {
          assertEquals(nextA++, edit.a());
          assertEquals(nextB++, edit.b());
          assertEquals(a[edit.a()], b[edit.b()]);
        }
        case DELETE -> assertEquals(nextA++, edit.a());
        case INSERT -> assertEquals(nextB++, edit.b());
      }
    }
    assertEquals(a.length, nextA);
    assertEquals(b.length, nextB);
  }

  private static int commonLength(int[] a, int[] b) {
    var table = new int[a.length + 1][b.length + 1];
    for (int i = 1; i <= a.length; i++) {
      for (int j = 1; j <= b.length; j++) {
        table[i][j] =
            a[i - 1] == b[j - 1]
                ? table[i - 1][j - 1] + 1
                : Math.max(table[i - 1][j], table[i][j - 1]);
      }
    }
    return table[a.length][b.length];
  }
}
