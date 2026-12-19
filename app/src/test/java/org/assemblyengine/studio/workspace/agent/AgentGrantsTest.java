package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.agent.AgentGate;
import org.assemblyengine.studio.agent.AgentGate.Rule;
import org.assemblyengine.studio.agent.AgentGrant;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentSaid;
import org.junit.jupiter.api.Test;

class AgentGrantsTest {
  private static final Path ENGINE = Path.of("/engines/dev/ae");
  private static final AgentPolicy POLICY =
      new AgentPolicy(Path.of("/sites/harbor"), ENGINE, List.of(), Map.of());
  private static final PermissionOption ONCE =
      new PermissionOption("once", AgentSaid.nothing(), "allow_once");

  private final AgentGrants grants = new AgentGrants();

  private static PermissionRequest command(String text) {
    var tool =
        ToolCall.of(
            Map.of("toolCallId", "c", "kind", "execute", "rawInput", Map.of("command", text)));
    return new PermissionRequest("s", tool, List.of(ONCE));
  }

  private Rule rule(String command) {
    return AgentGate.judge(command(command), POLICY, grants.all()).rule();
  }

  private void grant(String command) {
    grants.add(AgentGate.offer(command(command), POLICY).orElseThrow());
  }

  @Test
  void aSessionStartsWithNoRule() {
    assertTrue(grants.isEmpty());
    assertEquals(Rule.ASKED, rule(ENGINE + " plan"));
  }

  @Test
  void aRuleForAnEngineSubcommandCoversThatSubcommandOfThatProgramAndNothingElse() {
    grant(ENGINE + " plan --snapshot a --registry b");
    assertEquals(Rule.GRANT, rule(ENGINE + " plan --snapshot c --registry d"));
    assertEquals(Rule.GRANT, rule(ENGINE + " --json plan"));
    assertEquals(Rule.ASKED, rule(ENGINE + " render"));
    assertEquals(Rule.ASKED, rule("ae plan"), "another spelling of the program is another program");
    assertEquals(Rule.ASKED, rule(ENGINE + " plan && ls"));
    assertEquals(Rule.REFUSED_COMMAND, rule(ENGINE + " apply"), "no rule changes a refusal");
  }

  @Test
  void aRuleForAnyOtherCommandCoversTheIdenticalCommandOnly() {
    grant("ls -la");
    grants.add(AgentGate.offer(command("ls -la"), POLICY).orElseThrow());
    assertEquals(1, grants.all().size(), "the same rule is added once");
    assertEquals(Rule.GRANT, rule("ls -la"));
    assertEquals(Rule.ASKED, rule("ls -l"));
    assertEquals(Rule.ASKED, rule("ls -la; rm x"));
  }

  @Test
  void aCommandThatIsNotSimpleOffersNoRuleAndIsCoveredByNone() {
    assertTrue(AgentGate.offer(command("ls && rm x"), POLICY).isEmpty());
    grant("ls");
    assertEquals(Rule.ASKED, rule("ls && rm x"));
  }

  @Test
  void clearingEndsEveryRule() {
    grant("ls -la");
    grant(ENGINE + " plan");
    assertEquals(2, grants.all().size());
    grants.clear();
    assertTrue(grants.isEmpty());
    assertEquals(Rule.ASKED, rule("ls -la"));
    assertEquals(Rule.ASKED, rule(ENGINE + " plan"));
  }

  @Test
  void theListOfRulesIsACopy() {
    grant("ls -la");
    var copy = grants.all();
    grants.clear();
    assertEquals(1, copy.size());
    assertThrows(
        UnsupportedOperationException.class, () -> copy.add(new AgentGrant.Host("x.test")));
  }
}
