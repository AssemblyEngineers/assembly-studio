package org.assemblyengine.studio.shapes;

import java.util.Objects;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// An element and, optionally, an address within it.
public record DesignAddress(String element, @Nullable ShapeId part) {
  public DesignAddress {
    Objects.requireNonNull(element);
  }

  /// Finds the most specific written address. Only member ranges are returned by the engine;
  /// inspect the source inside a known record-list range for its rows and fields.
  public static DesignAddress finding(
      WorkspaceClient.Members reply, @Nullable Range range, @Nullable String source) {
    String element = reply.element().name();
    if (range == null) return new DesignAddress(element, null);
    for (var member : reply.members()) {
      var span = writtenRange(member);
      if (span == null || !contains(span, range)) continue;
      var part = new ShapeId(member.name(), -1, null);
      if (source != null
          && (member.type() == MemberType.RECORDS
              || member.type() == MemberType.ELEMENTS
              || member.type() == MemberType.POSITIONS)) {
        int start = offset(source, span.start()), end = offset(source, span.end());
        int from = offset(source, range.start()), to = offset(source, range.end());
        if (start >= 0 && end >= start && from >= start && to >= from && to <= end) {
          var nested = new ListSource(source, end, from, to).address(member, start);
          if (nested != null) part = nested;
        }
      }
      return new DesignAddress(element, part);
    }
    return new DesignAddress(element, null);
  }

  // The engine may leave out the range of a written member, which then covers nothing.
  private static @Nullable Range writtenRange(Member member) {
    var written = member.written().orElse(null);
    return written == null ? null : written.range();
  }

  private static boolean contains(Range outer, Range inner) {
    return compare(outer.start(), inner.start()) <= 0
        && compare(inner.start(), outer.end()) < 0
        && compare(inner.start(), inner.end()) <= 0
        && compare(inner.end(), outer.end()) <= 0;
  }

  private static int compare(Position a, Position b) {
    int line = Long.compare(a.line(), b.line());
    return line == 0 ? Long.compare(a.character(), b.character()) : line;
  }

  private static int offset(String source, Position position) {
    if (position.line() < 0 || position.character() < 0 || position.character() > source.length())
      return -1;
    int start = 0;
    for (long line = 0; line < position.line(); line++) {
      start = source.indexOf('\n', start) + 1;
      if (start == 0) return -1;
    }
    int end = source.indexOf('\n', start);
    if (end < 0) end = source.length();
    if (end > start && source.charAt(end - 1) == '\r') end--;
    if (position.character() > end - start) return -1;
    int index = start + (int) position.character();
    return index > start
            && index < end
            && Character.isLowSurrogate(source.charAt(index))
            && Character.isHighSurrogate(source.charAt(index - 1))
        ? -1
        : index;
  }

  private record ListSource(String source, int limit, int from, int to) {
    @Nullable ShapeId address(Member member, int start) {
      if (!at(start, '[')) return null;
      int row = 0;
      int cursor = skip(start + 1);
      while (cursor < limit && !at(cursor, ']')) {
        int end = valueEnd(cursor);
        if (end <= cursor) return null;
        if (inside(cursor, end))
          return new ShapeId(
              member.name(),
              row,
              member.type() == MemberType.RECORDS && at(cursor, '{')
                  ? field(member, cursor, end)
                  : null);
        if (from < end) break;
        cursor = skip(end);
        if (!at(cursor, ',')) break;
        cursor = skip(cursor + 1);
        row++;
      }
      return null;
    }

    private @Nullable String field(Member member, int start, int end) {
      int cursor = skip(start + 1);
      while (cursor < end - 1) {
        int nameStart = cursor;
        while (cursor < end - 1 && nameChar(source.charAt(cursor))) cursor++;
        if (cursor == nameStart) return null;
        String name = source.substring(nameStart, cursor);
        cursor = skip(cursor);
        if (!at(cursor, '=')) return null;
        cursor = skip(cursor + 1);
        int after = valueEnd(cursor);
        if (after <= cursor || after >= end) return null;
        if (inside(nameStart, after)) {
          for (var field : member.fields()) if (field.name().equals(name)) return name;
          return null;
        }
        if (from < after) return null;
        cursor = skip(after);
        if (at(cursor, ',')) cursor = skip(cursor + 1);
      }
      return null;
    }

    private boolean inside(int start, int end) {
      return start <= from && from < end && to <= end;
    }

    private int valueEnd(int start) {
      if (start >= limit) return -1;
      return switch (source.charAt(start)) {
        case '"' -> quotedEnd(start);
        case '[' -> groupEnd(start, ']');
        case '{' -> groupEnd(start, '}');
        default -> bareEnd(start);
      };
    }

    private int bareEnd(int start) {
      int at = start;
      while (at < limit && !endsBareValue(source.charAt(at))) at++;
      return at;
    }

    private static boolean endsBareValue(char c) {
      return Character.isWhitespace(c) || c == ',' || c == ']' || c == '}' || c == '#';
    }

    // Member spans come from the engine. Track depth to find the outer boundary while leaving
    // validation of nested syntax to the engine.
    private int groupEnd(int start, char closing) {
      int depth = 1;
      for (int at = start + 1; at < limit; at++) {
        char c = source.charAt(at);
        switch (c) {
          case '"' -> {
            int end = quotedEnd(at);
            if (end < 0) return -1;
            at = end - 1;
          }
          case '#' -> {
            at = source.indexOf('\n', at);
            if (at < 0) return -1;
          }
          case '{', '[' -> depth++;
          case '}', ']' -> {
            if (--depth == 0) return c == closing ? at + 1 : -1;
          }
          default -> {}
        }
      }
      return -1;
    }

    private int quotedEnd(int start) {
      for (int at = start + 1; at < limit; at++) {
        char c = source.charAt(at);
        if (c == '\\') at++;
        else if (c == '"') return at + 1;
        else if (c == '\n' || c == '\r') return -1;
      }
      return -1;
    }

    private boolean at(int index, char c) {
      return index < limit && source.charAt(index) == c;
    }

    private int skip(int index) {
      while (index < limit) {
        char c = source.charAt(index);
        if (c == '#') {
          int newline = source.indexOf('\n', index);
          if (newline < 0) return limit;
          index = newline + 1;
        } else if (Character.isWhitespace(c)) index++;
        else break;
      }
      return index;
    }

    private static boolean nameChar(char c) {
      return Character.isLetterOrDigit(c) || c == '_' || c == '-';
    }
  }
}
