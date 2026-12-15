package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.editor.AeEditor.AcceptanceMark;
import org.assemblyengine.studio.editor.AeEditor.DraftMark;

/// One shared operation occupies a place in the native undo history of every file it affects. A
/// preview action chooses the latest shared step, not the typing in an unrelated editor.
final class DesignHistory {
  @FunctionalInterface
  interface Replay {
    void run(boolean redo, Discard discard, Consumer<String> complete);
  }

  @FunctionalInterface
  interface ConfirmUndo {
    void ask(String name, List<Path> files, CheckDiscard check, Consumer<String> decision);
  }

  record Discard(Path file, String laterText) {}

  @FunctionalInterface
  interface CheckDiscard {
    void check(Discard discard) throws IOException;
  }

  @FunctionalInterface
  interface ConfirmDiscard {
    void ask(String name, Discard discard, CheckDiscard check, Consumer<String> decision);
  }

  static final class Step {
    final String name;
    final List<Path> files;
    final Replay replay;
    final Runnable discarded;
    final boolean textOnly;
    final CheckDiscard checkDiscard;
    boolean retainedInverse;
    Map<Path, String> expectedSaved = Map.of();
    Map<Path, Typing> bundledTyping = Map.of();
    private String stoppedReplay;
    private String undone;
    private String redone;

    Step(
        String name,
        Collection<Path> files,
        Replay replay,
        Runnable discarded,
        boolean textOnly,
        CheckDiscard checkDiscard) {
      this.name = name;
      this.files = List.copyOf(new LinkedHashSet<>(files));
      this.replay = replay;
      this.discarded = discarded;
      this.textOnly = textOnly;
      this.checkDiscard = checkDiscard;
    }

    /// Names what undoing and redoing the step did, for a step whose name alone would not say it
    /// ("Restored your version of grade.ae." rather than "Undid “Reload from disk”.").
    Step outcomes(String undone, String redone) {
      this.undone = undone;
      this.redone = redone;
      return this;
    }

    /// What the status line says after the step is undone or redone, or null for its name.
    String outcome(boolean redo) {
      return redo ? redone : undone;
    }
  }

  record Inverse(Step step) {}

  /// The same admission accompanies the commit result even if its original tabs have closed.
  record KeepAdmission(Map<Path, AcceptanceMark> marks) {
    KeepAdmission {
      marks = Map.copyOf(marks);
    }

    AcceptanceMark mark(Path file) {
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

  private record Tail(AeEditor editor, int count, String originalText) {
    Path file() {
      return editor.file();
    }

    void roll(boolean redo) {
      for (int i = 0; i < count; i++) editor.completeLinkedEdit(redo);
    }
  }

  private static final class ActiveReplay {
    // A null revision means the replay deleted the file.
    final Map<Path, String> revisions = new HashMap<>();
    final Map<Path, Typing> drafts = new HashMap<>();
    final Set<Path> restoredBeforeRefusal = new LinkedHashSet<>();
  }

  private final Function<Path, AeEditor> open;
  private final Function<Path, String> savedText;
  private final ConfirmUndo confirmUndo;
  private final ConfirmDiscard confirmDiscard;
  private final Map<Path, String> closedSaved = new HashMap<>();
  private final Runnable changed;
  private final java.util.function.Supplier<String> busy;
  private final Consumer<String> report;
  private final LinkedHashSet<Step> order = new LinkedHashSet<>();
  private final LinkedHashSet<Step> applied = new LinkedHashSet<>();
  private final LinkedHashSet<Step> undone = new LinkedHashSet<>();
  // Confined to the event thread until the replay's file and editor results have been published.
  private ActiveReplay activeReplay;
  private boolean confirming;

  DesignHistory(
      Function<Path, AeEditor> open,
      Runnable changed,
      java.util.function.Supplier<String> busy,
      Consumer<String> report,
      Function<Path, String> savedText,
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

  /// Receives the exact text a replay wrote, or null for a deletion, before it reports success.
  /// Reading the live file here could mistake a later writer's revision for our own.
  void replayedRevision(Path file, String text) {
    activeReplay.revisions.put(file, text);
  }

  /// Records the files that reached disk even though the checkpoint did not advance. A deleted file
  /// with a rewound draft must keep its tab until that draft can be put back.
  Set<Path> checkpointReplayStopped(RestoredFiles files) {
    activeReplay.restoredBeforeRefusal.addAll(files.written().keySet());
    activeReplay.restoredBeforeRefusal.addAll(files.deleted());
    var keepOpen = new LinkedHashSet<>(files.deleted());
    keepOpen.retainAll(activeReplay.drafts.keySet());
    return keepOpen;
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
      Step step, boolean alreadyUndone, Map<Path, DraftMark> draft, KeepAdmission admission) {
    if (step.files.isEmpty()) return;
    if (!alreadyUndone) invalidateRedo(step.files);
    order.add(step);
    (alreadyUndone ? undone : applied).add(step);
    captureSaved(step);
    var replaced = new LinkedHashSet<Object>();
    for (Path file : step.files) {
      var editor = open.apply(file);
      if (editor == null) continue;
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

  /// Takes what the step's files hold on disk now as what the step left there. A step whose edit is
  /// saved as a part of it, as Move block's is, can then be undone after that save, which would
  /// otherwise read as later saved text the undo must not replace.
  void savedWith(Step step) {
    if (applied.contains(step)) captureSaved(step);
  }

  void tabClosed(Path file, String saved) {
    if (order.stream().anyMatch(step -> step.expectedSaved.containsKey(file)))
      closedSaved.put(file, saved);
  }

  private void captureSaved(Step step) {
    captureSaved(step, Map.of());
  }

  private void captureSaved(Step step, Map<Path, String> published) {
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

  private void append(AeEditor editor, Object mark) {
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
      affected.addAll(step.files);
      iterator.remove();
      // A selective undo is itself an applied source step, even after a new branch makes
      // redo unavailable from the preview.
      if (!step.retainedInverse) forget(step);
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
    step.discarded.run();
  }

  void close() {
    for (var step : order) step.discarded.run();
    order.clear();
    undone.clear();
    applied.clear();
    closedSaved.clear();
  }

  Step latest(boolean redo) {
    var stack = redo ? undone : applied;
    return stack.isEmpty() ? null : stack.getLast();
  }

  private Discard discardCandidate(Step step, boolean redo) {
    if (step == null || redo || step.checkDiscard == null || !step.bundledTyping.isEmpty())
      return null;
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
      if (!laterSavedText(expected, actual)) continue;
      if (discard != null) return null;
      discard = new Discard(file, actual);
    }
    return discard;
  }

  String blocked(Step step, boolean redo) {
    return blocked(step, redo, discardCandidate(step, redo));
  }

  private String blocked(Step step, boolean redo, Discard discard) {
    if (step == null || !order.contains(step) || redo == applied.contains(step))
      return redo ? "No design edit to redo." : "No design edit to undo.";
    if (replaying() || confirming) return "Wait for the current edit to finish.";
    var unavailable = busy.get();
    if (unavailable != null) return unavailable;
    if (step.stoppedReplay != null) return step.stoppedReplay;
    if (step.textOnly) return null;
    for (var file : step.files) {
      var blocker = fileBlocker(step, redo, file, discard);
      if (blocker != null) return blocker;
    }
    return null;
  }

  private String fileBlocker(Step step, boolean redo, Path file, Discard discard) {
    var editor = open.apply(file);
    var actual = editor == null ? closedSaved.get(file) : savedText.apply(file);
    if (laterSavedText(step.expectedSaved.get(file), actual)) {
      if (discard != null && file.equals(discard.file())) return null;
      return action(step, redo)
          + " would replace later saved text in "
          + file
          + ". Your changes are kept.";
    }
    if (editor == null) {
      if (!step.bundledTyping.containsKey(file)) return null;
      return "Open " + file + " to " + (redo ? "redo " : "undo ") + step.name + " with its typing.";
    }
    if (redo ? editor.linkedEdit(true) == step : editor.typingAboveHistoryStep(step) >= 0)
      return null;
    return action(step, redo)
        + " needs "
        + file
        + " as it was "
        + (redo ? "before" : "after")
        + " the edit. Your later changes are kept.";
  }

  private static boolean laterSavedText(String expected, String actual) {
    return expected != null && actual != null && !expected.equals(actual);
  }

  private static String action(Step step, boolean redo) {
    return (redo ? "Redo " : "Undo ") + step.name;
  }

  private Map<Path, Tail> laterTyping(Step step, boolean redo) {
    if (redo || step.textOnly) return Map.of();
    var tails = new LinkedHashMap<Path, Tail>();
    for (Path file : step.files) {
      var editor = open.apply(file);
      if (editor == null) continue;
      int count = editor.typingAboveHistoryStep(step);
      if (count > 0) tails.put(file, new Tail(editor, count, editor.area().getText()));
    }
    return tails;
  }

  CompletableFuture<Optional<String>> replay(Step step, boolean redo) {
    var discard = discardCandidate(step, redo);
    String blocker = blocked(step, redo, discard);
    if (blocker != null) return CompletableFuture.completedFuture(Optional.of(blocker));
    var result = new CompletableFuture<Optional<String>>();
    var tails = laterTyping(step, redo);
    if (tails.isEmpty() && discard == null) {
      performReplay(step, redo, null, tails, result);
    } else {
      confirming = true;
      Consumer<String> decision =
          refusal -> {
            confirming = false;
            if (refusal != null) {
              result.complete(Optional.of(refusal));
              return;
            }
            var latestDiscard = discardCandidate(step, redo);
            var problem = blocked(step, redo, latestDiscard);
            if (problem != null
                || !java.util.Objects.equals(discard, latestDiscard)
                || !tails.equals(laterTyping(step, redo))) {
              result.complete(
                  Optional.of(
                      problem != null ? problem : "The design changed. Nothing was undone."));
              return;
            }
            performReplay(step, redo, discard, tails, result);
          };
      if (discard == null)
        confirmUndo.ask(step.name, List.copyOf(tails.keySet()), step.checkDiscard, decision);
      else confirmDiscard.ask(step.name, discard, step.checkDiscard, decision);
    }
    return result;
  }

  private void performReplay(
      Step step,
      boolean redo,
      Discard discard,
      Map<Path, Tail> tails,
      CompletableFuture<Optional<String>> result) {
    activeReplay = new ActiveReplay();
    if (!redo) rewindTyping(step.bundledTyping, tails.values(), activeReplay.drafts);
    step.replay.run(
        redo,
        discard,
        problem -> {
          try {
            if (problem == null) finishReplay(step, redo, discard, tails.values());
            else recoverRefusedReplay(step, tails, problem);
          } finally {
            activeReplay = null;
            changed.run();
          }
          result.complete(Optional.ofNullable(problem));
        });
  }

  private void finishReplay(Step step, boolean redo, Discard discard, Collection<Tail> tails) {
    recordReplay(step, redo, discard);
    if (redo) {
      applyTyping(step.bundledTyping, true);
    } else if (!tails.isEmpty()) {
      // Only a successful undo can move the typing out of the native redo stacks.
      for (var tail : tails) tail.editor().discardRedoAfterHistoryStep(step);
      step.bundledTyping = Map.copyOf(activeReplay.drafts);
    }
  }

  private void rewindTyping(
      Map<Path, Typing> typing, Collection<Tail> tails, Map<Path, Typing> drafts) {
    tails.forEach(tail -> tail.roll(false));
    applyTyping(typing, false);
    drafts.putAll(typing);
    for (var tail : tails)
      drafts.put(tail.file(), new Typing(tail.editor().area().getText(), tail.originalText()));
  }

  private void recoverRefusedReplay(Step step, Map<Path, Tail> tails, String problem) {
    var restored = activeReplay.restoredBeforeRefusal;
    if (!restored.isEmpty()) {
      // The link still separates native edits made on either side of the acceptance in tabs
      // that kept their baseline. The shared step can no longer move all those cursors together.
      step.stoppedReplay = problem;
      restored.forEach(closedSaved::remove);
    }
    for (var file : restored) {
      var editor = open.apply(file);
      if (editor != null) restoreDraft(editor, activeReplay.drafts.get(file));
    }
    activeReplay.drafts.forEach((file, draft) -> {
      if (!restored.contains(file)
          && !recoverTyping(file, draft, step.bundledTyping, tails.get(file)))
        step.stoppedReplay = problem;
    });
  }

  private boolean recoverTyping(Path file, Typing draft, Map<Path, Typing> bundle, Tail tail) {
    var editor = open.apply(file);
    if (editor == null) return false;
    if (!draft.before().equals(editor.area().getText())
        || tail != null && tail.editor() != editor) {
      restoreDraft(editor, draft);
      return false;
    }
    var bundled = bundle.get(file);
    if (bundled != null) bundled.apply(editor, true);
    if (tail != null) tail.roll(true);
    return true;
  }

  private void restoreDraft(AeEditor editor, Typing draft) {
    // Native offsets belong to the previous baseline. Keep the exact draft and the shared
    // links, while retiring native edits that could now target different text.
    editor.area().discardAllEdits();
    attach(editor);
    if (draft != null && !draft.after().equals(editor.area().getText()))
      editor.withoutHistory(() ->
          editor.area().replaceRange(draft.after(), 0, editor.area().getDocument().getLength()));
  }

  private void applyTyping(Map<Path, Typing> typing, boolean redo) {
    typing.forEach((file, saved) -> saved.apply(open.apply(file), redo));
  }

  private void recordReplay(Step step, boolean redo, Discard discard) {
    if (discard != null) closedSaved.remove(discard.file());
    // Older steps still expect their own revisions. Keep the shared observation current so they
    // can distinguish the preceding replay from typing saved after the step.
    activeReplay.revisions.forEach((file, text) -> {
      if (text == null) closedSaved.remove(file);
      else closedSaved.put(file, text);
    });
    captureSaved(step, activeReplay.revisions);
    (redo ? undone : applied).remove(step);
    (redo ? applied : undone).add(step);
    for (var file : step.files) {
      var editor = open.apply(file);
      if (editor != null) advanceHistoryMark(editor, step, redo);
    }
  }

  private void advanceHistoryMark(AeEditor editor, Step step, boolean redo) {
    if (editor.linkedEdit(redo) == step) {
      editor.completeLinkedEdit(redo);
    } else if (editor.linkedEdit(!redo) instanceof Inverse inverse && inverse.step() == step) {
      editor.completeLinkedEdit(!redo);
    } else {
      // A selective undo may be surrounded by later native edits. Its inverse records the
      // replay without moving past or discarding those edits.
      if (!redo) step.retainedInverse = true;
      append(editor, redo ? step : new Inverse(step));
    }
  }
}
