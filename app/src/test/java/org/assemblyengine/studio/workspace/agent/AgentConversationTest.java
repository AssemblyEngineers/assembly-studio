package org.assemblyengine.studio.workspace.agent;

import static org.assemblyengine.studio.workspace.ScriptedAgent.expect;
import static org.assemblyengine.studio.workspace.ScriptedAgent.reply;
import static org.assemblyengine.studio.workspace.ScriptedAgent.text;
import static org.assemblyengine.studio.workspace.ScriptedAgent.update;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.ScriptedAgent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The conversation as a person meets it, with a scripted adapter standing in for the agent. No
/// real agent process runs.
@Timeout(60)
class AgentConversationTest {
  private static final String CONTEXT_TEXT =
      new AgentContext(
              "northwest_pillar",
              "pavilion.ae",
              List.of(8d, 6d, 14d, 0d, 0d, 20d),
              List.of(),
              ".ae/studio/annotations.json")
          .text();

  @TempDir Path temporary;

  @BeforeEach
  void canonicalSite() throws Exception {
    // The receipt inventory refuses a site reached through a link.
    temporary = temporary.toRealPath();
  }

  private record Live(
      AgentPanel panel, AtomicReference<AgentClient> client, ChildProcesses children)
      implements AutoCloseable {
    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(panel::close);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      } catch (InvocationTargetException failure) {
        throw new AssertionError(failure.getCause());
      } finally {
        children.stopAll();
      }
    }
  }

  @Test
  void aLongReplyFollowsTheBottomOnlyWhileTheReaderIsThere() throws Exception {
    var gate = temporary.resolve("more");
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(
        expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Describe the pavilion")));
    tail.add(text(paragraphs("A", 40)));
    tail.add(Map.of("awaitFile", gate.toString()));
    tail.add(text(paragraphs("B", 30)));
    tail.add(reply(4, Map.of("stopReason", "end_turn")));
    try (var live = open(Theme.LIGHT, tail)) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Describe the pavilion");
      var scroll = (ThreadScroll) find(panel, ThreadScroll.class);
      var bar = scroll.pane().getVerticalScrollBar();
      awaitLaidOut(
          panel,
          () ->
              logOf(panel).contains("A-40")
                  && atBottom(bar)
                  && bar.getMaximum() > bar.getVisibleAmount());
      SwingUtilities.invokeAndWait(
          () -> assertTrue(scroll.following(), "a reader at the bottom follows new words"));

      SwingUtilities.invokeAndWait(() -> bar.setValue(0));
      SwingUtilities.invokeAndWait(
          () -> assertFalse(scroll.following(), "a reader who scrolled up is not followed"));
      Files.createFile(gate);
      awaitLaidOut(panel, () -> logOf(panel).contains("B-30") && scroll.hasUnseen());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(0, bar.getValue(), "new words did not move the reader's place");
        var latest = (JButton) component(panel, "agentNewMessages");
        assertTrue(latest.isVisible() && Buttons.acts(latest));
        latest.doClick();
        assertTrue(scroll.following());
        assertFalse(scroll.hasUnseen());
        assertTrue(atBottom(bar), "the button returns to the newest words");
      });
    }
  }

  /// An agent that ignores `_meta` never reads the system prompt, so the site instructions travel
  /// in the first prompt. The scripted agent checks they open that prompt word for word and that
  /// the second prompt is exactly what the builder sent, with nothing ahead of the site details.
  @Test
  void theFirstPromptOfASessionAloneCarriesTheSiteInstructions() throws Exception {
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "First")));
    tail.add(text("First reply"));
    tail.add(reply(4, Map.of("stopReason", "end_turn")));
    tail.add(expect(5, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Second")));
    tail.add(text("Second reply"));
    tail.add(reply(5, Map.of("stopReason", "end_turn")));
    try (var live = open(Theme.LIGHT, tail)) {
      var panel = live.panel();
      connect(panel);
      send(panel, "First");
      await(panel, () -> logOf(panel).contains("First reply") && !panel.turnRunning(), "turn 1");
      send(panel, "Second");
      await(panel, () -> logOf(panel).contains("Second reply") && !panel.turnRunning(), "turn 2");
      SwingUtilities.invokeAndWait(
          () -> assertEquals(1, count(panel, "agentSentInstructions"), "marked once, on turn 1"));
    }
  }

  private static int count(Container root, String name) {
    int found = 0;
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) found++;
      if (child instanceof Container nested) found += count(nested, name);
    }
    return found;
  }

  @Test
  void aRequestWhileTheBuilderTypesNeverBecomesConsentAndTheDraftIsKept() throws Exception {
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Add a bench")));
    tail.add(permission(11));
    tail.add(answer(11, "reject"));
    tail.add(
        update(
            Map.of(
                "sessionUpdate",
                "tool_call_update",
                "toolCallId",
                "tool-11",
                "status",
                "failed",
                "rawOutput",
                "User refused permission to run tool")));
    tail.add(text("I did not run it."));
    tail.add(reply(4, Map.of("stopReason", "end_turn")));
    try (var live = open(Theme.LIGHT, tail)) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Add a bench");
      await(panel, () -> panel.waitingPermissions() == 1, "the request");
      SwingUtilities.invokeAndWait(() -> {
        var composer = (JTextArea) component(panel, "agentComposer");
        composer.setText("Next: widen the steps");
        assertTrue(panel.drafting(composer), "the draft is what holds the keys");
        // Submitting the draft, by the keys it binds, answers nothing.
        composer.getActionMap().get("agent.send").actionPerformed(null);
        assertEquals(1, panel.waitingPermissions(), "typing and sending are not consent");
        // The turn's last step says it waits and is the way to the request.
        assertEquals("Waiting for you", ((JLabel) component(panel, "agentTurnState")).getText());
        assertNull(
            component(panel, "agentTurnRequest"),
            "no button leads to the request: it is in the dock");
        var request = component(panel, "agentPermissionCard");
        assertTrue(request.isVisible());
        assertTrue(
            SwingUtilities.isDescendingFrom(request, component(panel, "agentDock")),
            "the request waits in the dock, not in the thread");
        var stop = (JButton) component(panel, "agentCancel");
        assertTrue(stop.isVisible() && Buttons.acts(stop));
        assertEquals("Wait for this turn to finish.", panel.unavailableReason("agent.send"));
      });
      SwingUtilities.invokeAndWait(() -> ((JButton) component(panel, "agentReject")).doClick());
      awaitState(() -> logOf(panel).contains("I did not run it."), "the reply");
      awaitState(() -> panel.unavailableReason("agent.cancel") != null, "the turn to end");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            "Next: widen the steps", ((JTextArea) component(panel, "agentComposer")).getText());
        var row = component(panel, "agentCall:tool-11");
        assertTrue(row.isVisible(), "a failed call shows in context, not behind a summary");
        var summary = (JToggleButton) component(panel, "agentActivityToggle");
        var said = summary.getAccessibleContext().getAccessibleName();
        assertTrue(said.contains("1 failed"), said);
      });
    }
  }

  @Test
  void aLostConnectionWithACardOpenLeavesNothingToAllowAndKeepsTheDraft() throws Exception {
    var gate = temporary.resolve("exit");
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Add a bench")));
    tail.add(permission(11));
    tail.add(Map.of("awaitFile", gate.toString()));
    tail.add(Map.of("exit", 1));
    try (var live = open(Theme.LIGHT, tail)) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Add a bench");
      await(panel, () -> panel.waitingPermissions() == 1, "the request");
      SwingUtilities.invokeAndWait(
          () -> ((JTextArea) component(panel, "agentComposer")).setText("Still writing this"));
      Files.createFile(gate);
      awaitState(() -> panel.waitingPermissions() == 0, "the card to go with the connection");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("No permission request is pending.", panel.unavailableReason("agent.allow"));
        panel.run("agent.allow");
        var card = component(panel, "agentPermissionCard");
        assertTrue(card == null || !card.isVisible(), "no card remains to be read as consent");
        assertNotNull(component(panel, "agentProblemDetails"), "the pane says the agent stopped");
        assertEquals(
            "Still writing this",
            ((JTextArea) component(panel, "agentComposer")).getText(),
            "the unsent draft outlives the connection");
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void picturesOfTheConversationAtNarrowAndNormalWidths(Theme theme) throws Exception {
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Check the headroom")));
    tail.add(
        update(
            Map.of(
                "sessionUpdate",
                "tool_call",
                "toolCallId",
                "r1",
                "name",
                "Read",
                "kind",
                "read",
                "title",
                "Read pavilion.ae",
                "status",
                "completed",
                "rawInput",
                Map.of("file_path", "pavilion.ae"))));
    tail.add(
        text(
            "The pillar rises from y 2 to y 5 and the eaves sit at y 6, so there are **four blocks** of clearance.\n\n```\ncells northwest_pillar {\n  box = { min = [4, 2, 5] max = [4, 5, 5] }\n}\n```"));
    tail.add(permission(11));
    tail.add(answer(11, "reject"));
    tail.add(
        update(
            Map.of(
                "sessionUpdate",
                "tool_call_update",
                "toolCallId",
                "tool-11",
                "status",
                "failed",
                "rawOutput",
                "User refused permission to run tool")));
    tail.add(reply(4, Map.of("stopReason", "end_turn")));
    try (var live = open(theme, tail)) {
      var panel = live.panel();
      for (var width : new int[] {280, 420}) {
        var name = width == 280 ? "-narrow" : "";
        SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
        ReviewScreenshotTest.shoot("agent-found" + name, theme, panel, new Dimension(width, 520));
      }
      connect(panel);
      for (var width : new int[] {280, 420})
        ReviewScreenshotTest.shoot(
            "agent-connected" + (width == 280 ? "-narrow" : ""),
            theme,
            panel,
            new Dimension(width, 520));
      send(panel, "Check the headroom");
      SwingUtilities.invokeAndWait(() ->
          ((JTextArea) component(panel, "agentComposer"))
              .setText("Then widen the steps by one block"));
      await(panel, () -> panel.waitingPermissions() == 1, "the request");
      for (var width : new int[] {420, 280})
        ReviewScreenshotTest.shoot(
            "agent-running" + (width == 280 ? "-narrow" : ""),
            theme,
            panel,
            new Dimension(width, 640));
      SwingUtilities.invokeAndWait(() -> ((JButton) component(panel, "agentReject")).doClick());
      awaitState(() -> panel.unavailableReason("agent.cancel") != null, "the turn to end");
      for (var width : new int[] {280, 420})
        ReviewScreenshotTest.shoot(
            "agent-rejected" + (width == 280 ? "-narrow" : ""),
            theme,
            panel,
            new Dimension(width, 640));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void picturesOfTheSampleTheDraftAndTheTurnSummary(Theme theme) throws Exception {
    var notes = new ArrayList<Annotation>();
    notes.add(note("a", "Headroom under the eaves looks tight here.", 4, 5, 5));
    notes.add(note("b", "Check the base of this pillar against the steps.", 11, 2, 10));
    var holder = new AtomicReference<AgentDraft>();
    var sample = new AtomicReference<AgentPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var draft = new AgentDraft(temporary, () -> List.copyOf(notes), () -> CONTEXT_TEXT, () -> {});
      draft.attach(notes.get(0));
      draft.attach(notes.get(1));
      draft.setText("Is there room to walk under the eaves here?\nIf not, propose a change.");
      // The second note changes after it was attached.
      notes.set(1, note("b", "The base moved; check it against the steps again.", 11, 2, 10));
      draft.refresh();
      holder.set(draft);
      sample.set(
          new AgentPanel(
              true,
              new ActionContext() {
                public void run(String id) {}

                public String commandLine(String id) {
                  return null;
                }

                public void status(String text) {}
              }));
    });
    for (var width : new int[] {280, 420}) {
      var name = width == 280 ? "-narrow" : "";
      var frame = new JPanel(new BorderLayout(0, 6));
      SwingUtilities.invokeAndWait(() -> {
        frame.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        StudioTheme.bg(frame, "surface-panel");
        frame.setOpaque(true);
        // The draft is drawn in the dock, as the pane shows it: its box has no edge of its own.
        var draft = holder.get();
        var empty = new JPanel();
        empty.setOpaque(false);
        empty.setVisible(false);
        frame.add(
            new AgentDock(
                empty,
                Ui.stack(StudioTheme.px("space-6"), draft.view(), draft.box()),
                draft.field()),
            BorderLayout.CENTER);
      });
      ReviewScreenshotTest.shoot("agent-draft" + name, theme, frame, new Dimension(width, 330));
      ReviewScreenshotTest.shoot(
          "agent-sample" + name, theme, sample.get(), new Dimension(width, 760));
    }
    SwingUtilities.invokeAndWait(sample.get()::close);
  }

  private static Annotation note(String id, String words, int x, int y, int z) {
    return new Annotation(
        id,
        Optional.empty(),
        Optional.empty(),
        Optional.of(new Annotation.Position(x, y, z)),
        Optional.empty(),
        Annotation.Status.OPEN,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        words);
  }

  private static String paragraphs(String tag, int count) {
    var text = new StringBuilder();
    for (int at = 1; at <= count; at++)
      text.append("Paragraph ")
          .append(tag)
          .append('-')
          .append(at)
          .append(" says something about the pavilion that takes a line or two to read.\n\n");
    return text.toString();
  }

  private static Map<String, Object> permission(int id) {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            id,
            "method",
            "session/request_permission",
            "params",
            Map.of(
                "sessionId", "s",
                "toolCall",
                    Map.of(
                        "toolCallId",
                        "tool-" + id,
                        "name",
                        "Bash",
                        "title",
                        "Short title",
                        "rawInput",
                        Map.of("command", "touch bench.ae")),
                "options",
                    List.of(
                        Map.of("optionId", "allow-once", "name", "Yes", "kind", "allow_once"),
                        Map.of("optionId", "reject", "name", "No", "kind", "reject_once")))));
  }

  private static Map<String, Object> answer(int id, String option) {
    return Map.of(
        "expect",
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            id,
            "result",
            Map.of("outcome", Map.of("outcome", "selected", "optionId", option))));
  }

  private Live open(Theme theme, List<Map<String, Object>> tail) throws Exception {
    var script = Files.createTempFile(temporary, "agent-", ".jsonl");
    ScriptedAgent.writeScript(script, AgentPolicy.of(temporary, null, List.of()), tail);
    var command = ScriptedAgent.command(script);
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var client = new AtomicReference<AgentClient>();
    var holder = new AtomicReference<AgentPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var actions =
          new ActionContext() {
            public void run(String id) {
              holder.get().run(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      holder.set(
          new AgentPanel(
              false,
              actions,
              () -> new AgentDiscovery.Found("Claude", Path.of(command.getFirst()), command),
              temporary,
              (ready, refused) -> ready.run(),
              () -> CONTEXT_TEXT,
              (agent, policy, permissions) ->
                  AgentClient.start(
                          agent.command(), policy, AgentClient.SYSTEM, children, permissions)
                      .thenApply(opened -> {
                        client.set(opened);
                        return opened;
                      })));
    });
    return new Live(holder.get(), client, children);
  }

  /// Waits, and says what the pane showed when it did not come.
  private static void await(AgentPanel panel, BooleanSupplier condition, String what)
      throws Exception {
    try {
      awaitState(condition, what);
    } catch (AssertionError timedOut) {
      var shown = new AtomicReference<String>();
      SwingUtilities.invokeAndWait(() ->
          shown.set(textOf(panel, "agentState") + "\n" + logOf(panel) + "\n" + everyText(panel)));
      throw new AssertionError(what + ". The pane showed:\n" + shown.get(), timedOut);
    }
  }

  private static void connect(AgentPanel panel) throws Exception {
    awaitState(() -> panel.unavailableReason("agent.start") == null, "discovery");
    SwingUtilities.invokeAndWait(() -> panel.run("agent.start"));
    awaitState(() -> textOf(panel, "agentState").equals("Ready"), "the session");
  }

  private static void send(AgentPanel panel, String message) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> ((JTextArea) component(panel, "agentComposer")).setText(message));
    awaitState(() -> panel.unavailableReason("agent.send") == null, "Send to be ready");
    SwingUtilities.invokeAndWait(() -> panel.run("agent.send"));
  }

  /// Lays the pane out each time it is asked, as a window would after each change.
  private static void awaitLaidOut(AgentPanel panel, BooleanSupplier condition) throws Exception {
    var scroll = (ThreadScroll) find(panel, ThreadScroll.class);
    var bar = scroll.pane().getVerticalScrollBar();
    await(
        panel,
        () -> {
          panel.setSize(320, 480);
          for (int pass = 0; pass < 4; pass++) relayout(panel);
          return condition.getAsBoolean();
        },
        "the conversation to settle (following "
            + scroll.following()
            + ", value "
            + bar.getValue()
            + ", extent "
            + bar.getVisibleAmount()
            + ", max "
            + bar.getMaximum()
            + ")");
  }

  private static String everyText(Container root) {
    var all = new StringBuilder();
    for (var child : root.getComponents()) {
      if (child instanceof JTextComponent area && !area.getText().isBlank())
        all.append(area.getName()).append(": ").append(area.getText()).append('\n');
      if (child instanceof Container nested) all.append(everyText(nested));
    }
    return all.toString();
  }

  private static boolean atBottom(JScrollBar bar) {
    return bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 4;
  }

  private static String logOf(AgentPanel panel) {
    return textOf(panel, "agentTranscript");
  }

  private static String textOf(AgentPanel panel, String name) {
    var found = component(panel, name);
    return found instanceof JTextComponent area ? area.getText() : "";
  }

  private static Component component(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = component(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Component find(Container root, Class<? extends Component> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return child;
      if (child instanceof Container nested) {
        var found = find(nested, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void relayout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) relayout(child);
  }
}
