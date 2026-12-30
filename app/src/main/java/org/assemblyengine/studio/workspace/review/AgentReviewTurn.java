package org.assemblyengine.studio.workspace.review;

import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/// Reserves the checkpoint before an agent is allowed to write. The event thread owns this
/// reservation from preparation through inspection, including a failed or cancelled prompt.
final class AgentReviewTurn {
  private boolean reserved;
  private ProposalController.@Nullable AgentTurn checkpoint;
  private @Nullable CompletableFuture<?> operation;

  boolean reserved() {
    return reserved;
  }

  void reserve() {
    reserved = true;
  }

  void prepared(ProposalController.AgentTurn turn) {
    checkpoint = turn;
  }

  boolean canFinish(ProposalController.AgentTurn turn) {
    return reserved && turn != null && turn == checkpoint && operation == null;
  }

  <T> CompletableFuture<T> begin() {
    var pending = new CompletableFuture<T>();
    operation = pending;
    return pending;
  }

  boolean finished(CompletableFuture<?> pending, boolean release) {
    if (operation != pending) return false;
    operation = null;
    if (release) {
      reserved = false;
      checkpoint = null;
    }
    return true;
  }

  void close() {
    var pending = operation;
    operation = null;
    reserved = false;
    checkpoint = null;
    if (pending != null)
      pending.completeExceptionally(
          new IllegalStateException("The workspace closed during the turn."));
  }
}
