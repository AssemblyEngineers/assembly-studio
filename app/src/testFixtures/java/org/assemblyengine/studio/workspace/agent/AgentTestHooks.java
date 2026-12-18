package org.assemblyengine.studio.workspace.agent;

import java.util.function.Supplier;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentDiscovery;

/// Reaches the agent package's package-private seams from tests in other packages, so the seams
/// stay out of the public surface the window uses.
public final class AgentTestHooks {
  /// Why Send waits while an attachment changed after it was attached.
  public static final String STALE_REASON = AgentDraft.STALE_REASON;

  private AgentTestHooks() {}

  public static AgentPanel agentPanel(boolean demo, ActionContext actions) {
    return new AgentPanel(demo, actions);
  }

  public static AgentPanel agentPanel(
      boolean demo, ActionContext actions, Supplier<AgentDiscovery.Result> discovery) {
    return new AgentPanel(demo, actions, discovery);
  }

  public static int waitingPermissions(AgentPanel panel) {
    return panel.waitingPermissions();
  }
}
