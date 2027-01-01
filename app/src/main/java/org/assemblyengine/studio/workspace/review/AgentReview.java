package org.assemblyengine.studio.workspace.review;

import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.proposal.AgentHandoff;
import org.jspecify.annotations.Nullable;

/// Review as the Agent pane works with it: the checkpoint each turn is taken against and the review
/// it ends in, and what Review tells the pane of the agent's changes. Every method runs on the
/// event thread.
public interface AgentReview {
  /// Reserves the proposal checkpoint before the agent may write. All disk work finishes before the
  /// returned future resolves, on the event thread.
  CompletableFuture<ProposalController.AgentTurn> prepareAgentTurn();

  /// Why the agent may be given nothing new because a restore waits, or null.
  @Nullable String restoreReason();

  /// Opens the review of what the turn changed, comparing it on screen while `openComparison`
  /// holds, and resolves with what to tell the builder.
  CompletableFuture<String> finishAgentTurn(
      ProposalController.AgentTurn turn, BooleanSupplier openComparison);

  /// Where a send-back's comments go: the conversation that asked for the changes.
  void handoffForReview(Supplier<AgentHandoff> next);

  /// Where the Agent pane is told what became of the agent's changes.
  void agentOutcomes(Consumer<String> outcome);

  /// Where the Agent pane is told how many of the agent's files still need review.
  void agentReviewNotice(Consumer<String> notice);

  /// Whether the Agent pane is the selected task pane.
  boolean agentTaskSelected();
}
