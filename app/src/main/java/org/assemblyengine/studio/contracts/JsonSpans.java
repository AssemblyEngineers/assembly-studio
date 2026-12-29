package org.assemblyengine.studio.contracts;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;

/// Where the members of a JSON object and the elements of an array sit in their text.
///
/// Editing `servers.json` splices new text into the old instead of writing the file again, so
/// whatever the edit does not touch keeps its bytes: other entries, member order, spacing and
/// members Studio has no model for. That needs offsets, which [Json] does not keep. The text given
/// here must already have parsed as JSON; this reads it without checking it again.
final class JsonSpans {
  /// A stretch of the text, from `start` up to but not including `end`.
  record Span(int start, int end) {}

  /// One member of an object: its decoded name, the span of its quoted name and the span of its
  /// value.
  record Member(String name, Span key, Span value) {}

  /// An object or array: the offsets of its brackets and what it holds.
  record Container(int open, int close, List<Member> members, List<Span> elements) {}

  private JsonSpans() {}

  /// The members of the object that starts at `at`, which holds a `{` after any whitespace.
  static Container object(String text, int at) {
    int open = skipSpace(text, at);
    var members = new ArrayList<Member>();
    int i = skipSpace(text, open + 1);
    while (text.charAt(i) != '}') {
      int keyEnd = skipString(text, i);
      var name = (String) Objects.requireNonNull(Json.parse(text.substring(i, keyEnd)));
      int colon = skipSpace(text, keyEnd);
      int valueStart = skipSpace(text, colon + 1);
      int valueEnd = skipValue(text, valueStart);
      members.add(new Member(name, new Span(i, keyEnd), new Span(valueStart, valueEnd)));
      i = skipSpace(text, valueEnd);
      if (text.charAt(i) == ',') i = skipSpace(text, i + 1);
    }
    return new Container(open, i, members, List.of());
  }

  /// The elements of the array that starts at `at`, which holds a `[` after any whitespace.
  static Container array(String text, int at) {
    int open = skipSpace(text, at);
    var elements = new ArrayList<Span>();
    int i = skipSpace(text, open + 1);
    while (text.charAt(i) != ']') {
      int end = skipValue(text, i);
      elements.add(new Span(i, end));
      i = skipSpace(text, end);
      if (text.charAt(i) == ',') i = skipSpace(text, i + 1);
    }
    return new Container(open, i, List.of(), elements);
  }

  static int skipSpace(String text, int at) {
    while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
    return at;
  }

  /// The offset after the value that starts at `at`.
  static int skipValue(String text, int at) {
    char first = text.charAt(at);
    if (first == '"') return skipString(text, at);
    if (first == '{') return skipContainer(text, at, '{', '}');
    if (first == '[') return skipContainer(text, at, '[', ']');
    // A number or a literal runs to the next character that cannot be part of one.
    while (at < text.length() && ",}] \t\r\n".indexOf(text.charAt(at)) < 0) at++;
    return at;
  }

  private static int skipString(String text, int at) {
    int i = at + 1;
    while (text.charAt(i) != '"') i += text.charAt(i) == '\\' ? 2 : 1;
    return i + 1;
  }

  private static int skipContainer(String text, int at, char open, char close) {
    int depth = 0;
    int i = at;
    while (true) {
      char c = text.charAt(i);
      if (c == '"') {
        i = skipString(text, i);
        continue;
      }
      if (c == open) depth++;
      else if (c == close && --depth == 0) return i + 1;
      i++;
    }
  }
}
