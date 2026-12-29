package org.assemblyengine.studio.proposal;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.proposal.Proposal.Acceptance;
import org.assemblyengine.studio.proposal.Proposal.AcceptanceKind;
import org.assemblyengine.studio.proposal.Proposal.AcceptedSolve;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Proposal.NamedSource;
import org.jspecify.annotations.Nullable;

/// The proposal's last settled state. Reading it never waits for checkpoint disk work.
///
/// @param checkpoint the base of the open review, when there is one
/// @param agentProposal whether the open review is a tentative agent turn
/// @param held the exact acceptance reopened by Undo, or null
/// @param manualCheckpoint whether a saved checkpoint is waiting to be compared
/// @param canUndoAccept whether an acceptance is available to undo
/// @param namedSource the source of a named review, when one is open
/// @param lastAcceptedSolve the accepted solve receipt, when retained
/// @param undoableAcceptanceKind the kind of the saved decision when it has an editor history step
///   to adopt
/// @param decidedFiles the disposition of the file decisions recorded so far
/// @param nextNumber the number of the next checkpoint the store will take
/// @param interruptedRestore the restore that could only be partly applied, when there is one
public record ProposalView(
    Optional<Checkpoint> checkpoint,
    boolean agentProposal,
    @Nullable Acceptance held,
    boolean manualCheckpoint,
    boolean canUndoAccept,
    Optional<NamedSource> namedSource,
    Optional<AcceptedSolve> lastAcceptedSolve,
    Optional<AcceptanceKind> undoableAcceptanceKind,
    Map<String, FileDecision> decidedFiles,
    long nextNumber,
    Optional<RestoreConflict> interruptedRestore) {
  public ProposalView {
    decidedFiles = Map.copyOf(decidedFiles);
  }

  public boolean isOpen() {
    return checkpoint.isPresent();
  }

  public boolean reopened() {
    return held != null;
  }

  public boolean agentReview() {
    return agentProposal || held != null && held.agent();
  }
}
