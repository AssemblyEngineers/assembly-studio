package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import java.util.regex.Pattern;

/// Event-thread state for source navigation. A generation represents an intent to go somewhere,
/// even when a load has yet to finish or the destination turns out to be unavailable.
final class EditorNavigation {
  record Location(Path file, int line, int column) {}

  enum Destination {
    SELECT,
    BACKGROUND,
    ABANDON
  }

  record PendingOpen(Path file, long generation, boolean allowBackground) {}

  private static final int HISTORY_LIMIT = 100;
  private static final Pattern LINE_AND_COLUMN = Pattern.compile("(\\d+)(?:\\s*:\\s*(\\d*))?");
  private final List<Location> history = new ArrayList<>();
  private final Map<Path, PendingOpen> loading = new HashMap<>();
  private int index = -1;
  private long generation;
  private boolean languageJumpPending;
  private int selecting;
  private int quietScopes;
  // A callback may finish after the quiet scope has returned.
  private long firstQuiet = 1;
  private long lastQuiet;

  long generation() {
    return generation;
  }

  void advance() {
    generation++;
  }

  void startLanguageJump() {
    languageJumpPending = true;
    advance();
  }

  void finishLanguageJump() {
    languageJumpPending = false;
  }

  void cancelLanguageJump() {
    if (!languageJumpPending) return;
    finishLanguageJump();
    advance();
  }

  void selectTab() {
    finishLanguageJump();
    advance();
  }

  /// Swing notifies listeners synchronously while a tab is selected, added or removed. The caller
  /// is already accounting for that move in history.
  void changeSelection(Runnable change) {
    selecting++;
    try {
      change.run();
    } finally {
      selecting--;
    }
  }

  boolean changingSelection() {
    return selecting != 0;
  }

  boolean opening() {
    return !loading.isEmpty();
  }

  boolean loading(Path file) {
    return loading.containsKey(file);
  }

  PendingOpen startLoading(Path file, boolean allowBackground) {
    var pending = new PendingOpen(file, generation, allowBackground);
    return loading.putIfAbsent(file, pending) == null ? pending : null;
  }

  /// A second finding in the same file can name a different range. Only the latest read may open
  /// the file, and finishing the earlier read must leave the later one pending.
  PendingOpen loadForFinding(Path file) {
    var pending = new PendingOpen(file, generation, false);
    loading.put(file, pending);
    return pending;
  }

  Destination finishLoading(PendingOpen request) {
    if (!loading.remove(request.file(), request)) return Destination.ABANDON;
    if (request.generation() == generation) return Destination.SELECT;
    return request.allowBackground() ? Destination.BACKGROUND : Destination.ABANDON;
  }

  void withoutFocus(Runnable action) {
    if (quietScopes++ == 0) {
      firstQuiet = generation + 1;
      lastQuiet = Long.MAX_VALUE;
    }
    try {
      action.run();
    } finally {
      if (--quietScopes == 0) lastQuiet = generation;
    }
  }

  boolean takesFocus(long requested) {
    return requested < firstQuiet || requested > lastQuiet;
  }

  boolean canGoBack() {
    return index > 0;
  }

  boolean canGoForward() {
    return index + 1 < history.size();
  }

  /// A history move takes effect only after the destination has been opened.
  record HistoryMove(int index, Location location) {}

  HistoryMove move(int direction) {
    int target = index + direction;
    advance();
    return new HistoryMove(target, history.get(target));
  }

  void arrived(HistoryMove move) {
    index = move.index();
  }

  void remember(Location location) {
    if (location != null && index >= 0 && history.get(index).file().equals(location.file())) {
      history.set(index, location);
    }
  }

  /// Returns whether the history changed, so the editor can refresh its action availability.
  boolean record(Location location) {
    if (location == null || (index >= 0 && history.get(index).equals(location))) return false;
    history.subList(index + 1, history.size()).clear();
    history.add(location);
    if (history.size() > HISTORY_LIMIT) history.removeFirst();
    index = history.size() - 1;
    return true;
  }

  boolean afterClose(Location selected) {
    if (selected == null) return false;
    for (int previous = index - 1; previous >= 0; previous--) {
      if (history.get(previous).file().equals(selected.file())) {
        index = previous;
        return false;
      }
    }
    return record(selected);
  }

  record LineEntry(int line, int column, String problem) {
    static LineEntry invalid(String problem) {
      return new LineEntry(0, 0, problem);
    }
  }

  /// Column counts include the position at the end of a line.
  static LineEntry parseLine(String input, int lines, IntUnaryOperator columnCount) {
    var match = LINE_AND_COLUMN.matcher(input == null ? "" : input.strip());
    if (!match.matches())
      return LineEntry.invalid("Enter a line number, or a line and column such as 12:4.");
    String typedLine = match.group(1);
    int line = coordinate(typedLine);
    if (line < 1 || line > lines)
      return LineEntry.invalid(
          "Line " + typedLine + " is out of range. Enter a number from 1 to " + lines + ".");
    String typedColumn = match.group(2);
    int column = typedColumn == null || typedColumn.isEmpty() ? 1 : coordinate(typedColumn);
    int columns = columnCount.applyAsInt(line);
    if (column < 1 || column > columns)
      return LineEntry.invalid(
          "Column "
              + typedColumn
              + " is out of range for line "
              + line
              + ". Enter a column from 1 to "
              + columns
              + ".");
    return new LineEntry(line, column, null);
  }

  private static int coordinate(String value) {
    return value.length() > 9 ? 0 : Integer.parseInt(value);
  }
}
