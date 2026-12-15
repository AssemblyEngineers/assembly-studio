package org.assemblyengine.studio.proposal;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.checkpoint.Checkpoint;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.proposal.Proposal.Acceptance;
import org.assemblyengine.studio.proposal.Proposal.AcceptedSolve;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Proposal.NamedSource;

/// A settled proposal's presentation state. Its readers never join checkpoint disk work.
record ProposalView(
    Optional<Checkpoint> checkpoint,
    boolean agentProposal,
    Acceptance held,
    boolean manualCheckpoint,
    boolean canUndoAccept,
    Optional<NamedSource> namedSource,
    Optional<AcceptedSolve> lastAcceptedSolve,
    Map<String, FileDecision> decidedFiles,
    long nextNumber,
    Optional<RestoreConflict> interruptedRestore) {
  ProposalView {
    decidedFiles = Map.copyOf(decidedFiles);
  }

  boolean isOpen() {
    return checkpoint.isPresent();
  }

  boolean reopened() {
    return held != null;
  }

  boolean agentReview() {
    return agentProposal || reopened() && held.agent();
  }
}
