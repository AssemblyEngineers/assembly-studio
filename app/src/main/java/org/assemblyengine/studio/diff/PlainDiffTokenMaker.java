package org.assemblyengine.studio.diff;

import javax.swing.text.Segment;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMakerBase;
import org.jspecify.annotations.Nullable;

/// The diff's token maker for files with no syntax coloring, which leaves each line as plain text.
public final class PlainDiffTokenMaker extends DiffTokenMaker {
  /// The syntax style name that selects this maker in an RSyntaxTextArea.
  static final String STYLE = "text/plain-diff";

  /// Makes the maker the text area asks for by its style name.
  public PlainDiffTokenMaker() {
    super(new Plain());
  }

  /// One identifier token for the whole line.
  private static final class Plain extends TokenMakerBase {
    @Override
    public String @Nullable [] getLineCommentStartAndEnd(int languageIndex) {
      return null;
    }

    @Override
    public Token getTokenList(Segment text, int initialTokenType, int startOffset) {
      resetTokenList();
      if (text.count > 0) {
        addToken(text, text.offset, text.offset + text.count - 1, Token.IDENTIFIER, startOffset);
      }
      addNullToken();
      return firstToken;
    }
  }
}
