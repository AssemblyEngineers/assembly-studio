package org.assemblyengine.studio.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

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

  private static final String ESCAPED = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~";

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
    return read(text, false);
  }

  static List<Block> read(String text, boolean keepLineBreaks) {
    var lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
    return new BlockReader(lines, keepLineBreaks).read();
  }

  private static final class BlockReader {
    private final String[] lines;
    private final boolean keepLineBreaks;
    private final List<Block> blocks = new ArrayList<>();
    private final StringBuilder paragraph = new StringBuilder();
    private Kind open = Kind.PARAGRAPH;
    private @Nullable Item openItem;

    BlockReader(String[] lines, boolean keepLineBreaks) {
      this.lines = lines;
      this.keepLineBreaks = keepLineBreaks;
    }

    List<Block> read() {
      for (int at = 0; at < lines.length; ) at = readLine(at);
      finishParagraph();
      return List.copyOf(blocks);
    }

    private int readLine(int at) {
      var line = lines[at];
      var trimmed = line.strip();
      var fence = fence(trimmed);
      if (fence != null) {
        finishParagraph();
        return readFence(at + 1, fence);
      }
      int heading = headingPrefix(trimmed);
      if (trimmed.isEmpty() || rule(trimmed)) finishParagraph();
      else if (heading > 0) {
        finishParagraph();
        var words = withoutClosingHashes(trimmed.substring(heading).strip());
        blocks.add(new Block(Kind.HEADING, 0, "", inline(words)));
      } else if (trimmed.startsWith("|") && trimmed.length() > 1) {
        finishParagraph();
        if (!divider(trimmed)) {
          boolean tableHeading = at + 1 < lines.length && divider(lines[at + 1].strip());
          blocks.add(row(trimmed, tableHeading));
        }
      } else {
        readParagraphLine(line, trimmed);
      }
      return at + 1;
    }

    private int readFence(int at, String fence) {
      var code = new StringBuilder();
      int first = at;
      for (; at < lines.length && !lines[at].strip().startsWith(fence); at++) {
        if (at != first) code.append('\n');
        code.append(lines[at]);
      }
      blocks.add(
          new Block(Kind.CODE, 0, "", List.of(new Span(code.toString(), false, false, true))));
      return at + 1;
    }

    private void readParagraphLine(String line, String trimmed) {
      var item = item(line);
      if (item != null) {
        finishParagraph();
        open = Kind.ITEM;
        openItem = item;
        appendWords(item.words());
      } else if (trimmed.startsWith(">")) {
        if (open != Kind.QUOTE) finishParagraph();
        open = Kind.QUOTE;
        appendWords(trimmed.substring(1).strip());
      } else {
        // A line that starts nothing new carries on the paragraph, item or quote before it.
        appendWords(keepLineBreaks ? line : trimmed);
      }
    }

    private void appendWords(String words) {
      if (!paragraph.isEmpty()) paragraph.append(keepLineBreaks ? '\n' : ' ');
      paragraph.append(words);
    }

    private void finishParagraph() {
      if (!paragraph.isEmpty()) {
        int depth = openItem == null ? 0 : openItem.depth();
        String marker = openItem == null ? "" : openItem.marker();
        blocks.add(new Block(open, depth, marker, inline(paragraph.toString())));
      }
      paragraph.setLength(0);
      open = Kind.PARAGRAPH;
      openItem = null;
    }
  }

  /// The fence a line opens a code block with, or null when it opens none.
  private static @Nullable String fence(String trimmed) {
    return trimmed.startsWith("```") ? "```" : trimmed.startsWith("~~~") ? "~~~" : null;
  }

  private static int headingPrefix(String line) {
    int hashes = run(line, 0, line.length(), '#');
    return hashes >= 1 && hashes <= 6 && hashes < line.length() && line.charAt(hashes) == ' '
        ? hashes
        : 0;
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

  private static @Nullable Item item(String line) {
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
    return join(new Inline(words).read());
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
    private final List<Span> spans = new ArrayList<>();
    // For the first backtick of a run that opens inline code, where the run that closes it starts.
    private final int[] codeClose;

    Inline(String s) {
      this.s = s;
      int length = s.length();
      codeClose = new int[length];
      Arrays.fill(codeClose, -1);
      // The next run of the same size after each run, found from the end in one pass.
      var next = new int[length];
      Arrays.fill(next, -1);
      var later = new HashMap<Integer, Integer>();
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

    List<Span> read() {
      new Run(s.length(), false, false, 0).readFrom(0);
      return spans;
    }

    /// A styled range ends at `to`. Its markers may use the shared code index, but cannot consume
    /// text outside the range. All ranges emit into one list in reading order.
    private final class Run {
      private final int to;
      private final boolean bold;
      private final boolean italic;
      private final int depth;
      private final StringBuilder plain = new StringBuilder();

      Run(int to, boolean bold, boolean italic, int depth) {
        this.to = to;
        this.bold = bold;
        this.italic = italic;
        this.depth = depth;
      }

      void readFrom(int from) {
        for (int at = from; at < to; ) at = readAt(at);
        flush();
      }

      private int readAt(int at) {
        if (escape(at, to)) {
          plain.append(s.charAt(at + 1));
          return at + 2;
        }
        char c = s.charAt(at);
        return switch (c) {
          case '`' -> code(at);
          case '*', '_' -> emphasis(at, c);
          case '[' -> link(at);
          case '<' -> address(at);
          default -> {
            plain.append(c);
            yield at + 1;
          }
        };
      }

      private int code(int at) {
        int width = run(s, at, to, '`');
        int close = codeClose[at];
        if (close < 0 || close + width > to) return literal(at, at + width);
        flush();
        var words = s.substring(at + width, close);
        if (words.length() > 2 && words.startsWith(" ") && words.endsWith(" "))
          words = words.substring(1, words.length() - 1);
        spans.add(new Span(words, bold, italic, true));
        return close + width;
      }

      private int emphasis(int at, char mark) {
        int width = run(s, at, to, mark);
        // The longest marker that closes wins, so `***` is bold and italic before it is `**`.
        if (depth < DEPTH) {
          for (int size = Math.min(3, width); size >= 1; size--) {
            int close = closingEmphasis(at, size, mark, to);
            if (close < 0) continue;
            flush();
            new Run(close, bold || size >= 2, italic || size != 2, depth + 1).readFrom(at + size);
            return close + size;
          }
        }
        return literal(at, at + width);
      }

      private int link(int at) {
        int labelEnd = linkLabelEnd(at, to);
        if (labelEnd < 0) return literal(at, at + 1);
        int end = linkAddressEnd(labelEnd + 2, to);
        if (end < 0) return literal(at, at + 1);
        flush();
        var label = s.substring(at + 1, labelEnd);
        var address = s.substring(labelEnd + 2, end).strip();
        int title = address.indexOf(' ');
        if (title > 0) address = address.substring(0, title);
        new Run(labelEnd, bold, italic, depth).readFrom(at + 1);
        if (!address.isEmpty() && !address.equals(label.strip()))
          spans.add(new Span(" (" + address + ")", bold, italic, false));
        return end + 1;
      }

      private int address(int at) {
        int close = addressEnd(at + 1, to);
        if (close < 0) return literal(at, at + 1);
        plain.append(s, at + 1, close);
        return close + 1;
      }

      private int literal(int from, int end) {
        plain.append(s, from, end);
        return end;
      }

      private void flush() {
        if (plain.isEmpty()) return;
        spans.add(new Span(plain.toString(), bold, italic, false));
        plain.setLength(0);
      }
    }

    private int linkLabelEnd(int open, int to) {
      int reach = Math.min(to - 1, open + SPAN);
      for (int at = open + 1; at < reach; at++) {
        char c = s.charAt(at);
        // A bracket inside the label means this one opens no link.
        if (c == '[') break;
        if (c == ']' && s.charAt(at + 1) == '(') return at;
      }
      return -1;
    }

    private int linkAddressEnd(int from, int to) {
      int reach = Math.min(to, from + SPAN);
      for (int at = from; at < reach; at++) if (s.charAt(at) == ')') return at;
      return -1;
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

    /// Where the marker of `size` characters at `open` closes, or -1 when it opens nothing: a
    /// marker opens only before a word and closes only after one, and an underscore inside a word,
    /// as in a name like `platform_east`, is never a marker.
    private int closingEmphasis(int open, int size, char c, int to) {
      int start = open + size;
      if (!opensEmphasis(open, start, c, to)) return -1;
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
          if (!wordUnderscore(c, close + size, to)) return close;
        }
        at += run - 1;
      }
      return -1;
    }

    private boolean opensEmphasis(int open, int start, char mark, int to) {
      return start < to
          && !Character.isWhitespace(s.charAt(start))
          && !wordUnderscore(mark, open - 1, to);
    }

    private boolean wordUnderscore(char mark, int neighbor, int to) {
      return mark == '_'
          && neighbor >= 0
          && neighbor < to
          && Character.isLetterOrDigit(s.charAt(neighbor));
    }
  }
}
