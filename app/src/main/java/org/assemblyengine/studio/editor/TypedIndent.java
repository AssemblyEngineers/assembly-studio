package org.assemblyengine.studio.editor;

import java.awt.event.ActionEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultEditorKit;
import org.fife.ui.rtextarea.RTextArea;

/// Indentation typed at the start of a line that Enter has just indented takes the place of what
/// Enter added.
///
/// Enter starts the new line with the indentation of the line before. A builder who types the
/// indentation as well, as anyone does who types a block the way it is written in the docs, got
/// both: a block typed with two spaces a level came out at four and then six, and only Check
/// formatting caught it. So, as in other code editors that keep the indentation a line was typed
/// with, a space typed while the new line holds only the indentation Enter added replaces it. The
/// builder who does not type indentation keeps it, and Tab still adds a level, since a Tab is a
/// request for one more.
final class TypedIndent {
  private final RTextArea area;
  // Where the indentation Enter added starts and ends, while the line holds only that and the caret
  // is still after it. Null at any other time.
  private int start = -1;
  private int end = -1;
  private boolean replacing;

  private TypedIndent(RTextArea area) {
    this.area = area;
  }

  static void install(RTextArea area) {
    new TypedIndent(area).attach();
  }

  private void attach() {
    // The area's own map, so other editors keep the action the look and feel shares.
    var map = area.getActionMap();
    Action enter = map.get(DefaultEditorKit.insertBreakAction);
    if (enter == null) return;
    map.put(
        DefaultEditorKit.insertBreakAction,
        new AbstractAction() {
          @Override
          public void actionPerformed(ActionEvent event) {
            forget();
            enter.actionPerformed(event);
            remember();
          }

          @Override
          public boolean isEnabled() {
            return enter.isEnabled();
          }
        });
    area.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                if (!replacing) forget();
              }

              public void removeUpdate(DocumentEvent event) {
                if (!replacing) forget();
              }

              public void changedUpdate(DocumentEvent event) {}
            });
    area.addCaretListener(event -> {
      if (!replacing && event.getDot() != end) forget();
    });
    area.addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyTyped(KeyEvent event) {
            if (event.getKeyChar() != ' '
                || event.getModifiersEx() != 0
                || end < 0
                || !area.isEditable()
                || !area.isEnabled()
                || area.getSelectionStart() != area.getSelectionEnd()
                || area.getCaretPosition() != end) return;
            event.consume();
            replacing = true;
            area.beginAtomicEdit();
            try {
              area.replaceRange(" ", start, end);
            } finally {
              area.endAtomicEdit();
              replacing = false;
              forget();
            }
          }
        });
  }

  /// Notes the indentation Enter just added, if the caret ends a line that holds only that.
  private void remember() {
    try {
      int caret = area.getCaretPosition();
      int lineStart = area.getLineStartOffset(area.getLineOfOffset(caret));
      if (caret == lineStart) return;
      var indent = area.getText(lineStart, caret - lineStart);
      if (!indent.isBlank()) return;
      start = lineStart;
      end = caret;
    } catch (BadLocationException outside) {
      forget();
    }
  }

  private void forget() {
    start = -1;
    end = -1;
  }
}
