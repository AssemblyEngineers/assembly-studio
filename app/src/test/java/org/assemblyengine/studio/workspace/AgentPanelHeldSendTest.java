package org.assemblyengine.studio.workspace;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.ScriptedAgent.expect;
import static org.assemblyengine.studio.workspace.ScriptedAgent.prompt;
import static org.assemblyengine.studio.workspace.ScriptedAgent.reply;
import static org.assemblyengine.studio.workspace.ScriptedAgent.text;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.assemblyengine.studio.workspace.agent.AgentTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AgentPanelHeldSendTest {
  private static final Path DESIGN = Path.of("site.ae");
  private static final String SOURCE =
      """
      site station { language = 1 }

      cells platform {}
      cells approach {}
      """;
  private static final String MESSAGE = "Inspect the selected cells.";
  private static final String REPLY = "Inspection complete.";

  @TempDir Path temporary;
  private Path site;
  private Path script;
  private StudioPreferences preferences;
  private WorkspaceView view;
  private AgentPanel agent;

  @BeforeEach
  void openWorkspace() throws Exception {
    site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve(DESIGN), SOURCE);
    script = temporary.resolve("agent.jsonl");
    preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    preferences.setAgentCommand(ScriptedAgent.commandLine(script));
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var mutations = new MutationRuns();
          return WorkspaceView.of(DemoSite.openLocal(site))
              .preferences(preferences)
              .mutationRuns(mutations)
              .engine(WorkspaceEngine.none())
              .build();
        });
    agent = view.agentPanelForTest();
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(
        () ->
            DESIGN.equals(view.editorPanel().currentFile())
                && proposals(view.proposals()).agentTurnUnavailableReason() == null,
        "the editor and checkpoint controls");
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void heldSendKeepsTheContextOfTheOriginalSelection() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.selectElementForTest("platform"));
    record(
        List.of(
            expect(4, "session/prompt", prompt(context("platform"), MESSAGE)),
            Map.of(
                "checkpoint",
                Map.of("root", preferences.checkpointsDirectory().toString(), "text", SOURCE)),
            text(REPLY),
            reply(4, Map.of("stopReason", "end_turn"))));
    connect();

    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).holdWorkerForTest(release));
      send(MESSAGE);
      awaitState(view.proposals()::agentOwnsDisk, "the pending checkpoint reservation");
      SwingUtilities.invokeAndWait(() -> {
        view.selectElementForTest("approach");
        assertEquals("approach", view.selectedElementForTest());
        assertEquals("Taking a checkpoint…", agentText("agentState").getText());
        assertEquals(MESSAGE, composer().getText());
        BlockedButtons.assertInert(sendButton());
        assertFalse(transcript().contains(MESSAGE));
      });
    } finally {
      release.complete(null);
    }

    awaitReply();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(transcript().contains(MESSAGE));
      assertEquals("", composer().getText());
    });
  }

  @Test
  void failedFirstCheckpointRetainsTheDraftAndBlocksDeliveryAndPermission() throws Exception {
    // On the first Send, a regular file at the store root makes checkpoint creation fail.
    var checkpointRoot = preferences.checkpointsDirectory();
    Files.createDirectories(checkpointRoot.getParent());
    Files.createFile(checkpointRoot);
    var askPermission = temporary.resolve("ask-permission");
    var cancelled = Files.createDirectory(temporary.resolve("permission")).resolve("cancelled");
    var revised = "Inspect only the approach.";
    record(
        List.of(
            Map.of("awaitFile", askPermission.toString()),
            writePermission(),
            Map.of(
                "expect",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    11,
                    "result",
                    Map.of("outcome", Map.of("outcome", "cancelled")))),
            Map.of("write", Map.of(cancelled.toString(), "")),
            expect(4, "session/prompt", prompt(context(""), revised)),
            text(REPLY),
            reply(4, Map.of("stopReason", "end_turn"))));
    connect();
    var before = onEdt(this::transcript);
    send(MESSAGE);
    awaitState(() -> named(agent, "agentProblemDetailsOutput") != null, "the checkpoint failure");
    SwingUtilities.invokeAndWait(() -> {
      var details = agentText("agentProblemDetailsOutput").getText();
      assertTrue(details.contains(checkpointRoot.toString()), details);
      assertEquals(MESSAGE, composer().getText());
      assertTrue(composer().isEditable());
      assertTrue(Buttons.acts(sendButton()));
    });

    requestAfterFailure(askPermission, cancelled);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(before, transcript());
      assertEquals(0, AgentTestHooks.waitingPermissions(agent));
      var card = named(agent, "agentPermissionCard");
      assertTrue(card == null || !card.isVisible(), "no request shows in the dock");
      assertFalse(view.proposals().agentOwnsDisk());
      assertTrue(proposals(view.proposals()).proposal().checkpoint().isEmpty());
      assertFalse(view.proposals().isOpen());
    });
    assertEquals(SOURCE, Files.readString(site.resolve(DESIGN)));

    // The adapter accepts only request 4 with the revised text, proving no prompt preceded it.
    Files.delete(checkpointRoot);
    send(revised);
    awaitReply();
  }

  private static void requestAfterFailure(Path gate, Path cancelled) throws Exception {
    try (var watch = cancelled.getFileSystem().newWatchService()) {
      cancelled.getParent().register(watch, ENTRY_CREATE);
      Files.createFile(gate);
      assertNotNull(watch.poll(5, TimeUnit.SECONDS), "the adapter received no cancellation");
      assertTrue(Files.exists(cancelled));
    }
  }

  private static Map<String, Object> writePermission() {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            11,
            "method",
            "session/request_permission",
            "params",
            Map.of(
                "sessionId",
                "s",
                "toolCall",
                Map.of("toolCallId", "edit", "kind", "edit", "title", "Write site.ae"),
                "options",
                List.of(Map.of("optionId", "allow", "name", "Allow", "kind", "allow_once")))));
  }

  private void record(List<Map<String, Object>> turns) throws Exception {
    ScriptedAgent.writeScript(
        script, AgentPolicy.of(site, null, AgentPolicy.secrets(preferences)), turns);
  }

  private String context(String selection) throws Exception {
    var eye = onEdt(() -> view.view3dPane().camera());
    return new AgentContext(
            selection,
            DESIGN.toString(),
            List.of(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance()),
            List.of(),
            Annotations.file(site).toString())
        .text();
  }

  private void connect() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("view.agent"));
    awaitState(() -> view.unavailableReason("agent.start") == null, "the scripted adapter");
    SwingUtilities.invokeAndWait(() -> view.run("agent.start"));
    awaitState(() -> agentText("agentState").getText().equals("Ready"), "the agent session");
  }

  private void send(String message) throws Exception {
    SwingUtilities.invokeAndWait(() -> composer().setText(message));
    SwingTestSignals.awaitEnabled(onEdt(this::sendButton));
    SwingUtilities.invokeAndWait(() -> sendButton().doClick(0));
  }

  private void awaitReply() throws Exception {
    awaitState(
        () ->
            transcript().contains(REPLY)
                && transcript().contains("No design file changes from this turn."),
        "the adapter reply and checkpoint release");
  }

  private JTextComponent composer() {
    return agentText("agentComposer");
  }

  private JButton sendButton() {
    return assertInstanceOf(JButton.class, named(agent, "agentSend"));
  }

  private String transcript() {
    return agentText("agentTranscript").getText();
  }

  private JTextComponent agentText(String name) {
    return assertInstanceOf(JTextComponent.class, named(agent, name));
  }
}
