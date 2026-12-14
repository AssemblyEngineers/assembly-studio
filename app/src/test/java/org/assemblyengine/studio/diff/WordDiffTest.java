package org.assemblyengine.studio.diff;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

final class WordDiffTest {
  @Test
  void sameLinesHaveNoMarks() {
    assertEquals(WordDiff.Marks.NONE, WordDiff.of("block = \"a\"", "block = \"a\""));
  }

  @Test
  void onlyTheChangedNumberIsMarked() {
    var marks = WordDiff.of("  min = [112, 64, -40]", "  min = [112, 66, -40]");

    assertEquals(List.of("64"), cut("  min = [112, 64, -40]", marks.before()));
    assertEquals(List.of("66"), cut("  min = [112, 66, -40]", marks.after()));
  }

  @Test
  void aChangedNameInsideAStringIsMarkedWithoutItsQuotes() {
    var before = "  block = \"minecraft:oak_planks\"";
    var after = "  block = \"minecraft:spruce_planks\"";
    var marks = WordDiff.of(before, after);

    assertEquals(List.of("oak_planks"), cut(before, marks.before()));
    assertEquals(List.of("spruce_planks"), cut(after, marks.after()));
  }

  @Test
  void anInsertedWordIsMarkedOnTheNewSideOnly() {
    var marks = WordDiff.of("road a", "road big a");

    assertEquals(List.of(), marks.before());
    assertEquals(List.of("big "), cut("road big a", marks.after()));
  }

  @Test
  void neighbouringChangedWordsAreOneMark() {
    var marks = WordDiff.of("x = 1 2 3 end", "x = 4 5 6 end");

    assertEquals(List.of("1 2 3"), cut("x = 1 2 3 end", marks.before()));
  }

  @Test
  void linesThatShareAlmostNothingAreNotMarked() {
    assertEquals(WordDiff.Marks.NONE, WordDiff.of("alpha beta gamma", "one two three four"));
  }

  @Test
  void changedWhiteSpaceIsMarked() {
    var marks = WordDiff.of("a = 1", "a  =  1");

    assertEquals(List.of(" "), cut("a = 1", marks.before()).subList(0, 1));
    assertEquals(false, marks.after().isEmpty());
  }

  private static List<String> cut(String line, List<WordDiff.Span> spans) {
    return spans.stream().map(span -> line.substring(span.start(), span.end())).toList();
  }
}
