package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class AgentConsistencyTest {
  private static PermissionOption option(String kind) {
    return new PermissionOption(kind, AgentSaid.cut("", 10, 1), kind);
  }

  @Test
  void aCardSaysAnOnceAnswerCoversOnlyThisRequest() {
    var line = AgentPermissionCards.reach(List.of(option("allow_once"), option("reject_once")));
    assertEquals("Allow once and Deny once cover this request only.", line);
  }

  @Test
  void aCardWithNoDenialNamesItsOwnDenyAsOnceOnly() {
    var line = AgentPermissionCards.reach(List.of(option("allow_once")));
    assertEquals("Allow once and Deny cover this request only.", line);
  }

  /// The card offers Allow once, Studio's Always allow and Deny. An agent's Always deny is not on
  /// it, so the line says nothing of it, and Studio's own Deny stands in when it was the only way
  /// the agent offered to turn the request down.
  @Test
  void aCardLeavesOutTheAgentsAlwaysDenyAndSaysOnlyWhatItOffers() {
    assertEquals(
        List.of("allow_once", "reject_once"),
        AgentPermissionCards.shown(
                List.of(option("allow_once"), option("reject_once"), option("reject_always")))
            .stream()
            .map(PermissionOption::kind)
            .toList());
    assertEquals(
        "Allow once and Deny once cover this request only.",
        AgentPermissionCards.reach(
            List.of(option("allow_once"), option("reject_once"), option("reject_always"))));
    assertEquals(
        "Allow once and Deny cover this request only.",
        AgentPermissionCards.reach(List.of(option("allow_once"), option("reject_always"))));
  }

  @Test
  void aChoiceOfUnknownKindIsNeverSaidToBeLimited() {
    var line = AgentPermissionCards.reach(List.of(option("allow_once"), option("")));
    assertTrue(line.contains("may reach beyond this request"), line);
    assertTrue(line.contains("can’t tell how far"), line);
  }

  @Test
  void messagesAndRejectHaveKeysAndAllowHasNone() {
    var keys = new HashSet<String>();
    for (var action : Actions.all()) {
      if (action.id().startsWith("agent.")) continue;
      if (action.mac() != null) keys.add(action.mac());
      if (action.other() != null) keys.add(action.other());
    }
    for (var id : List.of("agent.previous-message", "agent.next-message", "agent.reject")) {
      var action = Actions.get(id);
      assertTrue(action.mac() != null && action.other() != null, id);
      assertFalse(keys.contains(action.mac()), id + " takes " + action.mac());
      assertFalse(keys.contains(action.other()), id + " takes " + action.other());
    }
    assertNull(Actions.get("agent.allow").mac());
    assertNull(Actions.get("agent.allow").other());
  }

  @Test
  void movingBetweenMessagesWorksOnceThereAreSome() throws Exception {
    var thread = new AgentThread[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      thread[0] = new AgentThread(failure -> {}, () -> null, () -> {});
      assertEquals("The conversation has no messages yet.", thread[0].messageMoveReason(1));
      assertFalse(thread[0].moveMessage(1));
      thread[0].said("You", "Hello");
      assertNull(thread[0].messageMoveReason(1));
      assertTrue(thread[0].moveMessage(-1));
    });
  }

  @Test
  void aMissingAgentCarriesItsCauseAsAValue() {
    assertEquals(AgentDiscovery.Cause.NOT_FOUND, new AgentDiscovery.Missing("x", "").cause());
    assertEquals(
        AgentDiscovery.Cause.NOT_SAVED,
        new AgentDiscovery.Missing("x", "", "d", AgentDiscovery.Cause.NOT_SAVED).cause());
  }
}
