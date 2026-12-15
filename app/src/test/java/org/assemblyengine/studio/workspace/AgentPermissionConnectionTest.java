package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AgentPermissionConnectionTest {
  private static final String SESSION = "reused-session-id";
  private static final PermissionOption DENY =
      new PermissionOption("deny", AgentSaid.nothing(), "reject_once");
  private static final ActionContext ACTIONS =
      new ActionContext() {
        @Override
        public void run(String id) {}

        @Override
        public String commandLine(String id) {
          return null;
        }

        @Override
        public void status(String text) {}
      };

  @Test
  void aStoppedAgentCannotAskDuringItsReplacementsTurn(@TempDir Path temporary) throws Exception {
    var site = temporary.toRealPath();
    var handlers = new LinkedBlockingQueue<AgentClient.PermissionHandler>();
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var panel = openPanel(site, children, handlers);
    try {
      var old = connect(panel, handlers);
      SwingUtilities.invokeAndWait(() -> panel.handOff(1, List.of()));
      await(panel, panel::turnRunning);

      var first = old.request(request("read")).toCompletableFuture();
      var queued = old.request(request("another-read")).toCompletableFuture();
      var reasonAtCancellation =
          first.thenApply(ignored -> panel.unavailableReason("agent.reject"));
      SwingUtilities.invokeAndWait(() -> assertEquals(2, panel.waitingPermissions()));
      SwingUtilities.invokeAndWait(() -> panel.run("agent.stop"));
      assertEquals(PermissionDecision.cancel(), first.get(5, TimeUnit.SECONDS));
      assertEquals(PermissionDecision.cancel(), queued.get(5, TimeUnit.SECONDS));
      assertEquals(
          "No permission request is pending.", reasonAtCancellation.get(5, TimeUnit.SECONDS));

      var replacement = connect(panel, handlers);
      SwingUtilities.invokeAndWait(() -> panel.handOff(2, List.of()));
      await(panel, panel::turnRunning);

      var request = request("read");
      var staleAnswer = old.request(request).toCompletableFuture();
      SwingUtilities.invokeAndWait(() -> assertEquals(0, panel.waitingPermissions()));
      assertEquals(PermissionDecision.cancel(), staleAnswer.get(5, TimeUnit.SECONDS));

      var activeAnswer = replacement.request(request).toCompletableFuture();
      await(panel, panel::needsPermission);
      SwingUtilities.invokeAndWait(() -> panel.run("agent.reject"));
      assertEquals(PermissionDecision.select(DENY.id()), activeAnswer.get(5, TimeUnit.SECONDS));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
      children.stopAll();
    }
  }

  private static PermissionRequest request(String id) {
    var tool = ToolCall.of(Map.of("toolCallId", id, "kind", "read"));
    return new PermissionRequest(SESSION, tool, List.of(DENY));
  }

  private static AgentPanel openPanel(
      Path site,
      ChildProcesses children,
      LinkedBlockingQueue<AgentClient.PermissionHandler> handlers)
      throws Exception {
    var launcher = Path.of(System.getProperty("java.home"), "bin", "java");
    var classpath =
        String.join(File.pathSeparator, location(FakeAgent.class), location(Json.class));
    var command =
        List.of(
            launcher.toString(),
            "-cp",
            classpath,
            FakeAgent.class.getName(),
            recording(site).toString());
    var found = new AgentDiscovery.Found("Fake ACP agent", launcher, command);
    var panel = new AtomicReference<AgentPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel.set(
          new AgentPanel(
              WorkspaceToolbar.Mode.LOCAL,
              ACTIONS,
              () -> found,
              site,
              (ready, refused) -> ready.run(),
              () -> "Site details\n{}",
              (agent, policy, permission) -> {
                handlers.add(permission);
                return AgentClient.start(
                    agent.command(), policy, AgentClient.SYSTEM, children, permission);
              }));
    });
    return panel.get();
  }

  private static AgentClient.PermissionHandler connect(
      AgentPanel panel, LinkedBlockingQueue<AgentClient.PermissionHandler> handlers)
      throws Exception {
    await(panel, () -> panel.unavailableReason("agent.start") == null);
    SwingUtilities.invokeAndWait(() -> panel.run("agent.start"));
    var handler = handlers.poll(5, TimeUnit.SECONDS);
    assertNotNull(handler);
    await(panel, () -> "Write a message first.".equals(panel.unavailableReason("agent.send")));
    return handler;
  }

  private static void await(AgentPanel panel, BooleanSupplier condition) throws Exception {
    var reached = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      Runnable check =
          () -> {
            if (condition.getAsBoolean()) reached.complete(null);
          };
      panel.onChange(check);
      check.run();
    });
    reached.get(5, TimeUnit.SECONDS);
  }

  private static Path recording(Path site) throws Exception {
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
            AgentPolicy.of(site, null).meta());
    var entries =
        List.of(
            expect(1, "initialize", capabilities),
            reply(1, Map.of("protocolVersion", 1)),
            expect(2, "session/new", session),
            reply(2, Map.of("sessionId", SESSION)),
            expect(3, "session/set_mode", Map.of("sessionId", SESSION, "modeId", "default")),
            reply(3, Map.of()));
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
