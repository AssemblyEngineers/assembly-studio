package org.assemblyengine.studio.diff;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/// The line differences between two texts, as the rows of a unified diff.
///
/// Each row is a line both texts have, a line only the old text has, or a line only the new text
/// has, in the order a reader meets them. A run of changed lines lists the removed lines before the
/// added ones. A line that moved shows as removed where it was and added where it went: the diff
/// compares lines, not blocks.
///
/// The end of a line counts as part of it, so a text that gains or loses its final newline differs
/// in that last line, and the row says which side lacks the newline. Line endings of `\r\n` are
/// read as `\n`.
public final class TextDiff {
  /// What a row says about its line.
  public enum Kind {
    /// A line both texts have.
    CONTEXT,
    /// A line only the new text has.
    ADDED,
    /// A line only the old text has.
    REMOVED
  }

  /// A range of characters in a row's text.
  ///
  /// @param start the offset of the first character
  /// @param end the offset after the last character
  public record Span(int start, int end) {}

  /// One line of the diff.
  ///
  /// @param kind whether the line is shared, added or removed
  /// @param beforeNumber the line's number in the old text from 1, or 0 for an added line
  /// @param afterNumber the line's number in the new text from 1, or 0 for a removed line
  /// @param text the line without its line ending
  /// @param noNewline whether the line is the last of its text and has no line ending
  /// @param words the ranges of `text` that differ from the line it was changed from, which only a
  ///   changed line that resembles its counterpart has
  public record Row(
      Kind kind,
      int beforeNumber,
      int afterNumber,
      String text,
      boolean noNewline,
      List<Span> words) {}

  /// Rows `[start, end)` of unchanged lines the view may hide.
  ///
  /// @param start the first hidden row
  /// @param end the row after the last hidden one
  public record Fold(int start, int end) {
    /// How many rows the fold hides.
    public int size() {
      return end - start;
    }
  }

  /// Rows `[start, end)` that are all added or removed lines.
  ///
  /// @param start the first changed row
  /// @param end the row after the last changed one
  public record Change(int start, int end) {}

  /// How many unchanged rows stay in view on each side of a change.
  public static final int CONTEXT_ROWS = 3;

  /// The fewest rows a fold hides, because a placeholder is no shorter than a line or two it would
  /// replace.
  static final int MIN_FOLD = 3;

  private final List<Row> rows;
  private final List<Fold> folds;
  private final List<Change> changes;
  private final int added;
  private final int removed;

  private TextDiff(List<Row> rows) {
    this.rows = List.copyOf(rows);
    this.changes = changes(this.rows);
    this.folds = folds(this.rows);
    int addedRows = 0;
    int removedRows = 0;
    for (var row : this.rows) {
      if (row.kind() == Kind.ADDED) {
        addedRows++;
      } else if (row.kind() == Kind.REMOVED) {
        removedRows++;
      }
    }
    this.added = addedRows;
    this.removed = removedRows;
  }

  /// The differences that turn `before` into `after`.
  public static TextDiff of(String before, String after) {
    var oldLines = lines(before);
    var newLines = lines(after);

    var ids = new HashMap<String, Integer>();
    var oldIds = ids(oldLines, ids);
    var newIds = ids(newLines, ids);

    var rows = new ArrayList<Row>();
    var removedLines = new ArrayList<Integer>();
    var addedLines = new ArrayList<Integer>();
    for (var edit : Myers.diff(oldIds, newIds)) {
      switch (edit.op()) {
        case EQUAL -> {
          flush(rows, oldLines, newLines, removedLines, addedLines);
          rows.add(row(Kind.CONTEXT, oldLines.get(edit.a()), edit.a() + 1, edit.b() + 1));
        }
        case DELETE -> removedLines.add(edit.a());
        case INSERT -> addedLines.add(edit.b());
      }
    }
    flush(rows, oldLines, newLines, removedLines, addedLines);
    return new TextDiff(rows);
  }

  /// Writes out a run of changed lines, the removed ones first, and marks the words that differ
  /// between the first removed line and the first added one, the second and the second, and so on.
  private static void flush(
      List<Row> rows,
      List<String> oldLines,
      List<String> newLines,
      List<Integer> removedLines,
      List<Integer> addedLines) {
    int paired = Math.min(removedLines.size(), addedLines.size());
    var removedRows = new ArrayList<Row>();
    var addedRows = new ArrayList<Row>();
    for (int i = 0; i < removedLines.size(); i++) {
      int line = removedLines.get(i);
      removedRows.add(row(Kind.REMOVED, oldLines.get(line), line + 1, 0));
    }
    for (int i = 0; i < addedLines.size(); i++) {
      int line = addedLines.get(i);
      addedRows.add(row(Kind.ADDED, newLines.get(line), 0, line + 1));
    }

    for (int i = 0; i < paired; i++) {
      var removedRow = removedRows.get(i);
      var addedRow = addedRows.get(i);
      var marks = WordDiff.of(removedRow.text(), addedRow.text());
      removedRows.set(i, withWords(removedRow, marks.before()));
      addedRows.set(i, withWords(addedRow, marks.after()));
    }

    rows.addAll(removedRows);
    rows.addAll(addedRows);
    removedLines.clear();
    addedLines.clear();
  }

  private static Row withWords(Row row, List<WordDiff.Span> marks) {
    var words = marks.stream().map(span -> new Span(span.start(), span.end())).toList();
    return new Row(
        row.kind(), row.beforeNumber(), row.afterNumber(), row.text(), row.noNewline(), words);
  }

  private static Row row(Kind kind, String line, int beforeNumber, int afterNumber) {
    boolean terminated = line.endsWith("\n");
    var text = terminated ? line.substring(0, line.length() - 1) : line;
    return new Row(kind, beforeNumber, afterNumber, text, !terminated, List.of());
  }

  /// The lines of a text, each with its line ending, so that a missing final newline makes the last
  /// line differ.
  static List<String> lines(String text) {
    var normal = text.replace("\r\n", "\n");
    var lines = new ArrayList<String>();
    int start = 0;
    while (start < normal.length()) {
      int newline = normal.indexOf('\n', start);
      int end = newline < 0 ? normal.length() : newline + 1;
      lines.add(normal.substring(start, end));
      start = end;
    }
    return lines;
  }

  private static int[] ids(List<String> lines, HashMap<String, Integer> ids) {
    var result = new int[lines.size()];
    for (int i = 0; i < result.length; i++) {
      result[i] = ids.computeIfAbsent(lines.get(i), key -> ids.size());
    }
    return result;
  }

  private static List<Change> changes(List<Row> rows) {
    var changes = new ArrayList<Change>();
    int i = 0;
    while (i < rows.size()) {
      if (rows.get(i).kind() == Kind.CONTEXT) {
        i++;
        continue;
      }
      int start = i;
      while (i < rows.size() && rows.get(i).kind() != Kind.CONTEXT) {
        i++;
      }
      changes.add(new Change(start, i));
    }
    return List.copyOf(changes);
  }

  /// Each run of unchanged rows, less the context kept beside a change, as a fold when it hides
  /// enough rows to be worth a placeholder. A text with no change at all is one fold.
  private static List<Fold> folds(List<Row> rows) {
    var folds = new ArrayList<Fold>();
    int i = 0;
    while (i < rows.size()) {
      if (rows.get(i).kind() != Kind.CONTEXT) {
        i++;
        continue;
      }
      int start = i;
      while (i < rows.size() && rows.get(i).kind() == Kind.CONTEXT) {
        i++;
      }
      int keepBefore = start > 0 ? CONTEXT_ROWS : 0;
      int keepAfter = i < rows.size() ? CONTEXT_ROWS : 0;
      int hiddenStart = start + keepBefore;
      int hiddenEnd = i - keepAfter;
      if (hiddenEnd - hiddenStart >= MIN_FOLD) {
        folds.add(new Fold(hiddenStart, hiddenEnd));
      }
    }
    return List.copyOf(folds);
  }

  /// Every row, in order.
  public List<Row> rows() {
    return rows;
  }

  /// The runs of unchanged rows a view may hide, in order. The rows beside each change stay out of
  /// every fold.
  public List<Fold> folds() {
    return folds;
  }

  /// The runs of changed rows, in order.
  public List<Change> changes() {
    return changes;
  }

  /// How many lines the new text has that the old one does not.
  public int added() {
    return added;
  }

  /// How many lines the old text has that the new one does not.
  public int removed() {
    return removed;
  }

  /// Whether the two texts are the same.
  public boolean unchanged() {
    return changes.isEmpty();
  }
}
