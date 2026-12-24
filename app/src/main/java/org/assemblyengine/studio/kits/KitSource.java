package org.assemblyengine.studio.kits;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.kits.KitPainting.Edit;
import org.assemblyengine.studio.kits.SourceBlocks.Block;
import org.assemblyengine.studio.kits.SourceBlocks.Fields;
import org.assemblyengine.studio.kits.SourceBlocks.Member;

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

  static Optional<List<Edit>> rename(String text, String section, String name) {
    return find(text, section)
        .map(block -> List.of(new Edit(block.nameStart(), block.nameEnd(), name)));
  }

  /// Removes the section's lines and one blank line beside them. Comments on those lines stay where
  /// the section stood.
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

  private static Edit removal(String text, Block block) {
    var newline = newline(text);
    boolean ownLine = startsLine(text, block.start());
    int start = ownLine ? lineStart(text, block.start()) : block.start();
    int end = block.end();
    if (restIsBlank(text, end)) end = ownLine ? nextLine(text, end) : lineEnd(text, end);
    var comments =
        SourceBlocks.comments(
            text, block.start(), Math.max(block.end(), lineEnd(text, block.end())));
    var kept = new StringBuilder();
    if (!comments.isEmpty()) {
      if (!ownLine) kept.append(newline);
      for (var comment : comments) kept.append(comment).append(ownLine ? newline : "");
    } else if (ownLine) {
      if (end < text.length() && text.substring(end, lineEnd(text, end)).isBlank())
        end = nextLine(text, end);
      else if (start > 0 && previousLineIsBlank(text, start))
        start = lineStart(text, lineStart(text, start) - newline.length());
    }
    return new Edit(start, end, kept.toString());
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

  private static boolean previousLineIsBlank(String text, int lineStart) {
    int end = lineStart - (text.startsWith("\r\n", lineStart - 2) ? 2 : 1);
    return text.substring(lineStart(text, end), end).isBlank();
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
