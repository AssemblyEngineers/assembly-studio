package org.assemblyengine.studio.editor;

import javax.swing.text.Segment;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMakerBase;

/// Colors `.ae` source the way the design system's syntax tokens describe it.
///
/// A block type starts a line with no indent and its element name follows it; a name on an indented
/// line is a member. This is coloring only: what a name means comes from the language server.
///
/// Each line is scanned on its own, so a token never spans lines and the maker keeps no state
/// between calls.
public final class AeTokenMaker extends TokenMakerBase {
  /// The syntax style name that selects this maker in an RSyntaxTextArea.
  public static final String STYLE = "text/ae";

  /// The token type of a bare word standing as a value. Plain diffs use `IDENTIFIER`, so a word
  /// gets a type of its own.
  public static final int WORD = Token.DATA_TYPE;

  private static final char COMMENT_START = '#';
  private static final char QUOTE = '"';

  @Override
  public String[] getLineCommentStartAndEnd(int languageIndex) {
    return new String[] {"# ", null};
  }

  // A { that ends a line opens a block, so Enter indents the next line a level more, and a } typed
  // on a line of its own goes back to the level of the line that opened its block, as in other
  // code editors. Before, Enter only copied the line above, and a } stayed at the inner level.
  @Override
  public boolean getCurlyBracesDenoteCodeBlocks(int languageIndex) {
    return true;
  }

  // The } finds its { through these pairs. RSyntaxTextArea's default has none.
  @Override
  public String getBracketPairs() {
    return "{}[]";
  }

  @Override
  public boolean getShouldIndentNextLineAfter(Token token) {
    return token != null && token.isSingleChar(Token.SEPARATOR, '{');
  }

  @Override
  public Token getTokenList(Segment text, int initialTokenType, int startOffset) {
    resetTokenList();

    char[] chars = text.array;
    int end = text.offset + text.count;
    // Converts an index into the segment's array to an offset in the document.
    int documentShift = startOffset - text.offset;
    boolean blockLine = text.count > 0 && !isIndent(chars[text.offset]);
    int words = 0;

    int i = text.offset;
    while (i < end) {
      int start = i;
      char c = chars[i];
      int type;

      if (isIndent(c)) {
        i = endOfIndent(chars, i, end);
        type = Token.WHITESPACE;
      } else if (c == COMMENT_START) {
        i = end;
        type = Token.COMMENT_EOL;
      } else if (c == QUOTE) {
        i = endOfString(chars, i, end);
        type = Token.LITERAL_STRING_DOUBLE_QUOTE;
      } else if (c == '-' || Character.isDigit(c)) {
        i = endOfNumber(chars, i, end);
        type = Token.LITERAL_NUMBER_DECIMAL_INT;
      } else if (Character.isLetter(c) || c == '_') {
        i = endOfWord(chars, i, end);
        type = wordType(blockLine, words, isMemberName(chars, i, end));
        words++;
      } else {
        i++;
        type = Token.SEPARATOR;
      }

      addToken(text, start, i - 1, type, documentShift + start);
    }

    addNullToken();
    return firstToken;
  }

  /// The type of a word: on a block line the first word is the block type and the rest are element
  /// names. Elsewhere a word followed by `=` is a member, and any other is a value, a choice or an
  /// element name written bare, which takes the color of a name.
  private static int wordType(boolean blockLine, int wordIndex, boolean member) {
    if (blockLine) {
      return wordIndex == 0 ? Token.RESERVED_WORD : Token.FUNCTION;
    }
    return member ? Token.VARIABLE : WORD;
  }

  /// A member name is followed by `=` on its own line, which is how a bare word is told from one.
  private static boolean isMemberName(char[] chars, int afterWord, int end) {
    return endOfIndent(chars, afterWord, end) < end
        && chars[endOfIndent(chars, afterWord, end)] == '=';
  }

  private static boolean isIndent(char c) {
    return c == ' ' || c == '\t';
  }

  private static int endOfIndent(char[] chars, int from, int end) {
    int i = from;
    while (i < end && isIndent(chars[i])) {
      i++;
    }
    return i;
  }

  /// Ends after the closing quote, or at the end of the line for a string left open.
  private static int endOfString(char[] chars, int openQuote, int end) {
    int i = openQuote + 1;
    while (i < end && chars[i] != QUOTE) {
      i++;
    }
    return i < end ? i + 1 : i;
  }

  /// Ends after the digits, where a leading minus sign counts as part of the number.
  private static int endOfNumber(char[] chars, int from, int end) {
    int i = from + 1;
    while (i < end && Character.isDigit(chars[i])) {
      i++;
    }
    return i;
  }

  private static int endOfWord(char[] chars, int from, int end) {
    int i = from;
    while (i < end && (Character.isLetterOrDigit(chars[i]) || chars[i] == '_')) {
      i++;
    }
    return i;
  }
}
