package org.assemblyengine.studio.diff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.assemblyengine.studio.diff.TextDiff.Kind;
import org.junit.jupiter.api.Test;

final class TextDiffTest {
  @Test
  void identicalTextsHaveNoChange() {
    var diff = TextDiff.of("a\nb\n", "a\nb\n");

    assertTrue(diff.unchanged());
    assertEquals(0, diff.added());
    assertEquals(0, diff.removed());
    assertEquals(List.of("  a", "  b"), render(diff));
  }

  @Test
  void anInsertedLineIsAddedWithItsNumberInTheNewText() {
    var diff = TextDiff.of("a\nc\n", "a\nb\nc\n");

    assertEquals(List.of("  a", "+ b", "  c"), render(diff));
    assertEquals(1, diff.added());
    assertEquals(0, diff.removed());
    var added = diff.rows().get(1);
    assertEquals(0, added.beforeNumber());
    assertEquals(2, added.afterNumber());
    assertEquals(2, diff.rows().get(2).beforeNumber());
    assertEquals(3, diff.rows().get(2).afterNumber());
  }

  @Test
  void aDeletedLineIsRemovedWithItsNumberInTheOldText() {
    var diff = TextDiff.of("a\nb\nc\n", "a\nc\n");

    assertEquals(List.of("  a", "- b", "  c"), render(diff));
    var removed = diff.rows().get(1);
    assertEquals(2, removed.beforeNumber());
    assertEquals(0, removed.afterNumber());
  }

  @Test
  void aChangedLineIsTheOldOneRemovedThenTheNewOneAdded() {
    var diff = TextDiff.of("a\nb\nc\n", "a\nB\nc\n");

    assertEquals(List.of("  a", "- b", "+ B", "  c"), render(diff));
    assertEquals(1, diff.changes().size());
    assertEquals(new TextDiff.Change(1, 3), diff.changes().getFirst());
  }

  @Test
  void aRunOfChangedLinesListsEveryRemovedLineBeforeEveryAddedOne() {
    var diff = TextDiff.of("a\nb\nc\nd\n", "a\nx\ny\nz\nd\n");

    assertEquals(List.of("  a", "- b", "- c", "+ x", "+ y", "+ z", "  d"), render(diff));
    assertEquals(1, diff.changes().size());
  }

  @Test
  void aMovedLineIsRemovedWhereItWasAndAddedWhereItWent() {
    var diff = TextDiff.of("one\ntwo\nthree\nfour\n", "two\nthree\nfour\none\n");

    assertEquals(List.of("- one", "  two", "  three", "  four", "+ one"), render(diff));
    assertEquals(2, diff.changes().size());
  }

  @Test
  void anEmptyOldTextIsAllAdded() {
    var diff = TextDiff.of("", "a\nb\n");

    assertEquals(List.of("+ a", "+ b"), render(diff));
    assertEquals(2, diff.added());
  }

  @Test
  void anEmptyNewTextIsAllRemoved() {
    var diff = TextDiff.of("a\nb\n", "");

    assertEquals(List.of("- a", "- b"), render(diff));
    assertEquals(2, diff.removed());
  }

  @Test
  void twoEmptyTextsHaveNoRows() {
    var diff = TextDiff.of("", "");

    assertEquals(List.of(), diff.rows());
    assertTrue(diff.unchanged());
    assertEquals(List.of(), diff.folds());
  }

  @Test
  void aBlankLineIsALine() {
    var diff = TextDiff.of("a\n\nb\n", "a\nb\n");

    assertEquals(List.of("  a", "- ", "  b"), render(diff));
  }

  @Test
  void gainingAFinalNewlineChangesTheLastLine() {
    var diff = TextDiff.of("a\nb", "a\nb\n");

    assertEquals(List.of("  a", "- b", "+ b"), render(diff));
    var removed = diff.rows().get(1);
    var added = diff.rows().get(2);
    assertTrue(removed.noNewline());
    assertFalse(added.noNewline());
    assertEquals(List.of(), removed.words());
  }

  @Test
  void losingAFinalNewlineChangesTheLastLine() {
    var diff = TextDiff.of("a\nb\n", "a\nb");

    assertEquals(List.of("  a", "- b", "+ b"), render(diff));
    assertFalse(diff.rows().get(1).noNewline());
    assertTrue(diff.rows().get(2).noNewline());
  }

  @Test
  void aTextWithNoFinalNewlineEqualsItself() {
    var diff = TextDiff.of("a\nb", "a\nb");

    assertTrue(diff.unchanged());
    assertTrue(diff.rows().get(1).noNewline());
  }

  @Test
  void windowsLineEndingsReadAsNewlines() {
    assertTrue(TextDiff.of("a\r\nb\r\n", "a\nb\n").unchanged());
  }

  @Test
  void rowsCarryTheWordsThatDifferInAChangedLine() {
    var diff = TextDiff.of("  max = [143, 64, -32]\n", "  max = [147, 64, -32]\n");

    var removed = diff.rows().get(0);
    var added = diff.rows().get(1);
    assertEquals(
        List.of("143"), words(removed), "only the number that changed is marked in the old line");
    assertEquals(List.of("147"), words(added));
  }

  @Test
  void aChangeBeyondTheContextFoldsTheLinesAroundIt() {
    var diff = TextDiff.of(lines(30, -1), lines(30, 15));

    assertEquals(1, diff.changes().size());
    // Rows 0 to 14 are shared, then the removed and added rows, then 14 more shared rows. The three
    // shared rows next to the change stay out of a fold.
    assertEquals(List.of(new TextDiff.Fold(0, 12), new TextDiff.Fold(20, 31)), diff.folds());
  }

  @Test
  void runsTooShortToBeWorthAPlaceholderAreNotFolded() {
    // Five shared rows on each side of the change, of which three stay in view, hide only two.
    var diff = TextDiff.of(lines(11, -1), lines(11, 5));

    assertEquals(List.of(), diff.folds());
  }

  @Test
  void unchangedTextIsOneFoldOfEveryRow() {
    var diff = TextDiff.of(lines(10, -1), lines(10, -1));

    assertEquals(List.of(new TextDiff.Fold(0, 10)), diff.folds());
  }

  @Test
  void aShortUnchangedTextIsNotFolded() {
    var diff = TextDiff.of("a\nb\n", "a\nb\n");

    assertEquals(List.of(), diff.folds());
  }

  @Test
  void aFileWithOneChangeHasNoFoldWhereTheChangeIsNearTheEnds() {
    var diff = TextDiff.of("a\nb\nc\nd\n", "a\nb\nC\nd\n");

    assertEquals(List.of(), diff.folds());
  }

  /// `count` numbered lines, with the one at `changed` replaced; -1 changes none.
  private static String lines(int count, int changed) {
    return IntStream.range(0, count)
        .mapToObj(i -> (i == changed ? "changed " : "line ") + i + "\n")
        .collect(Collectors.joining());
  }

  private static List<String> render(TextDiff diff) {
    return diff.rows().stream()
        .map(row ->
            (row.kind() == Kind.ADDED ? "+ " : row.kind() == Kind.REMOVED ? "- " : "  ")
                + row.text())
        .toList();
  }

  private static List<String> words(TextDiff.Row row) {
    return row.words().stream()
        .map(span -> row.text().substring(span.start(), span.end()))
        .toList();
  }
}
