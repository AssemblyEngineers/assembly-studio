package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.agent.FakeAgent;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// What the pane does with a request Studio answers itself, a request it asks about, and the keys
/// that answer one. Requests are made through the handler the pane gave the agent connection, as
/// the agent's process would make them.
@Timeout(60)
class AgentStudioAnswersTest {
  private static final String SESSION = "gate-session";
  private static final Path ENGINE = Path.of("/engines/dev/ae");
  private static final PermissionOption ONCE =
      new PermissionOption("once", AgentSaid.nothing(), "allow_once");
  private static final PermissionOption NO =
      new PermissionOption("no", AgentSaid.nothing(), "reject_once");

  @TempDir Path temporary;
  private final LinkedBlockingQueue<AgentClient.PermissionHandler> handlers =
      new LinkedBlockingQueue<>();
  private final List<String> run = new CopyOnWriteArrayList<>();
  private final AtomicReference<AgentPanel> holder = new AtomicReference<>();
  private final ChildProcesses children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
  private AgentPanel panel;
  private Path site;
  private Path engine = ENGINE;
  private int calls;
  private int turns;

  @BeforeEach
  void open() throws Exception {
    site = temporary.toRealPath();
    openPanel(Theme.DARK);
  }

  private void openPanel(Theme theme) throws Exception {
    Files.writeString(site.resolve("notes.txt"), "notes");
    var launcher = Path.of(System.getProperty("java.home"), "bin", "java");
    var classpath =
        String.join(File.pathSeparator, location(FakeAgent.class), location(Json.class));
    var command =
        List.of(
            launcher.toString(),
            "-cp",
            classpath,
            FakeAgent.class.getName(),
            recording().toString());
    var found = new AgentDiscovery.Found("Fake ACP agent", launcher, command);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      panel =
          new AgentPanel(
              false,
              context(),
              () -> found,
              site,
              (ready, refused) -> ready.run(),
              () -> "Site details\n{}",
              (agent, policy, permission) -> {
                handlers.add(permission);
                return AgentClient.start(
                    agent.command(), policy, AgentClient.SYSTEM, children, permission);
              });
      panel.engine(() -> Optional.of(engine));
      holder.set(panel);
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(panel::close);
    children.stopAll();
  }

  private ActionContext context() {
    return new ActionContext() {
      @Override
      public void run(String id) {
        run.add(id);
        if (id.startsWith("agent.allow") || id.equals("agent.reject")) holder.get().run(id);
      }

      @Override
      public String commandLine(String id) {
        return null;
      }

      @Override
      public void status(String text) {}
    };
  }

  private AgentClient.PermissionHandler connect() throws Exception {
    await(() -> panel.unavailableReason("agent.start") == null);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.start"));
    var handler = handlers.poll(10, TimeUnit.SECONDS);
    assertNotNull(handler);
    await(() -> "Write a message first.".equals(panel.unavailableReason("agent.send")));
    // Only a session with a turn running can ask. The recording ends before the prompt is
    // answered, so the turn stays open for the requests the test makes.
    SwingUtilities.invokeAndWait(() -> panel.handOff(++turns, List.of()));
    await(panel::turnRunning);
    return handler;
  }

  private PermissionRequest request(Map<String, Object> call) {
    var fields = new java.util.LinkedHashMap<String, Object>(call);
    fields.put("toolCallId", "call-" + ++calls);
    return new PermissionRequest(SESSION, ToolCall.of(fields), List.of(ONCE, NO));
  }

  private PermissionRequest command(String text) {
    return request(Map.of("kind", "execute", "rawInput", Map.of("command", text)));
  }

  private PermissionRequest read(String path) {
    return request(Map.of("kind", "read", "rawInput", Map.of("path", path)));
  }

  private static PermissionDecision answerOf(CompletableFuture<PermissionDecision> answer)
      throws Exception {
    return answer.get(10, TimeUnit.SECONDS);
  }

  /// The request with its Always allow choice and the line that says how long it lasts, at the
  /// narrowest width the pane goes and a usual one, in each theme.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theAlwaysAllowChoiceAndItsScopeFitAtEveryWidth(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(panel::close);
    openPanel(theme);
    var handler = connect();
    handler.request(command(ENGINE + " plan --snapshot a --registry b"));
    await(panel::needsPermission);
    for (int width : List.of(260, 420)) {
      SwingUtilities.invokeAndWait(() -> {
        panel.setSize(width, 760);
        for (int pass = 0; pass < 6; pass++) relayout(panel);
        var card = (JComponent) find(panel, "agentPermissionCard");
        for (var name : List.of("agentAllow", "agentAlwaysAllow", "agentReject")) {
          var button = find(panel, name);
          var box = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), card);
          assertTrue(
              box.x >= 0 && box.x + box.width <= card.getWidth(),
              name + " runs out of the request at " + width + ": " + box);
          assertTrue(button.getWidth() >= button.getPreferredSize().width, name + " is cut off");
        }
        var scope = find(panel, "agentPermissionAlwaysScope");
        assertTrue(scope.getHeight() >= scope.getPreferredSize().height, "the scope line is whole");
      });
      ReviewScreenshotTest.shoot(
          width == 260 ? "agent-always-allow-narrow" : "agent-always-allow",
          theme,
          panel,
          new Dimension(width, 760));
    }
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
  }

  private static void relayout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) relayout(child);
  }

  @Test
  void aRequestThatOnlyReadsTheSiteIsAnsweredByStudioAndNeverShown() throws Exception {
    var handler = connect();
    var answer = handler.request(read("notes.txt")).toCompletableFuture();
    assertEquals(PermissionDecision.select("once"), answerOf(answer));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, panel.waitingPermissions());
      var card = find(panel, "agentPermissionCard");
      assertTrue(card == null || !card.isVisible(), "no request is shown");
      assertTrue(text(panel, "agentTranscript").contains("Allowed by Studio"));
      var row = (AgentThread.CallRow) find(panel, "agentCall:call-1");
      assertNotNull(row);
      assertFalse(row.needsAttention(), "an allowed call folds into its run");
      // Nobody was asked, so the run says so on hover, and shows why when it is opened.
      var run = (AgentActivity) find(panel, "agentActivity");
      var toggle = (JToggleButton) find(panel, "agentActivityToggle");
      assertTrue(toggle.getToolTipText().endsWith(", allowed by Studio"), toggle.getToolTipText());
      assertFalse(row.isVisible());
      run.setExpanded(true);
      assertTrue(row.isVisible());
      assertTrue(row.allowance.isVisible());
      assertTrue(
          row.allowance.getText().startsWith("Allowed by Studio: "), row.allowance.getText());
      assertTrue(row.allowance.getText().length() > "Allowed by Studio: ".length());
      run.setExpanded(false);
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aRunOpenedShowsWhyStudioAllowedEachCall(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(panel::close);
    openPanel(theme);
    var handler = connect();
    answerOf(handler.request(read("notes.txt")).toCompletableFuture());
    answerOf(handler.request(command(ENGINE + " check pavilion.ae")).toCompletableFuture());
    SwingUtilities.invokeAndWait(() -> {
      ((AgentActivity) find(panel, "agentActivity")).setExpanded(true);
      for (int width : List.of(280, 420)) {
        panel.setSize(width, 420);
        for (int pass = 0; pass < 6; pass++) relayout(panel);
        for (var id : List.of("call-1", "call-2")) {
          var row = (AgentThread.CallRow) find(panel, "agentCall:" + id);
          assertTrue(row.allowance.isVisible() && row.allowance.getHeight() > 0, id);
          assertTrue(row.allowance.getHeight() >= row.allowance.getPreferredSize().height, id);
        }
      }
    });
    ReviewScreenshotTest.shoot("agent-allowed-by-studio", theme, panel, new Dimension(420, 420));
    ReviewScreenshotTest.shoot(
        "agent-allowed-by-studio-narrow", theme, panel, new Dimension(280, 420));
  }

  @Test
  void aRefusedEngineCommandIsDeniedWithTheReasonUnderItsRow() throws Exception {
    var handler = connect();
    var answer = handler.request(command(ENGINE + " --json apply")).toCompletableFuture();
    assertEquals(PermissionDecision.select("no"), answerOf(answer));
    SwingUtilities.invokeAndWait(() -> {
      var row = (AgentThread.CallRow) find(panel, "agentCall:call-1");
      assertEquals("Denied by Studio", row.state.getText());
      assertTrue(row.refusal.isVisible());
      assertTrue(row.refusal.getText().contains("ae apply"), row.refusal.getText());
      assertTrue(text(panel, "agentTranscript").contains("Denied by Studio"));
      assertEquals(0, panel.waitingPermissions());
    });
  }

  @Test
  void aDenialWithNoRejectChoiceCancels() throws Exception {
    var handler = connect();
    var bare =
        new PermissionRequest(
            SESSION,
            command("ae fetch").tool(),
            List.of(new PermissionOption("always-no", AgentSaid.nothing(), "reject_always")));
    assertEquals(
        PermissionDecision.cancel(), answerOf(handler.request(bare).toCompletableFuture()));
  }

  @Test
  void aRequestWithNoAllowOnceChoiceIsAskedEvenWhenStudioWouldAllowIt() throws Exception {
    var handler = connect();
    var denyOnly = new PermissionRequest(SESSION, read("notes.txt").tool(), List.of(NO));
    var answer = handler.request(denyOnly).toCompletableFuture();
    await(panel::needsPermission);
    assertFalse(answer.isDone());
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    assertEquals(PermissionDecision.select("no"), answerOf(answer));
  }

  @Test
  void alwaysAllowAddsOneRuleAnswersOnceAndKeepsTheScopeInView() throws Exception {
    var handler = connect();
    var first = handler.request(command("ls -la")).toCompletableFuture();
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> {
      var always = (JButton) find(panel, "agentAlwaysAllow");
      assertEquals("Always allow this command", always.getText());
      assertEquals(
          "Always allow lasts until this agent is disconnected.",
          text(panel, "agentPermissionAlwaysScope"));
      assertNull(panel.unavailableReason("agent.allow-always"));
      always.doClick();
    });
    // The agent's own allow always is never sent: the answer is allow once.
    assertEquals(PermissionDecision.select("once"), answerOf(first));
    var second = handler.request(command("ls -la")).toCompletableFuture();
    assertEquals(PermissionDecision.select("once"), answerOf(second));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, panel.waitingPermissions());
      assertTrue(text(panel, "agentTranscript").contains("Allowed by Always allow"));
    });
    var other = handler.request(command("ls -la elsewhere")).toCompletableFuture();
    await(panel::needsPermission);
    assertFalse(other.isDone(), "the rule is for that command and no other");
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    assertEquals(PermissionDecision.select("no"), answerOf(other));
  }

  @Test
  void anEngineCommandIsOfferedAsItsSubcommandAndAnAlwaysAllowCoversOnlyThat() throws Exception {
    var handler = connect();
    var plan = handler.request(command(ENGINE + " plan --snapshot a --registry b"));
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> {
      var always = (JButton) find(panel, "agentAlwaysAllow");
      assertEquals("Always allow ae plan", always.getText());
      panel.run("agent.allow-always");
    });
    assertEquals(PermissionDecision.select("once"), answerOf(plan.toCompletableFuture()));
    assertEquals(
        PermissionDecision.select("once"),
        answerOf(
            handler.request(command(ENGINE + " --json plan --snapshot c")).toCompletableFuture()));
    var render = handler.request(command(ENGINE + " render")).toCompletableFuture();
    await(panel::needsPermission);
    assertFalse(render.isDone());
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(render);
  }

  @Test
  void noGrantReachesARefusedSubcommand() throws Exception {
    var handler = connect();
    var plan = handler.request(command(ENGINE + " plan"));
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.allow-always"));
    answerOf(plan.toCompletableFuture());
    var apply = handler.request(command(ENGINE + " apply")).toCompletableFuture();
    assertEquals(PermissionDecision.select("no"), answerOf(apply));
  }

  @Test
  void aRequestThatOffersNoAlwaysAllowHasNoButtonAndTheActionSaysWhy() throws Exception {
    var handler = connect();
    var chained = handler.request(command("ls && cat notes.txt")).toCompletableFuture();
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(find(panel, "agentAlwaysAllow"));
      assertNull(find(panel, "agentPermissionAlwaysScope"));
      assertEquals(
          "Studio can’t offer Always allow for this request.",
          panel.unavailableReason("agent.allow-always"));
      panel.run("agent.allow-always");
      assertEquals(1, panel.waitingPermissions(), "nothing was answered");
    });
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(chained);
  }

  @Test
  void aRuleLastsUntilTheAgentIsDisconnected() throws Exception {
    var handler = connect();
    var first = handler.request(command("ls -la"));
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.allow-always"));
    answerOf(first.toCompletableFuture());
    SwingUtilities.invokeAndWait(() -> panel.run("agent.stop"));
    var next = connect();
    var again = next.request(command("ls -la")).toCompletableFuture();
    await(panel::needsPermission);
    assertFalse(again.isDone(), "a new session starts with no rule");
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(again);
  }

  @Test
  void aRuleEndsWhenTheWindowsEngineChanges() throws Exception {
    var handler = connect();
    var first = handler.request(command("ls -la"));
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.allow-always"));
    answerOf(first.toCompletableFuture());
    engine = Path.of("/engines/other/ae");
    SwingUtilities.invokeAndWait(panel::engineChanged);
    var again = handler.request(command("ls -la")).toCompletableFuture();
    await(panel::needsPermission);
    assertFalse(again.isDone());
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(again);
  }

  @Test
  void aKeyInsideTheChoicesAnswersAndNoWhereElse() throws Exception {
    var handler = connect();
    for (var keys :
        List.of(
            new Object[] {KeyEvent.VK_ENTER, "once"},
            new Object[] {KeyEvent.VK_A, "once"},
            new Object[] {KeyEvent.VK_ESCAPE, "no"})) {
      // Always allow adds a rule for the command, so each request is its own.
      var answer = handler.request(command("ls " + keys[1] + keys[0])).toCompletableFuture();
      await(panel::needsPermission);
      SwingUtilities.invokeAndWait(() -> {
        var group = (Container) find(panel, "agentPermissionChoices");
        var button = firstButton(group);
        press(button, (int) keys[0], 0);
      });
      assertEquals(PermissionDecision.select((String) keys[1]), answerOf(answer));
      await(() -> !panel.needsPermission());
    }
  }

  @Test
  void returnInADraftSendsItWithoutAnsweringARequestThatArrivedWhileTyping() throws Exception {
    var handler = connect();
    SwingUtilities.invokeAndWait(
        () -> ((JTextComponent) find(panel, "agentComposer")).setText("Check the ramp"));
    var answer = handler.request(command("ls -la")).toCompletableFuture();
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> {
      var composer = (JTextComponent) find(panel, "agentComposer");
      assertFalse(panel.draftEmpty());
      var group = (JComponent) find(panel, "agentPermissionChoices");
      assertFalse(SwingUtilities.isDescendingFrom(composer, group), "the draft is outside it");
      // The keys of the group are bound to the group, so none of them is reachable from the draft.
      assertNull(composer.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_A, 0)));
      // Shift and Return add a line to the draft, and send nothing.
      composer.setCaretPosition(composer.getText().length());
      press(composer, KeyEvent.VK_ENTER, KeyEvent.SHIFT_DOWN_MASK);
      assertEquals("Check the ramp\n", composer.getText());
      assertFalse(run.contains("agent.send"), run.toString());
      // Return in the draft is the draft's: it sends, and answers nothing.
      press(composer, KeyEvent.VK_ENTER, 0);
      assertEquals(List.of("agent.send"), run);
      assertEquals(1, panel.waitingPermissions());
      // The chords that sent before still send, and answer nothing either.
      press(composer, KeyEvent.VK_ENTER, KeyEvent.CTRL_DOWN_MASK);
      press(composer, KeyEvent.VK_ENTER, KeyEvent.META_DOWN_MASK);
      assertEquals(List.of("agent.send", "agent.send", "agent.send"), run);
      assertEquals(1, panel.waitingPermissions());
    });
    assertFalse(answer.isDone(), "the request is still waiting for the builder");
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(answer);
  }

  @Test
  void aRequestThatArrivesOverAnEmptyDraftTakesTheKeysOnTheCardNotOnAChoice() throws Exception {
    var handler = connect();
    var answer = handler.request(command("ls -la")).toCompletableFuture();
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> {
      var composer = find(panel, "agentComposer");
      var group = find(panel, "agentPermissionChoices");
      assertTrue(panel.draftEmpty());
      var target = panel.permissionArrival(composer);
      assertNotNull(target, "an empty draft has nothing to lose");
      assertFalse(target instanceof javax.swing.AbstractButton, "no key acts on the card");
      assertTrue(SwingUtilities.isDescendingFrom(group, target), "the choices are one Tab away");
      assertFalse(SwingUtilities.isDescendingFrom(target, group));
      // Nothing to hold the keys, or the keys already in the pane, are taken too. A word typed
      // or a control outside the pane keeps them.
      assertEquals(target, panel.permissionArrival(null));
      assertEquals(target, panel.permissionArrival(group));
      assertNull(panel.permissionArrival(new JButton("elsewhere")));
      ((JTextComponent) composer).setText("Check the ramp");
      assertNull(panel.permissionArrival(composer));
    });
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(answer);
  }

  @Test
  void aRequestFromAnOldConnectionDoesNotChangeWhatTheNextCardOffers() throws Exception {
    var old = connect();
    SwingUtilities.invokeAndWait(() -> panel.run("agent.stop"));
    engine = Path.of("/engines/other/ae");
    // The agent is told which engine it has as its session starts, so the recording follows.
    recording();
    var current = connect();
    var first = current.request(command("ls -la")).toCompletableFuture();
    await(panel::needsPermission);
    var plan = current.request(command(engine + " plan --snapshot a")).toCompletableFuture();
    await(() -> panel.waitingPermissions() == 2);
    // A late request from the connection that was replaced is cancelled. It says nothing of the
    // engine the new session was told about, which the card queued behind the first builds on.
    assertEquals(
        PermissionDecision.cancel(),
        answerOf(old.request(command(ENGINE + " plan")).toCompletableFuture()));
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(first);
    await(() -> panel.waitingPermissions() == 1);
    SwingUtilities.invokeAndWait(() -> {
      var always = (JButton) find(panel, "agentAlwaysAllow");
      assertEquals("Always allow ae plan", always.getText());
    });
    SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
    answerOf(plan);
  }

  @Test
  void theKeymapGivesRejectItsChordAndAllowAndAlwaysAllowNone() throws Exception {
    var handler = connect();
    handler.request(command("ls -la"));
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> {
      var reject = (JButton) find(panel, "agentReject");
      assertEquals("Shortcut: " + Actions.get("agent.reject").keyText(), reject.getToolTipText());
      for (var id : List.of("agent.allow", "agent.allow-always")) {
        assertNull(Actions.get(id).mac(), id);
        assertNull(Actions.get(id).other(), id);
      }
    });
  }

  private static JButton firstButton(Container group) {
    return (JButton) find(group, "agentAllow");
  }

  /// Sends a key to a component the way the window does: through its key bindings.
  private static void press(Component target, int code, int modifiers) {
    var event =
        new KeyEvent(
            target,
            KeyEvent.KEY_PRESSED,
            System.currentTimeMillis(),
            modifiers,
            code,
            code == KeyEvent.VK_ENTER ? '\n' : KeyEvent.CHAR_UNDEFINED);
    SwingUtilities.processKeyBindings(event);
  }

  private static String text(Container root, String name) {
    return ((JTextComponent) find(root, name)).getText();
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private void await(BooleanSupplier condition) throws Exception {
    var reached = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      Runnable check =
          () -> {
            if (condition.getAsBoolean()) reached.complete(null);
          };
      panel.onChange(check);
      check.run();
    });
    reached.get(10, TimeUnit.SECONDS);
  }

  private Path recording() throws Exception {
    var capabilities =
        Map.of(
            "protocolVersion",
            1,
            "clientCapabilities",
            Map.of("fs", Map.of("readTextFile", false, "writeTextFile", false), "terminal", false),
            "clientInfo",
            Map.of("name", "assembly-studio", "title", "Assembly Studio", "version", "1"));
    var session =
        Map.of(
            "cwd",
            site.toString(),
            "mcpServers",
            List.of(),
            "_meta",
            AgentPolicy.of(site, engine).meta());
    var entries = new ArrayList<Map<String, Object>>();
    entries.add(expect(1, "initialize", capabilities));
    entries.add(reply(1, Map.of("protocolVersion", 1)));
    entries.add(expect(2, "session/new", session));
    entries.add(reply(2, Map.of("sessionId", SESSION)));
    entries.add(expect(3, "session/set_mode", Map.of("sessionId", SESSION, "modeId", "default")));
    entries.add(reply(3, Map.of()));
    return Files.write(site.resolve("agent.jsonl"), entries.stream().map(Json::encode).toList());
  }

  private static Map<String, Object> expect(int id, String method, Map<String, ?> params) {
    return Map.of("expect", Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
  }

  private static Map<String, Object> reply(int id, Map<String, ?> result) {
    return Map.of("send", Map.of("jsonrpc", "2.0", "id", id, "result", result));
  }

  private static String location(Class<?> type) throws Exception {
    return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
  }
}
