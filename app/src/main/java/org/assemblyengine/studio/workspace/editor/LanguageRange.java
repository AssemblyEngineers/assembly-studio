package org.assemblyengine.studio.workspace.editor;

import java.math.BigDecimal;
import java.util.Map;

/// A language-server range uses zero-based UTF-16 coordinates and an exclusive end.
record LanguageRange(Position start, Position end) {
  static LanguageRange read(Object value) {
    if (!(value instanceof Map<?, ?> range)) return null;
    var start = Position.read(range.get("start"));
    var end = Position.read(range.get("end"));
    return start == null || end == null ? null : new LanguageRange(start, end);
  }

  boolean fits(String text) {
    int first = start.offsetIn(text);
    return first >= 0 && end.offsetIn(text) >= first;
  }

  record Position(int line, int column) {
    static Position read(Object value) {
      if (!(value instanceof Map<?, ?> map)) return null;
      int line = coordinate(map.get("line"));
      int column = coordinate(map.get("character"));
      return line < 0 || column < 0 ? null : new Position(line, column);
    }

    private static int coordinate(Object value) {
      if (!(value instanceof Number number)) return -1;
      try {
        int result = new BigDecimal(number.toString()).intValueExact();
        return result >= 0 && result < Integer.MAX_VALUE ? result : -1;
      } catch (NumberFormatException | ArithmeticException error) {
        return -1;
      }
    }

    int offsetIn(String text) {
      int start = 0;
      for (int i = 0; i < line; i++) {
        int next = text.indexOf('\n', start);
        if (next < 0) return -1;
        start = next + 1;
      }
      int end = text.indexOf('\n', start);
      if (end < 0) end = text.length();
      if (end > start && text.charAt(end - 1) == '\r') end--;
      if (column > end - start) return -1;
      int result = start + column;
      if (result > start
          && result < end
          && Character.isHighSurrogate(text.charAt(result - 1))
          && Character.isLowSurrogate(text.charAt(result))) return -1;
      return result;
    }
  }
}
