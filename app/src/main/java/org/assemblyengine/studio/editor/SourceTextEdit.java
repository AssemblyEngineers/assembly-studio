package org.assemblyengine.studio.editor;

import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Document;
import javax.swing.text.Element;
import javax.swing.text.JTextComponent;
import javax.swing.text.Segment;
import javax.swing.undo.AbstractUndoableEdit;

/// Shared history can restore the same source with new line elements. Store the text and offset so
/// replay uses the current document structure. The history cursor determines which exact revision
/// owns the offset. RSyntax uses the event to group typing at newline boundaries.
final class SourceTextEdit extends AbstractUndoableEdit implements DocumentEvent {
  private final JTextComponent area;
  private final Document document;
  private final int offset;
  private final EventType type;
  private final String text;

  SourceTextEdit(JTextComponent area, DocumentEvent event, String text) {
    this.area = area;
    document = event.getDocument();
    offset = event.getOffset();
    type = event.getType();
    this.text = text;
  }

  @Override
  public void undo() {
    super.undo();
    apply(type == EventType.REMOVE);
  }

  @Override
  public void redo() {
    super.redo();
    apply(type == EventType.INSERT);
  }

  private void apply(boolean insert) {
    try {
      if (insert) document.insertString(offset, text, null);
      else remove();
    } catch (BadLocationException invalidHistory) {
      throw new IllegalStateException(
          "The source edit is outside the current document.", invalidHistory);
    }
    moveCaret(offset + (insert ? text.length() : 0));
  }

  private void remove() throws BadLocationException {
    var current = new Segment();
    document.getText(offset, text.length(), current);
    if (!text.contentEquals(current))
      throw new IllegalStateException("The source edit does not match the current document.");
    document.remove(offset, text.length());
  }

  private void moveCaret(int position) {
    // A normal document event follows the selection. Undo and Redo place it at the edit.
    if (area.getCaret() instanceof DefaultCaret caret
        && (caret.getUpdatePolicy() == DefaultCaret.ALWAYS_UPDATE
            || caret.getUpdatePolicy() == DefaultCaret.UPDATE_WHEN_ON_EDT
                && SwingUtilities.isEventDispatchThread())) caret.setDot(position);
  }

  @Override
  public int getOffset() {
    return offset;
  }

  @Override
  public int getLength() {
    return text.length();
  }

  @Override
  public Document getDocument() {
    return document;
  }

  @Override
  public EventType getType() {
    return type;
  }

  @Override
  public ElementChange getChange(Element element) {
    return null;
  }
}
