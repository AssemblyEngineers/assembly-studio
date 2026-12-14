package org.assemblyengine.studio.proposal;

import java.util.List;

/// Where the comments of a send back go: to the agent, as its next message.
///
/// A proposal without an attached session uses [#NONE], so its comments remain in the annotations
/// file. The workspace controller attaches the Agent pane and hands off only after its background
/// send-back step has ended, allowing the next turn to reuse the proposal's checkpoint.
@FunctionalInterface
public interface AgentHandoff {
  /// Hands over the comments of one send back. Runs on the thread that sent it back.
  ///
  /// @param checkpoint the id of the checkpoint the proposal stays open against
  /// @param comments the comments of this send back, in the order written
  void handOff(long checkpoint, List<Annotation> comments);

  /// The offline case: comments stay in the annotations file.
  AgentHandoff NONE = (checkpoint, comments) -> {};
}
