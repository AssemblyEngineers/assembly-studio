package org.assemblyengine.studio.editor;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Cursor;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.InputMethodEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.UndoableEditEvent;
import javax.swing.text.AbstractDocument.DefaultDocumentEvent;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultEditorKit;
import javax.swing.text.Document;
import javax.swing.text.EditorKit;
import javax.swing.text.Element;
import javax.swing.text.JTextComponent;
import javax.swing.text.Position;
import javax.swing.text.Segment;
import javax.swing.text.StyleConstants;
import javax.swing.text.TabExpander;
import javax.swing.text.View;
import javax.swing.undo.AbstractUndoableEdit;
import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoableEdit;
import org.assemblyengine.studio.editor.AeEditor.AcceptanceMark;
import org.assemblyengine.studio.editor.AeEditor.DraftMark;
import org.assemblyengine.studio.editor.AeEditor.FindingMark;
import org.assemblyengine.studio.editor.SourceTextEdit.Composition;
import org.assemblyengine.studio.theme.StudioTheme;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaEditorKit;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaUI;
import org.fife.ui.rsyntaxtextarea.RSyntaxUtilities;
import org.fife.ui.rsyntaxtextarea.SyntaxView;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenPainter;
import org.fife.ui.rsyntaxtextarea.WrappedSyntaxView;
import org.fife.ui.rtextarea.IconRowHeader;
import org.fife.ui.rtextarea.LineNumberList;
import org.fife.ui.rtextarea.RTextArea;
import org.fife.ui.rtextarea.RTextAreaUI;
import org.fife.ui.rtextarea.RUndoManager;

/// Keeps a single component between two source lines without inserting text or splitting the
/// buffer.
class InlineSourceArea extends OffscreenTextArea {
  private static final String CLOSE_CARD = "finding.close";
  // Leading whitespace is read this far at most; a deeper indent is capped at half a row anyway.
  private static final int MAX_INDENT_COLUMNS = 256;
  private static final EditorKit EDITOR_KIT =
      new RSyntaxTextAreaEditorKit() {
        @Override
        public IconRowHeader createIconRowHeader(RTextArea text) {
          return new SourceMarks((InlineSourceArea) text);
        }

        @Override
        public LineNumberList createLineNumberList(RTextArea area) {
          return new GapLineNumbers((InlineSourceArea) area);
        }
      };

  private final int sourceRightInset = getRightHandSideCorrection();
  private Map<Integer, FindingMark> findingMarks = Map.of();
  private java.util.List<JLabel> accessibleMarks;
  private JComponent card;
  private Position anchor;
  private int cardHeight;
  private Runnable layoutChanged = () -> {};
  private BiFunction<Integer, Point, JPopupMenu> contextMenu;

  FindingMark findingMarkAt(int line) {
    return findingMarks.get(line);
  }

  void contextMenu(BiFunction<Integer, Point, JPopupMenu> contextMenu) {
    this.contextMenu = contextMenu;
  }

  JPopupMenu prepareContextMenu(Point point) {
    int offset = viewToModel2D(point);
    if (offset < 0 || contextMenu == null) return null;
    int character = characterAt(point);
    if (character < getSelectionStart() || character >= getSelectionEnd()) setCaretPosition(offset);
    return contextMenu.apply(character < 0 ? offset : character, point);
  }

  /// Unlike viewToModel2D, this does not snap blank space to the nearest character or line.
  int characterAt(Point point) {
    int offset = viewToModel2D(point);
    if (offset < 0) return -1;
    try {
      var caret = modelToView2D(offset);
      if (caret == null || point.y < caret.getY() || point.y >= caret.getMaxY()) return -1;
      if (point.x < caret.getX()) {
        if (offset == 0) return -1;
        var previous = modelToView2D(offset - 1);
        return previous != null && previous.getY() == caret.getY() && point.x >= previous.getX()
            ? offset - 1
            : -1;
      }
      if (offset == getDocument().getLength()) return -1;
      var next = modelToView2D(offset + 1);
      if (next == null) return -1;
      double right =
          next.getY() == caret.getY() ? next.getX() : wrappedCharacterRight(offset, caret);
      return point.x < right ? offset : -1;
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private double wrappedCharacterRight(int offset, Rectangle2D caret) {
    // The next caret belongs to another row, so use this character's width instead.
    var token = modelToToken(offset);
    if (token == null) return caret.getX();
    return caret.getX()
        + getFontMetricsForTokenType(token.getType())
            .charWidth(token.charAt(offset - token.getOffset()));
  }

  void onGapChanged(Runnable listener) {
    layoutChanged = listener;
  }

  boolean hasCard() {
    return card != null;
  }

  InlineSourceArea(String text) {
    super(text);
    // The library's shared undo actions replace their titles as the undo history changes.
    // Studio owns the menu and its stable action names.
    setPopupMenu(null);
    setLayout(null);
    getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), CLOSE_CARD);
    // The library binds Home and End to the ends of the whole document on macOS, so End on a
    // line put the text after the file's last brace. They move along the line, as in other code
    // editors there; the library's line start is smart, first to the indent and then column 0.
    // Command with the arrows keeps the library's macOS meaning: the line with Left and Right,
    // the document with Up and Down.
    var keys = getInputMap(WHEN_FOCUSED);
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_HOME, 0), DefaultEditorKit.beginLineAction);
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_END, 0), DefaultEditorKit.endLineAction);
    keys.put(
        KeyStroke.getKeyStroke(KeyEvent.VK_HOME, InputEvent.SHIFT_DOWN_MASK),
        DefaultEditorKit.selectionBeginLineAction);
    keys.put(
        KeyStroke.getKeyStroke(KeyEvent.VK_END, InputEvent.SHIFT_DOWN_MASK),
        DefaultEditorKit.selectionEndLineAction);
    getActionMap()
        .put(
            CLOSE_CARD,
            new AbstractAction() {
              @Override
              public boolean isEnabled() {
                return gapHeight() != 0;
              }

              @Override
              public void actionPerformed(ActionEvent event) {
                closeCard();
              }
            });
  }

  /// Brings the caret into view from the start of its line while the caret is in the line's
  /// indentation.
  ///
  /// The caret asks for its own thin rectangle, and the view scrolls only as far as that. After a
  /// line wider than the editor had scrolled it right, the caret back in a line's indentation, as
  /// after Enter or a `}` that goes back a level, stopped the view a column or two short of the
  /// left edge, and every line lost its first characters until the builder scrolled by hand.
  @Override
  public void scrollRectToVisible(Rectangle wanted) {
    var port = SwingUtilities.getAncestorOfClass(javax.swing.JViewport.class, this);
    if (port instanceof javax.swing.JViewport viewport
        && wanted.x > 0
        && wanted.x + wanted.width <= viewport.getExtentSize().width
        && caretInIndentation(wanted))
      wanted = new Rectangle(0, wanted.y, wanted.x + wanted.width, wanted.height);
    super.scrollRectToVisible(wanted);
  }

  /// Whether `wanted` is the caret's own rectangle and the caret is at or within the whitespace
  /// that starts its line.
  private boolean caretInIndentation(Rectangle wanted) {
    try {
      int caret = getCaretPosition();
      int start = getLineStartOffset(getLineOfOffset(caret));
      if (!getText(start, caret - start).isBlank()) return false;
      var at = modelToView2D(caret);
      return at != null && Math.abs(at.getX() - wanted.x) < 1;
    } catch (BadLocationException outside) {
      return false;
    }
  }

  @Override
  protected Document createDefaultModel() {
    return new SourceDocument();
  }

  @Override
  protected void processInputMethodEvent(InputMethodEvent event) {
    var document = (SourceDocument) getDocument();
    if (event.getID() != InputMethodEvent.INPUT_METHOD_TEXT_CHANGED
        || event.isConsumed()
        || !isEditable()) {
      super.processInputMethodEvent(event);
      return;
    }
    var previousDraft = document.composition;
    var text = event.getText();
    if (previousDraft != null
        || text != null
            && text.getEndIndex() - text.getBeginIndex() > event.getCommittedCharacterCount()) {
      linkedUndo().sealTyping();
    }
    boolean wasUpdating = document.updatingComposition;
    document.updatingComposition = true;
    try {
      document.finishEmptyComposition();
      super.processInputMethodEvent(event);
    } finally {
      document.updatingComposition = wasUpdating;
      if (previousDraft != null && previousDraft != document.composition) {
        linkedUndo().releaseFinishedDrafts();
      }
    }
  }

  @Override
  protected boolean saveComposedText(int position) {
    var document = (SourceDocument) getDocument();
    boolean wasUpdating = document.updatingComposition;
    document.updatingComposition = true;
    try {
      return super.saveComposedText(position);
    } finally {
      document.updatingComposition = wasUpdating;
    }
  }

  @Override
  protected void restoreComposedText() {
    var document = (SourceDocument) getDocument();
    boolean wasUpdating = document.updatingComposition;
    document.updatingComposition = true;
    try {
      super.restoreComposedText();
    } finally {
      document.updatingComposition = wasUpdating;
      linkedUndo().releaseFinishedDrafts();
    }
  }

  private static final class SourceDocument extends RSyntaxDocument {
    private boolean updatingComposition;
    private boolean captureRemoval = true;
    private Composition composition;
    private DefaultDocumentEvent composedRemoval;
    private SourceTextEdit.Change removedText;

    SourceDocument() {
      super(SYNTAX_STYLE_NONE);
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

    SourceTextEdit.Change changedText(DocumentEvent event) {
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

  @Override
  protected RUndoManager createUndoManager() {
    return new LinkedUndo(this);
  }

  LinkedUndo linkedUndo() {
    return (LinkedUndo) getUndoManager();
  }

  /// Keep text changes in the editor's normal chronological undo history, but let the workspace
  /// move the files before advancing any of the affected editors' undo cursors.
  static final class LinkedUndo extends RUndoManager {
    private record Link(Object key, Consumer<Boolean> replay) {}

    private final InlineSourceArea area;
    private boolean suppress;
    private Group typing;
    private int lastCaret;
    private int atomicDepth;
    private WeakReference<Admission> pendingAdmission = new WeakReference<>(null);
    Runnable typed = () -> {};

    private static final class Step extends AbstractUndoableEdit {
      private final Link link;
      private final String name;

      Step(Object key, String name, Consumer<Boolean> replay) {
        link = new Link(key, replay);
        this.name = name;
      }

      @Override
      public String getPresentationName() {
        return name;
      }
    }

    // Swing advances its cursor before invoking a compound edit. Own the group's members so
    // we can check their offsets in replay order before changing either the cursor or the text.
    private static final class Group extends CompoundEdit {
      @Override
      public boolean isInProgress() {
        // Open typing is immediately undoable. Replay seals it before calling Swing.
        return false;
      }

      boolean canReplay(InlineSourceArea area, boolean redo, boolean composing) {
        if (redo ? !canRedo() : !canUndo()) return false;
        if (edits.size() == 1) {
          var edit = edits.getFirst();
          return canReplay(edit, redo, composing)
              && (!(edit instanceof SourceTextEdit text) || text.matchesCurrentSource(redo));
        }
        var preview = new StringBuilder(area.getText());
        for (var edit : redo ? edits : edits.reversed()) {
          if (!canReplay(edit, redo, composing)) return false;
          if (edit instanceof SourceTextEdit text && !text.preview(preview, redo)) return false;
        }
        return true;
      }

      private static boolean canReplay(UndoableEdit edit, boolean redo, boolean composing) {
        if (redo ? !edit.canRedo() : !edit.canUndo()) return false;
        return !(edit instanceof SourceTextEdit text) || text.canReplay(redo, composing);
      }

      boolean releaseFinishedDrafts() {
        boolean empty = true;
        for (var edit : edits) {
          if (!(edit instanceof SourceTextEdit text) || !text.releaseFinishedDraft()) empty = false;
        }
        return empty;
      }
    }

    LinkedUndo(InlineSourceArea area) {
      super(area);
      this.area = area;
    }

    void append(Object key, String name, Consumer<Boolean> replay) {
      var next = linkAt(true);
      if (composing() && next != null && next.key().equals(key)) {
        // Text-only workspace replay can publish a link that was hidden from the Redo check.
        // Advance that link in place so publication keeps the following redo history intact.
        complete(true);
        return;
      }
      sealTyping();
      super.addEdit(new Step(key, name, replay));
      updateActions();
    }

    private void sealTyping() {
      if (typing == null || atomicDepth != 0) return;
      typing.end();
      typing = null;
    }

    @Override
    public void beginInternalAtomicEdit() {
      if (!isEnabled()) return;
      sealTyping();
      atomicDepth++;
    }

    @Override
    public void endInternalAtomicEdit() {
      if (atomicDepth == 0 || --atomicDepth != 0 || typing == null) return;
      var group = typing;
      sealTyping();
      if (!group.releaseFinishedDrafts()) super.addEdit(group);
      updateActions();
    }

    private void record(UndoableEdit edit) {
      int caret = area.getCaretPosition();
      boolean newline = edit instanceof SourceTextEdit text && text.isSingleNewline();
      if (newline || Math.abs(caret - lastCaret) > 1) sealTyping();
      lastCaret = caret;
      if (typing == null) {
        typing = new Group();
        typing.addEdit(edit);
        if (atomicDepth == 0) {
          super.addEdit(typing);
          updateActions();
        }
      } else typing.addEdit(edit);
      if (newline) sealTyping();
    }

    private void releaseFinishedDrafts() {
      for (int i = edits.size() - 1; i >= 0; i--) {
        if (edits.get(i) instanceof Group group && group.releaseFinishedDrafts()) trimEdits(i, i);
      }
      updateActions();
    }

    record Boundary(
        WeakReference<LinkedUndo> owner, WeakReference<UndoableEdit> preceding, boolean empty)
        implements DraftMark {}

    // A Keep runs alone. Track its insertion point through branch changes and history eviction
    // without holding on to an edit or the text it can restore.
    static final class Admission implements AcceptanceMark {
      private int position;
      private int redoEnd;

      Admission(int position, int redoEnd) {
        this.position = position;
        this.redoEnd = redoEnd;
      }

      void trimmed(int from, int to) {
        position = afterTrim(position, from, to);
        redoEnd = afterTrim(redoEnd, from, to);
      }

      private static int afterTrim(int position, int from, int to) {
        return position - Math.max(0, Math.min(position, to + 1) - from);
      }
    }

    DraftMark boundary() {
      sealTyping();
      var preceding = editToBeUndone();
      return new Boundary(
          new WeakReference<>(this), new WeakReference<>(preceding), preceding == null);
    }

    AcceptanceMark admitAcceptance() {
      sealTyping();
      var admission = new Admission(cursor(), edits.size());
      pendingAdmission = new WeakReference<>(admission);
      return admission;
    }

    @Override
    protected void trimEdits(int from, int to) {
      var admission = pendingAdmission.get();
      if (admission != null) admission.trimmed(from, to);
      int open = typing == null ? -1 : edits.indexOf(typing);
      if (open >= 0 && open >= from && open <= to) typing = null;
      super.trimEdits(from, to);
    }

    @Override
    public void discardAllEdits() {
      var admission = pendingAdmission.get();
      if (admission != null) admission.trimmed(0, edits.size() - 1);
      super.discardAllEdits();
      typing = null;
      atomicDepth = 0;
    }

    /// Once a draft is accepted, its checkpoint owns the file changes. Native edits that
    /// implemented those changes must not also appear below the single acceptance step.
    List<Object> coalesceAfter(Object token) {
      int first = firstAfter(token);
      if (first < 0) return List.of();
      sealTyping();
      var shared = new ArrayList<Object>();
      trimHistory(first, edits.size(), shared);
      updateActions();
      return shared;
    }

    private int firstAfter(Object token) {
      if (!(token instanceof Boundary boundary) || boundary.owner().get() != this) return -1;
      if (boundary.empty()) return 0;
      int index = edits.lastIndexOf(boundary.preceding().get());
      return index < 0 ? -1 : index + 1;
    }

    List<Object> publishAcceptance(
        Object key,
        String name,
        Consumer<Boolean> replay,
        DraftMark draft,
        AcceptanceMark admitted) {
      sealTyping();
      var admission = pendingAdmission.get();
      var step = new Step(key, name, replay);
      if (admission == null || admission != admitted) {
        // A tab opened since admission has the shared links it opened with, then its own
        // typing. None of that typing was part of the accepted revision.
        insertApplied(firstNativeEdit(), step);
        updateActions();
        return List.of();
      }
      pendingAdmission.clear();
      int cursor = cursor();
      int boundary = Math.min(cursor, admission.position);
      var shared = new ArrayList<Object>();
      // As with a new edit, retire redo that already existed at admission. A redo created
      // while Keep was in flight can still restore the builder's later typing.
      trimHistory(Math.max(cursor, admission.position), admission.redoEnd, shared);
      int first = firstAfter(draft);
      if (first >= 0 && first < boundary) {
        trimHistory(first, boundary, shared);
        boundary = first;
      }
      insertApplied(boundary, step);
      updateActions();
      return shared;
    }

    private void trimHistory(int from, int to, List<Object> shared) {
      if (from >= to) return;
      for (int i = from; i < to; i++)
        if (edits.get(i) instanceof Step step) shared.add(step.link.key());
      trimEdits(from, to - 1);
    }

    private int cursor() {
      var next = editToBeRedone();
      return next == null ? edits.size() : edits.indexOf(next);
    }

    private int firstNativeEdit() {
      int position = 0;
      int cursor = cursor();
      while (position < cursor && edits.get(position) instanceof Step) position++;
      return position;
    }

    private void insertApplied(int position, Step step) {
      // Redo the text-free link at Swing's cursor to advance it without replaying typing or
      // dropping redo. Then move the link below the applied typing in the same history.
      int cursor = cursor();
      step.undo();
      edits.add(cursor, step);
      redoTo(step);
      Collections.rotate(edits.subList(position, cursor + 1), 1);
      trimForLimit();
    }

    void forget(Object key) {
      boolean removed = false;
      for (int i = edits.size() - 1; i >= 0; i--) {
        if (edits.get(i) instanceof Step step && step.link.key().equals(key)) {
          trimEdits(i, i);
          removed = true;
        }
      }
      if (removed) updateActions();
    }

    void withoutRecording(Runnable write) {
      var source = area.getDocument() instanceof SourceDocument document ? document : null;
      boolean wasCapturingRemoval = source != null && source.captureRemoval;
      boolean previous = suppress;
      suppress = true;
      // Restores can replace entire buffers. No history entry needs a copy of that removal.
      if (source != null) source.captureRemoval = false;
      try {
        write.run();
      } finally {
        if (source != null) source.captureRemoval = wasCapturingRemoval;
        suppress = previous;
      }
    }

    @Override
    public boolean addEdit(UndoableEdit edit) {
      return !suppress && super.addEdit(edit);
    }

    @Override
    public void undoableEditHappened(UndoableEditEvent event) {
      if (suppress || !isEnabled()) return;
      var edit = event.getEdit();
      if (edit instanceof DefaultDocumentEvent change
          && change.getDocument() instanceof SourceDocument source
          && change.getType() != DocumentEvent.EventType.CHANGE) {
        var text = source.changedText(change);
        if (text == null) return;
        edit = new SourceTextEdit(area, change, text);
      }
      record(edit);
      typed.run();
    }

    private Link linkAt(boolean redo) {
      var edit = redo ? editToBeRedone() : editToBeUndone();
      return edit instanceof Step step ? step.link : null;
    }

    String name(boolean redo) {
      var edit = redo ? editToBeRedone() : editToBeUndone();
      return edit == null ? null : edit instanceof Step step ? step.name : "Typing";
    }

    Object linkedEdit(boolean redo) {
      if (redo && composing()) return null;
      var link = linkAt(redo);
      return link == null ? null : link.key();
    }

    int typingAbove(Object key) {
      // Workspace Undo uses this count to rewind typing before replacing its source files.
      if (composing()) return -1;
      int count = 0;
      for (int i = edits.indexOf(editToBeUndone()); i >= 0; i--) {
        var edit = edits.get(i);
        if (edit instanceof Step step) return step.link.key() == key ? count : -1;
        if (edit.isSignificant()) count++;
      }
      return -1;
    }

    void discardRedoAfter(Object key) {
      var next = editToBeRedone();
      if (next instanceof Step step && step.link.key() == key) {
        int first = edits.indexOf(next) + 1;
        if (first < edits.size()) trimEdits(first, edits.size() - 1);
        updateActions();
      }
    }

    @Override
    public void undo() {
      replay(false);
    }

    @Override
    public void redo() {
      replay(true);
    }

    @Override
    public void undoOrRedo() {
      replay(editToBeRedone() != null);
    }

    private void replay(boolean redo) {
      var link = linkAt(redo);
      if (link == null) complete(redo);
      else if (composing()) UIManager.getLookAndFeel().provideErrorFeedback(area);
      else link.replay().accept(redo);
    }

    void complete(boolean redo) {
      var target = redo ? editToBeRedone() : editToBeUndone();
      if (target instanceof Group group && !group.canReplay(area, redo, composing())) {
        UIManager.getLookAndFeel().provideErrorFeedback(area);
        return;
      }
      sealTyping();
      withoutRecording(() -> {
        if (redo) super.redo();
        else super.undo();
      });
    }

    private boolean composing() {
      return area.getDocument() instanceof SourceDocument source
          && (source.updatingComposition || source.composition != null);
    }
  }

  void showAfter(int line, JComponent component) throws BadLocationException {
    var position = getDocument().createPosition(getLineStartOffset(line));
    if (card != null) remove(card);
    cardHeight = component.getPreferredSize().height;
    card = component;
    anchor = position;
    add(card);
    refreshGap();
  }

  void closeCard() {
    if (card == null) return;
    removeCard();
    requestFocusInWindow();
  }

  void removeCard() {
    if (card == null) return;
    remove(card);
    card = null;
    cardHeight = 0;
    anchor = null;
    refreshGap();
  }

  void findingMarks(Map<Integer, FindingMark> marks) {
    findingMarks = marks;
    accessibleMarks = null;
    if (accessibleContext != null)
      accessibleContext.firePropertyChange(
          AccessibleContext.ACCESSIBLE_VISIBLE_DATA_PROPERTY, false, true);
    int correction = sourceRightInset;
    if (!marks.isEmpty()) {
      var metrics = getFontMetrics(StudioTheme.font("ui-small"));
      int gap = titleGap();
      for (var mark : marks.values())
        correction = Math.max(correction, gap + metrics.stringWidth(mark.title()));
    }
    // The unwrapped editor can scroll to titles beyond the longest source line.
    if (getRightHandSideCorrection() != correction) {
      setRightHandSideCorrection(correction);
      revalidate();
    }
    var gutter = RSyntaxUtilities.getGutter(this);
    if (gutter != null) gutter.repaint();
    repaint();
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new AccessibleSourceArea();
    return accessibleContext;
  }

  private final class AccessibleSourceArea extends AccessibleJTextArea {
    @Override
    public int getAccessibleChildrenCount() {
      return super.getAccessibleChildrenCount() + findingMarks.size();
    }

    @Override
    public Accessible getAccessibleChild(int index) {
      int children = super.getAccessibleChildrenCount();
      if (index < children) return super.getAccessibleChild(index);
      int marker = index - children;
      if (marker >= findingMarks.size()) return null;
      if (accessibleMarks == null)
        accessibleMarks =
            findingMarks.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> {
                  var text = new JLabel(entry.getValue().title());
                  var context = text.getAccessibleContext();
                  context.setAccessibleName(entry.getValue().description());
                  context.setAccessibleParent(InlineSourceArea.this);
                  return text;
                })
                .toList();
      return accessibleMarks.get(marker);
    }
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    if (findingMarks.isEmpty()) return;
    var clip = graphics.getClipBounds();
    if (clip == null) clip = getVisibleRect();
    graphics.setFont(StudioTheme.font("ui-small"));
    graphics.setColor(StudioTheme.color("text-muted"));
    var metrics = graphics.getFontMetrics();
    int last = lineAt(clip.y + clip.height);
    for (int line = lineAt(clip.y); line <= last; line++) {
      var mark = findingMarks.get(line);
      if (mark == null) continue;
      var bounds = titleBounds(line, mark, metrics);
      if (bounds != null && bounds.intersects(clip))
        graphics.drawString(mark.title(), bounds.x, bounds.y + metrics.getAscent());
    }
  }

  @Override
  protected void processMouseEvent(MouseEvent event) {
    if (contextMenu != null && event.isPopupTrigger()) {
      var popup = prepareContextMenu(event.getPoint());
      if (popup != null && isShowing()) {
        requestFocusInWindow();
        popup.show(this, event.getX(), event.getY());
      }
      event.consume();
      return;
    }
    if (event.getID() == MouseEvent.MOUSE_CLICKED && SwingUtilities.isLeftMouseButton(event)) {
      var mark = titleAt(event.getPoint());
      if (mark != null) {
        mark.open().run();
        return;
      }
    }
    super.processMouseEvent(event);
  }

  @Override
  protected void processMouseMotionEvent(MouseEvent event) {
    super.processMouseMotionEvent(event);
    if (event.getID() == MouseEvent.MOUSE_MOVED)
      setCursor(
          Cursor.getPredefinedCursor(
              titleAt(event.getPoint()) == null ? Cursor.TEXT_CURSOR : Cursor.HAND_CURSOR));
  }

  @Override
  public String getToolTipText(MouseEvent event) {
    var mark = titleAt(event.getPoint());
    return mark == null
        ? super.getToolTipText(event)
        : "<html>" + org.assemblyengine.studio.ui.Html.escape(mark.description()) + "</html>";
  }

  private FindingMark titleAt(Point point) {
    if (findingMarks.isEmpty()) return null;
    int line = lineAt(point.y);
    var mark = findingMarks.get(line);
    if (mark == null) return null;
    var bounds = titleBounds(line, mark, getFontMetrics(StudioTheme.font("ui-small")));
    return bounds != null && bounds.contains(point) ? mark : null;
  }

  private Rectangle titleBounds(int line, FindingMark mark, FontMetrics metrics) {
    try {
      int end = Math.min(getDocument().getLength(), getLineEndOffset(line) - 1);
      var caret = modelToView2D(end);
      if (caret == null) return null;
      int x = (int) caret.getX() + titleGap();
      int y = (int) caret.getY() + getMaxAscent() - metrics.getAscent();
      return new Rectangle(x, y, metrics.stringWidth(mark.title()), metrics.getHeight());
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static int titleGap() {
    return UIScale.scale(StudioTheme.px("space-12"));
  }

  private int lineAt(int y) {
    int offset = viewToModel2D(new Point(0, y));
    return getDocument().getDefaultRootElement().getElementIndex(offset);
  }

  private int visualRowsHeight(int line, int top) {
    if (!getLineWrap()) return getLineHeight();
    try {
      int end = Math.min(getDocument().getLength(), getLineEndOffset(line) - 1);
      var last = modelToView2D(end);
      return last == null ? getLineHeight() : (int) last.getMaxY() - top;
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private void refreshGap() {
    doLayout();
    possiblyUpdateCurrentLineHighlightLocation();
    revalidate();
    var gutter = RSyntaxUtilities.getGutter(this);
    if (gutter != null) gutter.repaint();
    repaint();
    layoutChanged.run();
  }

  @Override
  public void doLayout() {
    super.doLayout();
    if (card == null) return;
    card.setVisible(gapHeight() != 0);
    if (!card.isVisible()) return;
    var insets = getInsets();
    int x = insets.left + padding();
    int width = Math.max(1, getVisibleRect().width - x - insets.right - padding());
    if (width <= 1) width = Math.max(1, getWidth() - x - insets.right - padding());
    card.setSize(width, cardHeight);
    int height = card.getPreferredSize().height;
    if (height != cardHeight) {
      cardHeight = height;
      revalidate();
    }
    card.setBounds(getVisibleRect().x + x, gapStart(insets.top) + padding(), width, height);
  }

  private int gapLine() {
    return getDocument().getDefaultRootElement().getElementIndex(anchor.getOffset());
  }

  private int gapHeight() {
    return card == null || isCodeFoldingEnabled() ? 0 : cardHeight + 2 * padding();
  }

  private int gapStart(int editorTop) {
    if (getLineWrap()) {
      try {
        int line = gapLine();
        var last =
            modelToView2D(
                Math.max(
                    getLineStartOffset(line),
                    Math.min(getDocument().getLength(), getLineEndOffset(line) - 1)));
        if (last != null) return (int) last.getMaxY();
      } catch (BadLocationException impossible) {
        throw new IllegalStateException(impossible);
      }
    }
    return editorTop + (gapLine() + 1) * getLineHeight();
  }

  private static int padding() {
    return UIScale.scale(StudioTheme.px("space-6"));
  }

  @Override
  protected RTextAreaUI createRTextAreaUI() {
    return new RSyntaxTextAreaUI(this) {
      @Override
      public View create(Element element) {
        return getLineWrap()
            ? new WrappedGapView(element)
            : new GapView(element, InlineSourceArea.this);
      }

      @Override
      public EditorKit getEditorKit(JTextComponent component) {
        return EDITOR_KIT;
      }
    };
  }

  // WrappedSyntaxView uses the child span for drawing, mouse hits and gutter numbers.
  // Extending the anchor's span moves all three, including when only the lower rows repaint.
  //
  // A continuation row starts at its line's indent, as in JetBrains, so wrapped text stays under
  // the line it belongs to: rows are measured narrower by the indent, painted at it, and placed
  // there by modelToView, which the caret, highlights and line titles all read.
  private final class WrappedGapView extends WrappedSyntaxView {
    private final Segment leading = new Segment();

    WrappedGapView(Element element) {
      super(element);
    }

    @Override
    protected int getSpan(int axis, int index) {
      return super.getSpan(axis, index)
          + (axis == Y_AXIS && card != null && index == gapLine() ? gapHeight() : 0);
    }

    @Override
    public float getPreferredSpan(int axis) {
      return super.getPreferredSpan(axis) + (axis == Y_AXIS ? gapHeight() : 0);
    }

    @Override
    public int viewToModel(float x, float y, Shape allocation, Position.Bias[] bias) {
      if (gapHeight() != 0) {
        int start = gapStart(allocation.getBounds().y);
        if (y >= start && y < start + gapHeight()) {
          bias[0] = Position.Bias.Forward;
          return Math.min(
              getDocument().getLength(), getElement().getElement(gapLine()).getEndOffset() - 1);
        }
      }
      int offset = super.viewToModel(x, y, allocation, bias);
      var line = lineOf(offset);
      int indent = indent(line);
      if (indent == 0 || onFirstRow(line, y, allocation)) return offset;
      return super.viewToModel(x - indent, y, allocation, bias);
    }

    @Override
    public Shape modelToView(int pos, Shape allocation, Position.Bias bias)
        throws BadLocationException {
      var shape = super.modelToView(pos, allocation, bias);
      if (shape == null) return null;
      // A backward position belongs to the row of the character before it.
      var line = lineOf(bias == Position.Bias.Backward ? Math.max(0, pos - 1) : pos);
      int indent = indent(line);
      var bounds = shape.getBounds2D();
      if (indent == 0 || onFirstRow(line, (float) bounds.getY(), allocation)) return shape;
      if (shape instanceof Rectangle rectangle) {
        rectangle.x += indent;
        return rectangle;
      }
      bounds.setRect(bounds.getX() + indent, bounds.getY(), bounds.getWidth(), bounds.getHeight());
      return bounds;
    }

    private boolean onFirstRow(Element line, float y, Shape allocation) {
      try {
        var first = super.modelToView(line.getStartOffset(), allocation, Position.Bias.Forward);
        return first == null || y < first.getBounds2D().getMaxY();
      } catch (BadLocationException stale) {
        return true;
      }
    }

    @Override
    protected void drawView(
        TokenPainter painter,
        Graphics2D g,
        Rectangle r,
        View view,
        int fontHeight,
        int y,
        int line) {
      super.drawView(indented(painter, r, view), g, r, view, fontHeight, y, line);
    }

    @Override
    protected void drawViewWithSelection(
        TokenPainter painter,
        Graphics2D g,
        Rectangle r,
        View view,
        int fontHeight,
        int y,
        int selStart,
        int selEnd) {
      super.drawViewWithSelection(
          indented(painter, r, view), g, r, view, fontHeight, y, selStart, selEnd);
    }

    private TokenPainter indented(TokenPainter painter, Rectangle r, View view) {
      int indent = indent(view.getElement());
      return indent == 0
          ? painter
          : new ContinuationPainter(painter, r.x, view.getStartOffset(), indent);
    }

    /// How far the line's continuation rows start from the left: the width of its own leading
    /// whitespace, at most half the row, so a deeply indented line keeps room for its text.
    private int indent(Element line) {
      int start = line.getStartOffset();
      int length = Math.min(line.getEndOffset() - 1 - start, MAX_INDENT_COLUMNS);
      if (length <= 0) return 0;
      try {
        getDocument().getText(start, length, leading);
      } catch (BadLocationException stale) {
        return 0;
      }
      var area = (RSyntaxTextArea) getContainer();
      int tab = Math.max(1, area.getTabSize());
      int columns = 0;
      int count = 0;
      for (; count < leading.count; count++) {
        char c = leading.array[leading.offset + count];
        if (c == ' ') columns++;
        else if (c == '\t') columns += tab - columns % tab;
        else break;
      }
      if (columns == 0 || count == leading.count) return 0;
      int width = columns * area.getFontMetrics(area.getFont()).charWidth(' ');
      int row = getWidth();
      return row <= 0 || row == Integer.MAX_VALUE ? width : Math.min(width, row / 2);
    }

    private Element lineOf(int offset) {
      var root = getDocument().getDefaultRootElement();
      return root.getElement(root.getElementIndex(offset));
    }

    // RSyntaxTextArea adds the allocation's top twice when it places a line and takes back only
    // the margin, assuming the insets are the margin. Studio's border makes the insets larger, so
    // without this the caret, highlights and line titles sat below the text they belong to.
    @Override
    public Shape getChildAllocation(int index, Shape allocation) {
      var child = super.getChildAllocation(index, allocation);
      if (child instanceof Rectangle rectangle) rectangle.y -= doubledTop(allocation.getBounds().y);
      return child;
    }

    @Override
    protected View getViewAtPoint(int x, int y, Rectangle allocation) {
      int top = allocation.y;
      var view = super.getViewAtPoint(x, y, allocation);
      allocation.y -= doubledTop(top);
      return view;
    }

    private int doubledTop(int top) {
      var margin = getMargin();
      return top - (margin == null ? 0 : margin.top);
    }

    // A row never starts with the punctuation that closes the value before it, such as ", -56",
    // "]]" or "} level", or with the "=" that binds a value to its name: such a break, or one
    // inside a word, moves back to the last space that is followed by the start of a value.
    @Override
    protected int calculateBreakPosition(int start, Token tokens, float x) {
      int fits = fits(start, tokens, x);
      var document = getDocument();
      int lineEnd = lineOf(start).getEndOffset();
      if (fits <= start + 1 || fits >= lineEnd - 1) return fits;
      try {
        var row = document.getText(start, fits - start + 1);
        int split = fits - start;
        if (!continues(row.charAt(split))
            && (Character.isWhitespace(row.charAt(split - 1))
                || Character.isWhitespace(row.charAt(split)))) return fits;
        for (int at = split - 1; at > 0; at--) {
          char next = row.charAt(at);
          if (Character.isWhitespace(row.charAt(at - 1))
              && !Character.isWhitespace(next)
              && !continues(next)) return row.substring(0, at).isBlank() ? fits : start + at;
        }
      } catch (BadLocationException stale) {
        return fits;
      }
      return fits;
    }

    // WrappedSyntaxView's own measure, with a continuation row narrower by its indent.
    private int fits(int start, Token tokens, float x) {
      var area = (RSyntaxTextArea) getContainer();
      float room = getWidth();
      if (room == Integer.MAX_VALUE) room = getPreferredSpan(X_AXIS);
      var line = lineOf(start);
      if (start > line.getStartOffset()) room -= indent(line);
      // At least one character fits, so a row always moves on, however narrow the editor.
      room = Math.max(room, area.getFontMetrics(area.getFont()).charWidth('m'));
      int at = start;
      for (var token = tokens; token != null && token.isPaintable(); token = token.getNextToken()) {
        float width = token.getWidth(area, this, x);
        if (width > room) {
          if (at == start) return token.getOffsetBeforeX(area, this, 0, room);
          // The next row starts after the whitespace the break falls in, not with it.
          return token.isWhitespace() ? at + token.length() : at;
        }
        room -= width;
        x += width;
        at += token.length();
      }
      return at + 1;
    }

    private static boolean continues(char c) {
      return ",;)]}=".indexOf(c) >= 0;
    }
  }

  /// Paints a continuation row's first token at the line's indent; the tokens after it follow from
  /// the x it returns.
  private record ContinuationPainter(
      TokenPainter painter, float rowStart, int lineStart, int indent) implements TokenPainter {
    private float at(Token token, float x) {
      return x == rowStart && token.getOffset() > lineStart ? x + indent : x;
    }

    @Override
    public float nextX(Token token, int charCount, float x, RSyntaxTextArea host, TabExpander e) {
      return painter.nextX(token, charCount, at(token, x), host, e);
    }

    @Override
    public float paint(
        Token token, Graphics2D g, float x, float y, RSyntaxTextArea host, TabExpander e) {
      return painter.paint(token, g, at(token, x), y, host, e);
    }

    @Override
    public float paint(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        float clipStart) {
      return painter.paint(token, g, at(token, x), y, host, e, clipStart);
    }

    @Override
    public float paint(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        float clipStart,
        boolean paintBG) {
      return painter.paint(token, g, at(token, x), y, host, e, clipStart, paintBG);
    }

    @Override
    public float paintSelected(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        boolean useSTC) {
      return painter.paintSelected(token, g, at(token, x), y, host, e, useSTC);
    }

    @Override
    public float paintSelected(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        float clipStart,
        boolean useSTC) {
      return painter.paintSelected(token, g, at(token, x), y, host, e, clipStart, useSTC);
    }
  }

  private static final class GapView extends SyntaxView {
    private final InlineSourceArea area;
    private final Rectangle lowerAllocation = new Rectangle();

    GapView(Element element, InlineSourceArea area) {
      super(element);
      this.area = area;
    }

    @Override
    public float getPreferredSpan(int axis) {
      return super.getPreferredSpan(axis) + (axis == Y_AXIS ? area.gapHeight() : 0);
    }

    @Override
    protected Rectangle2D lineToRect(Shape allocation, int line) {
      var rect = super.lineToRect(allocation, line);
      int height = area.gapHeight();
      if (rect != null && height != 0 && allocation != lowerAllocation && line > area.gapLine()) {
        rect.setRect(rect.getX(), rect.getY() + height, rect.getWidth(), rect.getHeight());
      }
      return rect;
    }

    @Override
    public int yForLine(Rectangle allocation, int line) {
      int y = super.yForLine(allocation, line);
      int height = area.gapHeight();
      return y >= 0 && height != 0 && line > area.gapLine() ? y + height : y;
    }

    @Override
    public int viewToModel(float x, float y, Shape allocation, Position.Bias[] bias) {
      int height = area.gapHeight();
      if (height != 0) {
        int start = area.gapStart(allocation.getBounds().y);
        if (y >= start + height) y -= height;
        else if (y >= start) {
          // A selection dragged past the card can cross it, but cannot put a caret inside it.
          bias[0] = Position.Bias.Forward;
          return getElement().getElement(area.gapLine()).getEndOffset() - 1;
        }
      }
      return super.viewToModel(x, y, allocation, bias);
    }

    @Override
    public void paint(Graphics graphics, Shape allocation) {
      int height = area.gapHeight();
      if (height == 0) {
        super.paint(graphics, allocation);
        return;
      }
      lowerAllocation.setBounds(allocation.getBounds());
      int start = area.gapStart(lowerAllocation.y);
      var clip = graphics.getClipBounds();
      if (clip.y < start) {
        var upper = clipped(graphics, clip, clip.y, start);
        try {
          super.paint(upper, allocation);
        } finally {
          upper.dispose();
        }
      }
      if (clip.y + clip.height > start + height) {
        var lower = clipped(graphics, clip, start + height, clip.y + clip.height);
        try {
          // SyntaxView walks fixed-height rows. Moving its allocation, not the graphics, also
          // keeps the rectangle cached by layered highlights in real component coordinates.
          lowerAllocation.y += height;
          lowerAllocation.height -= height;
          super.paint(lower, lowerAllocation);
        } finally {
          lower.dispose();
        }
      }
    }
  }

  private static Graphics clipped(Graphics graphics, Rectangle clip, int top, int bottom) {
    var copy = graphics.create();
    copy.clipRect(clip.x, top, clip.width, bottom - top);
    return copy;
  }

  private static final class SourceMarks extends IconRowHeader {
    private final InlineSourceArea area;

    SourceMarks(InlineSourceArea area) {
      super(area);
      this.area = area;
      var mouse =
          new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
              var mark = markAt(event.getY());
              if (mark != null && SwingUtilities.isLeftMouseButton(event)) mark.open().run();
            }

            @Override
            public void mouseMoved(MouseEvent event) {
              setCursor(
                  markAt(event.getY()) == null
                      ? Cursor.getDefaultCursor()
                      : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            }
          };
      addMouseListener(mouse);
      addMouseMotionListener(mouse);
    }

    @Override
    public String getToolTipText(MouseEvent event) {
      var mark = markAt(event.getY());
      return mark == null ? super.getToolTipText(event) : mark.description();
    }

    private FindingMark markAt(int y) {
      int line = area.lineAt(y);
      var mark = area.findingMarks.get(line);
      if (mark == null) return null;
      int top = lineY(line);
      return y >= top && y < top + area.getLineHeight() ? mark : null;
    }

    private int lineY(int line) {
      try {
        return area.yForLine(line);
      } catch (BadLocationException impossible) {
        throw new IllegalStateException(impossible);
      }
    }

    private Icon iconAt(int line) {
      var mark = area.findingMarks.get(line);
      if (mark != null) return mark.icon();
      try {
        var icons = getTrackingIcons(line);
        return icons.length == 0 ? null : icons[icons.length - 1].getIcon();
      } catch (BadLocationException impossible) {
        throw new IllegalStateException(impossible);
      }
    }

    @Override
    protected void paintComponent(Graphics g) {
      var clip = g.getClipBounds();
      paintBackgroundImpl(g, clip);
      int last = area.lineAt(clip.y + clip.height);
      for (int line = area.lineAt(clip.y); line <= last; line++) {
        var icon = iconAt(line);
        if (icon == null) continue;
        int x = (getWidth() - icon.getIconWidth()) / 2;
        int y = lineY(line);
        if (icon instanceof AeEditor.RangeMark range) {
          range.paintRows(g, x, y, area.visualRowsHeight(line, y));
        } else {
          icon.paintIcon(this, g, x, y + (area.getLineHeight() - icon.getIconHeight()) / 2);
        }
      }
    }
  }

  private static final class GapLineNumbers extends LineNumberList {
    private final InlineSourceArea area;

    GapLineNumbers(InlineSourceArea area) {
      super(area);
      this.area = area;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      int height = area.gapHeight();
      if (height == 0 || area.getLineWrap()) {
        super.paintComponent(graphics);
        return;
      }
      int start = area.gapStart(area.getInsets().top);
      var clip = graphics.getClipBounds();
      if (clip.y < start) {
        var upper = clipped(graphics, clip, clip.y, start);
        try {
          super.paintComponent(upper);
        } finally {
          upper.dispose();
        }
      }
      graphics.setColor(getGutter().getBackground());
      graphics.fillRect(0, start, getWidth(), height);
      if (clip.y + clip.height > start + height) {
        var lower = clipped(graphics, clip, start + height, clip.y + clip.height);
        try {
          // Unlike SyntaxView, the stock line-number painter only uses its graphics coordinates.
          lower.translate(0, height);
          super.paintComponent(lower);
        } finally {
          lower.dispose();
        }
      }
    }
  }
}
