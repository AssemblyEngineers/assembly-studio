package org.assemblyengine.studio.ui;

import java.util.ArrayList;
import java.util.List;

/// The common subset of Markdown an agent writes its replies in, read into blocks of styled text.
///
/// It reads paragraphs, headings, bullet and numbered lists, quotes, fenced code blocks, simple
/// tables, inline code, bold, italics and links. A link becomes its words followed by its address,
/// since nothing here can be clicked. Everything else is kept as the text it is: an HTML tag is
/// text, and so is a marker that is never closed. A reply is read again as each part of it arrives,
/// so a block that is still being written, such as a code block with no closing fence, reads as
/// what it will be.
///
/// Reading never fails: any text is some Markdown.
///
/// The text is an agent's and may be written to make reading it slow, so reading is bounded. It
/// uses no regular expression, which can take a time out of all proportion to a crafted line, or
/// overflow the stack on one. A marker closes only within [#SPAN] characters of where it opens and
/// styles nest only [#DEPTH] deep, so the time taken grows with the length of the text and not with
/// its square. A marker past either bound is the characters it is.
public final class Markdown {
  /// The most characters of a reply that are read as Markdown. A longer one is shown as the plain
  /// text it is: laying out styled text that long would hold the window still.
  public static final int LIMIT = 40_000;

  /// How far ahead a marker's closing is looked for. Bold, italics, inline code and a link's
  /// address all close within a sentence or two in a reply anyone reads.
  static final int SPAN = 1000;

  /// How deep bold and italics nest before a marker is left as its characters.
  static final int DEPTH = 6;

  private static final String ESCAPED = "\\`*_{}[]()#+-.!|<>~";

  private Markdown() {}

  /// A run of text in one style.
  ///
  /// @param code whether the run is inline code, shown in the mono face as written
  public record Span(String text, boolean bold, boolean italic, boolean code) {}

  /// What a block is.
  public enum Kind {
    PARAGRAPH,
    HEADING,
    /// One item of a list. Its marker is `marker`, such as `•` or `2.`.
    ITEM,
    QUOTE,
    /// A fenced code block. It has one span, the code as written, with its line breaks.
    CODE,
    /// One row of a table. Its cells are joined in `spans`.
    ROW
  }

  /// One block of a reply.
  ///
  /// @param depth how far a list item is nested, from 0
  /// @param marker what a list item starts with, and empty for every other block
  public record Block(Kind kind, int depth, String marker, List<Span> spans) {
    public Block {
      spans = List.copyOf(spans);
    }

    /// The block's words with no styling.
    public String text() {
      var text = new StringBuilder();
      for (var span : spans) text.append(span.text());
      return text.toString();
    }
  }

  /// Reads a reply into its blocks, in order.
  public static List<Block> read(String text) {
    var blocks = new ArrayList<Block>();
    var lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
    var paragraph = new StringBuilder();
    Kind open = null;
    int depth = 0;
    String marker = "";
    for (int i = 0; i < lines.length; i++) {
      var line = lines[i];
      var trimmed = line.strip();
      var fence = fence(trimmed);
      if (fence != null) {
        open = close(blocks, open, depth, marker, paragraph);
        var code = new StringBuilder();
        int end = i + 1;
        for (; end < lines.length && !lines[end].strip().startsWith(fence); end++) {
          if (!code.isEmpty()) code.append('\n');
          code.append(lines[end]);
        }
        blocks.add(
            new Block(Kind.CODE, 0, "", List.of(new Span(code.toString(), false, false, true))));
        i = end;
        continue;
      }
      if (trimmed.isEmpty() || rule(trimmed)) {
        open = close(blocks, open, depth, marker, paragraph);
        continue;
      }
      int hashes = 0;
      while (hashes < trimmed.length() && trimmed.charAt(hashes) == '#') hashes++;
      if (hashes >= 1
          && hashes <= 6
          && hashes < trimmed.length()
          && trimmed.charAt(hashes) == ' ') {
        open = close(blocks, open, depth, marker, paragraph);
        var words = withoutClosingHashes(trimmed.substring(hashes).strip());
        blocks.add(new Block(Kind.HEADING, 0, "", inline(words)));
        continue;
      }
      if (trimmed.startsWith("|") && trimmed.length() > 1) {
        open = close(blocks, open, depth, marker, paragraph);
        // The row over a line of dashes holds the table's headings.
        boolean heading = i + 1 < lines.length && divider(lines[i + 1].strip());
        if (!divider(trimmed)) blocks.add(row(trimmed, heading));
        continue;
      }
      var item = item(line);
      if (item != null) {
        open = close(blocks, open, depth, marker, paragraph);
        open = Kind.ITEM;
        depth = item.depth();
        marker = item.marker();
        paragraph.append(item.words());
        continue;
      }
      if (trimmed.startsWith(">")) {
        if (open != Kind.QUOTE) open = close(blocks, open, depth, marker, paragraph);
        open = Kind.QUOTE;
        if (!paragraph.isEmpty()) paragraph.append(' ');
        paragraph.append(trimmed.substring(1).strip());
        continue;
      }
      // A line that starts nothing new carries on the paragraph, item or quote before it.
      if (open == null) open = Kind.PARAGRAPH;
      if (!paragraph.isEmpty()) paragraph.append(' ');
      paragraph.append(trimmed);
    }
    close(blocks, open, depth, marker, paragraph);
    return List.copyOf(blocks);
  }

  private static Kind close(
      List<Block> blocks, Kind open, int depth, String marker, StringBuilder words) {
    if (open != null && !words.isEmpty())
      blocks.add(
          new Block(
              open,
              open == Kind.ITEM ? depth : 0,
              open == Kind.ITEM ? marker : "",
              inline(words.toString())));
    words.setLength(0);
    return null;
  }

  /// The fence a line opens a code block with, or null when it opens none.
  private static String fence(String trimmed) {
    return trimmed.startsWith("```") ? "```" : trimmed.startsWith("~~~") ? "~~~" : null;
  }

  /// Whether a line is a rule: three or more of one of `-`, `*` and `_`, with any space between.
  private static boolean rule(String trimmed) {
    if (trimmed.isEmpty()) return false;
    char mark = trimmed.charAt(0);
    if (mark != '-' && mark != '*' && mark != '_') return false;
    int marks = 0;
    for (int at = 0; at < trimmed.length(); at++) {
      char c = trimmed.charAt(at);
      if (c == mark) marks++;
      else if (!Character.isWhitespace(c)) return false;
    }
    return marks >= 3;
  }

  /// Whether a line is the line of dashes under a table's headings, such as `|---|:--|`.
  private static boolean divider(String trimmed) {
    if (!trimmed.startsWith("|")) return false;
    boolean dash = false;
    for (int at = 1; at < trimmed.length(); at++) {
      char c = trimmed.charAt(at);
      if (c == '-') dash = true;
      else if (c != '|' && c != ':' && c != ' ') return false;
    }
    return dash;
  }

  /// A heading's words without the hashes some writers close it with, as in `## Title ##`.
  private static String withoutClosingHashes(String words) {
    int end = words.length();
    while (end > 0 && words.charAt(end - 1) == '#') end--;
    if (end == words.length() || end == 0 || !Character.isWhitespace(words.charAt(end - 1)))
      return words;
    return words.substring(0, end).stripTrailing();
  }

  /// The cells of a table row, split at each bar that no backslash comes before.
  private static List<String> cells(String inner) {
    var cells = new ArrayList<String>();
    var cell = new StringBuilder();
    for (int at = 0; at < inner.length(); at++) {
      char c = inner.charAt(at);
      if (c == '\\' && at + 1 < inner.length() && inner.charAt(at + 1) == '|') {
        cell.append('|');
        at++;
      } else if (c == '|') {
        cells.add(cell.toString());
        cell.setLength(0);
      } else cell.append(c);
    }
    cells.add(cell.toString());
    return cells;
  }

  /// A table row as one line: its cells in order with a dot between them. The first row of a table
  /// holds its headings, which are bold.
  private static Block row(String trimmed, boolean heading) {
    var inner =
        trimmed.substring(1, trimmed.endsWith("|") ? trimmed.length() - 1 : trimmed.length());
    var spans = new ArrayList<Span>();
    for (var cell : cells(inner)) {
      if (!spans.isEmpty()) spans.add(new Span("  ·  ", false, false, false));
      for (var span : inline(cell.strip()))
        spans.add(new Span(span.text(), span.bold() || heading, span.italic(), span.code()));
    }
    return new Block(Kind.ROW, 0, "", join(spans));
  }

  private record Item(int depth, String marker, String words) {}

  private static Item item(String line) {
    int indent = 0;
    while (indent < line.length() && (line.charAt(indent) == ' ' || line.charAt(indent) == '\t'))
      indent++;
    var rest = line.substring(indent);
    int depth = Math.min(4, line.substring(0, indent).replace("\t", "  ").length() / 2);
    if (rest.length() > 2 && "-*+".indexOf(rest.charAt(0)) >= 0 && rest.charAt(1) == ' ')
      return new Item(depth, "•", rest.substring(2).strip());
    int digits = 0;
    while (digits < rest.length() && Character.isDigit(rest.charAt(digits))) digits++;
    if (digits > 0
        && digits <= 9
        && digits + 2 < rest.length()
        && (rest.charAt(digits) == '.' || rest.charAt(digits) == ')')
        && rest.charAt(digits + 1) == ' ')
      return new Item(depth, rest.substring(0, digits) + ".", rest.substring(digits + 2).strip());
    return null;
  }

  /// Reads the styled runs of one block's words.
  public static List<Span> inline(String words) {
    var spans = new ArrayList<Span>();
    new Inline(words).read(0, words.length(), false, false, 0, spans);
    return join(spans);
  }

  /// Neighbours in one style read as one run.
  private static List<Span> join(List<Span> spans) {
    var joined = new ArrayList<Span>();
    Span open = null;
    // One builder for a run, however many pieces it is joined from: joining them two at a time
    // copies the run once for each piece.
    var text = new StringBuilder();
    for (var span : spans) {
      if (span.text().isEmpty()) continue;
      if (open != null
          && (open.bold() != span.bold()
              || open.italic() != span.italic()
              || open.code() != span.code())) {
        joined.add(new Span(text.toString(), open.bold(), open.italic(), open.code()));
        text.setLength(0);
      }
      open = span;
      text.append(span.text());
    }
    if (open != null)
      joined.add(new Span(text.toString(), open.bold(), open.italic(), open.code()));
    return joined;
  }

  private static int run(String s, int from, int to, char c) {
    int end = from;
    while (end < to && s.charAt(end) == c) end++;
    return end - from;
  }

  /// One block's words, with where each run of backticks that opens inline code closes. That is
  /// worked out once for the words, so the search for the end of a bold or italic run steps over
  /// code without looking for its end again each time.
  private static final class Inline {
    private final String s;
    // For the first backtick of a run that opens inline code, where the run that closes it starts.
    private final int[] codeClose;

    Inline(String s) {
      this.s = s;
      int length = s.length();
      codeClose = new int[length];
      java.util.Arrays.fill(codeClose, -1);
      // The next run of the same size after each run, found from the end in one pass.
      var next = new int[length];
      java.util.Arrays.fill(next, -1);
      var later = new java.util.HashMap<Integer, Integer>();
      for (int at = length - 1; at >= 0; at--) {
        if (s.charAt(at) != '`') continue;
        int start = at;
        while (start > 0 && s.charAt(start - 1) == '`') start--;
        next[start] = later.getOrDefault(at - start + 1, -1);
        later.put(at - start + 1, start);
        at = start;
      }
      for (int at = 0; at < length; ) {
        char c = s.charAt(at);
        if (escape(at, length)) {
          at += 2;
          continue;
        }
        if (c != '`') {
          at++;
          continue;
        }
        int run = run(s, at, length, '`');
        // A run cut short by an escaped backtick before it has no entry, and opens nothing.
        int close = at == 0 || s.charAt(at - 1) != '`' ? next[at] : -1;
        if (close >= 0 && close - at <= SPAN) {
          codeClose[at] = close;
          at = close + run;
        } else at += run;
      }
    }

    private boolean escape(int at, int to) {
      return s.charAt(at) == '\\' && at + 1 < to && ESCAPED.indexOf(s.charAt(at + 1)) >= 0;
    }

    void read(int from, int to, boolean bold, boolean italic, int depth, List<Span> out) {
      var plain = new StringBuilder();
      int i = from;
      while (i < to) {
        char c = s.charAt(i);
        if (escape(i, to)) {
          plain.append(s.charAt(i + 1));
          i += 2;
          continue;
        }
        if (c == '`') {
          int run = run(s, i, to, '`');
          int close = codeClose[i];
          if (close >= 0 && close + run <= to) {
            flush(plain, bold, italic, out);
            var code = s.substring(i + run, close);
            if (code.length() > 2 && code.startsWith(" ") && code.endsWith(" "))
              code = code.substring(1, code.length() - 1);
            out.add(new Span(code, bold, italic, true));
            i = close + run;
            continue;
          }
          plain.append(s, i, i + run);
          i += run;
          continue;
        }
        if (c == '*' || c == '_') {
          int whole = run(s, i, to, c);
          boolean handled = false;
          // The longest marker that closes wins, so `***` is bold and italic before it is `**`.
          for (int size = Math.min(3, whole); depth < DEPTH && size >= 1 && !handled; size--) {
            int close = closingEmphasis(i, size, c, to);
            if (close < 0) continue;
            flush(plain, bold, italic, out);
            read(i + size, close, bold || size >= 2, italic || size != 2, depth + 1, out);
            i = close + size;
            handled = true;
          }
          if (handled) continue;
          plain.append(s, i, i + whole);
          i += whole;
          continue;
        }
        if (c == '[') {
          int close = -1;
          int reach = Math.min(to - 1, i + SPAN);
          for (int at = i + 1; at < reach; at++) {
            char inside = s.charAt(at);
            // A bracket inside the label means this one opens no link.
            if (inside == '[') break;
            if (inside == ']' && s.charAt(at + 1) == '(') {
              close = at;
              break;
            }
          }
          int end = -1;
          if (close > i)
            for (int at = close + 2; at < Math.min(to, close + 2 + SPAN); at++)
              if (s.charAt(at) == ')') {
                end = at;
                break;
              }
          if (end > close) {
            flush(plain, bold, italic, out);
            var label = s.substring(i + 1, close);
            var address = s.substring(close + 2, end).strip();
            int title = address.indexOf(' ');
            if (title > 0) address = address.substring(0, title);
            read(i + 1, close, bold, italic, depth, out);
            if (!address.isEmpty() && !address.equals(label.strip()))
              out.add(new Span(" (" + address + ")", bold, italic, false));
            i = end + 1;
            continue;
          }
        }
        if (c == '<') {
          int close = addressEnd(i + 1, to);
          if (close > 0) {
            plain.append(s, i + 1, close);
            i = close + 1;
            continue;
          }
        }
        plain.append(c);
        i++;
      }
      flush(plain, bold, italic, out);
    }

    /// Where the `>` is that closes an address written as `<https://…>` from `from`, or -1 when
    /// what is there is not one. Anything else in angle brackets stays the characters it is.
    private int addressEnd(int from, int to) {
      int scheme = 0;
      for (var known : List.of("https://", "http://", "mailto:"))
        if (s.startsWith(known, from) && from + known.length() <= to) {
          scheme = known.length();
          break;
        }
      if (scheme == 0) return -1;
      for (int at = from + scheme; at < Math.min(to, from + SPAN); at++) {
        char c = s.charAt(at);
        if (c == '>') return at > from + scheme ? at : -1;
        if (c == '<' || Character.isWhitespace(c)) return -1;
      }
      return -1;
    }

    private static void flush(StringBuilder plain, boolean bold, boolean italic, List<Span> out) {
      if (plain.isEmpty()) return;
      out.add(new Span(plain.toString(), bold, italic, false));
      plain.setLength(0);
    }

    /// Where the marker of `size` characters at `open` closes, or -1 when it opens nothing: a
    /// marker opens only before a word and closes only after one, and an underscore inside a word,
    /// as in a name like `platform_east`, is never a marker.
    private int closingEmphasis(int open, int size, char c, int to) {
      int start = open + size;
      if (start >= to || Character.isWhitespace(s.charAt(start))) return -1;
      if (c == '_' && open > 0 && Character.isLetterOrDigit(s.charAt(open - 1))) return -1;
      boolean inner = false;
      int reach = Math.min(to, start + SPAN);
      for (int at = start + 1; at + size <= reach; at++) {
        if (s.charAt(at) == '\\') {
          at++;
          continue;
        }
        if (s.charAt(at) == '`' && codeClose[at] >= 0) {
          // Code keeps its own asterisks: a marker inside it closes nothing.
          at = codeClose[at] + run(s, at, to, '`') - 1;
          continue;
        }
        if (s.charAt(at) != c) continue;
        int run = run(s, at, to, c);
        boolean afterWord = !Character.isWhitespace(s.charAt(at - 1));
        if (run != size && run != 3) {
          // The other marker, as bold inside italics: it opens or closes its own run.
          inner = !inner;
        } else if (afterWord) {
          // Three in a row close an inner run first, so `*a **b***` ends its italics last.
          int close = run == size || !inner ? at : at + run - size;
          boolean inWord =
              c == '_' && close + size < to && Character.isLetterOrDigit(s.charAt(close + size));
          if (!inWord) return close;
        }
        at += run - 1;
      }
      return -1;
    }
  }
}
