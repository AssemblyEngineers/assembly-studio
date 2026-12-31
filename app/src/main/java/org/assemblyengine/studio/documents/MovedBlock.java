package org.assemblyengine.studio.documents;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// One complete block selected by its declaration line and type. Keep the original snapshot with it
/// so the move can only remove the same block from the same text.
public final class MovedBlock {
  private final String before;
  private final int start;
  private final int end;
  private final String text;

  private MovedBlock(String before, int start, int end, String text) {
    this.before = before;
    this.start = start;
    this.end = end;
    this.text = text;
  }

  public String before() {
    return before;
  }

  public String after() {
    return before.substring(0, start) + before.substring(end);
  }

  public int start() {
    return start;
  }

  public int end() {
    return end;
  }

  public String text() {
    return text;
  }

  /// The block of `type` that starts on a line, with the comment lines just above it, or null when
  /// the line starts with something else or its braces do not close.
  ///
  /// @param line the 0-based line the engine's finding gives for the block
  public static @Nullable MovedBlock at(String text, int line, String type) {
    if (!type.matches("[A-Za-z_][A-Za-z0-9_]*")) return null;
    var lines = text.split("\n", -1);
    if (line < 0 || line >= lines.length) return null;
    // `site s {} cells p {` has a block of the finding's type on its line, but not first: moving
    // from the line's start would take the site block too.
    // A field such as uses = [] is not a declaration, even if a later line has braces.
    if (!lines[line].strip().matches(Pattern.quote(type) + "\\s+[A-Za-z_][A-Za-z0-9_]*\\s*\\{.*"))
      return null;
    int last = closingLine(lines, line);
    if (last < 0) return null;
    int first = firstLine(lines, line);
    int start = offset(lines, first);
    int end = Math.min(text.length(), offset(lines, last + 1));
    var block = text.substring(start, end);
    if (!block.endsWith("\n")) block += text.contains("\r\n") ? "\r\n" : "\n";
    if (doubleGap(lines, first, last)) end = offset(lines, last + 2);
    // A block last in its file takes the blank lines before it along, so the file does not end in
    // the gap that set the block apart.
    if (text.substring(end).isBlank()) {
      int kept = first;
      while (kept > 0 && lines[kept - 1].isBlank()) kept--;
      start = offset(lines, kept);
      end = text.length();
    }
    return new MovedBlock(text, start, end, block);
  }

  /// Comments immediately above a block belong to it.
  private static int firstLine(String[] lines, int line) {
    while (line > 0 && lines[line - 1].strip().startsWith("#")) line--;
    return line;
  }

  /// Take the blank line after a block when one is left before it.
  private static boolean doubleGap(String[] lines, int first, int last) {
    return (first == 0 || lines[first - 1].isBlank())
        && last + 1 < lines.length - 1
        && lines[last + 1].isBlank();
  }

  /// Whether a file's text has the block, starting on a line of its own, in either line ending. A
  /// second copy of the same block would only make the engine report two elements of one name, so
  /// finding it means an earlier move already added it.
  public static boolean holds(String text, String block) {
    var lines = "\n" + text.replace("\r\n", "\n");
    return lines.contains("\n" + block.replace("\r\n", "\n"));
  }

  /// The line whose `}` closes the first `{` from `line` on, or -1. Braces in strings and after a
  /// `#` comment are not counted.
  private static int closingLine(String[] lines, int line) {
    int depth = 0;
    boolean opened = false;
    for (int i = line; i < lines.length; i++) {
      boolean quoted = false;
      var text = lines[i];
      for (int c = 0; c < text.length(); c++) {
        char ch = text.charAt(c);
        if (quoted) {
          if (ch == '\\') c++;
          else if (ch == '"') quoted = false;
        } else if (ch == '"') quoted = true;
        else if (ch == '#') break;
        else if (ch == '{') {
          depth++;
          opened = true;
        } else if (ch == '}') {
          if (--depth < 0) return -1;
          if (opened && depth == 0) {
            var tail = text.substring(c + 1).strip();
            return tail.isEmpty() || tail.startsWith("#") ? i : -1;
          }
        }
      }
    }
    return -1;
  }

  private static int offset(String[] lines, int line) {
    int offset = 0;
    for (int i = 0; i < line && i < lines.length; i++) offset += lines[i].length() + 1;
    return offset;
  }
}
