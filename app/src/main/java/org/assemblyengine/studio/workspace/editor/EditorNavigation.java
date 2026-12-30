package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Event-thread state for source navigation. A generation represents an intent to go somewhere,
/// even when a load has yet to finish or the destination turns out to be unavailable.
final class EditorNavigation {
  record Location(Path file, int line, int column) {}

  enum Destination {
    SELECT,
    BACKGROUND,
    ABANDON
  }

  enum LoadMode {
    OPEN_IN_BACKGROUND,
    CURRENT_ONLY,
    REPLACE_PENDING,
    REVEAL_ELEMENT;

    boolean opensInBackground() {
      return this == OPEN_IN_BACKGROUND || this == REVEAL_ELEMENT;
    }

    boolean replaces(LoadMode pending) {
      return this == REPLACE_PENDING || (this == REVEAL_ELEMENT && pending == REVEAL_ELEMENT);
    }
  }

  /// Lets a transient surface retain ownership of source presentation across the file read.
  @FunctionalInterface
  public interface Presentation {
    boolean show(Runnable placement);
  }

  /// Focus and presentation belong to the initiating interaction, including after a file read.
  record Intent(long generation, boolean takesFocus, Presentation presentation) {}

  record PendingOpen(Path file, Intent intent, LoadMode mode) {}

  private static final int HISTORY_LIMIT = 100;
  private static final Pattern LINE_AND_COLUMN = Pattern.compile("(\\d+)(?:\\s*:\\s*(\\d*))?");
  private final List<Location> history = new ArrayList<>();
  private final Map<Path, PendingOpen> loading = new HashMap<>();
  private int index = -1;
  private long generation;
  private long selectionRevision;
  private long authoringCaretRevision;
  private int selecting;
  private int quietScopes;
  private Presentation presentation =
      placement -> {
        placement.run();
        return true;
      };

  long generation() {
    return generation;
  }

  void advance() {
    generation++;
  }

  long authoringCaretRevision() {
    return authoringCaretRevision;
  }

  /// An explicit caret choice supersedes a temporary source reveal, even at the same offset.
  void authoringCaretMoved() {
    authoringCaretRevision++;
  }

  Intent intent() {
    return new Intent(generation, quietScopes == 0, presentation);
  }

  void presentThrough(Presentation next, Runnable action) {
    var previous = presentation;
    presentation = next;
    try {
      action.run();
    } finally {
      presentation = previous;
    }
  }

  boolean current(Intent intent) {
    return intent.generation() == generation;
  }

  long selectionRevision() {
    return selectionRevision;
  }

  /// An intent can account for its own selection. Counting every change still lets it detect a
  /// second selection made by a synchronous Swing listener in that same scope.
  void tabChanged() {
    selectionRevision++;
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

  boolean blocksLoad(Path file, LoadMode mode) {
    var pending = loading.get(file);
    return pending != null && !mode.replaces(pending.mode());
  }

  boolean loading(PendingOpen request) {
    return loading.get(request.file()) == request;
  }

  /// A second reveal or finding in the same file can name a different range. Only the latest read
  /// may open the file, and finishing the earlier read must leave the later one pending.
  @Nullable PendingOpen startLoading(Path file, Intent intent, LoadMode mode) {
    if (blocksLoad(file, mode)) return null;
    var pending = new PendingOpen(file, intent, mode);
    loading.put(file, pending);
    return pending;
  }

  Destination finishLoading(PendingOpen request) {
    if (!loading(request)) return Destination.ABANDON;
    loading.remove(request.file());
    if (current(request.intent())) return Destination.SELECT;
    return request.mode().opensInBackground() ? Destination.BACKGROUND : Destination.ABANDON;
  }

  void withoutFocus(Runnable action) {
    quietScopes++;
    try {
      action.run();
    } finally {
      quietScopes--;
    }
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

  void remember(@Nullable Location location) {
    if (location != null && index >= 0 && history.get(index).file().equals(location.file())) {
      history.set(index, location);
    }
  }

  /// Returns whether the history changed, so the editor can refresh its action availability.
  boolean record(@Nullable Location location) {
    if (location == null || (index >= 0 && history.get(index).equals(location))) return false;
    history.subList(index + 1, history.size()).clear();
    history.add(location);
    if (history.size() > HISTORY_LIMIT) history.removeFirst();
    index = history.size() - 1;
    return true;
  }

  boolean afterClose(@Nullable Location selected) {
    if (selected == null) return false;
    for (int previous = index - 1; previous >= 0; previous--) {
      if (history.get(previous).file().equals(selected.file())) {
        index = previous;
        return false;
      }
    }
    return record(selected);
  }

  record LineEntry(int line, int column, @Nullable String problem) {
    static LineEntry invalid(String problem) {
      return new LineEntry(0, 0, problem);
    }
  }

  /// Column counts include the position at the end of a line.
  static LineEntry parseLine(@Nullable String input, int lines, IntUnaryOperator columnCount) {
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
