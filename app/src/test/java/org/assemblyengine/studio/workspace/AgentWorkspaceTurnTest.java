package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ScriptedAgent.expect;
import static org.assemblyengine.studio.workspace.ScriptedAgent.reply;
import static org.assemblyengine.studio.workspace.ScriptedAgent.text;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.agent.AgentPolicy;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Sends an agent turn from a whole workspace, so the window saves every open tab and the prompt
/// carries the context the window shows. The agent panel's own tests live with it in
/// `workspace.agent`; this one needs the window.
@Timeout(30)
class AgentWorkspaceTurnTest {
  @TempDir Path temporary;

  @BeforeEach
  void canonicalSite() throws Exception {
    temporary = temporary.toRealPath();
  }

  @Test
  void workspaceSavesEveryOpenTabAndSendsItsActualContext(@TempDir Path settings) throws Exception {
    Files.writeString(temporary.resolve(SITE_TAB.file()), SITE_TAB.original());
    Files.writeString(temporary.resolve(OTHER_TAB.file()), OTHER_TAB.original());
    var engine = temporary.resolve("engines/chosen/ae");
    var preferences = new StudioPreferences(settings.resolve("preferences.properties"));
    var script = configureWorkspaceAgent(preferences, engine);
    var workspace = openAgentWorkspace(preferences, engine);
    try {
      var prepared = editTabsAndReadPromptContext(workspace);
      appendWorkspaceTurn(script, prepared.context());
      sendWorkspaceTurn(workspace, prepared.panel());
      try (var kept = Files.walk(settings.resolve("checkpoints"))) {
        assertEquals(
            List.of(),
            kept.filter(file -> file.endsWith("manifest.json")).toList(),
            "The turn changed nothing, so its checkpoint is gone before the workspace closes.");
      }
      assertEquals(SITE_TAB.saved(), Files.readString(temporary.resolve(SITE_TAB.file())));
      assertEquals(OTHER_TAB.saved(), Files.readString(temporary.resolve(OTHER_TAB.file())));
    } finally {
      SwingUtilities.invokeAndWait(workspace::dispose);
    }
  }

  private record DesignTab(Path file, String original, String saved) {}

  private static final DesignTab SITE_TAB =
      new DesignTab(
          Path.of("site.ae"), "# Original site\nsite = {}\n", "# Saved site\nsite = {}\n");
  private static final DesignTab OTHER_TAB =
      new DesignTab(
          Path.of("other.ae"), "# Original other\nother = {}\n", "# Saved other\nother = {}\n");

  private Path configureWorkspaceAgent(StudioPreferences preferences, Path engine)
      throws Exception {
    // Give the fake agent the site's engine and the preferences files it must refuse.
    var script = script(engine, AgentPolicy.secrets(preferences));
    assertTrue(
        AgentPolicy.of(temporary, engine)
            .instructions()
            .contains(engine + ". Run it by that path"));
    preferences.setAgentCommand(ScriptedAgent.commandLine(script));
    return script;
  }

  private WorkspaceView openAgentWorkspace(StudioPreferences preferences, Path engine)
      throws Exception {
    var local = DemoSite.openLocal(temporary);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new MutationRuns();
      return WorkspaceView.of(local)
          .preferences(preferences)
          .mutationRuns(runs)
          .engine(WorkspaceEngine.fixed(new Engine(engine)))
          .build();
    });
  }

  private record PreparedWorkspaceTurn(AgentPanel panel, String context) {}

  private PreparedWorkspaceTurn editTabsAndReadPromptContext(WorkspaceView workspace)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(workspace);
    SwingUtilities.invokeAndWait(() -> {
      selectedArea(workspace.editorPanel()).setText(SITE_TAB.saved());
      workspace.editorPanel().open(OTHER_TAB.file());
    });
    WorkspaceTestSupport.awaitLoaded(workspace);
    return onEdt(() -> {
      selectedArea(workspace.editorPanel()).setText(OTHER_TAB.saved());
      var eye = workspace.view3dPane().camera();
      var context =
          new AgentContext(
                  "",
                  OTHER_TAB.file().toString(),
                  List.of(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance()),
                  List.of(),
                  Annotations.file(temporary).toString())
              .text();
      assertFalse(context.contains("servers"), context);
      return new PreparedWorkspaceTurn(find(workspace, AgentPanel.class), context);
    });
  }

  private void appendWorkspaceTurn(Path script, String context) throws Exception {
    var turn =
        List.of(
            expect(4, "session/prompt", ScriptedAgent.prompt(context, "Run tools")),
            Map.<String, Object>of(
                "files",
                Map.of(
                    temporary.resolve(SITE_TAB.file()).toString(), SITE_TAB.saved(),
                    temporary.resolve(OTHER_TAB.file()).toString(), OTHER_TAB.saved())),
            text("Saved both tabs"),
            reply(4, Map.of("stopReason", "end_turn")));
    Files.write(script, turn.stream().map(Json::encode).toList(), StandardOpenOption.APPEND);
  }

  private static void sendWorkspaceTurn(WorkspaceView workspace, AgentPanel panel)
      throws Exception {
    await(panel, () -> panel.unavailableReason("agent.start") == null);
    SwingUtilities.invokeAndWait(() -> workspace.run("agent.start"));
    await(panel, () -> label(panel, "agentState").getText().equals("Ready"));
    SwingUtilities.invokeAndWait(() -> {
      label(panel, "agentComposer").setText("Run tools");
      workspace.run("agent.send");
      // The prompt keeps the file in front when Send was pressed, even as the builder moves on.
      workspace.editorPanel().open(SITE_TAB.file());
    });
    await(
        panel,
        () ->
            !panel.turnRunning()
                && label(panel, "agentTranscript").getText().contains("Saved both tabs"));
    // Wait for checkpoint disposal before closing the workspace and removing its preferences.
    await(
        panel,
        () ->
            label(panel, "agentTranscript")
                .getText()
                .contains("No design file changes from this turn."));
  }

  private static RSyntaxTextArea selectedArea(Container root) {
    var tabs = find(root, JTabbedPane.class);
    return find((Container) tabs.getSelectedComponent(), RSyntaxTextArea.class);
  }

  private static <T extends Component> T find(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container nested) {
        var found = find(nested, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// @param engine the engine the window checks the site with
  /// @param secrets the servers files the session is told to refuse
  private Path script(Path engine, List<Path> secrets) throws Exception {
    var file = Files.createTempFile(temporary, "agent-", ".jsonl");
    ScriptedAgent.writeScript(file, AgentPolicy.of(temporary, engine, secrets), List.of());
    return file;
  }

  private static void await(AgentPanel panel, BooleanSupplier condition) throws Exception {
    try {
      // WorkspaceView owns the panel's change callback. Waiting must leave it installed.
      SwingTestSignals.awaitState(condition, "the agent panel to update", 10);
    } catch (AssertionError failure) {
      if (!(failure.getCause() instanceof TimeoutException)) throw failure;
      var detail =
          onEdt(() ->
              label(panel, "agentState").getText()
                  + "\n"
                  + label(panel, "agentTranscript").getText());
      throw new AssertionError(detail, failure);
    }
  }

  private static JTextArea label(Container root, String name) {
    return (JTextArea) component(root, name);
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
}
