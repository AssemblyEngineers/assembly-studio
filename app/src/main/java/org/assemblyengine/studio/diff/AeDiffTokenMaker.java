package org.assemblyengine.studio.diff;

import org.assemblyengine.studio.editor.AeTokenMaker;

/// The diff's token maker for `.ae` files, which colors a line as the editor does.
public final class AeDiffTokenMaker extends DiffTokenMaker {
  /// The syntax style name that selects this maker in an RSyntaxTextArea.
  static final String STYLE = "text/ae-diff";

  /// Makes the maker the text area asks for by its style name.
  public AeDiffTokenMaker() {
    super(new AeTokenMaker());
  }
}
