package org.assemblyengine.studio.workspace.agent;

import static org.assemblyengine.studio.workspace.ScriptedAgent.expect;
import static org.assemblyengine.studio.workspace.ScriptedAgent.reply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.ScriptedAgent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AgentOptionsTest {
  // What choices are remembered under: the command of the agent, not its name.
  private static final String KEY = "/usr/local/bin/omp acp";
  @TempDir Path temporary;
  private final ChildProcesses children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
  private final List<String> problems = new ArrayList<>();
  private final List<String> changes = new ArrayList<>();
  private final List<String> overrides = new ArrayList<>();
  private StudioPreferences preferences;
  private AgentOptions options;
  private AgentClient client;
  private Session session;

  private static Map<String, Object> thinking(String current) {
    return Map.of(
        "id",
        "thinking",
        "name",
        "Thinking",
        "category",
        "thought_level",
        "type",
        "select",
        "currentValue",
        current,
        "options",
        List.of(
            Map.of("value", "off", "name", "Off"),
            Map.of("value", "medium", "name", "Medium"),
            Map.of("value", "high", "name", "High")));
  }

  private static Map<String, Object> mode(String current) {
    return Map.of(
        "id",
        "mode",
        "name",
        "Mode",
        "category",
        "mode",
        "type",
        "select",
        "currentValue",
        current,
        "options",
        List.of(
            Map.of("value", "default", "name", "Default"),
            Map.of("value", "plan", "name", "Plan")));
  }

  private static Map<String, Object> all(String thinking, String mode) {
    return Map.of("configOptions", List.of(mode(mode), thinking(thinking)));
  }

  private static Map<String, Object> set(int id, String option, String value) {
    return expect(
        id,
        "session/set_config_option",
        Map.of("sessionId", "s", "configId", option, "value", value));
  }

  @BeforeEach
  void preferences() {
    preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    options =
        new AgentOptions(
            () -> preferences, () -> changes.add(shown()), problems::add, overrides::add);
  }

  @AfterEach
  void stop() {
    children.stopAll();
  }

  private String shown() {
    return options.all().stream()
        .map(option -> option.id() + "=" + option.currentValue())
        .reduce((a, b) -> a + " " + b)
        .orElse("");
  }

  /// Opens a session whose agent offers a mode and a thinking level, then answers `tail`.
  private void open(Map<String, Object> opened, List<Map<String, Object>> tail) throws Exception {
    open(opened, tail, KEY);
  }

  private void open(Map<String, Object> opened, List<Map<String, Object>> tail, String key)
      throws Exception {
    var script = temporary.resolve("agent.jsonl");
    var policy = AgentPolicy.of(temporary, null, List.of());
    ScriptedAgent.writeScript(script, policy, opened, tail);
    client =
        AgentClient.start(
                ScriptedAgent.command(script),
                policy,
                AgentClient.SYSTEM,
                children,
                request -> CompletableFuture.completedFuture(PermissionDecision.cancel()))
            .get(5, TimeUnit.SECONDS);
    client.initialize().get(5, TimeUnit.SECONDS);
    session = client.newSession().get(5, TimeUnit.SECONDS);
    client.setMode(session, "default").get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> options.open(client, session, "omp", key));
  }

  private void await(BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < end) {
      var done = new boolean[1];
      SwingUtilities.invokeAndWait(() -> done[0] = condition.getAsBoolean());
      if (done[0]) return;
      Thread.sleep(10);
    }
    throw new AssertionError("Timed out. Shown: " + shown() + " problems: " + problems);
  }

  @Test
  void showsTheOptionsAndSaysWhyOneCannotBeChosen() throws Exception {
    assertEquals("Connect an agent first.", options.unavailableReason("model"));
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of());
    assertEquals("thinking", options.first("thought_level").orElseThrow().id());
    assertEquals("mode", options.first("mode").orElseThrow().id());
    assertNull(options.unavailableReason("mode"));
    assertEquals("This agent offers no model choice.", options.unavailableReason("model"));
    assertEquals("This agent offers no thinking choice.", withoutThinking());
  }

  private String withoutThinking() {
    options.replace(options.all().stream().filter(o -> o.category().equals("mode")).toList());
    return options.unavailableReason("thought_level");
  }

  @Test
  void aChoiceShowsAtOnceAndIsRememberedOnceTheAgentHasTakenIt() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), reply(4, all("high", "default"))));
    SwingUtilities.invokeAndWait(() -> options.choose("thinking", "high"));
    assertEquals("high", options.find("thinking").orElseThrow().currentValue(), "shown at once");
    await(() -> !preferences.agentChoices(KEY, "thinking").isEmpty());
    assertEquals(List.of("high"), preferences.agentChoices(KEY, "thinking"));
    assertEquals("high", options.find("thinking").orElseThrow().currentValue());
    assertEquals(List.of(""), problems.stream().distinct().toList(), "no problem was said");
  }

  @Test
  void aChoiceMadeWhileTheWindowHoldsItIsNotSentAndSaysWhy() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of());
    SwingUtilities.invokeAndWait(() -> {
      options.holdWhile(() -> "Wait for the restore.");
      options.choose("thinking", "high");
      assertEquals("medium", options.find("thinking").orElseThrow().currentValue());
    });
    assertTrue(problems.contains("Wait for the restore."), problems.toString());
  }

  @Test
  void aRefusalBringsTheOldValueBackWithOneLine() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(
            set(4, "thinking", "high"),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    4,
                    "error",
                    Map.of("code", -32602, "message", "High is not available for this model")))));
    SwingUtilities.invokeAndWait(() -> options.choose("thinking", "high"));
    await(() -> problems.stream().anyMatch(line -> !line.isEmpty()));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("medium", options.find("thinking").orElseThrow().currentValue());
      assertEquals(
          "Studio couldn’t change Thinking: High is not available for this model",
          problems.getLast());
      assertFalse(problems.getLast().contains("\n"));
    });
    assertEquals(List.of(), preferences.agentChoices(KEY, "thinking"), "a refusal is not kept");
  }

  private static Map<String, Object> refusal(int id, Map<String, Object> error) {
    return Map.of("send", Map.of("jsonrpc", "2.0", "id", id, "error", error));
  }

  /// An adapter that throws answers with the stock message of the error code and puts what it threw
  /// in `details`.
  private static Map<String, Object> thrown(int id, String details) {
    return refusal(
        id,
        Map.of("code", -32603, "message", "Internal error", "data", Map.of("details", details)));
  }

  @Test
  void aRefusedModeSaysTheAgentsReasonAndGoesBackToTheModeInForce() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "mode", "plan"), thrown(4, "Plan mode is turned off by settings")));
    SwingUtilities.invokeAndWait(() -> options.choose("mode", "plan"));
    await(() -> problems.stream().anyMatch(line -> !line.isEmpty()));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("default", options.find("mode").orElseThrow().currentValue());
      assertEquals(
          "Studio couldn’t change Mode: Plan mode is turned off by settings", problems.getLast());
    });
  }

  @Test
  void aStockErrorMessageAloneIsNotGivenAsTheReason() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(
            set(4, "mode", "plan"),
            refusal(4, Map.of("code", -32603, "message", "Internal error"))));
    SwingUtilities.invokeAndWait(() -> options.choose("mode", "plan"));
    await(() -> problems.stream().anyMatch(line -> !line.isEmpty()));
    SwingUtilities.invokeAndWait(() ->
        assertEquals(
            "Studio couldn’t change Mode: the agent did not accept it.", problems.getLast()));
  }

  /// The second choice is made while the first is still shown, and neither was ever in force.
  @Test
  void twoRefusalsInARowGoBackToTheAgentsValueAndNotToTheFirstChoice() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(
            set(4, "thinking", "high"),
            set(5, "thinking", "off"),
            thrown(4, "Not now"),
            thrown(5, "Not now")));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      options.choose("thinking", "off");
    });
    await(() -> problems.stream().anyMatch(line -> !line.isEmpty()));
    SwingUtilities.invokeAndWait(
        () -> assertEquals("medium", options.find("thinking").orElseThrow().currentValue()));
  }

  @Test
  void aRefusalGoesBackToWhatAnUpdateSaidWhileTheChoiceWasOnItsWay() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), thrown(4, "Not now")));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      options.replace(AgentProtocol.configOptions(all("off", "default").get("configOptions")));
    });
    await(() -> problems.stream().anyMatch(line -> !line.isEmpty()));
    SwingUtilities.invokeAndWait(
        () -> assertEquals("off", options.find("thinking").orElseThrow().currentValue()));
  }

  private static Map<String, Object> opening(String thinking) {
    return Map.of("sessionId", "s", "configOptions", all(thinking, "default").get("configOptions"));
  }

  private String thinkingShown() {
    return options.find("thinking").orElseThrow().currentValue();
  }

  private void choose(String id, String value) throws Exception {
    SwingUtilities.invokeAndWait(() -> options.choose(id, value));
  }

  private void update(String thinking) {
    options.replace(AgentProtocol.configOptions(all(thinking, "default").get("configOptions")));
  }

  private boolean remembered(String thinking) {
    return preferences.agentChoices(KEY, "thinking").contains(thinking);
  }

  private boolean refusalSaid() {
    return problems.stream().anyMatch(line -> !line.isEmpty());
  }

  // In the tests below the agent holds an answer back until Studio sends one more choice, so that
  // the answers reach the event thread in the order each test is about.

  @Test
  void anOlderChoiceTheAgentTookIsNotSaidToBeTheAgentsOwn() throws Exception {
    open(
        opening("off"),
        List.of(
            set(4, "thinking", "medium"),
            reply(4, all("medium", "default")),
            set(5, "thinking", "high"),
            set(6, "thinking", "off"),
            reply(5, all("high", "default")),
            set(7, "mode", "plan"),
            thrown(6, "Not now"),
            thrown(7, "Not now")));
    choose("thinking", "medium");
    await(() -> remembered("medium"));
    choose("thinking", "high");
    choose("thinking", "off");
    await(() -> remembered("high"));
    choose("mode", "plan");
    await(() -> thinkingShown().equals("high") && idle());
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of(), overrides));
  }

  /// The update that says High is the agent's answer to the older choice, ahead of the reply.
  @Test
  void aValueAnOlderChoiceAskedForIsNotSaidToBeTheAgentsOwnBeforeItsReply() throws Exception {
    open(
        opening("off"),
        List.of(
            set(4, "thinking", "medium"),
            reply(4, all("medium", "default")),
            set(5, "thinking", "high"),
            set(6, "thinking", "off"),
            thrown(6, "Not now"),
            set(7, "mode", "plan"),
            reply(5, all("high", "default")),
            thrown(7, "Not now")));
    choose("thinking", "medium");
    await(() -> remembered("medium"));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      update("high");
      options.choose("thinking", "off");
    });
    await(this::refusalSaid);
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of(), overrides));
    choose("mode", "plan");
    await(() -> remembered("high"));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("high", thinkingShown());
      assertEquals(List.of(), overrides);
    });
  }

  @Test
  void anOlderChoiceAnsweredAfterTheNewerOneWasRefusedComesOnShow() throws Exception {
    open(
        opening("medium"),
        List.of(
            set(4, "thinking", "high"),
            set(5, "thinking", "off"),
            thrown(5, "Not now"),
            set(6, "mode", "plan"),
            reply(4, all("high", "default")),
            thrown(6, "Not now")));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      update("medium");
      options.choose("thinking", "off");
    });
    await(this::refusalSaid);
    SwingUtilities.invokeAndWait(() -> assertEquals("medium", thinkingShown()));
    choose("mode", "plan");
    await(() -> thinkingShown().equals("high"));
  }

  /// A reply to another option, sent later and in first, says nothing about this one once an update
  /// has been taken.
  @Test
  void aReplyForAnotherOptionDoesNotHideAnOlderAnswer() throws Exception {
    open(
        opening("medium"),
        List.of(
            set(4, "thinking", "high"),
            set(5, "thinking", "off"),
            set(6, "mode", "plan"),
            reply(6, all("medium", "default")),
            set(7, "mode", "plan"),
            reply(4, all("high", "default")),
            thrown(5, "Not now"),
            thrown(7, "Not now")));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      options.choose("thinking", "off");
      options.choose("mode", "plan");
      update("medium");
    });
    await(() -> !overrides.isEmpty());
    choose("mode", "plan");
    await(() -> thinkingShown().equals("high"));
  }

  @Test
  void anOlderAnswerThatArrivesLastDoesNotReplaceTheNewerOne() throws Exception {
    open(
        opening("medium"),
        List.of(
            set(4, "thinking", "high"),
            set(5, "thinking", "off"),
            reply(5, all("off", "default")),
            set(6, "mode", "plan"),
            reply(4, all("high", "default")),
            thrown(6, "Not now")));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      options.choose("thinking", "off");
    });
    await(() -> remembered("off"));
    choose("mode", "plan");
    await(() -> remembered("high") && refusalSaid());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("off", thinkingShown());
      update("off");
      assertEquals(List.of(), overrides, "Off is still the choice the agent took last");
    });
  }

  @Test
  void anUpdateFromTheAgentReplacesWhatIsShown() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of());
    SwingUtilities.invokeAndWait(() ->
        options.replace(AgentProtocol.configOptions(all("off", "plan").get("configOptions"))));
    assertEquals("mode=plan thinking=off", shown());
  }

  @Test
  void aReplyForASessionThatEndedIsIgnored() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(
            set(4, "thinking", "high"),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    4,
                    "error",
                    Map.of("code", -32602, "message", "Too late")))));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      options.close();
    });
    Thread.sleep(500);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of(), options.all());
      assertTrue(problems.stream().allMatch(String::isEmpty), "no late refusal was said");
    });
  }

  @Test
  void theLastChoiceIsMadeAgainWhenANewSessionStartsWithAnotherValue() throws Exception {
    preferences.rememberAgentChoice(KEY, "thinking", "high");
    preferences.rememberAgentChoice(KEY, "mode", "default");
    preferences.rememberAgentChoice(KEY, "other", "x");
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), reply(4, all("high", "default"))));
    // Mode is already what was chosen last, and "other" is not offered, so only thinking is sent.
    await(() -> options.find("thinking").orElseThrow().currentValue().equals("high"));
    assertEquals("mode=default thinking=high", shown());
    assertEquals(List.of("high"), preferences.agentChoices(KEY, "thinking"));
  }

  /// The scripted agent fails on a request it was not told to expect, so a mode that was sent would
  /// take the place of the thinking request below and the thinking would never settle.
  @Test
  void aRememberedModeIsNeverChosenAgainButTheOtherChoicesAre() throws Exception {
    preferences.rememberAgentChoice(KEY, "mode", "plan");
    preferences.rememberAgentChoice(KEY, "thinking", "high");
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), reply(4, all("high", "default"))));
    await(() -> options.find("thinking").orElseThrow().currentValue().equals("high"));
    assertEquals("mode=default thinking=high", shown(), "the session's own mode is in force");
    assertEquals(List.of(), options.recent("mode"), "a mode has no recent choices");
  }

  @Test
  void aModeTheBuilderChoosesIsNotRemembered() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(
            set(4, "mode", "plan"),
            reply(4, all("medium", "plan")),
            set(5, "thinking", "high"),
            reply(5, all("high", "plan"))));
    SwingUtilities.invokeAndWait(() -> options.choose("mode", "plan"));
    await(() -> options.find("mode").orElseThrow().currentValue().equals("plan"));
    SwingUtilities.invokeAndWait(() -> options.choose("thinking", "high"));
    await(() -> !preferences.agentChoices(KEY, "thinking").isEmpty());
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertEquals(List.of(), preferences.agentChoices(KEY, "mode"));
  }

  /// The reply and the update reach the event thread by different paths. Both are taken in one
  /// event here, so the reply is surely handled after the update. The update may have left the
  /// agent before the choice reached it, so its old value for the option is no change of the
  /// agent's: the chip keeps the choice, the reply settles it, and nothing is said. The update's
  /// other options are newer than the reply's list and stay.
  @Test
  void anUpdateWhileAChoiceIsOnItsWayLeavesThatOptionToTheReply() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), reply(4, all("high", "default"))));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      options.replace(AgentProtocol.configOptions(all("medium", "plan").get("configOptions")));
      assertEquals("mode=plan thinking=high", shown(), "the choice stays on show");
    });
    // The choice is still settled, which remembers it, so waiting for that waits for the reply.
    await(() -> !preferences.agentChoices(KEY, "thinking").isEmpty());
    assertEquals("mode=plan thinking=high", shown());
    assertEquals(List.of(), overrides, "the agent changed nothing on its own");
    // Once the reply is in, an update that moves off the choice is the agent's own change.
    SwingUtilities.invokeAndWait(() -> {
      options.replace(AgentProtocol.configOptions(all("off", "plan").get("configOptions")));
      assertEquals("mode=plan thinking=off", shown());
    });
    assertEquals(
        List.of(
            "omp changed Thinking from High to Off on its own. Studio didn’t ask for this change."),
        overrides);
  }

  /// A reply that answers with another value than the update on show had is the agent's word on the
  /// option, even though the update came in after the choice was sent.
  @Test
  void aReplyAfterAnUpdateStillShowsWhatTheAgentAnswered() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), reply(4, all("off", "default"))));
    SwingUtilities.invokeAndWait(() -> {
      options.choose("thinking", "high");
      options.replace(AgentProtocol.configOptions(all("medium", "plan").get("configOptions")));
    });
    await(() -> !overrides.isEmpty());
    assertEquals("mode=plan thinking=off", shown());
    assertEquals(List.of("omp kept Thinking at Off when Studio asked for High."), overrides);
  }

  /// The Claude adapter leaves the plan mode when the builder approves the plan, and says so with
  /// an update. The builder's answer moved it, so the line must not say the agent did it alone.
  @Test
  void aChangeAfterTheBuilderAnsweredARequestIsNotSaidToBeTheAgentsOwn() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "mode", "plan"), reply(4, all("medium", "plan"))));
    SwingUtilities.invokeAndWait(() -> options.choose("mode", "plan"));
    await(() -> options.find("mode").orElseThrow().currentValue().equals("plan") && idle());
    SwingUtilities.invokeAndWait(() -> {
      options.turnStarted();
      options.requestAnswered();
      options.replace(AgentProtocol.configOptions(all("medium", "default").get("configOptions")));
      assertEquals(
          List.of("omp changed Mode from Plan to Default after you answered its request."),
          overrides);
    });
  }

  /// Two choices may share a name, such as a model and a dated snapshot of it. A line that names
  /// both by that name alone would say the model changed to itself.
  @Test
  void aChangeBetweenChoicesThatShareANameSaysTheirValues() throws Exception {
    Map<String, Object> haiku = Map.of("configOptions", List.of(model("claude-haiku-4-5")));
    open(
        Map.of("sessionId", "s", "configOptions", List.of(model("claude-opus-5"))),
        List.of(set(4, "model", "claude-haiku-4-5"), reply(4, haiku)));
    SwingUtilities.invokeAndWait(() -> options.choose("model", "claude-haiku-4-5"));
    await(() -> !preferences.agentChoices(KEY, "model").isEmpty());
    SwingUtilities.invokeAndWait(() -> {
      options.replace(AgentProtocol.configOptions(List.of(model("claude-haiku-4-5-20251001"))));
      assertEquals(
          List.of(
              "omp changed Model from Claude Haiku 4.5 (claude-haiku-4-5) to Claude Haiku 4.5"
                  + " (claude-haiku-4-5-20251001) on its own. Studio didn’t ask for this change."),
          overrides);
    });
  }

  private static Map<String, Object> model(String current) {
    return Map.of(
        "id",
        "model",
        "name",
        "Model",
        "category",
        "model",
        "type",
        "select",
        "currentValue",
        current,
        "options",
        List.of(
            Map.of("value", "claude-opus-5", "name", "Claude Opus 5"),
            Map.of("value", "claude-haiku-4-5", "name", "Claude Haiku 4.5"),
            Map.of("value", "claude-haiku-4-5-20251001", "name", "Claude Haiku 4.5")));
  }

  /// Whether every choice sent has been answered: the mode is not remembered, so nothing else says
  /// when its reply is in.
  private boolean idle() {
    return !options.waiting();
  }

  /// An agent may move off a model the builder chose in the middle of a turn, as omp does when a
  /// quota runs out and its retry falls back to another model. The chip follows the agent, and the
  /// conversation says once that the agent, not the builder, made the change.
  @Test
  void aValueTheAgentTookAndLaterReplacesOnItsOwnIsSaidOnce() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), reply(4, all("high", "default"))));
    SwingUtilities.invokeAndWait(() -> options.choose("thinking", "high"));
    await(() -> !preferences.agentChoices(KEY, "thinking").isEmpty());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of(), overrides, "the agent took the choice");
      // An update that keeps the choice says nothing.
      options.replace(AgentProtocol.configOptions(all("high", "plan").get("configOptions")));
      assertEquals(List.of(), overrides);
      options.replace(AgentProtocol.configOptions(all("off", "plan").get("configOptions")));
      assertEquals("mode=plan thinking=off", shown(), "the chip shows what the agent says");
      assertEquals(
          List.of(
              "omp changed Thinking from High to Off on its own. Studio didn’t ask for this"
                  + " change."),
          overrides);
      // The builder hears it once, and the agent's own value from then on is not news.
      options.replace(AgentProtocol.configOptions(all("medium", "plan").get("configOptions")));
      assertEquals(1, overrides.size());
    });
  }

  @Test
  void aReplyWithAnotherValueThanTheOneAskedForIsSaidAndNotRemembered() throws Exception {
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(set(4, "thinking", "high"), reply(4, all("medium", "default"))));
    SwingUtilities.invokeAndWait(() -> options.choose("thinking", "high"));
    await(() -> !overrides.isEmpty());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("medium", options.find("thinking").orElseThrow().currentValue());
      assertEquals(List.of("omp kept Thinking at Medium when Studio asked for High."), overrides);
    });
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertEquals(List.of(), preferences.agentChoices(KEY, "thinking"), "a refusal is not kept");
  }

  /// Every custom command is named "Agent", so the name cannot tell two of them apart. A choice
  /// that an earlier version kept under the name is ignored, since it may belong to either.
  @Test
  void twoAgentsWithTheSameNameDoNotShareTheirChoices() throws Exception {
    preferences.rememberAgentChoice("/opt/first/agent --acp", "thinking", "high");
    // What earlier versions kept, under the name, which is the same for both agents.
    preferences.rememberAgentChoice("omp", "thinking", "high");
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    open(
        Map.of("sessionId", "s", "configOptions", all("medium", "default").get("configOptions")),
        List.of(),
        "/opt/second/agent --acp");
    // A choice that was sent would show at once, so this is what the second agent started with.
    assertEquals("mode=default thinking=medium", shown());
    assertEquals(List.of(), options.recent("thinking"));
  }
}
