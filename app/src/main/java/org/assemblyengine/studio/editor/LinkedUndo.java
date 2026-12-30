package org.assemblyengine.studio.editor;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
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
import org.assemblyengine.studio.editor.SourceTextEdit.Composition;
import org.fife.ui.rtextarea.RUndoManager;
import org.jspecify.annotations.Nullable;

/// Stores native typing and workspace links in the same chronological history. The workspace
/// advances its links after moving the files, and can rewind the typing above a link first.
final class LinkedUndo extends RUndoManager {
  private record Link(Object key, Consumer<Boolean> replay) {}

  private final InlineSourceArea area;
  private boolean suppress;
  private @Nullable Group typing;
  private @Nullable DraftHistory draftHistory;
  private int lastCaret;
  private int atomicDepth;
  private final Set<Boundary> draftBoundaries = Collections.newSetFromMap(new WeakHashMap<>());
  private WeakReference<Admission> pendingAdmission = new WeakReference<>(null);
  Runnable typed = () -> {};
  // The name of the group being recorded, or null for typing.
  private @Nullable String naming;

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
    private boolean changesCommittedSource;
    private final @Nullable String name;

    Group(@Nullable String name) {
      this.name = name;
    }

    void record(UndoableEdit edit, boolean changesSource) {
      addEdit(edit);
      changesCommittedSource |= changesSource;
    }

    @Override
    public boolean isInProgress() {
      // Open typing is immediately undoable. Replay seals it before calling Swing.
      return false;
    }

    @Override
    public void die() {
      super.die();
      edits.clear();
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
      edits.removeIf(edit -> edit instanceof SourceTextEdit text && text.releaseFinishedDraft());
      return edits.isEmpty();
    }
  }

  // On the event thread, the draft owns its provisional groups. References to the native
  // groups preserve replay order between them while using the native groups' real cursor state.
  private static final class DraftHistory {
    private final Composition draft;
    private final List<Group> groups = new ArrayList<>();

    DraftHistory(Composition draft) {
      this.draft = draft;
    }

    @Nullable Group target(boolean redo) {
      for (var group : redo ? groups : groups.reversed()) {
        if (group.canUndo() != redo) return group;
      }
      return null;
    }

    void record(Group group, boolean newGroup) {
      // The native history retires its own redo when it admits a committed change.
      groups.removeIf(entry -> entry.canRedo() && discardProvisional(entry));
      if (!newGroup) return;
      var next = target(true);
      groups.add(next == null ? groups.size() : groups.indexOf(next), group);
    }

    void trimNativeGroups(List<UndoableEdit> discarded) {
      if (groups.isEmpty()) return;
      var removed = new HashSet<>(discarded);
      int undoEnd = 0;
      int redoStart = groups.size();
      for (int i = 0; i < groups.size(); i++) {
        var group = groups.get(i);
        if (!removed.contains(group)) continue;
        if (group.canUndo()) undoEnd = i + 1;
        else redoStart = Math.min(redoStart, i);
      }
      // Provisional edits beyond an evicted native group depend on a revision we can no longer
      // reach. Remove them with the barrier itself, keeping any native groups Swing still owns.
      groups
          .subList(redoStart, groups.size())
          .removeIf(group -> removed.contains(group) || discardProvisional(group));
      groups
          .subList(0, undoEnd)
          .removeIf(group -> removed.contains(group) || discardProvisional(group));
    }

    private static boolean discardProvisional(Group group) {
      if (group.changesCommittedSource) return false;
      group.die();
      return true;
    }

    void release() {
      for (var group : groups) {
        if (!discardProvisional(group)) group.releaseFinishedDrafts();
      }
    }
  }

  LinkedUndo(InlineSourceArea area) {
    super(area);
    this.area = area;
  }

  void append(Object key, String name, Consumer<Boolean> replay) {
    if (advanceHiddenRedo(key)) return;
    sealTyping();
    super.addEdit(new Step(key, name, replay));
    updateActions();
  }

  void insertReplay(Object key, String name, Consumer<Boolean> replay, boolean applied) {
    if (applied && advanceHiddenRedo(key)) return;
    sealTyping();
    int position = insertAtCursor(new Step(key, name, replay), applied);
    finishInsertion(position);
    updateActions();
  }

  private boolean advanceHiddenRedo(Object key) {
    var next = linkAt(true);
    if (!composing() || next == null || !next.key().equals(key)) return false;
    // Workspace replay can finish while composition hides the existing Redo link.
    complete(true);
    return true;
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
    if (!group.releaseFinishedDrafts()) publishGroup(group, true);
  }

  private void record(UndoableEdit edit, boolean changesSource) {
    // Swing can report a commit after removing the old draft, before the input event returns.
    syncComposition();
    int caret = area.getCaretPosition();
    boolean newline = edit instanceof SourceTextEdit text && text.isSingleNewline();
    if (newline || Math.abs(caret - lastCaret) > 1) sealTyping();
    lastCaret = caret;
    boolean newGroup = typing == null;
    if (newGroup) typing = new Group(naming);
    var typing = Objects.requireNonNull(this.typing);
    boolean wasCommitted = typing.changesCommittedSource;
    typing.record(edit, changesSource);
    if (atomicDepth == 0 && (newGroup || !wasCommitted && typing.changesCommittedSource)) {
      publishGroup(typing, newGroup);
    }
    if (newline) sealTyping();
  }

  private void publishGroup(Group group, boolean newGroup) {
    if (draftHistory != null) draftHistory.record(group, newGroup);
    // Swing clears redo when a group enters the native history, including an open group that
    // starts with draft-only removals and later acquires a committed edit.
    if (group.changesCommittedSource) super.addEdit(group);
    updateActions();
  }

  void compositionChanged() {
    syncComposition();
    updateActions();
  }

  private void syncComposition() {
    var draft = composition();
    if (draft == (draftHistory == null ? null : draftHistory.draft)) return;
    // A commit can already be in native history when Swing installs the next draft at the same
    // caret. Seal it here so the draft's first deletion cannot join that published typing.
    sealTyping();
    if (draftHistory != null) draftHistory.release();
    if (typing != null && typing.releaseFinishedDrafts()) typing = null;
    draftHistory = draft == null ? null : new DraftHistory(draft);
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
    if (draftHistory != null && from <= to)
      draftHistory.trimNativeGroups(edits.subList(from, to + 1));
    int open = typing == null ? -1 : edits.indexOf(typing);
    if (open >= 0 && open >= from && open <= to) typing = null;
    super.trimEdits(from, to);
  }

  @Override
  public void discardAllEdits() {
    trimMarks(0, edits.size() - 1);
    super.discardAllEdits();
    if (draftHistory != null) draftHistory.release();
    draftHistory = null;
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
      Object key,
      String name,
      Consumer<Boolean> replay,
      @Nullable DraftMark draft,
      @Nullable AcceptanceMark admitted) {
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
    int position = next == null ? edits.size() : edits.indexOf(next);
    // Swing's next target skips insignificant edits, which can still be on the Redo side.
    while (position > 0 && edits.get(position - 1).canRedo()) position--;
    return position;
  }

  private int firstNativeEdit() {
    int position = 0;
    int cursor = cursor();
    while (position < cursor && edits.get(position) instanceof Step) position++;
    return position;
  }

  private void insertApplied(int position, Step step) {
    int cursor = insertAtCursor(step, true);
    Collections.rotate(edits.subList(position, cursor + 1), 1);
    finishInsertion(position);
  }

  private int insertAtCursor(Step step, boolean applied) {
    // The new link starts on the Redo side, so Swing's cursor stays in place. Normal addEdit
    // would retire that branch, including the typing the link will make replayable again.
    int cursor = cursor();
    step.undo();
    edits.add(cursor, step);
    if (applied) redoTo(step);
    return cursor;
  }

  private void finishInsertion(int position) {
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
    boolean changesSource = !(edit instanceof SourceTextEdit text) || !text.isDraftOnly();
    record(edit, changesSource);
    if (changesSource) typed.run();
  }

  private @Nullable Link linkAt(boolean redo) {
    var edit = redo ? editToBeRedone() : editToBeUndone();
    return edit instanceof Step step ? step.link : null;
  }

  @Nullable String name(boolean redo) {
    if (provisionalTarget(redo) != null) return "Typing";
    var edit = redo ? editToBeRedone() : editToBeUndone();
    if (edit instanceof Group group && group.name != null) return group.name;
    return edit == null ? null : edit instanceof Step step ? step.name : "Typing";
  }

  /// Names the group that `edit` records, in place of Typing.
  void named(String name, Runnable edit) {
    naming = name;
    try {
      edit.run();
    } finally {
      naming = null;
    }
  }

  @Nullable Object linkedEdit(boolean redo) {
    if (redo ? composing() : provisionalTarget(false) != null) return null;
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

  boolean hasTypingRedoAfter(Object key) {
    return editToBeUndone() instanceof Step step
        && step.link.key() == key
        && editToBeRedone() instanceof Group group
        && group.canRedo();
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
  public boolean canUndo() {
    return provisionalTarget(false) != null || super.canUndo();
  }

  @Override
  public boolean canRedo() {
    return provisionalTarget(true) != null || super.canRedo();
  }

  @Override
  public String getUndoPresentationName() {
    var group = provisionalTarget(false);
    return group == null ? super.getUndoPresentationName() : group.getUndoPresentationName();
  }

  @Override
  public String getRedoPresentationName() {
    var group = provisionalTarget(true);
    return group == null ? super.getRedoPresentationName() : group.getRedoPresentationName();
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
    replay(undoOrRedoUsesRedo());
  }

  @Override
  public boolean canUndoOrRedo() {
    return provisionalTarget(true) != null
        || provisionalTarget(false) != null
        || super.canUndoOrRedo();
  }

  private boolean undoOrRedoUsesRedo() {
    return provisionalTarget(true) != null
        || provisionalTarget(false) == null && editToBeRedone() != null;
  }

  private @Nullable Group provisionalTarget(boolean redo) {
    var target = draftHistory == null ? null : draftHistory.target(redo);
    return target == null || target.changesCommittedSource ? null : target;
  }

  private void replay(boolean redo) {
    var provisional = provisionalTarget(redo);
    if (provisional != null) {
      if (!canReplay(provisional, redo)) return;
      sealTyping();
      withoutRecording(() -> {
        if (redo) provisional.redo();
        else provisional.undo();
      });
      updateActions();
      return;
    }
    var link = linkAt(redo);
    if (link == null) complete(redo);
    else if (composing()) UIManager.getLookAndFeel().provideErrorFeedback(area);
    else link.replay().accept(redo);
  }

  void complete(boolean redo) {
    var target = redo ? editToBeRedone() : editToBeUndone();
    if (target instanceof Group group && !canReplay(group, redo)) return;
    moveCursor(redo);
  }

  private boolean canReplay(Group group, boolean redo) {
    if (group.canReplay(area, redo, composing())) return true;
    UIManager.getLookAndFeel().provideErrorFeedback(area);
    return false;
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

  private @Nullable Composition composition() {
    return area.getDocument() instanceof SourceDocument source ? source.composition() : null;
  }
}
