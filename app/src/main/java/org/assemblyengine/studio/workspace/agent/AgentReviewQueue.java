package org.assemblyengine.studio.workspace.agent;

import java.util.ArrayDeque;
import org.jspecify.annotations.Nullable;

/// The review handoffs for one conversation. Keep the head until the client accepts its prompt or
/// the builder dismisses a failure. A later handoff cannot resume a failed head.
final class AgentReviewQueue {
  /// @param text what the agent is sent
  /// @param shown the same comments as the conversation shows them
  record Message(String text, String shown) {}

  private final ArrayDeque<Message> messages = new ArrayDeque<>();
  private boolean retryRequired;

  void enqueue(String text, String shown) {
    messages.addLast(new Message(text, shown));
  }

  boolean isEmpty() {
    return messages.isEmpty();
  }

  @Nullable Message next() {
    return retryRequired ? null : messages.peekFirst();
  }

  boolean failed() {
    return retryRequired;
  }

  void fail(Message message) {
    requireHead(message);
    retryRequired = true;
  }

  void sent(Message message) {
    requireHead(message);
    messages.removeFirst();
  }

  void retry() {
    requireFailure();
    retryRequired = false;
  }

  void dismiss() {
    requireFailure();
    messages.removeFirst();
    retryRequired = false;
  }

  private void requireHead(@Nullable Message message) {
    if (message == null || messages.peekFirst() != message || retryRequired)
      throw new IllegalStateException("The review message is no longer ready to send");
  }

  private void requireFailure() {
    if (!retryRequired) throw new IllegalStateException("No review message failed to send");
  }
}
