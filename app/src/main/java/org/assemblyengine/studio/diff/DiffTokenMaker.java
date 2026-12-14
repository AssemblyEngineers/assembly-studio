package org.assemblyengine.studio.diff;

import javax.swing.text.Segment;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMakerBase;

/// Colors the lines of a diff: the notes the view puts between its rows in the muted note color,
/// and every other line as the file's own language would.
///
/// A note, such as the count of unchanged lines a fold hides, starts with [#NOTE_MARK]. A diff
/// holds one language at a time, so the language's maker comes from a subclass.
public abstract class DiffTokenMaker extends TokenMakerBase {
  /// The character a note line starts with.
  static final char NOTE_MARK = '…';

  /// The token type a note line has, which the view colors as muted text.
  static final int NOTE_TOKEN = Token.COMMENT_MULTILINE;

  private final TokenMakerBase language;

  DiffTokenMaker(TokenMakerBase language) {
    this.language = language;
  }

  @Override
  public String[] getLineCommentStartAndEnd(int languageIndex) {
    return language.getLineCommentStartAndEnd(languageIndex);
  }

  @Override
  public Token getTokenList(Segment text, int initialTokenType, int startOffset) {
    if (text.count > 0 && text.array[text.offset] == NOTE_MARK) {
      resetTokenList();
      addToken(text, text.offset, text.offset + text.count - 1, NOTE_TOKEN, startOffset);
      addNullToken();
      return firstToken;
    }
    return language.getTokenList(text, initialTokenType, startOffset);
  }
}
