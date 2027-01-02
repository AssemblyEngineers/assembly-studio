package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionDecision;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.Refusal;
import org.assemblyengine.studio.agent.AgentProtocol.TextUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.ToolUpdate;
import org.assemblyengine.studio.agent.AgentProtocol.Update;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AgentClientTest {
  @TempDir Path site;

  @Test
  void replaysInitializeManualModeUpdatesPermissionsCancelAndAuthFailure() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var permissions = new LinkedBlockingQueue<PermissionRequest>();
    var decisions = new AtomicInteger();
    var process = new AtomicReference<Process>();
    var recorded = Path.of(getClass().getResource("transcript.jsonl").toURI());
    var transcript = site.resolve("recorded.jsonl");
    Files.writeString(
        transcript,
        Files.readString(recorded)
            .replace("\"$site\"", Json.encode(site.toString()))
            .replace("\"$meta\"", Json.encode(policy().meta())));
    try (var client =
        start(
            transcript,
            children,
            request -> {
              permissions.add(request);
              return CompletableFuture.completedFuture(
                  PermissionDecision.select(
                      decisions.getAndIncrement() == 0 ? "reject" : "allow-once"));
            },
            process)) {
      var updates = new LinkedBlockingQueue<Update>();
      var remove = client.subscribe(updates::add);
      var initialized = client.initialize().get(5, TimeUnit.SECONDS);
      assertEquals(1, initialized.protocolVersion());
      assertEquals("0.107.0", initialized.agent().orElseThrow().version().code());
      assertEquals(
          List.of("ACP agent"),
          children.running().stream().map(ChildProcesses.Running::label).toList());
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      client.setMode(session, "default").get(5, TimeUnit.SECONDS);
      assertEquals(
          "end_turn",
          client.prompt(session, "Run touch probe.txt").get(5, TimeUnit.SECONDS).stopReason());
      var permission = permissions.poll(5, TimeUnit.SECONDS);
      assertNotNull(permission);
      assertEquals("Bash", permission.tool().name().code());
      assertEquals("touch probe.txt", permission.tool().title().code());
      assertEquals("touch probe.txt", permission.tool().command().orElseThrow().code());
      assertEquals(
          List.of("allow_once", "reject_once"),
          permission.options().stream().map(PermissionOption::kind).toList());
      assertInstanceOf(ToolUpdate.class, updates.poll(5, TimeUnit.SECONDS));
      assertInstanceOf(ToolUpdate.class, updates.poll(5, TimeUnit.SECONDS));
      assertTrue(
          ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose().contains("declined"));
      assertEquals(
          "end_turn",
          client.prompt(session, "Run touch probe.txt").get(5, TimeUnit.SECONDS).stopReason());
      assertNotNull(permissions.poll(5, TimeUnit.SECONDS));
      assertTrue(
          ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose().contains("now exists"));
      var prompt = client.prompt(session, "Write a railway description");
      assertEquals("The Harr", ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose());
      client.cancel(session);
      assertEquals("cancelled", prompt.get(5, TimeUnit.SECONDS).stopReason());
      var error =
          assertThrows(
              ExecutionException.class,
              () -> client.prompt(session, "Say hi").get(5, TimeUnit.SECONDS));
      var refusal = assertInstanceOf(Refusal.class, error.getCause());
      assertEquals(-32000, refusal.code());
      assertEquals("Authentication required", refusal.getMessage());
      assertFalse(Files.exists(site.resolve("probe.txt")));
      remove.run();
      children.stopAll();
      assertEquals(0, client.exit().get(5, TimeUnit.SECONDS).code());
      assertTrue(children.isEmpty());
      assertFalse(process.get().isAlive());
    }
  }

  @Test
  void aBlockedListenerDoesNotBlockResponsesOrTheReader() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var release = new CountDownLatch(1);
    var entered = new CountDownLatch(1);
    var script =
        mini(
            expect(
                3,
                "session/prompt",
                Map.of("sessionId", "s", "prompt", List.of(Map.of("type", "text", "text", "hi")))),
            update("s", "first"),
            reply(3, Map.of("stopReason", "end_turn")));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      client.subscribe(update -> {
        entered.countDown();
        try {
          release.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      });
      var prompt = client.prompt(session, "hi");
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertEquals("end_turn", prompt.get(5, TimeUnit.SECONDS).stopReason());
    } finally {
      release.countDown();
      children.stopAll();
    }
  }

  @Test
  void rejectsSupersededPromptsAndIgnoresOldSessionUpdates() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        mini(
            expect(
                3,
                "session/prompt",
                Map.of("sessionId", "s", "prompt", List.of(Map.of("type", "text", "text", "hi")))),
            expect(4, "session/new", sessionNew()),
            reply(4, Map.of("sessionId", "replacement")),
            reply(3, Map.of("stopReason", "end_turn")),
            update("s", "late"),
            update("replacement", "current"));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(updates::add);
      var old = client.prompt(session, "hi");
      var replacement = client.newSession().get(5, TimeUnit.SECONDS);
      assertThrows(ExecutionException.class, () -> old.get(5, TimeUnit.SECONDS));
      assertThrows(IllegalStateException.class, () -> client.cancel(session));
      assertEquals("replacement", replacement.id());
      assertEquals("current", ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose());
      assertTrue(updates.isEmpty());
    } finally {
      children.stopAll();
    }
  }

  @Test
  void crashRejectsPendingRequestsAndRetainsExitStatusAndStderr() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var process = new AtomicReference<Process>();
    var script = mini();
    try (var client =
        AgentClient.start(
                command(script, "crash"),
                policy(),
                (argv, cwd, environment) -> {
                  var child = AgentClient.SYSTEM.start(argv, cwd, environment);
                  process.set(child);
                  return child;
                },
                children,
                request -> CompletableFuture.completedFuture(PermissionDecision.cancel()))
            .get(5, TimeUnit.SECONDS)) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var prompt = client.prompt(session, "crash");
      assertThrows(ExecutionException.class, () -> prompt.get(5, TimeUnit.SECONDS));
      var exit = client.exit().get(5, TimeUnit.SECONDS);
      assertEquals(23, exit.code());
      assertTrue(exit.stderr().contains("Recorded adapter diagnostics"));
      assertTrue(children.isEmpty());
      assertThrows(IllegalStateException.class, client::newSession);
    } finally {
      children.stopAll();
    }
  }

  /// An agent can write its final reply and exit before Studio has read it. The reply still
  /// arrives, and the session ends after it.
  @Test
  void aFinalReplyWrittenJustBeforeExitIsStillDelivered() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        mini(
            expect(
                3,
                "session/prompt",
                Map.of("sessionId", "s", "prompt", List.of(Map.of("type", "text", "text", "bye")))),
            update("s", "last words"),
            reply(3, Map.of("stopReason", "end_turn")),
            Map.of("exit", 0));
    try (var client =
        AgentClient.start(
                command(script),
                policy(),
                (argv, cwd, environment) ->
                    new ReadAfterExit(AgentClient.SYSTEM.start(argv, cwd, environment)),
                children,
                request -> CompletableFuture.completedFuture(PermissionDecision.cancel()))
            .get(5, TimeUnit.SECONDS)) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(updates::add);

      var reply = client.prompt(session, "bye").get(5, TimeUnit.SECONDS);

      assertNotNull(reply);
      assertEquals("last words", ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose());
      assertEquals(0, client.exit().get(5, TimeUnit.SECONDS).code());
    } finally {
      children.stopAll();
    }
  }

  /// A process whose last output reaches Studio only after the process has exited, as it can when
  /// the reader is slower than the exit.
  private static final class ReadAfterExit extends Process {
    private final Process process;
    private final java.io.InputStream output;

    ReadAfterExit(Process process) {
      this.process = process;
      this.output =
          new java.io.FilterInputStream(process.getInputStream()) {
            @Override
            public int read(byte[] buffer, int offset, int length) throws java.io.IOException {
              int read = super.read(buffer, offset, length);
              if (read > 0
                  && new String(buffer, offset, read, StandardCharsets.UTF_8)
                      .contains("last words")) {
                try {
                  process.waitFor();
                  Thread.sleep(300);
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                }
              }
              return read;
            }
          };
    }

    @Override
    public java.io.OutputStream getOutputStream() {
      return process.getOutputStream();
    }

    @Override
    public java.io.InputStream getInputStream() {
      return output;
    }

    @Override
    public java.io.InputStream getErrorStream() {
      return process.getErrorStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      return process.waitFor();
    }

    @Override
    public int exitValue() {
      return process.exitValue();
    }

    @Override
    public void destroy() {
      process.destroy();
    }

    @Override
    public Process destroyForcibly() {
      return process.destroyForcibly();
    }

    @Override
    public boolean isAlive() {
      return process.isAlive();
    }

    @Override
    public long pid() {
      return process.pid();
    }

    @Override
    public ProcessHandle toHandle() {
      return process.toHandle();
    }

    @Override
    public CompletableFuture<Process> onExit() {
      return process.onExit().thenApply(exited -> this);
    }
  }

  /// An agent process chooses what it writes to its error stream. A line is cut where it is read,
  /// and only so much of all the lines is kept, the last of them.
  @Test
  void theErrorStreamIsKeptWithinALimitForEachLineAndForAllOfThem() throws Exception {
    var long1 = "a" + "\uD83D\uDE00".repeat(AgentLimits.STDERR_LINE) + "\nnext";
    var read = new java.io.StringReader(long1);
    var first = AgentClient.stderrLine(read);
    assertTrue(first.endsWith(" … 4,001 more characters not kept"), first.substring(3_990));
    assertEquals(AgentLimits.STDERR_LINE - 1, first.indexOf(" … "), "no half of a character");
    assertEquals("next", AgentClient.stderrLine(read));
    assertNull(AgentClient.stderrLine(read));

    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script = mini(Map.of("stderr", Map.of("lines", 300, "length", 10_000)), Map.of("exit", 7));
    try (var client =
        AgentClient.start(
                command(script),
                policy(),
                AgentClient.SYSTEM,
                children,
                request -> CompletableFuture.completedFuture(PermissionDecision.cancel()))
            .get(5, TimeUnit.SECONDS)) {
      client.initialize().get(5, TimeUnit.SECONDS);
      client.newSession().get(5, TimeUnit.SECONDS);
      var exit = client.exit().get(20, TimeUnit.SECONDS);
      assertEquals(7, exit.code());
      int most = AgentLimits.STDERR_LINE + 40;
      for (var line : exit.stderr()) assertTrue(line.length() <= most, line.length() + "");
      assertTrue(
          exit.said().length() <= AgentLimits.STDERR + exit.stderr().size(),
          "kept " + exit.said().length() + " characters");
      assertEquals("Fixture exit", exit.stderr().getLast(), "the last lines are the ones kept");
      assertTrue(exit.stderr().get(exit.stderr().size() - 2).startsWith("299 eee"));
      assertTrue(exit.stderr().get(exit.stderr().size() - 2).endsWith(" more characters not kept"));
    } finally {
      children.stopAll();
    }
  }

  @Test
  void closesPendingRequestsAndItsOwnedProcessWithoutStoppingOtherChildren() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var first = new AtomicReference<Process>();
    var second = new AtomicReference<Process>();
    var script = mini();
    var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            first);
    try (var other =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            second)) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var prompt = client.prompt(session, "held");
      client.close();
      assertThrows(ExecutionException.class, () -> prompt.get(5, TimeUnit.SECONDS));
      assertEquals(0, client.exit().get(5, TimeUnit.SECONDS).code());
      client.termination().get(5, TimeUnit.SECONDS);
      assertFalse(first.get().isAlive());
      assertTrue(second.get().isAlive());
      assertEquals(1, other.initialize().get(5, TimeUnit.SECONDS).protocolVersion());
    } finally {
      client.close();
      children.stopAll();
    }
  }

  @Test
  void unsupportedInboundRequestsGetMethodNotFoundAndPermissionErrorsCancel() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        mini(
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    "fs",
                    "method",
                    "fs/read_text_file",
                    "params",
                    Map.of())),
            Map.of(
                "expect",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    "fs",
                    "error",
                    Map.of("code", -32601, "message", "Method not found"))),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    "permission",
                    "method",
                    "session/request_permission",
                    "params",
                    Map.of(
                        "sessionId",
                        "s",
                        "toolCall",
                        Map.of("toolCallId", "t", "rawInput", Map.of("command", "ls")),
                        "options",
                        List.of(Map.of("optionId", "yes", "name", "Yes", "kind", "allow_once"))))),
            Map.of(
                "expect",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    "permission",
                    "result",
                    Map.of("outcome", Map.of("outcome", "cancelled")))),
            update("s", "answered"));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.failedFuture(new IllegalStateException("View closed")),
            new AtomicReference<>())) {
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(updates::add);
      client.initialize().get(5, TimeUnit.SECONDS);
      client.newSession().get(5, TimeUnit.SECONDS);
      assertEquals("answered", ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose());
    } finally {
      children.stopAll();
    }
  }

  /// The agent runs commands of its own, so what Studio's environment holds for other tools, such
  /// as a forge token, must not reach it. The engine's folder comes first on its path.
  @Test
  void aForgeTokenInStudiosEnvironmentDoesNotReachTheAgent() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var engineFolder = site.resolve("engine").toString();
    var script =
        mini(
            Map.of(
                "environment",
                Map.of(
                    "has",
                    Map.of(
                        "PATH",
                        engineFolder + ":/usr/bin:/bin",
                        "HOME",
                        site.toString(),
                        "ANTHROPIC_API_KEY",
                        "sign-in"),
                    "absent",
                    List.of("GITEA_TOKEN"))),
            update("s", "checked"));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(updates::add);
      client.initialize().get(5, TimeUnit.SECONDS);
      client.newSession().get(5, TimeUnit.SECONDS);
      assertEquals("checked", ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose());
    } finally {
      children.stopAll();
    }
  }

  /// A choice to allow from now on would write a rule into the site for every later session. It is
  /// not offered, and an answer that names it is not sent.
  @Test
  void aChoiceToAllowForGoodIsNeitherOfferedNorSent() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var options =
        List.of(
            Map.of("optionId", "allow-once", "name", "Yes", "kind", "allow_once"),
            Map.of("optionId", "allow-always", "name", "Yes, always", "kind", "allow_always"),
            Map.of("optionId", "reject", "name", "No", "kind", "reject_once"));
    var script =
        mini(
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    "permission",
                    "method",
                    "session/request_permission",
                    "params",
                    Map.of(
                        "sessionId",
                        "s",
                        "toolCall",
                        Map.of("toolCallId", "t", "rawInput", Map.of("command", "ls")),
                        "options",
                        options))),
            Map.of(
                "expect",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    "permission",
                    "result",
                    Map.of("outcome", Map.of("outcome", "cancelled")))),
            update("s", "answered"));
    var offered = new LinkedBlockingQueue<PermissionRequest>();
    try (var client =
        start(
            script,
            children,
            request -> {
              offered.add(request);
              // Even an answer that names the withheld choice is not sent as chosen.
              return CompletableFuture.completedFuture(PermissionDecision.select("allow-always"));
            },
            new AtomicReference<>())) {
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(updates::add);
      client.initialize().get(5, TimeUnit.SECONDS);
      client.newSession().get(5, TimeUnit.SECONDS);
      var request = offered.poll(5, TimeUnit.SECONDS);
      assertEquals(
          List.of("allow_once", "reject_once"),
          request.options().stream().map(PermissionOption::kind).toList());
      assertEquals(1, request.permanent());
      assertFalse(request.onlyPermanent());
      assertEquals("answered", ((TextUpdate) updates.poll(5, TimeUnit.SECONDS)).text().prose());
    } finally {
      children.stopAll();
    }
  }

  @Test
  void launchFailureIsReportedWithoutRegisteringAProcess() {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var started =
        AgentClient.start(
            List.of("missing"),
            policy(),
            (argv, cwd, environment) -> {
              throw new java.io.IOException("Not installed");
            },
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()));
    var failure = assertThrows(ExecutionException.class, () -> started.get(5, TimeUnit.SECONDS));
    assertEquals("Not installed", failure.getCause().getMessage());
    assertTrue(children.isEmpty());
  }

  private static final Map<String, Object> THINKING =
      Map.of(
          "id",
          "thinking",
          "name",
          "Thinking",
          "category",
          "thought_level",
          "type",
          "select",
          "currentValue",
          "medium",
          "options",
          List.of(
              Map.of("value", "medium", "name", "Medium"),
              Map.of("value", "high", "name", "High")));
  private static final Map<String, Object> EXTENDED =
      Map.of("id", "extended", "name", "Extended", "type", "boolean", "currentValue", false);

  private static Map<String, Object> withOptions(Object... options) {
    return Map.of("sessionId", "s", "configOptions", List.of(options));
  }

  private static Map<String, Object> thinkingNow(String value) {
    var changed = new java.util.HashMap<>(THINKING);
    changed.put("currentValue", value);
    return Map.of("configOptions", List.of(changed, EXTENDED));
  }

  @Test
  void aSessionCarriesTheOptionsTheAgentOfferedAndSettingOneSendsTheValue() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        miniOpening(
            withOptions(THINKING, EXTENDED),
            expect(
                3,
                "session/set_config_option",
                Map.of("sessionId", "s", "configId", "thinking", "value", "high")),
            reply(3, thinkingNow("high")));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      assertEquals(
          List.of("thinking", "extended"), session.options().stream().map(o -> o.id()).toList());
      var after = client.setConfigOption(session, "thinking", "high").get(5, TimeUnit.SECONDS);
      assertEquals("high", after.getFirst().currentValue());
      assertEquals(2, after.size());
    } finally {
      children.stopAll();
    }
  }

  @Test
  void anOptionThatIsOnOrOffIsSentAsABooleanWithItsType() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        miniOpening(
            withOptions(THINKING, EXTENDED),
            expect(
                3,
                "session/set_config_option",
                Map.of("sessionId", "s", "configId", "extended", "type", "boolean", "value", true)),
            reply(3, thinkingNow("medium")));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      assertEquals(
          2, client.setConfigOption(session, "extended", "true").get(5, TimeUnit.SECONDS).size());
    } finally {
      children.stopAll();
    }
  }

  @Test
  void anAgentCanRefuseAChoiceAndTheSessionGoesOn() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        miniOpening(
            withOptions(THINKING),
            expect(
                3,
                "session/set_config_option",
                Map.of("sessionId", "s", "configId", "thinking", "value", "max")),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    3,
                    "error",
                    Map.of("code", -32602, "message", "No such value"))),
            expect(
                4,
                "session/prompt",
                Map.of("sessionId", "s", "prompt", List.of(Map.of("type", "text", "text", "hi")))),
            reply(4, Map.of("stopReason", "end_turn")));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var refused =
          assertThrows(
              ExecutionException.class,
              () -> client.setConfigOption(session, "thinking", "max").get(5, TimeUnit.SECONDS));
      assertEquals(
          "No such value", assertInstanceOf(Refusal.class, refused.getCause()).getMessage());
      assertEquals("end_turn", client.prompt(session, "hi").get(5, TimeUnit.SECONDS).stopReason());
    } finally {
      children.stopAll();
    }
  }

  private static Map<String, Object> modes() {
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
        "default",
        "options",
        List.of(
            Map.of("value", "default", "name", "Manual"), Map.of("value", "auto", "name", "Auto")));
  }

  private static List<String> values(List<AgentProtocol.ConfigOption> options) {
    return options.getFirst().choices().stream().map(AgentProtocol.ConfigChoice::value).toList();
  }

  /// The values of the mode offered by the session, by the reply to a choice and by an update, in
  /// that order, of an agent that calls itself `name` and lists `auto` in all three.
  private List<List<String>> modesOffered(String name) throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var changed =
        Map.of("sessionUpdate", "config_option_update", "configOptions", List.of(modes()));
    var script =
        miniAnswering(
            Map.of("protocolVersion", 1, "agentInfo", Map.of("name", name, "version", "1")),
            withOptions(modes()),
            expect(
                3,
                "session/set_config_option",
                Map.of("sessionId", "s", "configId", "mode", "value", "default")),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "method",
                    "session/update",
                    "params",
                    Map.of("sessionId", "s", "update", changed))),
            reply(3, Map.of("configOptions", List.of(modes()))));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(updates::add);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var after = client.setConfigOption(session, "mode", "default").get(5, TimeUnit.SECONDS);
      var update =
          assertInstanceOf(AgentProtocol.ConfigUpdate.class, updates.poll(5, TimeUnit.SECONDS));
      return List.of(values(session.options()), values(after), values(update.options()));
    } finally {
      children.stopAll();
    }
  }

  @Test
  void theClaudeAdapterIsNotOfferedTheAutoModeThatThePolicyTurnsOff() throws Exception {
    var manual = List.of("default");
    assertEquals(
        List.of(manual, manual, manual), modesOffered("@agentclientprotocol/claude-agent-acp"));
  }

  @Test
  void anotherAgentKeepsItsOwnAutoMode() throws Exception {
    var both = List.of("default", "auto");
    assertEquals(List.of(both, both, both), modesOffered("another-agent"));
  }

  /// An option's id, its values and a refusal's reason are the agent's own text. Any of them can
  /// name a person or a server or hold a key while looking like plain words.
  @Test
  void aRefusalIsLoggedWithoutAnyTextTheAgentWroteItself() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var known = "Cannot set permission mode to plan: auto mode disabled by settings";
    var reasons =
        List.of(
            "User jsmith is not allowed to use plan mode",
            "invalid password hunter2",
            "API key abcd1234efgh5678 was refused",
            "Cannot reach play2.local",
            "Cannot reach buildbox",
            "Cannot set permission mode to jsmith: auto mode disabled by settings",
            known + " for jsmith");
    var tail = new ArrayList<Map<String, Object>>();
    tail.add(setting(3, "mode", "plan"));
    tail.add(thrown(3, known));
    for (int i = 0; i < reasons.size(); i++) {
      tail.add(setting(4 + i, "mode", "plan"));
      tail.add(thrown(4 + i, reasons.get(i)));
    }
    var named = 4 + reasons.size();
    tail.add(setting(named, "play2.local", "buildbox"));
    tail.add(
        thrown(named, "Cannot set permission mode to buildbox: auto mode disabled by settings"));
    @SuppressWarnings("unchecked")
    var script = miniOpening(withOptions(THINKING), tail.toArray(Map[]::new));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var log = new CapturedLog();
      for (int i = 0; i <= reasons.size(); i++)
        assertRefused(client.setConfigOption(session, "mode", "plan"));
      assertRefused(client.setConfigOption(session, "play2.local", "buildbox"));

      var refused = "The agent refused to set mode to plan (code -32603), reason: ";
      log.await(refused + known);
      log.await(
          "The agent refused to set [not logged] to [not logged] (code -32603), reason: [not"
              + " logged]");
      var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (log.text().split(Pattern.quote(refused + "[not logged]"), -1).length <= reasons.size()
          && System.nanoTime() < deadline) Thread.sleep(10);
      assertEquals(
          reasons.size() + 1,
          log.text().split(Pattern.quote(refused + "[not logged]"), -1).length,
          log.text());
      for (var secret : List.of("jsmith", "hunter2", "abcd1234efgh5678", "play2", "buildbox"))
        assertFalse(log.text().contains(secret), log.text());
    } finally {
      children.stopAll();
    }
  }

  private static void assertRefused(CompletableFuture<?> reply) {
    assertThrows(ExecutionException.class, () -> reply.get(5, TimeUnit.SECONDS));
  }

  private static Map<String, Object> setting(int id, String option, String value) {
    return expect(
        id,
        "session/set_config_option",
        Map.of("sessionId", "s", "configId", option, "value", value));
  }

  private static Map<String, Object> thrown(int id, String details) {
    var error =
        Map.of("code", -32603, "message", "Internal error", "data", Map.of("details", details));
    return Map.of("send", Map.of("jsonrpc", "2.0", "id", id, "error", error));
  }

  @Test
  void aConfigOptionUpdateReachesListenersForTheCurrentSessionOnly() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var changed =
        Map.of(
            "sessionUpdate",
            "config_option_update",
            "configOptions",
            thinkingNow("high").get("configOptions"));
    var script =
        miniOpening(
            withOptions(THINKING),
            expect(3, "session/new", sessionNew()),
            reply(3, Map.of("sessionId", "replacement")),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "method",
                    "session/update",
                    "params",
                    Map.of("sessionId", "s", "update", changed))),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "method",
                    "session/update",
                    "params",
                    Map.of("sessionId", "replacement", "update", changed))));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      client.newSession().get(5, TimeUnit.SECONDS);
      var updates = new LinkedBlockingQueue<Update>();
      client.subscribe(updates::add);
      client.newSession().get(5, TimeUnit.SECONDS);
      var config =
          assertInstanceOf(AgentProtocol.ConfigUpdate.class, updates.poll(5, TimeUnit.SECONDS));
      assertEquals("replacement", config.sessionId());
      assertEquals("high", config.options().getFirst().currentValue());
      assertTrue(updates.isEmpty(), "what the replaced session says is not heard");
    } finally {
      children.stopAll();
    }
  }

  @Test
  void aFailedUpdateListenerIsLoggedWithoutWhatItSays() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        miniOpening(
            withOptions(THINKING),
            Map.of(
                "send",
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "method",
                    "session/update",
                    "params",
                    Map.of(
                        "sessionId",
                        "s",
                        "update",
                        Map.of(
                            "sessionUpdate",
                            "config_option_update",
                            "configOptions",
                            thinkingNow("high").get("configOptions"))))));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      client.subscribe(update -> {
        throw new IllegalStateException(
            "made-up agent words", new IOException("made-up design text"));
      });
      var log = new CapturedLog();
      client.newSession().get(5, TimeUnit.SECONDS);

      log.await("An agent update listener failed");
      var logged = log.from(AgentClient.class).getFirst();
      assertTrue(logged.contains("java.lang.IllegalStateException"), logged);
      assertTrue(logged.contains("Caused by: java.io.IOException"), logged);
      assertTrue(logged.contains("at " + AgentClientTest.class.getName()), logged);
      assertFalse(log.text().contains("made-up"), log.text());
    } finally {
      children.stopAll();
    }
  }

  @Test
  void aChoiceForASessionThatWasReplacedFailsAndIsNeverAnswered() throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var script =
        miniOpening(
            withOptions(THINKING),
            expect(
                3,
                "session/set_config_option",
                Map.of("sessionId", "s", "configId", "thinking", "value", "high")),
            expect(4, "session/new", sessionNew()),
            reply(4, Map.of("sessionId", "replacement")),
            reply(3, thinkingNow("high")));
    try (var client =
        start(
            script,
            children,
            request -> CompletableFuture.completedFuture(PermissionDecision.cancel()),
            new AtomicReference<>())) {
      client.initialize().get(5, TimeUnit.SECONDS);
      var session = client.newSession().get(5, TimeUnit.SECONDS);
      var old = client.setConfigOption(session, "thinking", "high");
      client.newSession().get(5, TimeUnit.SECONDS);
      assertThrows(ExecutionException.class, () -> old.get(5, TimeUnit.SECONDS));
      assertThrows(
          IllegalStateException.class, () -> client.setConfigOption(session, "thinking", "low"));
    } finally {
      children.stopAll();
    }
  }

  private AgentClient start(
      Path script,
      ChildProcesses children,
      AgentClient.PermissionHandler permissions,
      AtomicReference<Process> process)
      throws Exception {
    return AgentClient.start(
            command(script),
            policy(),
            (argv, cwd, environment) -> {
              assertEquals(site, cwd);
              assertEquals(policy().environment(), environment);
              var child = AgentClient.SYSTEM.start(argv, cwd, environment);
              process.set(child);
              return child;
            },
            children,
            permissions)
        .get(5, TimeUnit.SECONDS);
  }

  /// Studio's environment in these tests: what a shell has, a forge token among it.
  private Map<String, String> shell() {
    return Map.of(
        "PATH",
        "/usr/bin:/bin",
        "HOME",
        site.toString(),
        "GITEA_TOKEN",
        "planted-forge-token",
        "ANTHROPIC_API_KEY",
        "sign-in");
  }

  private AgentPolicy policy() {
    return new AgentPolicy(site, site.resolve("engine").resolve("ae"), shell());
  }

  private Map<String, Object> sessionNew() {
    return Map.of("cwd", site.toString(), "mcpServers", List.of(), "_meta", policy().meta());
  }

  static List<String> command(Path script, String... mode) {
    var command =
        new java.util.ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                location(FakeAgent.class) + File.pathSeparator + location(Json.class),
                FakeAgent.class.getName(),
                script.toString()));
    command.addAll(List.of(mode));
    return command;
  }

  private static String location(Class<?> type) {
    return Path.of(
            java.net.URI.create(
                type.getProtectionDomain().getCodeSource().getLocation().toExternalForm()))
        .toString();
  }

  @SafeVarargs
  private final Path mini(Map<String, Object>... tail) throws Exception {
    return miniOpening(Map.of("sessionId", "s"), tail);
  }

  /// A script whose session/new answer is `opened`.
  @SafeVarargs
  private final Path miniOpening(Map<String, Object> opened, Map<String, Object>... tail)
      throws Exception {
    return miniAnswering(Map.of("protocolVersion", 1), opened, tail);
  }

  /// A script whose initialize answer is `initialized` and session/new answer is `opened`.
  @SafeVarargs
  private final Path miniAnswering(
      Map<String, Object> initialized, Map<String, Object> opened, Map<String, Object>... tail)
      throws Exception {
    var lines = new java.util.ArrayList<String>();
    lines.add(
        Json.encode(
            expect(
                1,
                "initialize",
                Map.of(
                    "protocolVersion",
                    1,
                    "clientCapabilities",
                    Map.of(
                        "fs",
                        Map.of("readTextFile", false, "writeTextFile", false),
                        "terminal",
                        false),
                    "clientInfo",
                    Map.of(
                        "name", "assembly-studio", "title", "Assembly Studio", "version", "1")))));
    lines.add(Json.encode(reply(1, initialized)));
    lines.add(Json.encode(expect(2, "session/new", sessionNew())));
    lines.add(Json.encode(reply(2, opened)));
    for (var entry : tail) lines.add(Json.encode(entry));
    var file = Files.createTempFile(site, "agent-", ".jsonl");
    Files.write(file, lines, StandardCharsets.UTF_8);
    return file;
  }

  private static Map<String, Object> expect(int id, String method, Map<String, Object> params) {
    return Map.of("expect", Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
  }

  private static Map<String, Object> reply(int id, Map<String, Object> result) {
    return Map.of("send", Map.of("jsonrpc", "2.0", "id", id, "result", result));
  }

  private static Map<String, Object> update(String session, String text) {
    return Map.of(
        "send",
        Map.of(
            "jsonrpc",
            "2.0",
            "method",
            "session/update",
            "params",
            Map.of(
                "sessionId",
                session,
                "update",
                Map.of(
                    "sessionUpdate",
                    "agent_message_chunk",
                    "content",
                    Map.of("type", "text", "text", text)))));
  }
}
