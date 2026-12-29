package org.assemblyengine.studio.editor;

import java.util.Objects;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent.EventType;
import javax.swing.text.AbstractDocument.DefaultDocumentEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Document;
import javax.swing.text.JTextComponent;
import javax.swing.text.Position;
import javax.swing.text.Segment;
import javax.swing.undo.AbstractUndoableEdit;
import javax.swing.undo.UndoableEdit;
import org.jspecify.annotations.Nullable;

/// Shared history can restore the same source with new line elements. Store the text and offset so
/// replay uses the current document structure. The history cursor determines which exact revision
/// owns the offset. A live draft additionally needs Swing's original edit to restore its attributes
/// and positions, which cease to belong to the document when the draft is replaced.
final class SourceTextEdit extends AbstractUndoableEdit {
  static final class Composition {
    private final Position start;
    private final Position end;
    private boolean active = true;

    Composition(Position start, Position end) {
      this.start = start;
      this.end = end;
    }

    boolean isRange(int offset, int length) {
      return start.getOffset() == offset && length() == length;
    }

    int length() {
      return end.getOffset() - start.getOffset();
    }

    void finish() {
      active = false;
    }

    Text committedPart(Text change) {
      int startInChange = start.getOffset() - change.offset();
      int endInChange = end.getOffset() - change.offset();
      String text = change.value();
      int from = Math.clamp(startInChange, 0, text.length());
      int to = Math.clamp(endInChange, 0, text.length());
      if (from < to) text = text.substring(0, from) + text.substring(to);
      return new Text(change.offset() - Math.clamp(-startInChange, 0, length()), text);
    }
  }

  record Text(int offset, String value) {
    private boolean fits(int length, boolean insert) {
      return offset >= 0 && offset <= length && (insert || value.length() <= length - offset);
    }
  }

  record Change(Text original, Text committed, @Nullable Composition composition) {
    Change(int offset, String value, @Nullable Composition composition) {
      this(new Text(offset, value), composition);
    }

    private Change(Text original, @Nullable Composition composition) {
      this(
          original,
          composition == null ? original : composition.committedPart(original),
          composition);
    }
  }

  private record DraftEdit(Composition composition, UndoableEdit swingEdit, Text original) {}

  private final JTextComponent area;
  private final Document document;
  private final EventType type;
  private final Text committed;
  private @Nullable DraftEdit draft;

  SourceTextEdit(JTextComponent area, DefaultDocumentEvent event, Change change) {
    this.area = area;
    document = event.getDocument();
    type = event.getType();
    committed = change.committed();
    if (committed.value().length() != change.original().value().length()) {
      // Only a composition makes the committed part differ from the original.
      draft = new DraftEdit(Objects.requireNonNull(change.composition()), event, change.original());
    }
  }

  @Override
  public void undo() {
    super.undo();
    apply(false);
  }

  @Override
  public void redo() {
    super.redo();
    apply(true);
  }

  @Override
  public void die() {
    if (draft != null) draft.swingEdit().die();
    super.die();
  }

  boolean releaseFinishedDraft() {
    if (draft != null && !draft.composition().active) {
      draft.swingEdit().die();
      draft = null;
    }
    return draft == null && isDraftOnly();
  }

  boolean isDraftOnly() {
    return committed.value().isEmpty();
  }

  boolean isSingleNewline() {
    return type == EventType.INSERT && "\n".equals(text().value());
  }

  private boolean inserts(boolean redo) {
    return redo == (type == EventType.INSERT);
  }

  /// The draft while its composition is still open, which this edit stands for until then.
  private @Nullable DraftEdit liveDraft() {
    return draft != null && draft.composition().active ? draft : null;
  }

  private Text text() {
    var draft = liveDraft();
    return draft != null ? draft.original() : committed;
  }

  boolean canReplay(boolean redo, boolean composing) {
    if (document != area.getDocument()) return false;
    var draft = liveDraft();
    if (draft != null) return redo ? draft.swingEdit().canRedo() : draft.swingEdit().canUndo();
    // Let the input method finish the draft. Asking it to end here can commit new typing and
    // change the very history target the builder selected.
    return !composing || isDraftOnly();
  }

  boolean matchesCurrentSource(boolean redo) {
    Text change = text();
    boolean insert = inserts(redo);
    if (change.value().isEmpty()) return true;
    if (!change.fits(document.getLength(), insert)) return false;
    if (insert) return true;
    var current = new Segment();
    try {
      document.getText(change.offset(), change.value().length(), current);
      return change.value().contentEquals(current);
    } catch (BadLocationException invalidHistory) {
      return false;
    }
  }

  boolean preview(StringBuilder source, boolean redo) {
    Text change = text();
    boolean insert = inserts(redo);
    if (change.value().isEmpty()) return true;
    if (!change.fits(source.length(), insert)) return false;
    int offset = change.offset();
    int length = change.value().length();
    if (insert) source.insert(offset, change.value());
    else {
      if (!change.value().contentEquals(source.subSequence(offset, offset + length))) return false;
      source.delete(offset, offset + length);
    }
    return true;
  }

  private void apply(boolean redo) {
    var draft = liveDraft();
    if (draft != null) {
      if (redo) draft.swingEdit().redo();
      else draft.swingEdit().undo();
      return;
    }
    if (isDraftOnly()) return;
    boolean insert = inserts(redo);
    int offset = committed.offset();
    String text = committed.value();
    try {
      if (insert) document.insertString(offset, text, null);
      else document.remove(offset, text.length());
    } catch (BadLocationException invalidHistory) {
      throw new IllegalStateException(
          "The source edit is outside the current document.", invalidHistory);
    }
    moveCaret(offset + (insert ? text.length() : 0));
  }

  private void moveCaret(int position) {
    // A normal document event follows the selection. Undo and Redo place it at the edit.
    if (area.getCaret() instanceof DefaultCaret caret
        && (caret.getUpdatePolicy() == DefaultCaret.ALWAYS_UPDATE
            || caret.getUpdatePolicy() == DefaultCaret.UPDATE_WHEN_ON_EDT
                && SwingUtilities.isEventDispatchThread())) caret.setDot(position);
  }
}
