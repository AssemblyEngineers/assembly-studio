package org.assemblyengine.studio.workspace.agent;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.agent.AgentGrant;

/// The Always allow rules the builder gave one agent session. They are Studio's own: they are never
/// sent to the agent or written into the site, and they last only as long as the session.
///
/// A set of rules is cleared when the agent is disconnected, when a new session begins, when the
/// engine the window uses changes, and when the servers Studio knows change. Each of those means
/// the builder's reason to trust the agent with this may no longer hold.
final class AgentGrants {
  private final List<AgentGrant> held = new ArrayList<>();

  /// Adds a rule once.
  void add(AgentGrant grant) {
    if (!held.contains(grant)) held.add(grant);
  }

  /// The rules now in force.
  List<AgentGrant> all() {
    return List.copyOf(held);
  }

  void clear() {
    held.clear();
  }

  boolean isEmpty() {
    return held.isEmpty();
  }
}
