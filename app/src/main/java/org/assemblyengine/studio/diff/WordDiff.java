package org.assemblyengine.studio.diff;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/// The words that differ between two versions of a line.
///
/// A word is a run of letters, digits and underscores, a run of white space, or one other
/// character, so `x = 12` and `x = 15` differ in `12` and `15` alone. Two lines that share too
/// little are not marked: when most of a line changed, tinting each word says no more than the
/// line's own background.
final class WordDiff {
  /// The least share of the two lines' non-blank characters that the unchanged words must cover for
  /// the changed words to be marked.
  private static final double MIN_SHARED = 0.3;

  /// A range of characters in a line.
  ///
  /// @param start the offset of the first character
  /// @param end the offset after the last character
  record Span(int start, int end) {}

  /// The changed words of each side.
  ///
  /// @param before ranges in the old line
  /// @param after ranges in the new line
  record Marks(List<Span> before, List<Span> after) {
    static final Marks NONE = new Marks(List.of(), List.of());
  }

  private WordDiff() {}

  /// The changed words of an old and a new line, or [Marks#NONE] when the lines are the same or
  /// share too little to mark.
  static Marks of(String before, String after) {
    if (before.equals(after)) {
      return Marks.NONE;
    }

    var ids = new HashMap<String, Integer>();
    var oldWords = words(before);
    var newWords = words(after);
    var oldIds = ids(before, oldWords, ids);
    var newIds = ids(after, newWords, ids);

    var oldChanged = new ArrayList<Span>();
    var newChanged = new ArrayList<Span>();
    long shared = 0;
    for (var edit : Myers.diff(oldIds, newIds)) {
      switch (edit.op()) {
        case EQUAL -> {
          var word = oldWords.get(edit.a());
          if (!isBlank(before, word)) {
            shared += word.end() - word.start();
          }
        }
        case DELETE -> add(oldChanged, oldWords.get(edit.a()), before);
        case INSERT -> add(newChanged, newWords.get(edit.b()), after);
      }
    }

    long total = nonBlank(before) + nonBlank(after);
    if (total == 0 || 2.0 * shared / total < MIN_SHARED) {
      return Marks.NONE;
    }
    return new Marks(List.copyOf(oldChanged), List.copyOf(newChanged));
  }

  /// Adds a range, joining it to the one before when nothing but white space lies between them.
  private static void add(List<Span> spans, Span span, String line) {
    if (!spans.isEmpty() && line.substring(spans.getLast().end(), span.start()).isBlank()) {
      var last = spans.removeLast();
      spans.add(new Span(last.start(), span.end()));
    } else {
      spans.add(span);
    }
  }

  private static int[] ids(String text, List<Span> words, HashMap<String, Integer> ids) {
    var result = new int[words.size()];
    for (int i = 0; i < result.length; i++) {
      var word = words.get(i);
      result[i] = ids.computeIfAbsent(text.substring(word.start(), word.end()), key -> ids.size());
    }
    return result;
  }

  private static List<Span> words(String text) {
    var words = new ArrayList<Span>();
    int i = 0;
    while (i < text.length()) {
      int start = i;
      char c = text.charAt(i);
      if (isWordCharacter(c)) {
        while (i < text.length() && isWordCharacter(text.charAt(i))) {
          i++;
        }
      } else if (Character.isWhitespace(c)) {
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
          i++;
        }
      } else {
        i += Character.charCount(text.codePointAt(i));
      }
      words.add(new Span(start, i));
    }
    return words;
  }

  private static boolean isWordCharacter(char c) {
    return Character.isLetterOrDigit(c) || c == '_';
  }

  private static boolean isBlank(String text, Span word) {
    return Character.isWhitespace(text.charAt(word.start()));
  }

  private static long nonBlank(String text) {
    return text.chars().filter(c -> !Character.isWhitespace(c)).count();
  }
}
