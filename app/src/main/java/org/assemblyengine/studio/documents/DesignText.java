package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.ExactNumber;
import org.jspecify.annotations.Nullable;

/// Projects an engine-printed value or block onto its existing source. The engine decides the
/// contents; matching entries keep their source spelling, comments and layout.
public final class DesignText {
  private static final Pattern LEXEME =
      Pattern.compile(
          "(?<layout>[ \\t\\r\\n]+)|(?<comment>#[^\\r\\n]*)|\"(?:[^\"\\\\]|\\\\.)*\"|[a-z][a-z0-9_]*|-?[0-9]+(?:[./][0-9]+)?|[=,{}\\[\\]]");

  private DesignText() {}

  /// Combine just the header fields understood by published modules. Keep the spelling of values
  /// (including quoted IDs and comments inside records) without copying comments as members.
  public static String siteHeader(
      String world, String assembly, String worldText, String assemblyText) throws IOException {
    var shared = worldHeader(worldText, world);
    var local = assemblyHeader(assemblyText, assembly);
    return "site "
        + world
        + " {\n  language = 1\n"
        + (shared.containsKey("uses")
            ? "  uses = " + spelling(worldText, shared.get("uses")) + "\n"
            : "")
        + "  dimension = "
        + spelling(assemblyText, local.get("dimension"))
        + "\n  bounds = "
        + spelling(assemblyText, local.get("bounds"))
        + "\n}\n";
  }

  private static String spelling(String text, @Nullable Entry entry) {
    var value = Objects.requireNonNull(entry).value();
    return text.substring(value.start(), value.end());
  }

  private static Value value(Map<String, Entry> fields, String name) {
    return Objects.requireNonNull(fields.get(name)).value();
  }

  static void checkWorldHeader(String text, String name) throws IOException {
    worldHeader(text, name);
  }

  private static Map<String, Entry> worldHeader(String text, String name) throws IOException {
    var fields = header(text, "world", name);
    if (!fields.keySet().equals(Set.of("format", "language"))
        && !fields.keySet().equals(Set.of("format", "language", "uses"))) throw invalidHeader();
    if (!"2".equals(spelling(text, fields.get("format")))
        || !"1".equals(spelling(text, fields.get("language")))) throw invalidHeader();
    if (fields.containsKey("uses")) checkUses(value(fields, "uses"));
    return fields;
  }

  private static void checkUses(Value value) throws IOException {
    if (!(value instanceof Items list)) throw invalidHeader();
    var seen = new HashSet<String>();
    for (var item : list.values()) {
      var id = string(item);
      if (!id.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*") || !seen.add(id))
        throw invalidHeader();
    }
  }

  static String assemblyDimension(String text, String name) throws IOException {
    return string(value(assemblyHeader(text, name), "dimension"));
  }

  private static Map<String, Entry> assemblyHeader(String text, String name) throws IOException {
    var fields = header(text, "assembly", name);
    if (!fields.keySet().equals(Set.of("dimension", "bounds"))
        || !string(value(fields, "dimension")).matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
        || !(value(fields, "bounds") instanceof Entries bounds)
        || !bounds.fields().keySet().equals(Set.of("min", "max"))) throw invalidHeader();
    var min = corner(value(bounds.fields(), "min"));
    var max = corner(value(bounds.fields(), "max"));
    for (int i = 0; i < min.length; i++) if (min[i] > max[i]) throw invalidHeader();
    return fields;
  }

  private static long[] corner(Value value) throws IOException {
    if (!(value instanceof Items list) || list.values().size() != 3) throw invalidHeader();
    var coordinates = new long[3];
    for (int i = 0; i < coordinates.length; i++) {
      if (!(list.values().get(i) instanceof Scalar scalar)) throw invalidHeader();
      try {
        coordinates[i] = Long.parseLong(scalar.text());
      } catch (NumberFormatException invalid) {
        throw invalidHeader();
      }
    }
    return coordinates;
  }

  private static String string(Value value) throws IOException {
    if (value instanceof Scalar scalar && scalar.text().startsWith("\"")) {
      try {
        if (Json.parse(scalar.text()) instanceof String text) return text;
      } catch (IllegalArgumentException invalid) {
        throw invalidHeader();
      }
    }
    throw invalidHeader();
  }

  private static Map<String, Entry> header(String text, String kind, String name)
      throws IOException {
    var root = parse(text, 4);
    if (root == null
        || !root.header().equals(List.of(kind, name))
        || !(root.value() instanceof Entries entries)) throw invalidHeader();
    return entries.fields();
  }

  private static IOException invalidHeader() {
    return new IOException("Invalid world or assembly header. Check its name and required fields.");
  }

  static String rewrite(String source, String printed) {
    if (source.equals(printed)) return source;
    var before = parse(source);
    var after = parse(printed);
    if (before == null || after == null || !Objects.equals(before.header(), after.header()))
      return printed;
    var changes = new ArrayList<TextPatch.Change>();
    new Projection(source, printed, changes).update(before.value(), after.value());
    return TextPatch.apply(source, changes);
  }

  private sealed interface Value permits Scalar, Entries, Items {
    int start();

    int end();
  }

  private record Scalar(int start, int end, String text) implements Value {}

  private record Entry(int start, Value value) {}

  private record Entries(int start, int end, Map<String, Entry> fields) implements Value {}

  private record Items(int start, int end, List<Value> values) implements Value {}

  private record Root(List<String> header, Value value) {}

  private record Token(int start, int end, String text) {}

  private static @Nullable Root parse(String text) {
    return parse(text, Integer.MAX_VALUE);
  }

  private static @Nullable Root parse(String text, int maxDepth) {
    var tokens = new ArrayList<Token>();
    var lex = LEXEME.matcher(text);
    int at = 0;
    while (lex.find()) {
      if (lex.start() != at) return null;
      at = lex.end();
      if (lex.group("layout") == null && lex.group("comment") == null)
        tokens.add(new Token(lex.start(), lex.end(), lex.group()));
    }
    if (at != text.length() || tokens.isEmpty()) return null;
    try {
      var parser = new Parser(tokens);
      var header =
          tokens.size() >= 3 && "{".equals(tokens.get(2).text())
              ? List.of(parser.take().text(), parser.take().text())
              : List.<String>of();
      var value = parser.value(maxDepth);
      return parser.index == tokens.size() ? new Root(header, value) : null;
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static final class Parser {
    private final List<Token> tokens;
    private int index;

    Parser(List<Token> tokens) {
      this.tokens = tokens;
    }

    private boolean at(String text) {
      return index < tokens.size() && tokens.get(index).text().equals(text);
    }

    private Token take() {
      if (index >= tokens.size()) throw new IllegalArgumentException();
      return tokens.get(index++);
    }

    private Token expect(String text) {
      if (!at(text)) throw new IllegalArgumentException();
      return take();
    }

    private Value value(int depth) {
      if (depth == 0) throw new IllegalArgumentException();
      var token = take();
      return switch (token.text()) {
        case "{" -> record(token.start(), depth - 1);
        case "[" -> list(token.start(), depth - 1);
        case "}", "]", "=", "," -> throw new IllegalArgumentException();
        default -> new Scalar(token.start(), token.end(), token.text());
      };
    }

    private Value record(int start, int depth) {
      var fields = new LinkedHashMap<String, Entry>();
      while (!at("}")) {
        var name = take();
        expect("=");
        if (fields.put(name.text(), new Entry(name.start(), value(depth))) != null)
          throw new IllegalArgumentException();
      }
      return new Entries(start, take().end(), fields);
    }

    private Value list(int start, int depth) {
      var items = new ArrayList<Value>();
      if (!at("]")) {
        items.add(value(depth));
        while (at(",")) {
          take();
          items.add(value(depth));
        }
      }
      return new Items(start, expect("]").end(), items);
    }
  }

  private record Projection(String source, String printed, List<TextPatch.Change> changes) {
    private void update(Value before, Value after) {
      if (before instanceof Entries a && after instanceof Entries b) updateRecord(a, b);
      else if (before instanceof Items a && after instanceof Items b) updateList(a, b);
      else if (!same(before, after))
        replace(before.start(), before.end(), printed.substring(after.start(), after.end()));
    }

    private void updateRecord(Entries before, Entries after) {
      for (var field : before.fields().entrySet()) {
        var entry = field.getValue();
        var next = after.fields().get(field.getKey());
        if (next != null) update(entry.value(), next.value());
        else removeEntry(entry.start(), entry.value().end());
      }
      var added =
          after.fields().keySet().stream().filter(k -> !before.fields().containsKey(k)).toList();
      if (added.isEmpty()) return;
      int close = before.end() - 1;
      boolean multiline = multiline(before);
      String indent =
          childIndent(
              before, before.fields().values().stream().findFirst().map(Entry::start).orElse(-1));
      String separator = multiline ? newline() + indent : " ";
      var insertion = new StringBuilder();
      for (var key : added) {
        var value = Objects.requireNonNull(after.fields().get(key)).value();
        insertion.append(separator).append(key).append(" = ");
        render(value, insertion, multiline, indent);
      }
      if (multiline) {
        // Keep trailing comments above the new setting, as the engine does when it adds one.
        int closingLine = lineStart(close);
        if (closingLine > before.start() && source.substring(closingLine, close).isBlank()) {
          replace(closingLine, closingLine, insertion.substring(newline().length()) + newline());
          return;
        }
      }
      int at = close;
      while (at > before.start() + 1 && horizontal(source.charAt(at - 1))) at--;
      if (at == close && !multiline) insertion.append(' ');
      replace(at, at, insertion.toString());
    }

    private void updateList(Items before, Items after) {
      var old = before.values();
      var next = after.values();
      var alignment = ListAlignment.between(old, next);
      int pairedEnd = Math.min(alignment.oldEnd(), alignment.newEnd());
      for (int index = alignment.start(); index < pairedEnd; index++) {
        update(old.get(index), next.get(index));
      }
      if (pairedEnd < alignment.oldEnd()) removeItems(old, pairedEnd, alignment.oldEnd());
      if (pairedEnd < alignment.newEnd())
        insertItems(before, pairedEnd, next.subList(pairedEnd, alignment.newEnd()));
    }

    private void removeItems(List<Value> items, int start, int end) {
      if (end < items.size()) {
        remove(items.get(start).start(), items.get(end).start());
        return;
      }
      int first = start == 0 ? items.getFirst().start() : items.get(start - 1).end();
      remove(first, items.getLast().end());
    }

    private void insertItems(Items before, int index, List<Value> added) {
      var old = before.values();
      boolean multiline = multiline(before);
      String indent = childIndent(before, old.isEmpty() ? -1 : old.getFirst().start());
      String gap = multiline ? newline() + indent : " ";
      var insertion = new StringBuilder();
      for (int row = 0; row < added.size(); row++) {
        if (row != 0) insertion.append(',').append(gap);
        render(added.get(row), insertion, multiline, indent);
      }
      if (index < old.size()) {
        int at = old.get(index).start();
        replace(at, at, insertion.append(',').append(gap).toString());
        return;
      }
      int close = before.end() - 1;
      int closingLine = lineStart(close);
      if (multiline && source.substring(closingLine, close).isBlank()) {
        // Keep a last row's end-of-line comment attached to that row.
        if (index != 0) replace(old.getLast().end(), old.getLast().end(), ",");
        replace(closingLine, closingLine, indent + insertion + newline());
      } else if (index != 0)
        replace(old.getLast().end(), old.getLast().end(), "," + gap + insertion);
      else replace(close, close, insertion.toString());
    }

    private void render(Value value, StringBuilder output, boolean multiline, String indent) {
      switch (value) {
        case Scalar scalar -> output.append(scalar.text());
        case Items items -> {
          output.append('[');
          for (var item : items.values()) {
            if (item != items.values().getFirst()) output.append(", ");
            render(item, output, false, indent);
          }
          output.append(']');
        }
        case Entries entries -> {
          output.append('{');
          String childIndent = indent + "  ";
          for (var field : entries.fields().entrySet()) {
            output.append(multiline ? newline() + childIndent : " ");
            output.append(field.getKey()).append(" = ");
            render(field.getValue().value(), output, multiline, childIndent);
          }
          if (!entries.fields().isEmpty()) output.append(multiline ? newline() + indent : " ");
          output.append('}');
        }
      }
    }

    /// A setting alone on its line takes the line with it, so removing it leaves no blank line.
    private void removeEntry(int start, int end) {
      int line = lineStart(start);
      int after = end;
      while (after < source.length() && horizontal(source.charAt(after))) after++;
      if (after < source.length() && source.charAt(after) == '\r') after++;
      boolean alone =
          source.substring(line, start).isBlank()
              && (after == source.length() || source.charAt(after) == '\n');
      if (!alone || after == source.length()) {
        remove(start, end);
        return;
      }
      remove(line, after + 1);
    }

    private void remove(int start, int end) {
      // Comments inside a removed value still belong to the author's file. Leave them where
      // they stood, with their line breaks, rather than moving nearby comments with the value.
      var lex = LEXEME.matcher(source).region(start, end);
      int first = start;
      while (lex.find()) {
        if (lex.group("comment") == null) continue;
        replace(first, lex.start(), "");
        first = lex.end();
        while (first < end && source.charAt(first) != '\n') first++;
        if (first < end) first++;
      }
      replace(first, end, "");
    }

    private void replace(int start, int end, String text) {
      if (start != end || !text.isEmpty()) changes.add(new TextPatch.Change(start, end, text));
    }

    private int lineStart(int index) {
      return source.lastIndexOf('\n', index - 1) + 1;
    }

    private String newline() {
      int first = source.indexOf('\n');
      return first > 0 && source.charAt(first - 1) == '\r' ? "\r\n" : "\n";
    }

    private boolean multiline(Value value) {
      return lineStart(value.end()) > value.start();
    }

    private String childIndent(Value parent, int child) {
      if (child >= 0 && lineStart(child) > parent.start()) {
        String indent = source.substring(lineStart(child), child);
        if (indent.isBlank()) return indent;
      }
      int line = lineStart(parent.start()), end = line;
      while (end < parent.start() && horizontal(source.charAt(end))) end++;
      return source.substring(line, end) + "  ";
    }
  }

  private static boolean horizontal(char c) {
    return c == ' ' || c == '\t';
  }

  /// Equal-length lists pair by position. When the length changes, matching edges anchor the
  /// insertion or removal so those entries keep their original spelling and layout.
  private record ListAlignment(int start, int oldEnd, int newEnd) {
    private static ListAlignment between(List<Value> old, List<Value> next) {
      int start = 0;
      int oldEnd = old.size();
      int newEnd = next.size();
      if (oldEnd == newEnd) return new ListAlignment(start, oldEnd, newEnd);
      while (start < oldEnd && start < newEnd && same(old.get(start), next.get(start))) start++;
      while (oldEnd > start && newEnd > start && same(old.get(oldEnd - 1), next.get(newEnd - 1))) {
        oldEnd--;
        newEnd--;
      }
      return new ListAlignment(start, oldEnd, newEnd);
    }
  }

  private static boolean same(Value before, Value after) {
    return switch (before) {
      case Scalar scalar -> after instanceof Scalar next && sameScalar(scalar.text(), next.text());
      case Entries entries ->
          after instanceof Entries next && sameFields(entries.fields(), next.fields());
      case Items items -> after instanceof Items next && sameItems(items.values(), next.values());
    };
  }

  private static boolean sameScalar(String before, String after) {
    if (before.equals(after)) return true;
    // Canonical print can shorten identical exact numbers in an unrelated field.
    return (before.indexOf('/') >= 0 || before.indexOf('.') >= 0)
        && number(before)
        && number(after)
        && ExactNumber.parse(before).canonical().equals(after);
  }

  private static boolean sameFields(Map<String, Entry> before, Map<String, Entry> after) {
    if (before.size() != after.size()) return false;
    for (var entry : before.entrySet()) {
      var next = after.get(entry.getKey());
      if (next == null || !same(entry.getValue().value(), next.value())) return false;
    }
    return true;
  }

  private static boolean sameItems(List<Value> before, List<Value> after) {
    if (before.size() != after.size()) return false;
    for (int index = 0; index < before.size(); index++)
      if (!same(before.get(index), after.get(index))) return false;
    return true;
  }

  private static boolean number(String text) {
    char first = text.charAt(0);
    return first == '-' || first >= '0' && first <= '9';
  }
}
