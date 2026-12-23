package org.assemblyengine.studio.contracts;

/// The lines of a file's text as the Engine counts them in the positions it sends: a line ends at a
/// line feed, a carriage return and line feed, or a carriage return alone, which are the line ends
/// of the language server protocol. Anything that turns one of those positions into an offset
/// counts here, so that what a review shows is what an edit changes.
public final class SourceLines {
  private SourceLines() {}

  /// The offset of a zero-based line and a character counted in UTF-16 units, or -1 when the line
  /// or the character is not in the text or the position is inside a surrogate pair.
  public static int offset(String text, long line, long character) {
    if (line < 0 || character < 0 || character > text.length()) return -1;
    int start = 0;
    for (long i = 0; i < line; i++) {
      int end = end(text, start);
      if (end == text.length()) return -1;
      start = end + (text.startsWith("\r\n", end) ? 2 : 1);
    }
    int end = end(text, start);
    if (character > end - start) return -1;
    int result = start + (int) character;
    if (result > start
        && result < end
        && Character.isHighSurrogate(text.charAt(result - 1))
        && Character.isLowSurrogate(text.charAt(result))) return -1;
    return result;
  }

  /// Whether the next line starts right after the character at `index`. A carriage return before a
  /// line feed is not the last of its line.
  public static boolean endsLine(String text, int index) {
    char at = text.charAt(index);
    return at == '\n' || at == '\r' && !text.startsWith("\n", index + 1);
  }

  /// Where the line holding `from` ends: at its line break, or at the end of the text.
  private static int end(String text, int from) {
    int at = from;
    while (at < text.length() && text.charAt(at) != '\n' && text.charAt(at) != '\r') at++;
    return at;
  }
}
