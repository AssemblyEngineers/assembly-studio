package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.studio.checkpoint.CheckpointStore.PendingReplay;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.editor.AeEditor.AcceptanceMark;
import org.assemblyengine.studio.editor.AeEditor.DraftMark;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.AcceptanceKind;
import org.jspecify.annotations.Nullable;

/// One shared operation occupies a place in the native undo history of every file it affects. A
/// preview action chooses the latest shared step, not the typing in an unrelated editor.
public final class DesignHistory {
  private static final String TYPING_CHANGED = "The typing history changed. Your changes are kept.";

  /// The name the history gives an accepted change, as its undo and redo commands show it.
  public static String acceptanceTitle(Proposal.Acceptance decision) {
    return acceptanceTitle(decision.kind());
  }

  public static String acceptanceTitle(AcceptanceKind kind) {
    return switch (kind) {
      case CHECKPOINT -> "Keep changes";
      case AGENT -> "Keep agent changes";
      case EXTENSION -> "Accept proposal";
      case SOLVE -> "Accept solve";
      case SURVEY -> "Accept survey";
    };
  }

  /// Undoes or redoes one shared step, then gives `complete` the problem that stopped it, or null
  /// when it finished. `discard` names a file whose later text the step may drop, or is null.
  @FunctionalInterface
  public interface Replay {
    void run(boolean redo, @Nullable Discard discard, Consumer<@Nullable String> complete);
  }

  @FunctionalInterface
  interface ConfirmUndo {
    void ask(
        String name,
        List<Path> files,
        @Nullable CheckDiscard check,
        Consumer<@Nullable String> decision);
  }

  /// A file whose text changed after a shared step, which undoing the step would drop.
  public record Discard(Path file, String laterText) {}

  /// Confirms that the file still holds the text a discard would drop, or throws. An undo that
  /// takes later typing with it checks with no discard.
  @FunctionalInterface
  public interface CheckDiscard {
    void check(@Nullable Discard discard) throws IOException;
  }

  @FunctionalInterface
  interface ConfirmDiscard {
    void ask(String name, Discard discard, CheckDiscard check, Consumer<@Nullable String> decision);
  }

  private sealed interface Link permits Step, Inverse {}

  /// One shared operation in the design history, with the name its undo and redo commands show and
  /// the files it changed.
  public static final class Step implements Link {
    public final String name;
    public final List<Path> files;
    final Replay replay;
    final Runnable discarded;
    final boolean textOnly;
    final @Nullable CheckDiscard checkDiscard;
    boolean retainedInverse;
    Map<Path, String> expectedSaved = Map.of();
    Map<Path, Typing> bundledTyping = Map.of();
    // A visible draft stays in its editor across replay. Its link identifies the exact native
    // cursor from which the next shared move may carry that draft without rewinding it.
    private Map<Path, Link> visibleDraftLinks = new HashMap<>();
    // Tabs that kept their own text over what the step wrote. The step stays out of their history,
    // where it would sit above that typing, until Undo finds them holding what it wrote.
    private final Set<AeEditor> waiting = new HashSet<>();
    private @Nullable String stoppedReplay;
    private @Nullable CheckpointRetry retry;
    private @Nullable String undone;
    private @Nullable String redone;

    public Step(
        String name,
        Collection<Path> files,
        Replay replay,
        Runnable discarded,
        boolean textOnly,
        @Nullable CheckDiscard checkDiscard) {
      this.name = name;
      this.files = List.copyOf(new LinkedHashSet<>(files));
      this.replay = replay;
      this.discarded = discarded;
      this.textOnly = textOnly;
      this.checkDiscard = checkDiscard;
    }

    /// Names what undoing and redoing the step did, for a step whose name alone would not say it
    /// ("Restored your version of grade.ae." rather than "Undid “Reload from disk”.").
    public Step outcomes(@Nullable String undone, @Nullable String redone) {
      this.undone = undone;
      this.redone = redone;
      return this;
    }

    /// What the status line says after the step is undone or redone, or null for its name.
    @Nullable String outcome(boolean redo) {
      return redo ? redone : undone;
    }
  }

  record Inverse(Step step) implements Link {}

  /// The same admission accompanies the commit result even if its original tabs have closed.
  public record KeepAdmission(Map<Path, AcceptanceMark> marks) {
    public KeepAdmission {
      marks = Map.copyOf(marks);
    }

    @Nullable AcceptanceMark mark(Path file) {
      return marks.get(file);
    }
  }

  private record Typing(String before, String after) {
    void apply(AeEditor editor, boolean redo) {
      var changes = TextPatch.between(redo ? before : after, redo ? after : before);
      editor.withoutHistory(() -> {
        for (var change : changes.reversed())
          editor.area().replaceRange(change.text(), change.start(), change.end());
      });
    }
  }

  enum ReopenReason {
    RECREATED,
    DRAFT_RECOVERY
  }

  /// History owns the unmounted editor until replay confirms recreation, Open encounters a
  /// replacement, or the branch retires. Native Redo alone holds no unsaved text to recover.
  private record ParkedDraft(
      Step step,
      AeEditor editor,
      @Nullable Typing typing,
      String baseline,
      Consumer<ReopenReason> reopen) {
    boolean hasDraft() {
      return typing != null;
    }

    boolean readyToReopen() {
      return editor.linkedEdit(true) == step && editor.area().getText().equals(baseline);
    }
  }

  /// Close approval follows the parked entries, since the same path can acquire different typing.
  public record ParkedDraftSnapshot(List<ParkedDraft> drafts) {
    public List<Path> paths() {
      return drafts.stream().map(draft -> draft.editor().file()).toList();
    }
  }

  private record Tail(AeEditor editor, int count, String originalText) {
    Path file() {
      return editor.file();
    }

    Tail rewind() {
      return new Tail(editor, move(false), originalText);
    }

    boolean restore() {
      return move(true) == count && originalText.equals(editor.area().getText());
    }

    private int move(boolean redo) {
      int moved = 0;
      while (moved < count && editor.tryCompleteTyping(redo)) moved++;
      return moved;
    }
  }

  private record CheckpointRetry(@Nullable Discard discard, PendingReplay journal) {}

  private static final class ActiveReplay {
    final Step step;
    // A null revision means the replay deleted the file.
    final Map<Path, @Nullable String> revisions = new HashMap<>();
    final Map<Path, Typing> drafts;
    // The counts here are actual cursor moves. An older Redo entry may follow these groups.
    final LinkedHashMap<Path, Tail> rewound = new LinkedHashMap<>();
    final Set<Path> restoredBeforeRefusal = new LinkedHashSet<>();
    final Set<Path> visibleDrafts = new LinkedHashSet<>();
    @Nullable PendingReplay pending;

    ActiveReplay(Step step, boolean redo) {
      this.step = step;
      pending = step.retry == null ? null : step.retry.journal();
      // Undo's drafts are already visible after an interruption. A redo with no progress can
      // still have a hidden bundle that must come back when the replay completes.
      drafts = new HashMap<>(step.retry != null && !redo ? Map.of() : step.bundledTyping);
    }
  }

  private final Function<Path, @Nullable AeEditor> open;
  private final Function<Path, @Nullable String> savedText;
  private final ConfirmUndo confirmUndo;
  private final ConfirmDiscard confirmDiscard;
  private final Map<Path, String> closedSaved = new HashMap<>();
  private final Runnable changed;
  private final Supplier<@Nullable String> busy;
  private final Consumer<String> report;
  private final LinkedHashSet<Step> order = new LinkedHashSet<>();
  private final LinkedHashSet<Step> applied = new LinkedHashSet<>();
  private final LinkedHashSet<Step> undone = new LinkedHashSet<>();
  private final Map<Path, ParkedDraft> parkedDrafts = new LinkedHashMap<>();
  // Confined to the event thread until the replay's file and editor results have been published.
  private @Nullable ActiveReplay activeReplay;
  private boolean confirming;
  // What an acceptance wrote, while its step is being recorded.
  private Map<Path, String> written = Map.of();

  DesignHistory(
      Function<Path, @Nullable AeEditor> open,
      Runnable changed,
      Supplier<@Nullable String> busy,
      Consumer<String> report,
      Function<Path, @Nullable String> savedText,
      ConfirmUndo confirmUndo,
      ConfirmDiscard confirmDiscard) {
    this.open = open;
    this.changed = changed;
    this.busy = busy;
    this.report = report;
    this.savedText = savedText;
    this.confirmUndo = confirmUndo;
    this.confirmDiscard = confirmDiscard;
  }

  boolean replaying() {
    return activeReplay != null;
  }

  /// The replay in progress, which everything that reports back to a replay runs inside.
  private ActiveReplay active() {
    return Objects.requireNonNull(activeReplay, "No design edit is replaying");
  }

  ParkedDraftSnapshot parkedDraftsForClose() {
    return new ParkedDraftSnapshot(
        parkedDrafts.values().stream().filter(ParkedDraft::hasDraft).toList());
  }

  /// Receives the exact text a replay wrote, or null for a deletion, before it reports success.
  /// Reading the live file here could mistake a later writer's revision for our own.
  void replayedRevision(Path file, @Nullable String text) {
    active().revisions.put(file, text);
  }

  /// Records the files that reached disk even though the checkpoint did not advance.
  void checkpointReplayStopped(RestoredFiles files) {
    active().restoredBeforeRefusal.addAll(files.written().keySet());
    active().restoredBeforeRefusal.addAll(files.deleted());
  }

  void checkpointReplayJournal(@Nullable PendingReplay pending) {
    active().pending = pending;
  }

  @Nullable PendingReplay checkpointReplayContinuation() {
    return activeReplay == null ? null : activeReplay.pending;
  }

  boolean hasReplayDraft(Path file) {
    return active().drafts.containsKey(file);
  }

  /// Admits an already visible draft for checkpoint replay. The saved revision is still checked by
  /// the checkpoint, while the editor keeps ownership of its text and native typing.
  boolean retainVisibleReplayDraft(AeEditor editor, boolean redo) {
    var file = editor.file();
    if (activeReplay == null || hasReplayDraft(file)) return false;
    if (activeReplay.pending == null && visibleDraftLink(activeReplay.step, editor, redo) == null)
      return false;
    activeReplay.visibleDrafts.add(file);
    return true;
  }

  boolean retainsVisibleReplayDraft(Path file) {
    return activeReplay != null && activeReplay.visibleDrafts.contains(file);
  }

  /// On successful deletion, the original editor is needed for bundled text or native Redo.
  boolean shouldPark(AeEditor editor) {
    return hasReplayDraft(editor.file()) || editor.hasTypingRedoAfterHistoryStep(active().step);
  }

  boolean isParked(AeEditor editor) {
    var parked = parkedDrafts.get(editor.file());
    return parked != null && parked.editor() == editor;
  }

  void parkDeletedDraft(AeEditor editor, Consumer<ReopenReason> reopen) {
    var file = editor.file();
    var draft = active().drafts.get(file);
    var baseline = draft == null ? editor.area().getText() : draft.before();
    parkedDrafts.put(file, new ParkedDraft(active().step, editor, draft, baseline, reopen));
  }

  Set<AeEditor> reopenReplayEditors(Set<Path> files, ReopenReason reason) {
    var reopened = new LinkedHashSet<AeEditor>();
    for (var parked : List.copyOf(parkedDrafts.values())) {
      if (parked.step() != active().step || !files.contains(parked.editor().file())) continue;
      reopen(parked, reason);
      reopened.add(parked.editor());
    }
    return reopened;
  }

  /// Open resolves the parked entry before a tab can be mounted for that path. A recovered draft
  /// keeps its missing baseline so the caller can show the disk version as a conflict.
  void resolveParkedEditorForOpen(Path file) {
    if (!parkedDrafts.containsKey(file)) return;
    invalidateRedo(List.of(file));
    var parked = parkedDrafts.get(file);
    if (parked == null) return;
    // A pending journal keeps its step. Transfer only this file's typing to the visible editor
    // so continuation can advance its saved baseline without replaying the draft a second time.
    if (parked.hasDraft()) {
      var hidden = new HashMap<>(parked.step().bundledTyping);
      hidden.remove(file);
      parked.step().bundledTyping = Map.copyOf(hidden);
    }
    retireParkedEditor(parked);
  }

  private void retireParkedDrafts(Step step) {
    for (var parked : List.copyOf(parkedDrafts.values())) {
      if (parked.step() == step) retireParkedEditor(parked);
    }
  }

  private void retireParkedEditor(ParkedDraft parked) {
    var typing = parked.typing();
    if (typing != null) {
      reopen(parked, ReopenReason.DRAFT_RECOVERY);
      restoreDraft(parked.editor(), typing.after());
    } else {
      parkedDrafts.remove(parked.editor().file());
      parked.editor().dispose();
    }
  }

  private void reopen(ParkedDraft parked, ReopenReason reason) {
    parkedDrafts.remove(parked.editor().file());
    parked.reopen().accept(reason);
  }

  void remember(Step step) {
    remember(step, false);
  }

  /// A review restored from disk already occupies the redo side of each source history.
  void remember(Step step, boolean alreadyUndone) {
    remember(step, alreadyUndone, Map.of(), null);
  }

  void rememberAcceptance(Step step, Map<Path, DraftMark> draft, KeepAdmission admission) {
    remember(step, false, draft, admission);
  }

  private void remember(
      Step step,
      boolean alreadyUndone,
      Map<Path, DraftMark> draft,
      @Nullable KeepAdmission admission) {
    if (step.files.isEmpty()) return;
    if (!alreadyUndone) invalidateRedo(step.files);
    order.add(step);
    (alreadyUndone ? undone : applied).add(step);
    captureSaved(step);
    var replaced = new LinkedHashSet<Object>();
    for (Path file : step.files) {
      var editor = open.apply(file);
      if (editor == null) continue;
      if (keptItsOwnText(editor)) {
        step.waiting.add(editor);
        continue;
      }
      if (admission == null) append(editor, step);
      else
        replaced.addAll(
            editor.publishHistoryAcceptance(
                step, step.name, replayLink(step, false), draft.get(file), admission.mark(file)));
      if (alreadyUndone) editor.completeLinkedEdit(false);
    }
    // One coalesced link may also live in another affected tab. Resolve each tab's draft range
    // before removing those links from the other histories.
    for (var mark : replaced) {
      if (mark instanceof Step old) forget(old);
      else if (mark instanceof Inverse inverse) forget(inverse.step());
    }
    changed.run();
  }

  /// Whether the file was just written under a tab that holds other text.
  private boolean keptItsOwnText(AeEditor editor) {
    var text = written.get(editor.file());
    return text != null && !text.equals(editor.area().getText());
  }

  /// Takes what the step's files hold on disk now as what the step left there. A step whose edit is
  /// saved as a part of it, as Move block's is, can then be undone after that save, which would
  /// otherwise read as later saved text the undo must not replace.
  void savedWith(Step step) {
    if (applied.contains(step)) captureSaved(step);
  }

  void tabClosed(Path file, String saved) {
    for (var step : order) {
      step.visibleDraftLinks.remove(file);
      step.waiting.removeIf(editor -> editor.file().equals(file));
    }
    if (order.stream().anyMatch(step -> step.expectedSaved.containsKey(file)))
      closedSaved.put(file, saved);
  }

  /// Runs `publish`, which records the step of an acceptance that wrote `written`. The step expects
  /// that text whatever the tabs show while it is recorded.
  void recordingWritten(Map<Path, String> written, Runnable publish) {
    // A tab closed while the files were written left the text from before them.
    written.forEach(closedSaved::replace);
    this.written = written;
    try {
      publish.run();
    } finally {
      this.written = Map.of();
    }
  }

  private void captureSaved(Step step) {
    captureSaved(step, written);
  }

  private void captureSaved(Step step, Map<Path, ? extends @Nullable String> published) {
    if (step.textOnly) return;
    var captured = new HashMap<Path, String>();
    for (Path file : step.files) {
      var text = published.containsKey(file) ? published.get(file) : savedText.apply(file);
      if (text != null) captured.put(file, text);
    }
    step.expectedSaved = captured;
  }

  void attach(AeEditor editor) {
    for (var step : order) {
      step.waiting.remove(editor);
      if (!applied.contains(step) || !step.files.contains(editor.file())) continue;
      append(editor, step);
      if (!step.textOnly) step.expectedSaved.putIfAbsent(editor.file(), editor.area().getText());
    }
    int redo = 0;
    for (var step : undone.reversed()) {
      if (!step.files.contains(editor.file())) continue;
      append(editor, step);
      if (!step.textOnly) step.expectedSaved.putIfAbsent(editor.file(), editor.area().getText());
      redo++;
    }
    for (int i = 0; i < redo; i++) editor.completeLinkedEdit(false);
  }

  private void append(AeEditor editor, Link mark) {
    boolean inverse = mark instanceof Inverse;
    var step = inverse ? ((Inverse) mark).step() : (Step) mark;
    var name = inverse ? "Undo " + step.name : step.name;
    editor.appendHistoryStep(mark, name, replayLink(step, inverse));
  }

  private Consumer<Boolean> replayLink(Step step, boolean inverse) {
    return redo ->
        replay(step, redo != inverse)
            .thenAccept(refusal ->
                refusal
                    .or(() -> Optional.ofNullable(step.outcome(redo != inverse)))
                    .ifPresent(report));
  }

  void invalidateRedo(Collection<Path> changedFiles) {
    if (undone.isEmpty()) return;
    var affected = new LinkedHashSet<>(changedFiles);
    for (var iterator = undone.reversed().iterator(); iterator.hasNext(); ) {
      var step = iterator.next();
      if (step.files.stream().noneMatch(affected::contains)) continue;
      // Typing can branch from the visible draft while the journal still owns this replay.
      if (step.retry != null) continue;
      affected.addAll(step.files);
      iterator.remove();
      // A selective undo is itself an applied source step, even after a new branch makes
      // redo unavailable from the preview.
      if (step.retainedInverse) retireParkedDrafts(step);
      else forget(step);
    }
  }

  void forget(Step step) {
    if (!order.remove(step)) return;
    undone.remove(step);
    applied.remove(step);
    for (Path file : step.files) {
      var editor = open.apply(file);
      if (editor != null) {
        editor.forgetHistoryStep(step);
        editor.forgetHistoryStep(new Inverse(step));
      }
    }
    retireParkedDrafts(step);
    step.discarded.run();
  }

  void close() {
    for (var step : order) step.discarded.run();
    order.clear();
    undone.clear();
    applied.clear();
    closedSaved.clear();
    for (var parked : parkedDrafts.values()) parked.editor().dispose();
    parkedDrafts.clear();
  }

  @Nullable Step latest(boolean redo) {
    var stack = redo ? undone : applied;
    return stack.reversed().stream()
        .filter(step -> step.retry != null)
        .findFirst()
        .orElseGet(() -> stack.isEmpty() ? null : stack.getLast());
  }

  private @Nullable Discard discardCandidate(@Nullable Step step, boolean redo) {
    if (step == null
        || redo
        || step.retry != null
        || step.checkDiscard == null
        || !step.bundledTyping.isEmpty()) return null;
    Discard discard = null;
    for (Path file : step.files) {
      var editor = open.apply(file);
      if (editor != null) {
        if (editor.typingAboveHistoryStep(step) != 0
            || !editor.area().getText().equals(savedText.apply(file))) return null;
        continue;
      }
      var expected = step.expectedSaved.get(file);
      var actual = closedSaved.get(file);
      if (actual == null || !laterSavedText(expected, actual)) continue;
      if (discard != null) return null;
      discard = new Discard(file, actual);
    }
    return discard;
  }

  @Nullable String blocked(@Nullable Step step, boolean redo) {
    return blocked(step, redo, discardCandidate(step, redo));
  }

  private @Nullable String blocked(@Nullable Step step, boolean redo, @Nullable Discard discard) {
    if (step == null || !order.contains(step) || redo == applied.contains(step)) return none(redo);
    if (replaying() || confirming) return "Wait for the current edit to finish.";
    var unavailable = busy.get();
    if (unavailable != null) return unavailable;
    if (step.stoppedReplay != null) return step.stoppedReplay;
    if (step.retry != null) return continuationBlocker(step, redo);
    if (step.textOnly) return null;
    for (var file : step.files) {
      var blocker = fileBlocker(step, redo, file, discard);
      if (blocker != null) return blocker;
    }
    return null;
  }

  private @Nullable String continuationBlocker(Step step, boolean redo) {
    if (!redo) return null;
    // A hidden bundle needs its original editor position. For visible drafts, saved versions
    // may have advanced during the interrupted replay, so the journal verifies them.
    for (var file : step.bundledTyping.keySet()) {
      var blocker = editorBlocker(step, true, file, open.apply(file));
      if (blocker != null) return blocker;
    }
    return null;
  }

  private @Nullable String fileBlocker(
      Step step, boolean redo, Path file, @Nullable Discard discard) {
    var editor = open.apply(file);
    var actual = editor == null ? closedSaved.get(file) : savedText.apply(file);
    if (laterSavedText(step.expectedSaved.get(file), actual)) {
      if (discard != null && file.equals(discard.file())) return null;
      return action(step, redo)
          + " would replace later saved text in "
          + file
          + ". Your changes are kept.";
    }
    return editorBlocker(step, redo, file, editor);
  }

  private @Nullable String editorBlocker(
      Step step, boolean redo, Path file, @Nullable AeEditor editor) {
    var parked = parkedDrafts.get(file);
    if (parked != null && parked.step() == step) {
      if (redo && editor == null && parked.readyToReopen()) return null;
      return action(step, redo)
          + " cannot restore the typing in "
          + file
          + ". Your changes are kept.";
    }
    if (editor == null) {
      if (!step.bundledTyping.containsKey(file)) return null;
      return "Open " + file + " to " + (redo ? "redo " : "undo ") + step.name + " with its typing.";
    }
    if (visibleDraftLink(step, editor, redo) != null || reaches(step, redo, file, editor))
      return null;
    return action(step, redo)
        + " needs "
        + file
        + " as it was "
        + (redo ? "before" : "after")
        + " the edit. Your later changes are kept.";
  }

  private static boolean reaches(Step step, boolean redo, Path file, AeEditor editor) {
    if (step.waiting.contains(editor))
      return editor.area().getText().equals(step.expectedSaved.get(file));
    return redo ? editor.linkedEdit(true) == step : editor.typingAboveHistoryStep(step) >= 0;
  }

  private static @Nullable Link visibleDraftLink(Step step, AeEditor editor, boolean redo) {
    var link = step.visibleDraftLinks.get(editor.file());
    if (link != null && editor.linkedEdit(redo != (link instanceof Inverse)) == link) return link;
    return null;
  }

  private static boolean laterSavedText(@Nullable String expected, @Nullable String actual) {
    return expected != null && actual != null && !expected.equals(actual);
  }

  private static String none(boolean redo) {
    return redo ? "No design edit to redo." : "No design edit to undo.";
  }

  private static String action(Step step, boolean redo) {
    return (redo ? "Redo " : "Undo ") + step.name;
  }

  private Map<Path, Tail> laterTyping(Step step, boolean redo) {
    if (redo || step.textOnly) return Map.of();
    var tails = new LinkedHashMap<Path, Tail>();
    for (Path file : step.files) {
      var editor = open.apply(file);
      if (editor == null || visibleDraftLink(step, editor, false) != null) continue;
      int count = editor.typingAboveHistoryStep(step);
      if (count > 0) tails.put(file, new Tail(editor, count, editor.area().getText()));
    }
    return tails;
  }

  CompletableFuture<Optional<String>> replay(@Nullable Step step, boolean redo) {
    if (step == null) return CompletableFuture.completedFuture(Optional.of(none(redo)));
    var discard = discardCandidate(step, redo);
    String blocker = blocked(step, redo, discard);
    if (blocker != null) return CompletableFuture.completedFuture(Optional.of(blocker));
    var result = new CompletableFuture<Optional<String>>();
    if (step.retry != null) {
      performReplay(step, redo, step.retry.discard(), Map.of(), result);
      return result;
    }
    var tails = laterTyping(step, redo);
    if (tails.isEmpty() && discard == null) {
      performReplay(step, redo, null, tails, result);
    } else {
      confirming = true;
      Consumer<@Nullable String> decision =
          refusal -> {
            confirming = false;
            if (refusal != null) {
              result.complete(Optional.of(refusal));
              return;
            }
            var latestDiscard = discardCandidate(step, redo);
            var problem = blocked(step, redo, latestDiscard);
            if (problem != null
                || !Objects.equals(discard, latestDiscard)
                || !tails.equals(laterTyping(step, redo))) {
              result.complete(
                  Optional.of(
                      problem != null
                          ? problem
                          : changedSinceAsked(
                              discard, latestDiscard, tails, laterTyping(step, redo))));
              return;
            }
            performReplay(step, redo, discard, tails, result);
          };
      if (discard == null)
        confirmUndo.ask(step.name, List.copyOf(tails.keySet()), step.checkDiscard, decision);
      else
        confirmDiscard.ask(
            // A discard is only found for a step that can check it.
            step.name, discard, Objects.requireNonNull(step.checkDiscard), decision);
    }
    return result;
  }

  /// Names the files whose later text differs from what the person was asked about, so a decision
  /// that covers several files says which one moved.
  private static String changedSinceAsked(
      @Nullable Discard asked,
      @Nullable Discard now,
      Map<Path, Tail> before,
      Map<Path, Tail> after) {
    var changed = new LinkedHashSet<Path>();
    if (!Objects.equals(asked, now)) {
      if (asked != null) changed.add(asked.file());
      if (now != null) changed.add(now.file());
    }
    for (var file : before.keySet())
      if (!before.get(file).equals(after.get(file))) changed.add(file);
    for (var file : after.keySet()) if (!before.containsKey(file)) changed.add(file);
    var names = changed.stream().map(Path::toString).toList();
    return names.isEmpty()
        ? "The design changed. Nothing was undone."
        : String.join(", ", names) + " changed after Studio asked. Nothing was undone.";
  }

  private void performReplay(
      Step step,
      boolean redo,
      @Nullable Discard discard,
      Map<Path, Tail> tails,
      CompletableFuture<Optional<String>> result) {
    // Check every tail against its source before the first cursor or document changes.
    if (tails.values().stream()
        .anyMatch(tail -> !tail.editor().canRewindTyping(step, tail.count()))) {
      result.complete(Optional.of(TYPING_CHANGED));
      return;
    }
    // Every waiting tab holds the written text, or the replay was blocked.
    for (var editor : step.waiting) append(editor, step);
    step.waiting.clear();
    activeReplay = new ActiveReplay(step, redo);
    if (step.retry == null && !redo && !rewindTyping(tails.values())) {
      try {
        recoverRefusedRewind(step);
      } finally {
        endReplay();
      }
      result.complete(Optional.of(TYPING_CHANGED));
      return;
    }
    step.replay.run(
        redo,
        discard,
        problem -> {
          try {
            completeReplay(step, redo, discard, problem);
          } finally {
            endReplay();
          }
          result.complete(Optional.ofNullable(problem));
        });
  }

  private void completeReplay(
      Step step, boolean redo, @Nullable Discard discard, @Nullable String problem) {
    if (problem == null) {
      finishReplay(step, redo, discard);
      step.retry = null;
      return;
    }
    recoverRefusedReplay(step, redo, problem);
    var pending = active().pending;
    if (pending != null) {
      step.retry = new CheckpointRetry(discard, pending);
    } else if (step.retry != null) {
      step.retry = null;
      step.stoppedReplay = problem;
    }
  }

  private void endReplay() {
    activeReplay = null;
    changed.run();
  }

  private void finishReplay(Step step, boolean redo, @Nullable Discard discard) {
    recordReplay(step, redo, discard);
    if (redo) {
      applyTyping(active().drafts, true);
    } else if (step.retry != null) {
      step.bundledTyping = Map.of();
    } else if (!active().rewound.isEmpty()) {
      // Only a successful undo can move the typing out of the native redo stacks.
      for (var tail : active().rewound.values())
        tail.editor().discardRedoAfterHistoryStep(step, tail.count());
      step.bundledTyping = Map.copyOf(active().drafts);
    }
  }

  private boolean rewindTyping(Collection<Tail> tails) {
    for (var tail : tails) {
      var rewound = tail.rewind();
      if (rewound.count() > 0) active().rewound.put(tail.file(), rewound);
      if (rewound.count() != tail.count()) return false;
    }
    var drafts = active().drafts;
    applyTyping(drafts, false);
    for (var tail : tails)
      drafts.put(tail.file(), new Typing(tail.editor().area().getText(), tail.originalText()));
    return true;
  }

  private void recoverRefusedRewind(Step step) {
    // A document listener can intervene after preflight. Only native groups have moved so far.
    for (var rewound : active().rewound.reversed().values()) {
      if (rewound.restore()) continue;
      restoreDraft(rewound.editor(), rewound.originalText());
      step.stoppedReplay = TYPING_CHANGED;
    }
  }

  private void recoverRefusedReplay(Step step, boolean redo, String problem) {
    var restored = active().restoredBeforeRefusal;
    if (!restored.isEmpty()) {
      // The link still separates native edits made on either side of the acceptance in tabs
      // that kept their baseline. The shared step can no longer move all those cursors together.
      if (active().pending == null) step.stoppedReplay = problem;
      restored.forEach(closedSaved::remove);
    }
    if (step.retry != null && active().drafts.isEmpty()) return;
    if (redo) {
      recoverRefusedRedo(step, restored);
      return;
    }
    restored.forEach(this::restoreReplayDraft);
    active()
        .drafts
        .forEach((file, draft) -> {
          if (!restored.contains(file)
              && !recoverTyping(
                  file, draft, step.bundledTyping.get(file), active().rewound.get(file))
              && active().pending == null) step.stoppedReplay = problem;
        });
  }

  private void recoverRefusedRedo(Step step, Set<Path> restored) {
    boolean journalRefused = step.retry != null && active().pending == null;
    if (restored.isEmpty() && !journalRefused) return;
    // Once a baseline advances or the journal is refused, the shared link can no longer bring
    // the bundle back. Publish every draft, including those on their original baselines.
    var drafts = active().drafts.keySet();
    reopenReplayEditors(drafts, ReopenReason.DRAFT_RECOVERY);
    var resetHistory = new LinkedHashSet<>(restored);
    resetHistory.addAll(drafts);
    resetHistory.forEach(this::restoreReplayDraft);
    step.bundledTyping = Map.of();
  }

  private void restoreReplayDraft(Path file) {
    if (retainsVisibleReplayDraft(file)) return;
    var editor = open.apply(file);
    var draft = active().drafts.get(file);
    if (editor != null) restoreDraft(editor, draft == null ? null : draft.after());
  }

  private boolean recoverTyping(
      Path file, Typing draft, @Nullable Typing bundled, @Nullable Tail rewound) {
    var editor = open.apply(file);
    if (editor == null) return false;
    if (draft.before().equals(editor.area().getText())
        && (rewound == null || rewound.editor() == editor)) {
      if (bundled != null) bundled.apply(editor, true);
      if (rewound == null || rewound.restore()) return true;
    }
    restoreDraft(editor, draft.after());
    return false;
  }

  private void restoreDraft(AeEditor editor, @Nullable String draft) {
    // Native offsets belong to the previous baseline. Keep the exact draft and the shared
    // links, while retiring native edits that could now target different text.
    editor.area().discardAllEdits();
    attach(editor);
    if (draft != null && !draft.equals(editor.area().getText()))
      editor.withoutHistory(
          () -> editor.area().replaceRange(draft, 0, editor.area().getDocument().getLength()));
  }

  private void applyTyping(Map<Path, Typing> typing, boolean redo) {
    // A replay is only admitted with the files whose typing it moves open.
    typing.forEach((file, saved) -> saved.apply(Objects.requireNonNull(open.apply(file)), redo));
  }

  private void recordReplay(Step step, boolean redo, @Nullable Discard discard) {
    if (discard != null) closedSaved.remove(discard.file());
    // Older steps still expect their own revisions. Keep the shared observation current so they
    // can distinguish the preceding replay from typing saved after the step.
    active()
        .revisions
        .forEach((file, text) -> {
          if (text == null) closedSaved.remove(file);
          else closedSaved.put(file, text);
        });
    captureSaved(step, active().revisions);
    (redo ? undone : applied).remove(step);
    (redo ? applied : undone).add(step);
    var visibleDraftLinks = new HashMap<Path, Link>();
    for (var file : step.files) {
      var editor = open.apply(file);
      var parked = parkedDrafts.get(file);
      if (editor == null && parked != null && parked.step() == step) editor = parked.editor();
      if (editor == null) continue;
      var link = advanceHistoryMark(editor, step, redo);
      if (retainsVisibleReplayDraft(file)) visibleDraftLinks.put(file, link);
    }
    step.visibleDraftLinks = visibleDraftLinks;
  }

  private Link advanceHistoryMark(AeEditor editor, Step step, boolean redo) {
    var link = adjacentReplayLink(editor, step, redo);
    if (link != null) {
      editor.completeLinkedEdit(redo != (link instanceof Inverse));
      return link;
    }
    if (step.retry != null) {
      // Typing during an interruption can leave the old link below the cursor or clear it.
      // Record the replay at the current position, ahead of the editor's queued Redo.
      editor.insertReplayedHistoryStep(step, step.name, replayLink(step, false), redo);
      return step;
    }
    // A selective undo across later edits is itself a new applied source step.
    if (!redo) step.retainedInverse = true;
    link = redo ? step : new Inverse(step);
    append(editor, link);
    return link;
  }

  private static @Nullable Link adjacentReplayLink(AeEditor editor, Step step, boolean redo) {
    var visible = visibleDraftLink(step, editor, redo);
    if (visible != null) return visible;
    if (editor.linkedEdit(redo) == step) return step;
    if (editor.linkedEdit(!redo) instanceof Inverse inverse && inverse.step() == step)
      return inverse;
    return null;
  }
}
