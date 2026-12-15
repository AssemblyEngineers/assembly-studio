package org.assemblyengine.studio.editor;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.UndoableEditEvent;
import javax.swing.text.AbstractDocument.DefaultDocumentEvent;
import javax.swing.undo.AbstractUndoableEdit;
import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoableEdit;
import org.assemblyengine.studio.editor.AeEditor.AcceptanceMark;
import org.assemblyengine.studio.editor.AeEditor.DraftMark;
import org.fife.ui.rtextarea.RUndoManager;

/// Stores native typing and workspace links in the same chronological history. The workspace
/// advances its links after moving the files, and can rewind the typing above a link first.
final class LinkedUndo extends RUndoManager {
  private record Link(Object key, Consumer<Boolean> replay) {}

  private final InlineSourceArea area;
  private boolean suppress;
  private Group typing;
  private int lastCaret;
  private int atomicDepth;
  private final Set<Boundary> draftBoundaries = Collections.newSetFromMap(new WeakHashMap<>());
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
      return preview(new StringBuilder(area.getText()), redo, composing);
    }

    boolean preview(StringBuilder source, boolean redo, boolean composing) {
      for (var edit : redo ? edits : edits.reversed()) {
        if (!canReplay(edit, redo, composing)) return false;
        if (edit instanceof SourceTextEdit text && !text.preview(source, redo)) return false;
      }
      return true;
    }

    boolean isSourceTyping() {
      // An opaque Swing edit can still replay locally, but it cannot enter a source simulation.
      return !edits.isEmpty() && edits.stream().allMatch(SourceTextEdit.class::isInstance);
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

  void sealTyping() {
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

  void releaseFinishedDrafts() {
    for (int i = edits.size() - 1; i >= 0; i--) {
      if (edits.get(i) instanceof Group group && group.releaseFinishedDrafts()) trimEdits(i, i);
    }
    updateActions();
  }

  // Eviction can remove the edit before a checkpoint while leaving later draft edits in history.
  // Track the gap itself. The proposal owns the mark, so the editor needs only a weak key.
  static final class Boundary implements DraftMark {
    private int position;

    Boundary(int position) {
      this.position = position;
    }
  }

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
  }

  private static int afterTrim(int position, int from, int to) {
    return position - Math.max(0, Math.min(position, to + 1) - from);
  }

  DraftMark boundary() {
    sealTyping();
    var boundary = new Boundary(edits.indexOf(editToBeUndone()) + 1);
    draftBoundaries.add(boundary);
    return boundary;
  }

  AcceptanceMark admitAcceptance() {
    sealTyping();
    var admission = new Admission(cursor(), edits.size());
    pendingAdmission = new WeakReference<>(admission);
    return admission;
  }

  @Override
  protected void trimEdits(int from, int to) {
    trimMarks(from, to);
    int open = typing == null ? -1 : edits.indexOf(typing);
    if (open >= 0 && open >= from && open <= to) typing = null;
    super.trimEdits(from, to);
  }

  @Override
  public void discardAllEdits() {
    trimMarks(0, edits.size() - 1);
    super.discardAllEdits();
    typing = null;
    atomicDepth = 0;
  }

  private void trimMarks(int from, int to) {
    if (from > to) return;
    for (var boundary : draftBoundaries) boundary.position = afterTrim(boundary.position, from, to);
    var admission = pendingAdmission.get();
    if (admission != null) admission.trimmed(from, to);
  }

  List<Object> publishAcceptance(
      Object key, String name, Consumer<Boolean> replay, DraftMark draft, AcceptanceMark admitted) {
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
    if (draft instanceof Boundary start && draftBoundaries.contains(start)) {
      int first = start.position;
      if (first < boundary) {
        trimHistory(first, boundary, shared);
        boundary = first;
      }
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
    // A new link at the gap itself belongs after the checkpoint.
    for (var boundary : draftBoundaries) if (position < boundary.position) boundary.position++;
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
    boolean previous = suppress;
    suppress = true;
    try {
      if (area.getDocument() instanceof SourceDocument source) source.withoutRemovalCapture(write);
      else write.run();
    } finally {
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

  boolean canRewindTyping(Object key, int count) {
    if (count < 0 || !canMoveTyping()) return false;
    int last = adjacentEdit(false);
    if (last < count) return false;
    int boundary = last - count;
    if (!(edits.get(boundary) instanceof Step step) || step.link.key() != key || !step.canUndo())
      return false;
    if (count == 0) return true;

    // Each older group must match the source produced by undoing every newer group.
    var source = new StringBuilder(area.getText());
    for (int i = last; i > boundary; i--) {
      if (!(edits.get(i) instanceof Group group)
          || !group.isSourceTyping()
          || !group.canUndo()
          || !group.preview(source, false, false)) return false;
    }
    return true;
  }

  boolean tryCompleteTyping(boolean redo) {
    if (!canMoveTyping()) return false;
    int index = adjacentEdit(redo);
    if (index < 0
        || !(edits.get(index) instanceof Group group)
        || !group.isSourceTyping()
        || !group.canReplay(area, redo, false)) return false;
    moveCursor(redo);
    return true;
  }

  private boolean canMoveTyping() {
    return isInProgress() && !suppress && atomicDepth == 0 && !composing();
  }

  private int adjacentEdit(boolean redo) {
    var target = redo ? editToBeRedone() : editToBeUndone();
    if (target == null) return -1;
    int index = edits.indexOf(target);
    int neighbor = index + (redo ? -1 : 1);
    if (neighbor < 0 || neighbor >= edits.size()) return index;
    // Swing skips insignificant edits when finding a target, but replays them on the way to it.
    // Verify the target is adjacent by checking that its neighbor is already across the cursor.
    var other = edits.get(neighbor);
    return (redo ? other.canUndo() : other.canRedo()) ? index : -1;
  }

  void discardRedoAfter(Object key, int count) {
    var next = editToBeRedone();
    if (count <= 0 || !(next instanceof Step step) || step.link.key() != key) return;
    int first = edits.indexOf(next) + 1;
    if (count > edits.size() - first) return;
    int end = first + count;
    // The workspace rewound this prefix before undoing the link. Any groups farther along
    // were already on Redo and still replay against the text restored by the bundle.
    for (int i = first; i < end; i++)
      if (!(edits.get(i) instanceof Group group) || !group.canRedo()) return;
    trimEdits(first, end - 1);
    updateActions();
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
    moveCursor(redo);
  }

  private void moveCursor(boolean redo) {
    sealTyping();
    withoutRecording(() -> {
      if (redo) super.redo();
      else super.undo();
    });
  }

  private boolean composing() {
    return area.getDocument() instanceof SourceDocument source && source.isComposing();
  }
}
