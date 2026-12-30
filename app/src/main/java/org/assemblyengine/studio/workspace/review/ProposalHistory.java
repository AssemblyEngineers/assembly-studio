package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.editor.AeEditor.DraftMark;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.jspecify.annotations.Nullable;

/// A durable acceptance occupies one shared editor history step across all affected files. The step
/// owns its checkpoint lease and the review evidence that Undo may reopen.
final class ProposalHistory {
  private static final String CHECKPOINT_UNDONE =
      "Restored the reviewed files from the checkpoint. The changes are open again in Review.";

  interface ReplayPresentation {
    void replayStarted();

    void replayFinished(Proposal.Acceptance decision, boolean redo, @Nullable String problem);
  }

  private record Draft(long checkpoint, Map<Path, DraftMark> boundaries) {}

  private final EditorPanel editor;
  private final LanguageServer lsp;
  private final ReviewSession review;
  private final ReviewAddresses addresses;
  private final ReplayPresentation presentation;
  private final Map<DesignHistory.Step, ReviewSolveStanding.Saved> standings = new WeakHashMap<>();
  private @Nullable Draft draft;
  // Replay keeps the command's target even while that step is on the redo side of history.
  private DesignHistory.@Nullable Step last;
  private boolean lastApplied;
  private DesignHistory.@Nullable Step reopened;
  private boolean closed;

  ProposalHistory(
      EditorPanel editor,
      LanguageServer lsp,
      ReviewSession review,
      ReviewAddresses addresses,
      ReplayPresentation presentation) {
    this.editor = editor;
    this.lsp = lsp;
    this.review = review;
    this.addresses = addresses;
    this.presentation = presentation;
  }

  DesignHistory.@Nullable Step last() {
    return last;
  }

  DesignHistory.@Nullable Step reopened() {
    return reopened;
  }

  ReviewSolveStanding.@Nullable Saved reopenedStanding() {
    return standings.get(reopened);
  }

  @Nullable String undoableTitle(@Nullable Proposal owner) {
    if (last != null) return lastApplied ? last.name : null;
    return owner == null
        ? null
        : owner.view().undoableAcceptanceKind().map(DesignHistory::acceptanceTitle).orElse(null);
  }

  static String reopenedReviewMessage(Proposal.Acceptance decision) {
    // Undo never removes a file its checkpoint cannot account for.
    return reopenedReview(decision) + leftAsTheyWere(decision, decision.files().before());
  }

  static String keptMessage(Proposal.Acceptance decision) {
    // Neither does Keep, of a file the accepted checkpoint cannot account for.
    return "Changes kept." + leftAsTheyWere(decision, decision.files().after());
  }

  /// What undoing a solve or a survey says, which names each file it wrote that the undo could not
  /// put back.
  static String undone(Proposal.Acceptance decision) {
    var stayed = stayed(decision, decision.files().before());
    var done = accepted(decision) + " undone.";
    return stayed.isEmpty()
        ? done + " The earlier files are back in place."
        : done + " Not put back: " + LeftAlone.list(stayed, 3, ", ") + ".";
  }

  /// "Solve" or "Survey", as the sentences about an accepted one begin.
  static String accepted(Proposal.Acceptance decision) {
    return decision.kind() == Proposal.AcceptanceKind.SURVEY ? "Survey" : "Solve";
  }

  /// A kit that counts as put back under another spelling of its name is one no design finds, so a
  /// review that closes on it names the file and the spelling. Says nothing when there is none.
  static String respelledNote(Map<String, String> respelled) {
    var note = new StringBuilder();
    new TreeMap<>(respelled)
        .forEach((path, spelled) -> {
          if (Normalizer.normalize(path, Normalizer.Form.NFC)
              .equals(Normalizer.normalize(spelled, Normalizer.Form.NFC)))
            note.append(" The disk stores the name of ")
                .append(path)
                .append(" in another Unicode form.");
          else
            note.append(" On the disk, ")
                .append(path)
                .append(" is spelled ")
                .append(spelled)
                .append('.');
        });
    if (!note.isEmpty()) note.append(" A design finds a kit only under its exact name.");
    return note.toString();
  }

  /// The files Keep left that the accepted side does not hold.
  static List<LeftAlone> leftByKeep(Proposal.Acceptance decision) {
    return stayed(decision, decision.files().after());
  }

  private static List<LeftAlone> stayed(Proposal.Acceptance decision, Checkpoint side) {
    return decision.files().leftAlone().stream()
        .filter(file -> !side.contains(file.path()))
        .toList();
  }

  /// Names the kits a replay toward `side` neither removed nor wrote over, or says nothing.
  private static String leftAsTheyWere(Proposal.Acceptance decision, Checkpoint side) {
    var stayed = stayed(decision, side);
    return stayed.isEmpty()
        ? ""
        : " Some files were left as they are: " + LeftAlone.list(stayed, 3, ", ") + ".";
  }

  private static String reopenedReview(Proposal.Acceptance decision) {
    if (decision.agent()) return "Keep undone. The agent’s changes are open for review again.";
    return decision.source() == null
        ? CHECKPOINT_UNDONE
        : "Accept undone. The proposal is open again for review.";
  }

  void markDraft(long checkpoint, Map<Path, DraftMark> boundaries) {
    draft = new Draft(checkpoint, boundaries);
  }

  void remember(Proposal owner, Proposal.Acceptance decision, List<Path> designFiles) {
    remember(owner, decision, designFiles, null);
  }

  void remember(
      Proposal owner,
      Proposal.Acceptance decision,
      List<Path> designFiles,
      DesignHistory.@Nullable KeepAdmission admission) {
    var files = filesChangedBy(decision, designFiles);
    if (files.isEmpty()) {
      editor.releaseCheckpointHistory(owner, decision);
      return;
    }
    Map<Path, DraftMark> draftBoundaries = Map.of();
    // Only a live admission establishes where the typing covered by the draft ends.
    if (admission != null
        && !decision.solve()
        && draft != null
        && decision.files().before().id() == draft.checkpoint()) {
      draftBoundaries = draft.boundaries();
      draft = null;
    }

    var step =
        new RetainedAcceptance(owner, decision, files).remember(false, draftBoundaries, admission);
    last = step;
    lastApplied = true;
    review.keep(step, addresses::snapshot);
    if (!decision.solve() && !decision.agent() && review.review() != null && lsp.designCurrent())
      standings.put(step, ReviewSolveStanding.capture(lsp));
  }

  void adoptReopened(Proposal owner) {
    owner
        .keepReopenedAcceptance()
        .ifPresent(decision -> {
          var files = filesChangedBy(decision, List.of());
          if (files.isEmpty()) editor.releaseCheckpointHistory(owner, decision);
          else
            reopened =
                new RetainedAcceptance(owner, decision, files).remember(true, Map.of(), null);
        });
  }

  private static Set<Path> filesChangedBy(Proposal.Acceptance decision, List<Path> designFiles) {
    var files = new LinkedHashSet<>(designFiles);
    for (var file : decision.files().changes()) files.add(Path.of(file.path()));
    return files;
  }

  private final class RetainedAcceptance {
    private final Proposal owner;
    private final Proposal.Acceptance decision;
    private final Set<Path> files;
    private DesignHistory.@Nullable Step step;

    RetainedAcceptance(Proposal owner, Proposal.Acceptance decision, Set<Path> files) {
      this.owner = owner;
      this.decision = decision;
      this.files = files;
    }

    DesignHistory.Step remember(
        boolean alreadyUndone,
        Map<Path, DraftMark> draft,
        DesignHistory.@Nullable KeepAdmission admission) {
      // Editor history creates the step before it can replay or release this acceptance.
      var built =
          new DesignHistory.Step(
              DesignHistory.acceptanceTitle(decision),
              files,
              this::replay,
              this::release,
              false,
              this::checkDiscard);
      step = built;
      // Preview history reports its own outcome after the Review callback has run.
      if (!decision.solve() && !decision.agent() && decision.source() == null)
        built.outcomes(CHECKPOINT_UNDONE, null);
      if (admission == null) editor.rememberHistory(built, alreadyUndone);
      else editor.rememberAcceptance(built, draft, admission);
      return built;
    }

    private void checkDiscard(DesignHistory.Discard discard) throws IOException {
      // History only asks when there is later text to drop.
      var dropped = Objects.requireNonNull(checkpointDiscard(files, discard));
      owner.checkAcceptanceDiscard(decision, dropped);
    }

    private void replay(
        boolean redo, DesignHistory.@Nullable Discard discard, Consumer<String> done) {
      // Only the step that remember built calls this.
      var replayed = Objects.requireNonNull(step);
      presentation.replayStarted();
      editor.replayCheckpoint(
          owner,
          decision,
          redo,
          checkpointDiscard(files, discard),
          problem -> {
            finishReplay(replayed, decision, redo, problem);
            done.accept(problem);
          });
    }

    private void release() {
      editor.releaseCheckpointHistory(owner, decision);
      // Only the step that remember built calls this.
      forget(Objects.requireNonNull(step));
    }
  }

  /// Checkpoints remember the latest decision across windows. Adopt it into the same history that
  /// handles a decision made in this window before running Undo.
  void adoptLast(Proposal owner) {
    if (last != null) return;
    var prior = owner.lastAcceptedSolve();
    if (prior.isEmpty()) {
      remember(owner, owner.keepAcceptedProposal(), List.of());
      return;
    }
    var element = prior.orElseThrow().element();
    var design =
        lsp.elements().stream()
            .filter(declared -> declared.name().equals(element))
            .map(declared -> Path.of(declared.path()))
            .toList();
    remember(owner, owner.keepAcceptedSolve(), design);
  }

  private void finishReplay(
      DesignHistory.Step step,
      Proposal.Acceptance decision,
      boolean redo,
      @Nullable String problem) {
    if (!closed && problem == null) {
      if (redo) last = step;
      if (last == step) lastApplied = redo;
      if (!decision.solve()) {
        reopened = redo ? null : step;
        if (!redo) review.reopen(step);
      }
    }
    presentation.replayFinished(decision, redo, problem);
  }

  void dropReopened() {
    if (reopened == null) return;
    editor.dropHistory(reopened);
    reopened = null;
  }

  private void forget(DesignHistory.Step step) {
    if (last == step) lastApplied = false;
    review.forget(step);
    standings.remove(step);
  }

  private static CheckpointStore.@Nullable Discard checkpointDiscard(
      Set<Path> files, DesignHistory.@Nullable Discard discard) {
    if (discard == null) return null;
    return new CheckpointStore.Discard(
        discard.file().toString().replace('\\', '/'),
        discard.laterText(),
        files.stream().map(path -> path.toString().replace('\\', '/')).toList());
  }

  void close() {
    closed = true;
  }
}
