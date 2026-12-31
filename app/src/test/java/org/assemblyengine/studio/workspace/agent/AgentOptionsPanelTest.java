package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.ScriptedAgent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The chips and the actions of the agent pane, against an agent that advertises options.
@Timeout(30)
class AgentOptionsPanelTest {
  @TempDir Path temporary;
  private final ChildProcesses children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
  private AgentPanel panel;
  private final List<String> dispatched = new ArrayList<>();
  private String waiting;
  private Runnable availabilityChanged;

  @BeforeEach
  void canonicalSite() throws Exception {
    // Studio refuses to send a message for a site reached through a link, as the temporary folder
    // is on macOS.
    temporary = temporary.toRealPath();
  }

  @AfterEach
  void close() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::close);
    children.stopAll();
  }

  private static Object ompOptions() throws Exception {
    try (var input =
        AgentOptionsPanelTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/agent/omp-config-options.json")) {
      return Json.parse(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }
  }

  private AgentPanel connected(Map<String, Object> opened) throws Exception {
    return connected(opened, List.of(), List.of());
  }

  /// @param settingMode what the agent sends while Studio sets the session's mode
  /// @param turns what the agent expects and sends after the session is open
  private AgentPanel connected(
      Map<String, Object> opened,
      List<Map<String, Object>> settingMode,
      List<Map<String, Object>> turns)
      throws Exception {
    var script = Files.createTempFile(temporary, "agent-", ".jsonl");
    ScriptedAgent.writeScript(
        script, AgentPolicy.of(temporary, null, List.of()), opened, settingMode, turns);
    var command = ScriptedAgent.command(script);
    var holder = new AtomicReference<AgentPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var actions =
          new ActionContext() {
            public void run(String id) {
              dispatched.add(id);
              holder.get().run(id);
            }

            public String unavailableReason(String id) {
              return waiting;
            }

            public Runnable onAvailabilityChanged(Runnable listener) {
              availabilityChanged = listener;
              return () -> availabilityChanged = null;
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
              () -> new AgentDiscovery.Found("omp", Path.of(command.getFirst()), command),
              temporary,
              (ready, cancelled) -> ready.run(),
              () -> "Site details\n{}",
              (agent, policy, permissions) ->
                  AgentClient.start(
                      agent.command(), policy, AgentClient.SYSTEM, children, permissions)));
    });
    panel = holder.get();
    await(() -> panel.unavailableReason("agent.start") == null);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.start"));
    await(() -> panel.unavailableReason("agent.send") != null && chip("mode") != null);
    return panel;
  }

  private AbstractButton chip(String id) {
    return (AbstractButton) find(panel, "agentOptionChip:" + id);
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
    long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < end) {
      var done = new boolean[1];
      SwingUtilities.invokeAndWait(() -> done[0] = condition.getAsBoolean());
      if (done[0]) return;
      Thread.sleep(10);
    }
    throw new AssertionError("Timed out waiting for the pane");
  }

  @Test
  void theHeaderIsOneRowThatDropsTheAgentsNameBeforeItCutsTheSitesAndStartsANewConversation()
      throws Exception {
    connected(Map.of("sessionId", "s", "configOptions", ompOptions()));
    SwingUtilities.invokeAndWait(() -> {
      var name = (javax.swing.JLabel) find(panel, "agentName");
      var site = find(panel, "agentSite");
      assertNotNull(site);
      for (int width : List.of(420, 340, 320, 280)) {
        panel.setSize(width, 640);
        for (int pass = 0; pass < 6; pass++) relayout(panel);
        boolean named = name.isVisible() && name.getWidth() > 0;
        if (named)
          assertTrue(site.getWidth() >= site.getPreferredSize().width, "the site is whole");
        if (width < 340) assertFalse(named, "the agent's name is left out under 340 at " + width);
      }
      var button = (AbstractButton) find(panel, "agentNewConversationButton");
      assertEquals("New conversation", button.getAccessibleContext().getAccessibleName());
      assertNull(panel.unavailableReason("agent.new-conversation"));
      var options = (AbstractButton) find(panel, "agentOptions");
      assertEquals("Agent options", options.getAccessibleContext().getAccessibleName());
    });
  }

  @Test
  void headerUsesTheWindowForAvailabilityAndDispatchEvenWhenTheRestoreStartsAfterOpening()
      throws Exception {
    connected(Map.of("sessionId", "s", "configOptions", ompOptions()));
    SwingUtilities.invokeAndWait(() -> {
      var button = (AbstractButton) find(panel, "agentNewConversationButton");
      var header = (AgentHeader) SwingUtilities.getAncestorOfClass(AgentHeader.class, button);
      var setup = (AbstractButton) header.optionsMenu().getComponent(0);
      assertTrue(Buttons.acts(button));
      waiting = "A restore is waiting.";
      availabilityChanged.run();
      assertFalse(Buttons.acts(button));
      assertEquals(waiting, button.getToolTipText());
      assertFalse(setup.isEnabled());
      assertEquals(waiting, setup.getToolTipText());
      panel.run("agent.new-conversation");
      assertNull(panel.unavailableReason("agent.new-conversation"));
      waiting = null;
      availabilityChanged.run();
      assertTrue(Buttons.acts(button));
      button.doClick();
      assertEquals(List.of("agent.new-conversation"), dispatched);
    });
  }

  @Test
  void anAgentThatAdvertisesNothingShowsNoChipsAndTheActionsSayWhy() throws Exception {
    var script = Files.createTempFile(temporary, "agent-", ".jsonl");
    ScriptedAgent.writeScript(script, AgentPolicy.of(temporary, null, List.of()), List.of());
    var command = ScriptedAgent.command(script);
    var holder = new AtomicReference<AgentPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel =
          new AgentPanel(
              false,
              new ActionContext() {
                public void run(String id) {}

                public String commandLine(String id) {
                  return null;
                }

                public void status(String text) {}
              },
              () -> new AgentDiscovery.Found("omp", Path.of(command.getFirst()), command),
              temporary,
              (ready, cancelled) -> ready.run(),
              () -> "",
              (agent, policy, permissions) ->
                  AgentClient.start(
                      agent.command(), policy, AgentClient.SYSTEM, children, permissions));
      holder.set(panel);
    });
    await(() -> panel.unavailableReason("agent.start") == null);
    assertEquals(
        "Connect an agent first.", onEdt(() -> panel.unavailableReason("agent.choose-model")));
    SwingUtilities.invokeAndWait(() -> panel.run("agent.start"));
    await(() ->
        panel.unavailableReason("agent.cancel") != null
            && panel.unavailableReason("agent.stop") == null);
    await(() -> panel.unavailableReason("agent.choose-model").startsWith("This agent offers"));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          "This agent offers no model choice.", panel.unavailableReason("agent.choose-model"));
      assertEquals(
          "This agent offers no thinking choice.",
          panel.unavailableReason("agent.choose-thinking"));
      assertEquals(
          "This agent offers no mode choice.", panel.unavailableReason("agent.choose-mode"));
      assertNull(find(panel, "agentOptionChip:model"));
      assertFalse(find(panel, "agentOptions.chips").isVisible());
    });
  }

  private static <T> T onEdt(java.util.concurrent.Callable<T> task) throws Exception {
    return org.assemblyengine.studio.workspace.SwingTestSignals.onEdt(task);
  }

  @Test
  void oneChipForEachOptionNamesTheChoiceInForceAndTheActionsOpenAvailable() throws Exception {
    connected(Map.of("sessionId", "s", "configOptions", ompOptions()));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Default", chip("mode").getText());
      assertEquals("Claude Opus 5.5", chip("model").getText());
      assertEquals("Medium", chip("thinking").getText());
      assertEquals(
          "Model: Claude Opus 5.5", chip("model").getAccessibleContext().getAccessibleName());
      assertTrue(chip("model").isFocusable(), "a chip takes the keyboard");
      for (var id : List.of("agent.choose-model", "agent.choose-thinking", "agent.choose-mode"))
        assertNull(panel.unavailableReason(id), id);
    });
  }

  @Test
  void aNarrowPaneKeepsTheModelChipAndFoldsTheRestBehindOneButton() throws Exception {
    connected(Map.of("sessionId", "s", "configOptions", ompOptions()));
    SwingUtilities.invokeAndWait(() -> panel.setSize(400, 700));
    var chips = (AgentOptionChips) onEdt(() -> find(panel, "agentOptions.chips"));
    SwingUtilities.invokeAndWait(() -> chips.paneWidth(400));
    assertTrue(onEdt(() -> chip("thinking") != null && chips.foldButton().isVisible() == false));
    SwingUtilities.invokeAndWait(() -> chips.paneWidth(339));
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(chip("model"));
      assertNull(chip("thinking"), "folded");
      assertNull(chip("mode"), "folded");
      assertTrue(chips.foldButton().isVisible());
      assertEquals(
          "Thinking and mode", chips.foldButton().getAccessibleContext().getAccessibleName());
    });
    SwingUtilities.invokeAndWait(() -> chips.paneWidth(340));
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(chip("thinking"));
      assertFalse(chips.foldButton().isVisible());
    });
  }

  /// Paints the pane at a width, as its screenshot, so the composer row can be looked at.
  private void paint(int width, String name) throws Exception {
    SwingUtilities.invokeAndWait(() -> panel.setSize(width, 760));
    // The pane tells its chips its width from a resize event, which comes after the call.
    await(() -> (width < 340) == (chip("thinking") == null));
    SwingUtilities.invokeAndWait(() -> {
      for (int pass = 0; pass < 6; pass++) relayout(panel);
      var image =
          new java.awt.image.BufferedImage(width, 760, java.awt.image.BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      panel.printAll(graphics);
      graphics.dispose();
      try {
        var out = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
        Files.createDirectories(out);
        javax.imageio.ImageIO.write(image, "png", out.resolve(name + ".png").toFile());
      } catch (java.io.IOException failure) {
        throw new AssertionError(failure);
      }
    });
  }

  private static void relayout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) relayout(child);
  }

  /// Just above the narrow width all three chips show, and there was room for only "De…", "Cla…"
  /// and "me…" on one line. Each chip is now whole, on a second line if need be, and nothing
  /// overlaps Attach or Send.
  @Test
  void everyChipIsWholeAtTheNarrowestWidthThatShowsThemAll() throws Exception {
    connected(Map.of("sessionId", "s", "configOptions", ompOptions()));
    int least = StudioTheme.px("agent-narrow-width");
    for (int width : List.of(least, least + 3, 400)) {
      paint(width, "agent-option-chips-whole-" + width);
      SwingUtilities.invokeAndWait(() -> {
        var footer = find(panel, "agentDockFooter");
        var send = find(panel, "agentSend");
        var sendAt = SwingUtilities.convertRectangle(send.getParent(), send.getBounds(), panel);
        for (var id : List.of("mode", "model", "thinking")) {
          var chip = chip(id);
          assertTrue(chip.isVisible() && chip.getWidth() > 0, id + " at " + width);
          assertTrue(
              chip.getWidth() >= chip.getPreferredSize().width,
              id + " is cut at " + width + ": " + chip.getWidth());
          var at = SwingUtilities.convertRectangle(chip.getParent(), chip.getBounds(), panel);
          assertFalse(at.intersects(sendAt), id + " overlaps Send at " + width);
          assertTrue(
              SwingUtilities.convertRectangle(footer.getParent(), footer.getBounds(), panel)
                  .contains(at),
              id + " is inside the footer at " + width);
        }
        assertEquals(send.getPreferredSize().height, send.getHeight(), "Send keeps its height");
      });
    }
  }

  /// The omp options, with the mode the agent says is in force.
  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> withMode(String mode) throws Exception {
    var all = new java.util.ArrayList<Map<String, Object>>();
    for (var option : (List<Map<String, Object>>) ompOptions()) {
      var copy = new java.util.HashMap<>(option);
      if ("mode".equals(copy.get("id"))) copy.put("currentValue", mode);
      all.add(copy);
    }
    return all;
  }

  private static Map<String, Object> optionsUpdate(List<Map<String, Object>> options) {
    return ScriptedAgent.update(
        Map.of("sessionUpdate", "config_option_update", "configOptions", options));
  }

  /// The Claude adapter answers session/new with the mode it would start in, then says the mode
  /// Studio set while Studio is still opening the session. The chip shows the mode the agent says
  /// last, which is the one it works in.
  @Test
  void theModeChipShowsTheModeTheAgentSaysWhileTheSessionOpens() throws Exception {
    connected(
        Map.of("sessionId", "s", "configOptions", withMode("plan")),
        List.of(optionsUpdate(withMode("default"))),
        List.of());
    await(() -> "Default".equals(chip("mode").getText()));
  }

  /// A step the builder allows can move the agent's mode, as approving a plan takes the Claude
  /// adapter out of the plan mode. The line about it says that it followed the answer, not that the
  /// agent changed the mode on its own.
  @Test
  void aModeChangeAfterTheBuilderAllowsAStepSaysItFollowedTheAnswer() throws Exception {
    var tool = Map.<String, Object>of("toolCallId", "plan-1", "title", "Exit plan mode");
    var options =
        List.of(
            Map.of("optionId", "yes", "name", "Yes", "kind", "allow_once"),
            Map.of("optionId", "no", "name", "No", "kind", "reject_once"));
    connected(
        Map.of("sessionId", "s", "configOptions", withMode("default")),
        List.of(),
        List.of(
            ScriptedAgent.expect(
                4,
                "session/set_config_option",
                Map.of("sessionId", "s", "configId", "mode", "value", "plan")),
            ScriptedAgent.reply(4, Map.of("configOptions", withMode("plan"))),
            ScriptedAgent.expect(
                5, "session/prompt", ScriptedAgent.prompt("Site details\n{}", "Make a plan.")),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    11,
                    "method",
                    "session/request_permission",
                    "params",
                    Map.of("sessionId", "s", "toolCall", tool, "options", options))),
            Map.of(
                "expect",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    11,
                    "result",
                    Map.of("outcome", Map.of("outcome", "selected", "optionId", "yes")))),
            optionsUpdate(withMode("default")),
            ScriptedAgent.reply(5, Map.of("stopReason", "end_turn"))));
    // The mode chip is folded at this width, so the choice is made from the folded menu.
    var chips = (AgentOptionChips) onEdt(() -> find(panel, "agentOptions.chips"));
    SwingUtilities.invokeAndWait(() -> {
      chips.paneWidth(339);
      choose(chips.foldedMenu(), "Mode: Default", "Plan");
    });
    await(() -> modeIs(chips, "plan"));
    SwingUtilities.invokeAndWait(
        () -> ((javax.swing.JTextArea) find(panel, "agentComposer")).setText("Make a plan."));
    await(() -> panel.unavailableReason("agent.send") == null);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.send"));
    await(panel::needsPermission);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.allow"));
    await(() -> modeIs(chips, "default") && !panel.turnRunning());
    SwingUtilities.invokeAndWait(() -> {
      var said = ((javax.swing.text.JTextComponent) find(panel, "agentTranscript")).getText();
      assertTrue(
          said.contains("omp changed Mode from Plan to Default after you answered its request."),
          said);
      assertFalse(said.contains("on its own"), said);
    });
  }

  private static boolean modeIs(AgentOptionChips chips, String value) {
    for (var item : chips.foldedMenu().getSubElements())
      if (item instanceof javax.swing.JMenu menu && menu.getText().startsWith("Mode: "))
        return menu.getText().equals("Mode: " + ("plan".equals(value) ? "Plan" : "Default"));
    return false;
  }

  /// Clicks a choice in a submenu of a menu, by the submenu's and the choice's text.
  private static void choose(javax.swing.JPopupMenu menu, String submenu, String choice) {
    for (var element : menu.getSubElements()) {
      if (!(element instanceof javax.swing.JMenu sub) || !sub.getText().equals(submenu)) continue;
      for (int at = 0; at < sub.getItemCount(); at++)
        if (sub.getItem(at).getText().equals(choice)) {
          sub.getItem(at).doClick();
          return;
        }
    }
    throw new AssertionError("No " + choice + " under " + submenu);
  }

  /// The chips share the footer's row with Attach and Send when they fit there, and take a line of
  /// their own only when they don't. The footer finds out when the chips change, too.
  @Test
  void theChipsShareTheFootersRowWhenTheyFitAndMoveOffItWhenTheyDoNot() throws Exception {
    var gate = temporary.resolve("long-model-name");
    connected(
        Map.of("sessionId", "s", "configOptions", ompOptions()),
        List.of(),
        List.of(Map.of("awaitFile", gate.toString()), optionsUpdate(withLongModelName())));
    paint(WIDE, "agent-option-chips-one-row");
    SwingUtilities.invokeAndWait(() -> assertEquals(Footer.ONE_ROW, footer()));
    paint(StudioTheme.px("agent-narrow-width"), "agent-option-chips-own-line");
    SwingUtilities.invokeAndWait(() -> assertEquals(Footer.OWN_LINE, footer()));
    paint(WIDE, "agent-option-chips-one-row-again");
    SwingUtilities.invokeAndWait(() -> assertEquals(Footer.ONE_ROW, footer()));

    // Still wide, the agent names a model too long for the row. The chips move to a line of their
    // own with no resize to tell the footer. AgentDockFooterTest checks the passes this takes.
    Files.writeString(gate, "");
    await(() -> chip("model").getText().startsWith("A model with"));
    SwingUtilities.invokeAndWait(() -> {
      for (int pass = 0; pass < 6; pass++) relayout(panel);
      assertEquals(Footer.OWN_LINE, footer());
      assertFooterHoldsItsParts();
    });
  }

  /// Attach, the chips and Send are inside the footer, and none of them overlap.
  private void assertFooterHoldsItsParts() {
    var footer = bounds(find(panel, "agentDockFooter"));
    var parts =
        List.of(
            bounds(find(panel, "agentAttach")),
            bounds(find(panel, "agentOptions.chips")),
            bounds(find(panel, "agentSend")));
    for (var part : parts) assertTrue(footer.contains(part), part + " is outside " + footer);
    for (int at = 0; at < parts.size(); at++)
      for (int other = at + 1; other < parts.size(); other++)
        assertFalse(parts.get(at).intersects(parts.get(other)), parts + " overlap");
  }

  /// A pane wide enough for Attach, the three omp chips and Send on one row.
  private static final int WIDE = 560;

  private enum Footer {
    ONE_ROW,
    OWN_LINE
  }

  /// Where the chips sit against Attach and Send, from their bounds in the pane.
  private Footer footer() {
    var chips = bounds(find(panel, "agentOptions.chips"));
    var attach = bounds(find(panel, "agentAttach"));
    var send = bounds(find(panel, "agentSend"));
    assertTrue(chips.width > 0 && attach.x + attach.width <= send.x);
    if (chips.y + chips.height <= Math.min(attach.y, send.y)) return Footer.OWN_LINE;
    assertTrue(attach.x + attach.width <= chips.x && chips.x + chips.width <= send.x);
    return Footer.ONE_ROW;
  }

  private java.awt.Rectangle bounds(Component part) {
    return SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), panel);
  }

  /// The omp options, with a model whose name is too long for the chips to share the row in a wide
  /// pane.
  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> withLongModelName() throws Exception {
    var all = new java.util.ArrayList<Map<String, Object>>();
    for (var option : (List<Map<String, Object>>) ompOptions()) {
      var copy = new java.util.HashMap<>(option);
      if ("model".equals(copy.get("id"))) {
        copy.put("currentValue", "long");
        copy.put(
            "options",
            List.of(Map.of("value", "long", "name", "A model with a very long name indeed")));
      }
      all.add(copy);
    }
    return all;
  }

  @Test
  void theComposerRowWithChipsFitsAtTheNormalAndTheNarrowWidth() throws Exception {
    connected(Map.of("sessionId", "s", "configOptions", ompOptions()));
    paint(400, "agent-option-chips-400");
    paint(280, "agent-option-chips-280");
    SwingUtilities.invokeAndWait(
        () -> assertNull(chip("thinking"), "the resize of the pane folded the chips"));
    SwingUtilities.invokeAndWait(() -> {
      var row = find(panel, "agentOptions.chips");
      var send = find(panel, "agentSend");
      assertTrue(row.getX() + row.getWidth() <= send.getX() + panel.getWidth(), "no overlap");
    });
  }
}
