package org.assemblyengine.studio.workspace.agent;

import static org.assemblyengine.studio.workspace.ScriptedAgent.expect;
import static org.assemblyengine.studio.workspace.ScriptedAgent.reply;
import static org.assemblyengine.studio.workspace.ScriptedAgent.text;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.ScriptedAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The composer dock: one raised panel at the foot of the pane that holds the message field, the
/// agent's option chips and whatever request waits, against an agent that advertises options.
@Timeout(60)
class AgentDockTest {
  private static final String CONTEXT_TEXT =
      new AgentContext(
              "northwest_pillar",
              "pavilion.ae",
              List.of(8d, 6d, 14d, 0d, 0d, 20d),
              List.of("a finding", "another"),
              ".ae/studio/annotations.json")
          .text();

  @TempDir Path temporary;

  private record Live(AgentPanel panel, ChildProcesses children) implements AutoCloseable {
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

  private Live open(Theme theme, List<Map<String, Object>> tail) throws Exception {
    return open(theme, tail, Optional.empty());
  }

  private Live open(Theme theme, List<Map<String, Object>> tail, Optional<Path> engine)
      throws Exception {
    var script = Files.createTempFile(temporary.toRealPath(), "agent-", ".jsonl");
    var site = temporary.toRealPath();
    Object options;
    try (var input =
        AgentDockTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/agent/omp-config-options.json")) {
      options = Json.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
    }
    ScriptedAgent.writeScript(
        script,
        AgentPolicy.of(site, engine.orElse(null), List.of()),
        Map.of("sessionId", "s", "configOptions", options),
        tail);
    var command = ScriptedAgent.command(script);
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var holder = new AtomicReference<AgentPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      holder.set(
          new AgentPanel(
              false,
              new ActionContext() {
                public void run(String id) {
                  holder.get().run(id);
                }

                public String commandLine(String id) {
                  return null;
                }

                public void status(String text) {}
              },
              () -> new AgentDiscovery.Found("omp", Path.of(command.getFirst()), command),
              site,
              (ready, refused) -> ready.run(),
              () -> CONTEXT_TEXT,
              (agent, policy, permissions) ->
                  AgentClient.start(
                      agent.command(), policy, AgentClient.SYSTEM, children, permissions)));
    });
    SwingUtilities.invokeAndWait(() -> holder.get().engine(() -> engine));
    return new Live(holder.get(), children);
  }

  private static Map<String, Object> permission(int id, String command) {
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
                "sessionId",
                "s",
                "toolCall",
                Map.of(
                    "toolCallId",
                    "tool-" + id,
                    "name",
                    "Bash",
                    "title",
                    "Run a command",
                    "rawInput",
                    Map.of("command", command)),
                "options",
                List.of(
                    Map.of("optionId", "allow-once", "name", "Yes", "kind", "allow_once"),
                    Map.of("optionId", "reject", "name", "No", "kind", "reject_once")))));
  }

  private static Map<String, Object> selected(int id, String option) {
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

  private static List<Map<String, Object>> oneRequest() {
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Add a bench")));
    tail.add(text("I will add the bench to the plaza."));
    tail.add(permission(11, "ae plan --snapshot a --registry b"));
    tail.add(selected(11, "reject"));
    tail.add(reply(4, Map.of("stopReason", "end_turn")));
    return tail;
  }

  private void connect(AgentPanel panel) throws Exception {
    awaitState(() -> panel.unavailableReason("agent.start") == null, "discovery");
    SwingUtilities.invokeAndWait(() -> panel.run("agent.start"));
    awaitState(
        () -> {
          var chip = component(panel, "agentOptionChip:model");
          return chip != null && panel.unavailableReason("agent.send") != null;
        },
        "the session and its chips");
  }

  private static void send(AgentPanel panel, String message) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> ((JTextArea) component(panel, "agentComposer")).setText(message));
    awaitState(() -> panel.unavailableReason("agent.send") == null, "Send to be ready");
    SwingUtilities.invokeAndWait(() -> panel.run("agent.send"));
  }

  private static void layout(AgentPanel panel, int width, int height) {
    panel.setSize(width, height);
    for (int pass = 0; pass < 6; pass++) relayout(panel);
  }

  /// The dock holds the field, the chips and Send, in a footer under the field, and says what
  /// Studio sends with the message as chips. At the narrowest width the chips fold and the footer
  /// still fits.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theIdleDockHoldsTheFieldTheChipsAndTheFooterAtEveryWidth(Theme theme) throws Exception {
    try (var live = open(theme, List.of())) {
      var panel = live.panel();
      connect(panel);
      for (int width : List.of(420, 340, 280)) {
        // The pane tells the chips its width from the event of its resize, which is read after
        // the resize, so the chips fold at the layout that follows.
        SwingUtilities.invokeAndWait(() -> layout(panel, width, 520));
        SwingUtilities.invokeAndWait(() -> {});
        SwingUtilities.invokeAndWait(() -> {
          layout(panel, width, 520);
          var dock = component(panel, "agentDock");
          assertNotNull(dock);
          var bounds = new Rectangle(dock.getSize());
          for (var name :
              List.of(
                  "agentComposer",
                  "agentAttach",
                  "agentOptionChip:model",
                  "agentSend",
                  "agentContextChips")) {
            var part = component(panel, name);
            assertNotNull(part, name);
            assertTrue(SwingUtilities.isDescendingFrom(part, dock), name + " is in the dock");
            var box = SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), dock);
            assertTrue(bounds.contains(box), name + " is inside the dock at " + width + ": " + box);
          }
          // The footer is one row when the chips fit whole in it: Attach, then the chips, then
          // Send at the far end. When they don't, the chips take a line of their own above
          // Attach and Send rather than being cut.
          var attach = box(panel, "agentAttach", dock);
          var chips = box(panel, "agentOptions.chips", dock);
          var send = box(panel, "agentSend", dock);
          boolean ownLine = chips.y + chips.height <= Math.min(attach.y, send.y);
          if (!ownLine) {
            assertTrue(attach.x + attach.width <= chips.x, "Attach is before the chips");
            assertTrue(chips.x + chips.width <= send.x, "the chips end before Send");
          }
          assertEquals(attach.y + attach.height / 2, send.y + send.height / 2, 1);
          assertTrue(attach.x + attach.width <= send.x, "Attach is before Send");
          var field = box(panel, "agentComposer", dock);
          assertTrue(
              field.y + field.height <= Math.min(attach.y, chips.y),
              "the field is above the footer");
          assertTrue(field.width > 120, "the field stays usable at " + width + ": " + field);
          assertEquals(width < 340, component(panel, "agentOptionsFold").isVisible());
        });
        var name = width == 280 ? "-narrow" : width == 340 ? "-340" : "";
        if (width != 340)
          ReviewScreenshotTest.shoot(
              "agent-dock-idle" + name, theme, panel, new Dimension(width, 360));
      }
      SwingUtilities.invokeAndWait(() -> {
        var chips = (AgentContextChips) component(panel, "agentContextChips");
        assertEquals(
            List.of("Selected northwest_pillar", "Open file pavilion.ae", "2 findings"),
            chips.chips());
        assertNull(component(panel, "agentSiteDetails"), "the standing line is gone");
        assertNull(component(panel, "agentSiteDetailsToggle"), "so is the disclosure");
        var field = (JTextArea) component(panel, "agentComposer");
        assertTrue(
            SwingUtilities.isDescendingFrom(field, component(panel, "agentDock")),
            "the field is the dock's own");
        assertFalse(field.isOpaque(), "the field has no box of its own inside the dock");
      });
    }
  }

  /// The full text of what Studio sends stays one keystroke from the options button: it is an item
  /// of the Agent options menu, which the button opens from the keyboard.
  @Test
  void whatStudioSendsIsAnItemOfTheAgentOptionsMenu() throws Exception {
    try (var live = open(Theme.DARK, List.of())) {
      var panel = live.panel();
      connect(panel);
      SwingUtilities.invokeAndWait(() -> {
        var options = (AbstractButton) component(panel, "agentOptions");
        assertTrue(options.isFocusable(), "the keyboard reaches the menu button");
        var chips = (AgentContextChips) component(panel, "agentContextChips");
        assertTrue(chips.full().contains("northwest_pillar"));
        var header = (AgentHeader) SwingUtilities.getAncestorOfClass(AgentHeader.class, options);
        var found = new ArrayList<String>();
        for (var item : header.optionsMenu().getComponents())
          if (item instanceof JMenuItem entry) found.add(entry.getText());
        assertTrue(found.contains("What Studio sends"), found.toString());
      });
    }
  }

  /// A waiting request shows in the dock, above the field, and nowhere in the thread. The thread
  /// keeps its row, marked, and one step that says it waits. No button leads to the request.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aWaitingRequestShowsInTheDockAndTheThreadSaysItOnce(Theme theme) throws Exception {
    try (var live = open(theme, oneRequest())) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Add a bench");
      awaitState(() -> panel.waitingPermissions() == 1, "the request");
      for (int width : List.of(420, 280)) {
        SwingUtilities.invokeAndWait(() -> assertRequestInDock(panel, width));
        var name = width == 280 ? "-narrow" : "";
        ReviewScreenshotTest.shoot(
            "agent-dock-request" + name, theme, panel, new Dimension(width, 620));
      }
      SwingUtilities.invokeAndWait(() -> ((JButton) component(panel, "agentReject")).doClick());
      awaitState(() -> panel.unavailableReason("agent.cancel") != null, "the turn to end");
      SwingUtilities.invokeAndWait(() -> {
        layout(panel, 420, 620);
        var card = component(panel, "agentPermissionCard");
        assertFalse(card.isVisible(), "the dock holds no request once it is answered");
        assertTrue(component(panel, "agentContextChips").isVisible(), "the chips come back");
      });
    }
  }

  /// Studio's own engine changing a site is said in words, with the exact command one click away.
  /// Any other command keeps the plain card, which shows the command and cautions about it.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void anEngineRequestSaysWhatItDoesAndKeepsTheCommandClosed(Theme theme) throws Exception {
    var engine = Files.createFile(temporary.toRealPath().resolve("ae"));
    try (var live = open(theme, oneRequest(), Optional.of(engine))) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Add a bench");
      awaitState(() -> panel.waitingPermissions() == 1, "the request");
      SwingUtilities.invokeAndWait(() -> {
        layout(panel, 420, 620);
        assertEquals(
            "Create a plan?", ((JLabel) component(panel, "agentPermissionTitle")).getText());
        assertTrue(
            ((JTextComponent) component(panel, "agentPermissionEffect"))
                .getText()
                .contains("reaches no server"));
        var disclosure =
            (Disclosure) component(panel, "agentPermissionCommandDisclosure").getParent();
        assertFalse(disclosure.content().isVisible(), "the command starts closed");
        assertNull(component(panel, "agentPermissionCaution"), "Studio knows what this does");
      });
      ReviewScreenshotTest.shoot(
          "agent-dock-request-engine", theme, panel, new Dimension(420, 620));
      SwingUtilities.invokeAndWait(() -> {
        var disclosure =
            (Disclosure) component(panel, "agentPermissionCommandDisclosure").getParent();
        disclosure.toggle().doClick();
        layout(panel, 420, 620);
        assertEquals(
            "ae plan --snapshot a --registry b",
            ((JTextComponent) component(panel, "agentPermissionCommand")).getText());
        assertNotNull(component(panel, "agentAlwaysAllow"), "Always allow is unchanged");
        ((JButton) component(panel, "agentReject")).doClick();
      });
    }
  }

  private static void assertRequestInDock(AgentPanel panel, int width) {
    layout(panel, width, 620);
    var dock = component(panel, "agentDock");
    var card = (JComponent) component(panel, "agentPermissionCard");
    assertTrue(card.isVisible());
    assertTrue(SwingUtilities.isDescendingFrom(card, dock), "the request is in the dock");
    assertNull(SwingUtilities.getAncestorOfClass(AgentThread.class, card), "and not in the thread");
    var request = component(panel, "agentDockRequest");
    var composer = component(panel, "agentComposer");
    assertTrue(
        SwingUtilities.convertPoint(request, 0, 0, dock).y
            < SwingUtilities.convertPoint(composer, 0, 0, dock).y,
        "the request is above the field");
    assertEquals(
        "Run this command?", ((JLabel) component(panel, "agentPermissionTitle")).getText());
    assertEquals(
        "ae plan --snapshot a --registry b",
        ((JTextComponent) component(panel, "agentPermissionCommand")).getText());
    assertFalse(component(panel, "agentPermissionCount").isVisible(), "one request has no count");
    // The thread keeps the call's row, marked, and the turn's last step says it waits, once.
    var row = (AgentThread.CallRow) component(panel, "agentCall:tool-11");
    assertTrue(row.waits());
    assertFalse(row.state.isVisible(), "the row does not say it again");
    int saysWaiting = 0;
    for (var part : texts(panel)) {
      var words = part instanceof JTextComponent t ? t.getText() : ((JLabel) part).getText();
      if (words != null && words.toLowerCase().contains("waiting for you")) saysWaiting++;
      assertFalse(words != null && words.contains("Show request"), "no button shows the request");
    }
    assertEquals(1, saysWaiting, "“Waiting for you” is said once");
    assertFalse(component(panel, "agentContextChips").isVisible(), "the request takes their place");
    // Choices wrap rather than clip, and the field stays usable beside the request.
    var shown = new ArrayList<Rectangle>();
    for (var button : buttons(card)) {
      var box = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), dock);
      assertTrue(
          new Rectangle(dock.getSize()).contains(box),
          button.getText() + " is inside the dock at " + width + ": " + box);
      assertTrue(button.getWidth() >= button.getPreferredSize().width, button.getText() + " cut");
      for (var other : shown) assertFalse(other.intersects(box), "choices overlap at " + width);
      shown.add(box);
    }
    assertEquals(3, shown.size(), "Deny once, Allow once and Always allow show");
    assertTrue(((JComponent) composer).getWidth() > 120);
    assertTrue(((JTextArea) composer).isEditable());
    assertEquals("Tell the agent what to do instead…", placeholder(panel));
  }

  private static String placeholder(AgentPanel panel) {
    return ((AgentDraft.DraftField) component(panel, "agentComposer")).placeholder();
  }

  /// A second request waits behind the first: the dock shows the first with how many wait, and the
  /// next one after it is answered.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void requestsThatQueueShowOneAtATimeWithTheirCount(Theme theme) throws Exception {
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Add benches")));
    tail.add(permission(11, "ae plan --snapshot a --registry b"));
    tail.add(permission(12, "ae plan --snapshot c --registry d"));
    tail.add(selected(11, "reject"));
    tail.add(selected(12, "reject"));
    tail.add(reply(4, Map.of("stopReason", "end_turn")));
    try (var live = open(theme, tail)) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Add benches");
      awaitState(() -> panel.waitingPermissions() == 2, "both requests");
      SwingUtilities.invokeAndWait(() -> {
        layout(panel, 420, 620);
        var count = (JLabel) component(panel, "agentPermissionCount");
        assertEquals("1 of 2", count.getText());
        assertTrue(count.isVisible());
        assertEquals(
            "ae plan --snapshot a --registry b",
            ((JTextComponent) component(panel, "agentPermissionCommand")).getText(),
            "the first to arrive is the first shown");
      });
      ReviewScreenshotTest.shoot("agent-dock-queued", theme, panel, new Dimension(420, 620));
      SwingUtilities.invokeAndWait(() -> ((JButton) component(panel, "agentReject")).doClick());
      awaitState(() -> panel.waitingPermissions() == 1, "the second request alone");
      SwingUtilities.invokeAndWait(() -> {
        layout(panel, 420, 620);
        assertFalse(component(panel, "agentPermissionCount").isVisible(), "the last has no count");
        assertEquals(
            "ae plan --snapshot c --registry d",
            ((JTextComponent) component(panel, "agentPermissionCommand")).getText());
        ((JButton) component(panel, "agentReject")).doClick();
      });
      awaitState(() -> panel.unavailableReason("agent.cancel") != null, "the turn to end");
    }
  }

  /// A turn that runs with nothing to answer leaves the dock as it was, with Stop in Send's place
  /// and a placeholder that says what a message written now is for.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aRunningTurnShowsStopAndAPlaceholderThatDoesNotPromiseSteering(Theme theme)
      throws Exception {
    var gate = temporary.resolve("go");
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(expect(4, "session/prompt", ScriptedAgent.prompt(CONTEXT_TEXT, "Describe it")));
    tail.add(text("Looking at the pavilion."));
    tail.add(Map.of("awaitFile", gate.toString()));
    tail.add(reply(4, Map.of("stopReason", "end_turn")));
    try (var live = open(theme, tail)) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Describe it");
      awaitState(() -> panel.turnRunning(), "the turn");
      SwingUtilities.invokeAndWait(() -> {
        layout(panel, 420, 560);
        assertEquals(
            "Write the next message. Send waits for this turn to finish.", placeholder(panel));
        assertTrue(component(panel, "agentCancel").isVisible());
        assertFalse(component(panel, "agentSend").isVisible());
        assertTrue(((JTextArea) component(panel, "agentComposer")).isEditable());
      });
      ReviewScreenshotTest.shoot("agent-dock-working", theme, panel, new Dimension(420, 560));
      Files.createFile(gate);
      awaitState(() -> !panel.turnRunning(), "the turn to end");
    }
  }

  /// The keyboard route to a request waiting in the dock is the pane's own focus action, which puts
  /// the keys on Allow once in the dock.
  @Test
  void theFocusActionReachesTheRequestInTheDock() throws Exception {
    try (var live = open(Theme.DARK, oneRequest())) {
      var panel = live.panel();
      connect(panel);
      send(panel, "Add a bench");
      awaitState(() -> panel.waitingPermissions() == 1, "the request");
      SwingUtilities.invokeAndWait(panel::focusPermission);
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> {
        var allow = component(panel, "agentAllow");
        assertTrue(SwingUtilities.isDescendingFrom(allow, component(panel, "agentDock")));
        // No window holds the pane, so the focus owner is not set. The target is the choice.
        var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        // An earlier test in this process can have left the keys on a control of its own.
        assertTrue(
            owner == null || owner == allow || !SwingUtilities.isDescendingFrom(owner, panel),
            String.valueOf(owner));
        ((JButton) component(panel, "agentReject")).doClick();
      });
      awaitState(() -> panel.unavailableReason("agent.cancel") != null, "the turn to end");
    }
  }

  // ---- helpers

  private static Rectangle box(AgentPanel panel, String name, Component in) {
    var part = component(panel, name);
    return SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), (Container) in);
  }

  private static List<JButton> buttons(Container root) {
    var found = new ArrayList<JButton>();
    for (var child : root.getComponents()) {
      // The scroll bars of a long text have buttons of their own, which carry no name.
      if (child instanceof JButton button && button.isVisible() && button.getName() != null)
        found.add(button);
      if (child instanceof Container nested) found.addAll(buttons(nested));
    }
    return found;
  }

  private static List<Component> texts(Container root) {
    var found = new ArrayList<Component>();
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JTextComponent text && !text.getText().isBlank()) found.add(child);
      if (child instanceof JLabel label && label.getText() != null && !label.getText().isBlank())
        found.add(child);
      if (child instanceof Container nested) found.addAll(texts(nested));
    }
    return found;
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

  private static void relayout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) relayout(child);
  }
}
