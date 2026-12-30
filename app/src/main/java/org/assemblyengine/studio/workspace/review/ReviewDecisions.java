package org.assemblyengine.studio.workspace.review;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Proposal.RedoKeep;
import org.assemblyengine.studio.proposal.ProposalView;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.Review.FileDiff;
import org.jspecify.annotations.Nullable;

/// Admits decisions against the comparison and one settled proposal publication. Retained rows
/// preserve earlier decisions. Finishing a review with kept files revalidates those versions
/// together.
final class ReviewDecisions {
  static final String NO_PROPOSAL =
      "Nothing is waiting for review. Save a checkpoint to compare your own edits.";

  enum Command {
    KEEP_FILE,
    UNDO_FILE,
    KEEP_CHANGES,
    UNDO_CHANGES;

    boolean keeps() {
      return this == KEEP_FILE || this == KEEP_CHANGES;
    }

    boolean singleFile() {
      return this == KEEP_FILE || this == UNDO_FILE;
    }
  }

  enum Target {
    FILES,
    KEPT_FILES,
    CHECKPOINT,
    HELD_REVIEW
  }

  enum Finish {
    UNCHANGED,
    KEPT,
    /// Nothing is left to decide, and the checkpoint holds a kit that could not be put back.
    UNRESTORED
  }

  record Presentation(Map<String, FileDecision> files, boolean reopened, String finishAdvice) {
    Presentation {
      files = Map.copyOf(files);
    }
  }

  sealed interface Admission permits Block, Decision {}

  sealed interface KeepAdmission permits Block, KeepDecision {}

  sealed interface KeepDecision extends KeepAdmission permits UndoKeep, ReinstateKeep {
    FileDiff file();
  }

  record UndoKeep(ProposalView view, FileDiff file) implements KeepDecision {}

  record ReinstateKeep(FileDiff file, RedoKeep token) implements KeepDecision {}

  enum Block implements Admission, KeepAdmission {
    NO_REVIEW(NO_PROPOSAL),
    WAIT_FOR_COMPARISON("Wait for the comparison to appear in Review."),
    REFRESHING_COMPARISON("Wait for Review to finish refreshing the comparison."),
    NO_PENDING_FILES("There are no changed files left to decide."),
    SAVED_CHANGES("Close unchanged review is available when the saved files match the checkpoint."),
    NO_FILE("Select a file that needs review."),
    NO_KEPT_FILE("Select a file you kept in this review."),
    NO_KEEP_TO_REDO("Select the file where you used Undo keep."),
    LAST_FILE("Use Keep on the remaining file to finish Review."),
    CONFLICT("Resolve the file with both your edits and the agent’s changes first."),
    KEPT_CONFLICT("Save or undo your open edits to the kept files before finishing Review."),
    CHANGED("The review changed. Review the files again before restoring.");

    private final String reason;

    Block(String reason) {
      this.reason = reason;
    }

    String reason() {
      return reason;
    }
  }

  record Decision(
      Command command,
      Target target,
      ProposalView view,
      @Nullable Review comparison,
      List<FileDiff> files,
      List<FileDiff> pending)
      implements Admission {
    Decision {
      files = List.copyOf(files);
      pending = List.copyOf(pending);
    }

    Rejection rejection(Restoration plan) {
      return describe(view, plan, pending, target == Target.CHECKPOINT);
    }

    private boolean sameScope(Decision current) {
      return target == current.target
          && view.checkpoint().equals(current.view.checkpoint())
          && view.held() == current.view.held()
          && view.agentProposal() == current.view.agentProposal()
          && view.namedSource().equals(current.view.namedSource())
          && view.decidedFiles().equals(current.view.decidedFiles())
          && view.nextNumber() == current.view.nextNumber()
          && files.equals(current.files)
          && pending.equals(current.pending);
    }
  }

  /// The dialog's scope comes from the admitted decision. A checkpoint restore can touch just one
  /// file or reach files absent from the comparison.
  record Rejection(
      ProposalView view,
      Restoration plan,
      List<String> remaining,
      boolean wholeCheckpoint,
      List<LeftAlone> leftAlone) {
    Rejection {
      remaining = List.copyOf(remaining);
      leftAlone = List.copyOf(leftAlone);
    }

    Rejection(
        ProposalView view, Restoration plan, List<String> remaining, boolean wholeCheckpoint) {
      this(view, plan, remaining, wholeCheckpoint, List.of());
    }

    Rejection leaving(List<LeftAlone> files) {
      return new Rejection(view, plan, remaining, wholeCheckpoint, files);
    }

    boolean checkpointComparison() {
      return !view.agentReview() && view.namedSource().isEmpty();
    }

    boolean includesPriorDecisions() {
      return wholeCheckpoint && view.agentProposal() && !view.decidedFiles().isEmpty();
    }
  }

  private final ProposalView view;
  private final @Nullable Review comparison;
  private final List<FileDiff> pending;
  private final boolean agentFiles;
  private final boolean awaitingPublication;

  ReviewDecisions(ProposalView view, @Nullable Review comparison) {
    this(view, comparison, false);
  }

  ReviewDecisions(ProposalView view, @Nullable Review comparison, boolean awaitingPublication) {
    this.view = view;
    this.awaitingPublication = awaitingPublication;
    this.comparison =
        !awaitingPublication
                && comparison != null
                && view.checkpoint()
                    .filter(value -> value.id() == comparison.checkpoint())
                    .isPresent()
            ? comparison
            : null;
    pending = pendingFiles(this.comparison, view.decidedFiles());
    agentFiles =
        this.comparison != null
            && view.agentReview()
            && this.comparison.files().stream().noneMatch(file -> privateStore(file.path()));
  }

  static boolean privateStore(String path) {
    return path.startsWith(".ae/")
        || path.startsWith(".ae-world/")
        || path.startsWith("data/stores/")
        || path.startsWith("data/stores/", path.indexOf('/') + 1);
  }

  boolean showsAgentFiles() {
    return agentFiles;
  }

  ProposalView view() {
    return view;
  }

  static List<FileDiff> pendingFiles(
      @Nullable Review comparison, Map<String, FileDecision> decisions) {
    return comparison == null
        ? List.of()
        : comparison.files().stream().filter(file -> isPending(file, decisions)).toList();
  }

  static boolean isPending(@Nullable FileDiff file, Map<String, FileDecision> decisions) {
    return file != null && !decisions.containsKey(file.path());
  }

  /// Undo rows describe archived bytes. Kept rows still differ on disk.
  static @Nullable Finish finish(
      List<FileDiff> pending, Map<String, FileDecision> decisions, boolean unrestored) {
    if (!pending.isEmpty()) return null;
    if (decisions.containsValue(FileDecision.KEPT)) return Finish.KEPT;
    return unrestored ? Finish.UNRESTORED : Finish.UNCHANGED;
  }

  @Nullable Block closeUnchangedBlock() {
    if (awaitingPublication) return Block.REFRESHING_COMPARISON;
    if (comparison == null) return Block.WAIT_FOR_COMPARISON;
    return agentFinish() == Finish.UNCHANGED ? null : Block.SAVED_CHANGES;
  }

  @Nullable Finish agentFinish() {
    return agentFiles && view.agentProposal() && !view.reopened()
        ? finish(
            pending,
            view.decidedFiles(),
            comparison != null && !comparison.compared().unrestored().isEmpty())
        : null;
  }

  Presentation presentation() {
    return new Presentation(view.decidedFiles(), view.reopened(), finishAdvice());
  }

  private String finishAdvice() {
    var stopped = view.interruptedRestore().orElse(null);
    if (stopped == null || agentFinish() == null) return "";
    var backup = stopped.backup();
    return "The earlier restore stopped at "
        + stopped.path()
        + ". Finishing this review leaves your saved files as they are."
        + (backup.isPresent()
            ? " You can recover checkpoint " + backup.getAsLong() + " after closing Review."
            : "");
  }

  @Nullable Path conflict(List<Path> dirty) {
    return agentFiles && !view.reopened() ? conflict(pending, dirty) : null;
  }

  private static @Nullable Path conflict(List<FileDiff> files, List<Path> dirty) {
    for (var path : dirty) {
      if (files.stream().anyMatch(file -> Path.of(file.path()).equals(path))) return path;
    }
    return null;
  }

  Admission admit(Command command, @Nullable String selectedPath, List<Path> dirty) {
    if (!view.isOpen()) return command.singleFile() ? Block.NO_FILE : Block.NO_REVIEW;
    if (awaitingPublication) return Block.REFRESHING_COMPARISON;
    if (command.singleFile() && (!agentFiles || view.reopened())) return Block.NO_FILE;
    if (comparison == null && command.keeps()) return Block.WAIT_FOR_COMPARISON;
    if (view.reopened()) return whole(command, Target.HELD_REVIEW);
    // A review that could not load still has a recovery path through the checkpoint's restore plan.
    if (!agentFiles) return whole(command, Target.CHECKPOINT);
    return selectFiles(command, selectedPath, dirty);
  }

  private Decision whole(Command command, Target target) {
    return new Decision(command, target, view, comparison, List.of(), List.of());
  }

  private Admission selectFiles(Command command, @Nullable String selectedPath, List<Path> dirty) {
    if (command == Command.KEEP_CHANGES && agentFinish() == Finish.KEPT) {
      // Only agent files can have kept ones to finish with, and they come from a comparison.
      var kept =
          Objects.requireNonNull(comparison).files().stream()
              .filter(file -> view.decidedFiles().get(file.path()) == FileDecision.KEPT)
              .toList();
      return conflict(kept, dirty) == null
          ? new Decision(command, Target.KEPT_FILES, view, comparison, kept, pending)
          : Block.KEPT_CONFLICT;
    }
    // With no file to decide, both decisions are about the checkpoint as a whole.
    if (agentFinish() == Finish.UNRESTORED && !command.singleFile())
      return whole(command, Target.CHECKPOINT);
    var files =
        command.singleFile()
            ? pending.stream().filter(file -> file.path().equals(selectedPath)).toList()
            : pending;
    if (files.isEmpty()) return command.singleFile() ? Block.NO_FILE : Block.NO_PENDING_FILES;
    if (conflict(files, dirty) != null) return Block.CONFLICT;
    return new Decision(command, Target.FILES, view, comparison, files, pending);
  }

  /// The selected row supplies the version for this command. Source and element selections may
  /// change independently, including while the proposal worker is waiting for its reservation.
  KeepAdmission admitKeep(
      boolean redo, @Nullable FileDiff selected, @Nullable RedoKeep token, List<Path> dirty) {
    if (awaitingPublication) return Block.REFRESHING_COMPARISON;
    var missing = redo ? Block.NO_KEEP_TO_REDO : Block.NO_KEPT_FILE;
    if (!agentFiles || !view.agentProposal() || view.reopened() || selected == null) return missing;
    // Agent files come from a comparison.
    if (!Objects.requireNonNull(comparison).files().contains(selected)) return missing;
    if (redo) {
      var block = redoBlock(selected, token);
      if (block != null) return block;
    } else if (view.decidedFiles().get(selected.path()) != FileDecision.KEPT) return missing;
    if (dirty.contains(Path.of(selected.path()))) return Block.CONFLICT;
    // redoBlock refuses a missing token.
    return redo
        ? new ReinstateKeep(selected, Objects.requireNonNull(token))
        : new UndoKeep(view, selected);
  }

  private @Nullable Block redoBlock(FileDiff selected, @Nullable RedoKeep token) {
    if (token == null || !token.matches(view, selected) || !pending.contains(selected))
      return Block.NO_KEEP_TO_REDO;
    return pending.size() < 2 ? Block.LAST_FILE : null;
  }

  /// A modal dialog can dispatch a selection change, another decision or a complete agent turn.
  /// Recheck the original files, including the rows the dialog said would stay open.
  Admission recheck(Decision approved, List<Path> dirty) {
    var selectedPath = approved.command.singleFile() ? approved.files.getFirst().path() : null;
    var current = admit(approved.command, selectedPath, dirty);
    if (current == Block.CONFLICT) return current;
    return current instanceof Decision decision && approved.sameScope(decision)
        ? approved
        : Block.CHANGED;
  }

  private static Rejection describe(
      ProposalView view, Restoration plan, List<FileDiff> pending, boolean wholeCheckpoint) {
    var remaining =
        pending.stream()
            .map(FileDiff::path)
            .filter(path -> !plan.written().contains(path) && !plan.deleted().contains(path))
            .toList();
    return new Rejection(view, plan, remaining, wholeCheckpoint);
  }
}
