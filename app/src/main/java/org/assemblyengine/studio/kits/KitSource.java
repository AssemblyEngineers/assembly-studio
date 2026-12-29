package org.assemblyengine.studio.kits;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.kits.KitPainting.Edit;
import org.assemblyengine.studio.kits.SourceBlocks.Block;
import org.assemblyengine.studio.kits.SourceBlocks.Fields;
import org.assemblyengine.studio.kits.SourceBlocks.Items;
import org.assemblyengine.studio.kits.SourceBlocks.Member;
import org.assemblyengine.studio.kits.SourceBlocks.Quoted;
import org.assemblyengine.studio.kits.SourceBlocks.Scalar;
import org.assemblyengine.studio.kits.SourceBlocks.Value;
import org.jspecify.annotations.Nullable;

/// The edits of a kit's text that the engine has no request for: a section added, copied, renamed
/// or removed, and a role added. Each touches only what it changes, so comments, order and layout
/// stay. An entry that is new is written as the engine formats one.
///
/// Every edit is empty when the text does not read as blocks or has no place for it.
final class KitSource {
  private static final String INDENT = "  ";

  private KitSource() {}

  /// A kit with nothing in it, as the engine formats one.
  static String empty(String name) {
    return "kit " + name + " {\n  version = 1\n  roles = {}\n  legend = {}\n}\n";
  }

  /// `text` with its kit entry called `name`.
  static Optional<String> named(String text, String name) {
    return kit(text)
        .map(kit -> text.substring(0, kit.nameStart()) + name + text.substring(kit.nameEnd()));
  }

  /// A section of empty cells after the last one, or at the end of a kit that has none.
  static Optional<List<Edit>> newSection(
      String text, String name, int width, int height, int column, int row, int bay) {
    var newline = newline(text);
    var entry = new StringBuilder("section ").append(name).append(" {").append(newline);
    entry.append(INDENT).append("bay = ").append(bay).append(newline);
    entry.append(INDENT).append("at = [").append(column).append(", ").append(row).append(']');
    entry.append(newline).append(INDENT).append("rows = [").append(newline);
    var cells = INDENT + INDENT + '"' + ".".repeat(width) + '"';
    for (int at = 0; at < height; at++)
      entry.append(cells).append(at + 1 < height ? "," : "").append(newline);
    entry.append(INDENT).append(']').append(newline).append('}');
    return SourceBlocks.parse(text)
        .map(blocks -> {
          var sections = blocks.stream().filter(KitSource::section).toList();
          return List.of(
              sections.isEmpty()
                  ? atEnd(text, entry.toString())
                  : after(text, sections.getLast(), entry.toString()));
        });
  }

  /// A copy of the section `source` called `name`, after it, with its comments.
  static Optional<List<Edit>> duplicate(String text, String source, String name) {
    return find(text, source)
        .map(block -> {
          var copy =
              text.substring(block.start(), block.nameStart())
                  + name
                  + text.substring(block.nameEnd(), block.end());
          return List.of(after(text, block, copy));
        });
  }

  /// Such a copy with a grid of another size.
  ///
  /// @param width the cells across the copy, and `height` the rows down it
  /// @param left the columns it gains before each row, or loses there when negative. The rest of
  ///   the change in width is at the right, and the change in height at the bottom.
  static Optional<List<Edit>> duplicate(
      String text, String source, String name, int width, int height, int left) {
    return duplicate(text, source, name)
        .flatMap(copy -> {
          var added = copy.getFirst();
          return resized(added.text(), width, height, left)
              .map(sized -> List.of(new Edit(added.start(), added.end(), sized)));
        });
  }

  /// `section`, the text of one section, with its grid and its `at` changed to another size.
  private static Optional<String> resized(String section, int width, int height, int left) {
    var blocks = SourceBlocks.parse(section);
    if (blocks.isEmpty()) return Optional.empty();
    var block = blocks.get().getFirst();
    var rows = items(block, "rows");
    var column = items(block, "at").stream().findFirst();
    if (rows.isEmpty() || !rows.stream().allMatch(row -> row instanceof Quoted))
      return Optional.empty();
    if (column.isEmpty() || !(column.get() instanceof Scalar at)) return Optional.empty();
    var edits = new ArrayList<Edit>();
    for (var value : rows.subList(0, Math.min(height, rows.size()))) {
      var row = (Quoted) value;
      var sized = row(row.text(), width, left);
      if (!sized.equals(row.text())) edits.add(new Edit(row.start(), row.end(), '"' + sized + '"'));
    }
    if (height < rows.size()) edits.add(dropped(section, rows.get(height - 1), rows.getLast()));
    if (height > rows.size())
      edits.add(added(section, rows.getLast(), height - rows.size(), width));
    if (left != 0)
      edits.add(new Edit(at.start(), at.end(), String.valueOf(Integer.parseInt(at.text()) + left)));
    edits.sort(Comparator.comparingInt(Edit::start));
    return Optional.of(EngineKits.edited(section, edits));
  }

  private static List<Value> items(Block block, String member) {
    return block.member(member).map(Member::value).orElse(null) instanceof Items items
        ? items.values()
        : List.of();
  }

  private static String row(String row, int width, int left) {
    var cells = ".".repeat(Math.max(left, 0)) + row.substring(Math.max(-left, 0));
    return cells.length() >= width
        ? cells.substring(0, width)
        : cells + ".".repeat(width - cells.length());
  }

  /// The rows after `kept` up to `last`, removed with their commas. Comments among them stay.
  private static Edit dropped(String text, Value kept, Value last) {
    int end = pastComma(text, last.end());
    // The last row's own comment goes with the others.
    if (restIsBlank(text, end)) end = lineEnd(text, end);
    var line = newline(text) + indent(text, kept.start());
    var comments = new StringBuilder();
    for (var comment : SourceBlocks.comments(text, kept.end(), end))
      comments.append(line).append(comment);
    // A comment runs to the end of its line, so what follows the rows can't share it.
    if (!comments.isEmpty() && !restIsBlank(text, end)) comments.append(line);
    return new Edit(kept.end(), end, comments.toString());
  }

  /// `count` empty rows after `last`, each on its own line where `last` ends one.
  private static Edit added(String text, Value last, int count, int width) {
    var empty = '"' + ".".repeat(width) + '"';
    int comma = pastComma(text, last.end());
    if (!startsLine(text, last.start()) || !restIsBlank(text, comma))
      return new Edit(last.end(), last.end(), (", " + empty).repeat(count));
    var line = newline(text) + indent(text, last.start()) + empty;
    int end = lineEnd(text, comma);
    var ending =
        comma > last.end() ? text.substring(last.end(), end) : "," + text.substring(comma, end);
    return new Edit(last.end(), end, ending + String.join(",", Collections.nCopies(count, line)));
  }

  /// Past the comma that follows `at` on its line, or `at` when none does.
  private static int pastComma(String text, int at) {
    int next = at;
    while (next < text.length() && (text.charAt(next) == ' ' || text.charAt(next) == '\t')) next++;
    return text.startsWith(",", next) ? next + 1 : at;
  }

  static Optional<List<Edit>> rename(String text, String section, String name) {
    return find(text, section)
        .map(block -> List.of(new Edit(block.nameStart(), block.nameEnd(), name)));
  }

  /// Removes the section. See [#removal] for what goes with it.
  static Optional<List<Edit>> delete(String text, String section) {
    return find(text, section).map(block -> List.of(removal(text, block)));
  }

  /// A role after the last one of the kit's roles.
  static Optional<List<Edit>> addRole(String text, String name, String block) {
    return kit(text)
        .flatMap(kit -> kit.member("roles"))
        .filter(member -> member.value() instanceof Fields)
        .map(member -> List.of(role(text, member, name + " = \"" + block + '"')));
  }

  private static Edit role(String text, Member roles, String entry) {
    var record = (Fields) roles.value();
    var newline = newline(text);
    var outer = indent(text, roles.start());
    int close = record.end() - 1;
    var members = record.members();
    var inner = outer + INDENT;
    if (!members.isEmpty() && startsLine(text, members.getLast().start()))
      inner = indent(text, members.getLast().start());
    if (members.isEmpty() && SourceBlocks.comments(text, record.start() + 1, close).isEmpty())
      return new Edit(
          record.start(), record.end(), "{" + newline + inner + entry + newline + outer + "}");
    if (startsLine(text, close))
      return new Edit(lineStart(text, close), lineStart(text, close), inner + entry + newline);
    int last = members.getLast().value().end();
    boolean oneLine = lineStart(text, record.start()) == lineStart(text, close);
    return new Edit(last, last, (oneLine ? " " : newline + inner) + entry);
  }

  /// Removes the block's own text. Comments on the lines it stood on stay where it stood, each on a
  /// line of its own. With none, the lines it had to itself go, and one blank line beside them.
  /// Each line's end is read from the text, since one file can hold both kinds.
  private static Edit removal(String text, Block block) {
    var newline = newline(text);
    boolean ownLine = startsLine(text, block.start());
    boolean endsLine = restIsBlank(text, block.end());
    int start = ownLine ? lineStart(text, block.start()) : block.start();
    int end = endsLine ? lineEnd(text, block.end()) : block.end();
    var comments = SourceBlocks.comments(text, block.start(), end);
    if (!comments.isEmpty()) {
      // A comment runs to the end of its line, so no other block may follow it there.
      var kept =
          (ownLine ? "" : newline) + String.join(newline, comments) + (endsLine ? "" : newline);
      return new Edit(start, end, kept);
    }
    if (ownLine && endsLine) {
      end = nextLine(text, end);
      if (end < text.length() && text.substring(end, lineEnd(text, end)).isBlank())
        end = nextLine(text, end);
      else if (start > 0 && text.substring(previousLine(text, start), start).isBlank())
        start = previousLine(text, start);
    }
    return new Edit(start, end, "");
  }

  /// `entry` after `block` and whatever comment ends its line, a blank line between.
  private static Edit after(String text, Block block, String entry) {
    var newline = newline(text);
    int at = restIsBlank(text, block.end()) ? lineEnd(text, block.end()) : block.end();
    return new Edit(at, at, newline + newline + entry);
  }

  private static Edit atEnd(String text, String entry) {
    var newline = newline(text);
    var gap =
        text.isEmpty() || text.endsWith(newline + newline)
            ? ""
            : text.endsWith("\n") || text.endsWith("\r") ? newline : newline + newline;
    return new Edit(text.length(), text.length(), gap + entry + newline);
  }

  /// The name of the kit entry of `text`, or empty when it has none.
  static Optional<String> kitName(String text) {
    return kit(text).map(Block::name);
  }

  /// Whether `after` leaves alone what a change of one block must not touch: every other block of
  /// `before` with the text it had, in the same order, no block that was not there, and every
  /// comment of `before` in order. Only a change that adds a block may add comments, those of the
  /// block it copies.
  static boolean untouched(String before, String after, KitDocument.Subject subject) {
    var was = SourceBlocks.parse(before);
    var now = SourceBlocks.parse(after);
    if (was.isEmpty() || now.isEmpty()) return false;
    if (!others(before, was.get(), subject.type(), subject.before())
        .equals(others(after, now.get(), subject.type(), subject.after()))) return false;
    var had = SourceBlocks.comments(before, 0, before.length());
    var has = SourceBlocks.comments(after, 0, after.length());
    return subject.before() == null ? inOrder(had, has) : had.equals(has);
  }

  private static List<String> others(
      String text, List<Block> blocks, String type, @Nullable String subject) {
    return blocks.stream()
        .filter(block -> !(block.type().equals(type) && block.name().equals(subject)))
        .map(block -> text.substring(block.start(), block.end()))
        .toList();
  }

  private static boolean inOrder(List<String> wanted, List<String> in) {
    int found = 0;
    for (var each : in) if (found < wanted.size() && wanted.get(found).equals(each)) found++;
    return found == wanted.size();
  }

  private static Optional<Block> kit(String text) {
    return SourceBlocks.parse(text)
        .flatMap(blocks -> blocks.stream().filter(block -> block.type().equals("kit")).findFirst());
  }

  private static Optional<Block> find(String text, String section) {
    return SourceBlocks.parse(text)
        .flatMap(blocks ->
            blocks.stream()
                .filter(block -> section(block) && block.name().equals(section))
                .findFirst());
  }

  private static boolean section(Block block) {
    return block.type().equals("section");
  }

  private static String newline(String text) {
    return text.contains("\r\n") ? "\r\n" : "\n";
  }

  private static int lineStart(String text, int at) {
    int start = at;
    while (start > 0 && text.charAt(start - 1) != '\n' && text.charAt(start - 1) != '\r') start--;
    return start;
  }

  private static int lineEnd(String text, int at) {
    int end = at;
    while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r') end++;
    return end;
  }

  private static int nextLine(String text, int at) {
    int end = lineEnd(text, at);
    if (text.startsWith("\r\n", end)) return end + 2;
    return Math.min(text.length(), end + 1);
  }

  /// Where the line before the one that starts at `start` starts, whichever way it ends.
  private static int previousLine(String text, int start) {
    return lineStart(text, start - (text.startsWith("\r\n", start - 2) ? 2 : 1));
  }

  private static boolean startsLine(String text, int at) {
    return text.substring(lineStart(text, at), at).isBlank();
  }

  private static boolean restIsBlank(String text, int at) {
    var rest = text.substring(at, lineEnd(text, at)).strip();
    return rest.isEmpty() || rest.startsWith("#");
  }

  private static String indent(String text, int at) {
    int start = lineStart(text, at);
    int end = start;
    while (end < text.length() && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) end++;
    return text.substring(start, end);
  }
}
