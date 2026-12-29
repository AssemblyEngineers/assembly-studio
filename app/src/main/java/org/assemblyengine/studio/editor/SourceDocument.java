package org.assemblyengine.studio.editor;

import javax.swing.event.DocumentEvent;
import javax.swing.event.UndoableEditEvent;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.StyleConstants;
import org.assemblyengine.studio.editor.SourceTextEdit.Composition;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.jspecify.annotations.Nullable;

/// Captures the source Swing removes before its undo event arrives and tracks the live input draft.
final class SourceDocument extends RSyntaxDocument {
  private boolean updatingComposition;
  private boolean captureRemoval = true;
  private @Nullable Composition composition;
  private @Nullable DefaultDocumentEvent composedRemoval;
  private SourceTextEdit.@Nullable Change removedText;

  SourceDocument() {
    super(SyntaxConstants.SYNTAX_STYLE_NONE);
  }

  @Nullable Composition composition() {
    return composition;
  }

  boolean isComposing() {
    return updatingComposition || composition != null;
  }

  // Swing can save and restore composed text within an input method event.
  boolean setUpdatingComposition(boolean updating) {
    boolean previous = updatingComposition;
    updatingComposition = updating;
    return previous;
  }

  void withoutRemovalCapture(Runnable write) {
    boolean previous = captureRemoval;
    // Restores can replace entire buffers. No history entry needs a copy of that removal.
    captureRemoval = false;
    try {
      write.run();
    } finally {
      captureRemoval = previous;
    }
  }

  @Override
  protected void insertUpdate(DefaultDocumentEvent event, AttributeSet attributes) {
    super.insertUpdate(event, attributes);
    if (updatingComposition
        && attributes != null
        && attributes.isDefined(StyleConstants.ComposedTextAttribute)) {
      finishComposition();
      // Use the same positions as Swing, even if a deletion collapses the range or removes
      // its element attributes. A native undo restores those positions with the text.
      try {
        int start = event.getOffset();
        composition =
            new Composition(createPosition(start), createPosition(start + event.getLength()));
      } catch (BadLocationException invalidEvent) {
        throw new IllegalStateException(invalidEvent);
      }
    }
  }

  @Override
  protected void removeUpdate(DefaultDocumentEvent event) {
    boolean startsComposed = startsInComposedText(event.getOffset());
    boolean replacingDraft =
        updatingComposition
            && composition != null
            && composition.isRange(event.getOffset(), event.getLength());
    if (replacingDraft) finishComposition();
    // Swing checks only the first character. When a real edit starts in composed text, it
    // drops the undo event for the entire removal, including any committed source it removed.
    if (startsComposed && !updatingComposition) composedRemoval = event;
    // The undo event arrives after the text has already been removed.
    removedText =
        captureRemoval && !replacingDraft && !(startsComposed && updatingComposition)
            ? snapshot(event)
            : null;
    super.removeUpdate(event);
  }

  private boolean startsInComposedText(int offset) {
    Element leaf = getDefaultRootElement();
    while (!leaf.isLeaf()) leaf = leaf.getElement(leaf.getElementIndex(offset));
    return leaf.getAttributes().isDefined(StyleConstants.ComposedTextAttribute);
  }

  void finishEmptyComposition() {
    if (composition != null && composition.length() == 0) finishComposition();
  }

  private void finishComposition() {
    if (composition != null) composition.finish();
    composition = null;
  }

  @Override
  protected void fireRemoveUpdate(DocumentEvent event) {
    // Undo and redo also notify document listeners; match only the original removal.
    var missing = event == composedRemoval ? composedRemoval : null;
    if (missing != null) composedRemoval = null;
    super.fireRemoveUpdate(event);
    if (missing != null) fireUndoableEditUpdate(new UndoableEditEvent(this, missing));
  }

  @Override
  protected void fireUndoableEditUpdate(UndoableEditEvent event) {
    try {
      super.fireUndoableEditUpdate(event);
    } finally {
      removedText = null;
    }
  }

  SourceTextEdit.@Nullable Change changedText(DocumentEvent event) {
    return event.getType() == DocumentEvent.EventType.REMOVE ? removedText : snapshot(event);
  }

  private SourceTextEdit.Change snapshot(DocumentEvent event) {
    try {
      int offset = event.getOffset();
      return new SourceTextEdit.Change(offset, getText(offset, event.getLength()), composition);
    } catch (BadLocationException invalidEvent) {
      throw new IllegalStateException(invalidEvent);
    }
  }
}
