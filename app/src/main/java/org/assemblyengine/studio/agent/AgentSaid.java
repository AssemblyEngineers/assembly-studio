package org.assemblyengine.studio.agent;

import org.jspecify.annotations.Nullable;

/// Text an agent sent. The only way to its characters is a method that makes them safe to show.
///
/// An agent is not trusted, and what it sends is shown where the builder grants it permissions. A
/// character that draws nothing, or that changes the order the characters around it are drawn in,
/// would let the text on screen differ from the text that runs. So Studio holds an agent's text as
/// this type and never as a string, and a component gets its characters from [#code] or [#prose],
/// which write every character outside what the mode allows as its code, such as a backslash, `u`
/// and `202E`. A new place that shows an agent's text has nothing else to call.
///
/// Both modes deny by default:
///
/// - [#code], for a command, a path, a diff, a title or a label, allows printable ASCII, the
///   letters and digits of other scripts that run left to right, one combining mark on a letter,
///   and a few common marks of punctuation. Everything else is written as its code.
/// - [#prose], for a reply, also allows the other visible characters of ordinary writing. Control
///   and format characters, spaces other than the ASCII space, characters that draw blank, private
///   and unassigned code points are still written as codes, and a letter keeps two marks at most.
///
/// A backslash the agent wrote before a `u` is itself written as its code, so a code Studio wrote
/// can never be taken for one the agent typed.
///
/// A text cut at a limit of [AgentLimits] says so at its end.
public final class AgentSaid {
  private static final AgentSaid NOTHING = new AgentSaid("", 0, 0);

  // Letters that draw as nothing: the Hangul fillers.
  private static final String BLANK_LETTERS = "ᅟᅠㅤﾠ";
  // Marks that draw as nothing: the combining grapheme joiner and two Khmer inherent vowels.
  private static final String BLANK_MARKS = "͏឴឵";
  // Punctuation of ordinary writing that code mode shows: quotes, dashes, the ellipsis, the
  // middle dot, the bullet, arrows, the multiplication sign and the degree sign.
  private static final String PLAIN_MARKS = "‘’“”–—…·•→←×°";

  private final String raw;
  private final int moreCharacters;
  private final int moreLines;
  private @Nullable String code;
  private @Nullable String prose;

  private AgentSaid(String raw, int moreCharacters, int moreLines) {
    this.raw = raw;
    this.moreCharacters = moreCharacters;
    this.moreLines = moreLines;
  }

  /// An agent's text, cut at [AgentLimits#TEXT] characters.
  public static AgentSaid of(String raw) {
    return cut(raw, AgentLimits.TEXT, Integer.MAX_VALUE);
  }

  /// No text.
  public static AgentSaid nothing() {
    return NOTHING;
  }

  /// An agent's text, cut at the first of `characters` characters and `lines` lines. A cut never
  /// falls inside a character that takes two `char`s.
  public static AgentSaid cut(String raw, int characters, int lines) {
    if (raw == null || raw.isEmpty()) return NOTHING;
    int end = raw.length();
    int seen = 1;
    if (lines != Integer.MAX_VALUE)
      for (int at = 0; at < end; at++)
        if (raw.charAt(at) == '\n' && ++seen > lines) {
          end = at;
          break;
        }
    end = Math.min(end, characters);
    if (end == raw.length()) return new AgentSaid(raw, 0, 0);
    if (end > 0 && Character.isHighSurrogate(raw.charAt(end - 1))) end--;
    int left = 0;
    for (int at = end; at < raw.length(); at++) if (raw.charAt(at) == '\n') left++;
    // A line break that ends the text starts no line.
    if (left > 0 && raw.charAt(raw.length() - 1) == '\n') left--;
    return new AgentSaid(raw.substring(0, end), raw.length() - end, left);
  }

  /// This text cut to `characters`, with what it had already lost still counted.
  AgentSaid shortened(int characters) {
    if (raw.length() <= characters) return this;
    var cut = cut(raw, Math.max(0, characters), Integer.MAX_VALUE);
    return new AgentSaid(cut.raw, cut.moreCharacters + moreCharacters, cut.moreLines + moreLines);
  }

  /// How many characters are held.
  int length() {
    return raw.length();
  }

  /// The text as it came, for the code of this package that reads it: to compare two texts, to
  /// place a path in the site. What that code makes of it is an agent's text again.
  String raw() {
    return raw;
  }

  /// Whether the text was cut at a limit.
  public boolean isCut() {
    return moreCharacters > 0;
  }

  /// How many lines were cut off.
  public int moreLines() {
    return moreLines;
  }

  public boolean isBlank() {
    return raw.isBlank() && moreCharacters == 0;
  }

  /// How many lines the text has, a text with no line break having one.
  public int lines() {
    int lines = 1;
    for (int at = 0; at < raw.length(); at++) if (raw.charAt(at) == '\n') lines++;
    return lines;
  }

  /// The text for a place that shows code: a command, a path, a diff, a title, a label.
  public String code() {
    if (code == null) code = shown(raw, false, false) + cutNote();
    return code;
  }

  /// The text for a place that shows writing: a reply.
  public String prose() {
    if (prose == null) prose = shown(raw, true, false) + cutNote();
    return prose;
  }

  /// One part of a text that arrives in parts, in prose mode, for a place that adds each part as it
  /// comes. A backslash that ends the part is written as its code, since the next part may begin
  /// with the `u` that would make a code of it.
  public String prosePart() {
    return shown(raw, true, true) + cutNote();
  }

  /// The start of the first line, to at most `limit` characters of the text, in code mode, with an
  /// ellipsis when there is more.
  public String codeLine(int limit) {
    var text = raw.strip();
    int end = text.indexOf('\n');
    var line = (end < 0 ? text : text.substring(0, end)).stripTrailing();
    boolean more = end >= 0 || moreCharacters > 0;
    if (line.length() > limit) {
      int cut = limit - 1;
      if (cut > 0 && Character.isHighSurrogate(line.charAt(cut - 1))) cut--;
      line = line.substring(0, cut).stripTrailing();
      more = true;
    }
    return shown(line, false, false) + (more ? "…" : "");
  }

  /// Any string in code mode, for text that is not an agent's field but may quote one, such as the
  /// message of a failure.
  public static String code(String text) {
    return of(text).code();
  }

  private String cutNote() {
    if (moreCharacters == 0) return "";
    var note = new StringBuilder(raw.indexOf('\n') >= 0 ? "\n" : " ");
    note.append("… ").append(String.format("%,d", moreCharacters));
    note.append(moreCharacters == 1 ? " more character" : " more characters");
    if (moreLines > 0)
      note.append(" on ")
          .append(String.format("%,d", moreLines))
          .append(moreLines == 1 ? " more line" : " more lines");
    return note.append(" not shown").toString();
  }

  private static String shown(String text, boolean prose, boolean part) {
    StringBuilder out = null;
    var visibility = new Visibility(prose);
    for (int at = 0; at < text.length(); ) {
      int point = text.codePointAt(at);
      boolean crlf = point == '\r' && at + 1 < text.length() && text.charAt(at + 1) == '\n';
      boolean keep = visibility.keeps(point, crlf || typedEscape(text, at, part));
      if (keep) {
        if (out != null) out.appendCodePoint(point);
      } else {
        if (out == null) out = new StringBuilder(text.length() + 16).append(text, 0, at);
        if (!crlf) out.append(escapedPoint(point));
      }
      at += Character.charCount(point);
    }
    return out == null ? text : out.toString();
  }

  private static boolean typedEscape(String text, int at, boolean part) {
    if (text.charAt(at) != '\\') return false;
    if (at + 1 == text.length()) return part;
    char next = text.charAt(at + 1);
    return next == 'u' || next == 'U';
  }

  private static String escapedPoint(int point) {
    return point > Character.MAX_VALUE
        ? String.format("\\u{%X}", point)
        : String.format("\\u%04X", point);
  }

  /// Combining marks belong to the most recent base. A rejected base ends that run, while a
  /// rejected mark leaves both the base and its remaining allowance intact.
  private static final class Visibility {
    private enum Base {
      NONE,
      LETTER_OR_DIGIT,
      SYMBOL
    }

    private final boolean prose;
    private final int markLimit;
    private Base base = Base.NONE;
    private int marks;

    Visibility(boolean prose) {
      this.prose = prose;
      markLimit = prose ? 2 : 1;
    }

    boolean keeps(int point, boolean forcedEscape) {
      if (forcedEscape) {
        base = Base.NONE;
        return false;
      }
      if (mark(point)) {
        if (!keepsMark(point)) return false;
        marks++;
        return true;
      }
      boolean keep = prose ? proseShows(point) : codeShows(point);
      base = keep ? baseOf(point) : Base.NONE;
      marks = 0;
      return keep;
    }

    private boolean keepsMark(int point) {
      return switch (base) {
        case LETTER_OR_DIGIT -> marks < markLimit && !blankMark(point);
        case SYMBOL -> prose && marks == 0 && point == VARIATION_EMOJI;
        case NONE -> false;
      };
    }

    private static Base baseOf(int point) {
      if (Character.isLetterOrDigit(point)) return Base.LETTER_OR_DIGIT;
      int type = Character.getType(point);
      return type == Character.OTHER_SYMBOL || type == Character.MATH_SYMBOL
          ? Base.SYMBOL
          : Base.NONE;
    }
  }

  // The selector that asks for the colored form of a symbol, which prose keeps once on a symbol.
  private static final int VARIATION_EMOJI = "️".codePointAt(0);

  private static boolean mark(int point) {
    return switch (Character.getType(point)) {
      case Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK ->
          true;
      default -> false;
    };
  }

  /// A mark that is never kept: one that draws nothing, or a variation selector, which is filed as
  /// a mark and changes the letter before it without being seen.
  private static boolean blankMark(int point) {
    if (point <= Character.MAX_VALUE && BLANK_MARKS.indexOf(point) >= 0) return true;
    var block = Character.UnicodeBlock.of(point);
    return block == Character.UnicodeBlock.VARIATION_SELECTORS
        || block == Character.UnicodeBlock.VARIATION_SELECTORS_SUPPLEMENT
        || block == Character.UnicodeBlock.MONGOLIAN && !Character.isLetter(point);
  }

  private static boolean ascii(int point) {
    return point >= ' ' && point <= '~';
  }

  private static boolean codeShows(int point) {
    if (point == '\n' || point == '\t' || ascii(point)) return true;
    if (point < Character.MAX_VALUE && PLAIN_MARKS.indexOf(point) >= 0) return true;
    if (!Character.isLetterOrDigit(point) || blankLetter(point)) return false;
    return switch (Character.getDirectionality(point)) {
      // A letter that runs right to left reorders what is drawn around it.
      case Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC ->
          false;
      default -> true;
    };
  }

  private static boolean proseShows(int point) {
    if (point == '\n' || point == '\t' || ascii(point)) return true;
    if (blankLetter(point)) return false;
    return switch (Character.getType(point)) {
      case Character.CONTROL,
          Character.FORMAT,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR,
          Character.SPACE_SEPARATOR,
          Character.SURROGATE,
          Character.PRIVATE_USE,
          Character.UNASSIGNED ->
          false;
      default -> !drawsBlank(point);
    };
  }

  private static boolean blankLetter(int point) {
    return point <= Character.MAX_VALUE && BLANK_LETTERS.indexOf(point) >= 0;
  }

  /// Symbols that draw as an empty box or as nothing: the blank Braille pattern and the object
  /// replacement character.
  private static boolean drawsBlank(int point) {
    return point == "⠀".codePointAt(0) || point == "￼".codePointAt(0);
  }

  /// The text in code mode, so that a string made from this by accident is still safe to show.
  @Override
  public String toString() {
    return code();
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof AgentSaid said
        && raw.equals(said.raw)
        && moreCharacters == said.moreCharacters
        && moreLines == said.moreLines;
  }

  @Override
  public int hashCode() {
    return raw.hashCode() * 31 + moreCharacters;
  }
}
