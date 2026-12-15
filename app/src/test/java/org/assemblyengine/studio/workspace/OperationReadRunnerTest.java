package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.OperationFollowThrough.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class OperationReadRunnerTest {
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String REGISTRY = "b".repeat(64);
  private static final String REQUEST = "sha256:" + "d".repeat(64);
  private static final String PLAN = "p-1122334455667788";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String VERIFY = "operation.verify";
  private static final String ORIGINAL = "r-000000000001", REVERSAL = "r-000000000002";

  @Test
  void publishesThePairOnlyOnceAfterRetryingJustTheMissingRegistry(@TempDir Path folder)
      throws Exception {
    var fixture = install(folder);
    var site = fixture.site();
    var reads = fixture.reads();
    var commands = new LocalCommandRuns();
    var published = new ArrayList<List<String>>();
    var runner =
        new OperationReadRunner(
            commands,
            (snapshot, registry) -> published.add(List.of(snapshot, registry)),
            new UnavailableLanguageServer());

    var partial = read(runner, reads, null);
    assertEquals(new OperationFollowThrough.ReadResult(SNAPSHOT, false), partial);
    assertEquals(1, commands.history(site, "fetchWorld").size());
    assertTrue(commands.manualFetchesForCanonical(site).isEmpty());
    assertTrue(published.isEmpty());

    Files.createFile(site.resolve("ready"));
    var complete = read(runner, reads, partial.snapshot());
    assertEquals(new OperationFollowThrough.ReadResult(SNAPSHOT, true, REGISTRY), complete);
    SwingUtilities.invokeAndWait(() -> runner.publishRead(complete));
    assertEquals(List.of(List.of(SNAPSHOT, REGISTRY)), published);
    assertEquals(
        List.of("snapshot", "registry", "registry"), Files.readAllLines(site.resolve("calls")));
  }

  @Test
  void reopenedWorkspaceRetriesTheSavedComparisonThroughItsRegisteredAction(@TempDir Path folder)
      throws Exception {
    var fixture = install(folder);
    installComparisonServer(folder.toRealPath());
    var site = fixture.site();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.createFile(site.resolve("ready"));
    var mode = Files.writeString(site.resolve("comparison-mode"), "malformed");
    var clock = new ManualEngineTimer();
    var preferences = new StudioPreferences(folder.resolve("prefs/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var operation = fixture.operation();
    var first = openWorkspace(fixture, preferences, clock);
    try {
      SwingUtilities.invokeAndWait(() -> first.operationCompleted(operation, true, 1));
      expectRetry(first, "comparison Studio couldn’t validate");
    } finally {
      closeWorkspace(first);
    }

    Files.writeString(mode, "timeout");
    var later = openWorkspace(fixture, preferences, clock);
    try {
      expectRetry(later, "Rollback comparison is pending");
      assertEquals(List.of(expectedQuery()), comparisonCalls(site));
      SwingUtilities.invokeAndWait(() -> {
        later.confirmFollowReadsForTest(text -> {
          throw new AssertionError("Comparison retry asked to confirm a server read");
        });
        later.run(VERIFY);
      });
      awaitComparisonCalls(site, 2);
      assertNull(onEdt(() -> later.statusBar().actionLabel(VERIFY)));
      clock.advance(Duration.ofMinutes(3));
      expectRetry(later, "comparison timed out");

      Files.writeString(fixture.config(), "{ }");
      SwingUtilities.invokeAndWait(() -> later.run(VERIFY));
      expectRetry(later, "engine or servers file changed");
      assertEquals(2, comparisonCalls(site).size());

      Files.writeString(fixture.config(), "{}");
      Files.writeString(mode, "compared");
      SwingUtilities.invokeAndWait(() -> later.run(VERIFY));
      awaitState(
          () -> later.statusBar().message().contains("1 of 2 compared rollback positions differ"),
          "completed comparison");
      assertTrue(onEdt(() -> later.statusBar().message()).contains("left 3 positions alone"));
      assertEquals(List.of("snapshot", "registry"), Files.readAllLines(site.resolve("calls")));
      assertEquals(
          List.of(expectedQuery(), expectedQuery(), expectedQuery()), comparisonCalls(site));
    } finally {
      closeWorkspace(later);
    }
  }

  @Test
  void failedSaveKeepsTheActionAndItsConfirmationCannotAuthorizeAnotherPlan(@TempDir Path folder)
      throws Exception {
    var fixture = install(folder);
    installComparisonServer(folder.toRealPath());
    var site = fixture.site();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var preferences = new StudioPreferences(folder.resolve("prefs/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var siteName = site.getFileName().toString();
    var file = PendingOperationStore.file(preferences.directory(), site, siteName);
    var obstruction = Files.writeString(Files.createDirectories(file).resolve("occupied"), "");
    var earlier = fixture.operation();
    var latest =
        new Operation(
            true,
            earlier.server(),
            earlier.reads(),
            List.of(ORIGINAL),
            earlier.executable(),
            site,
            "p-2222222222222222",
            null,
            earlier.target());
    var view = openWorkspace(fixture, preferences, new ManualEngineTimer());
    try {
      SwingUtilities.invokeAndWait(() -> view.operationCompleted(earlier, false, 1));
      awaitState(
          () -> view.statusBar().message().contains("could not save verification progress"),
          "the pending save failure");
      assertEquals("Check completed operation", onEdt(() -> view.statusBar().actionLabel(VERIFY)));

      Files.delete(obstruction);
      Files.delete(file);
      SwingUtilities.invokeAndWait(() -> {
        view.confirmFollowReadsForTest(text -> {
          assertTrue(text.contains("Roll back"));
          assertTrue(text.contains("fetch snapshot"));
          assertTrue(text.contains("fetch registry"));
          view.operationCompleted(latest, false, 2);
          return true;
        });
        view.statusBar().runAction(VERIFY);
      });

      var saved = PendingOperationStore.load(file, site).get(5, TimeUnit.SECONDS);
      assertNotNull(saved);
      assertEquals(latest, saved.operation());
      assertEquals(Phase.DEFERRED, saved.phase());
      assertFalse(Files.exists(site.resolve("calls")));
    } finally {
      closeWorkspace(view);
    }
  }

  private static WorkspaceView openWorkspace(
      Fixture fixture, StudioPreferences preferences, ManualEngineTimer clock) throws Exception {
    var site = DemoSite.openLocal(fixture.site(), clock.timers());
    var mutations = new MutationRuns();
    var workspace =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(
              site,
              ignored -> {},
              ignored -> {},
              null,
              preferences,
              mutations,
              new LocalCommandRuns(mutations.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              WorkspaceEngine.fixed(fixture.engine()));
        });
    try {
      awaitLoaded(workspace);
      awaitState(() -> EngineReadiness.accepts(site.lsp().state()), "engine initialization");
      return workspace;
    } catch (Exception | AssertionError failure) {
      try {
        closeWorkspace(workspace);
      } catch (Exception closeFailure) {
        failure.addSuppressed(closeFailure);
      }
      throw failure;
    }
  }

  private static void closeWorkspace(WorkspaceView workspace) throws Exception {
    SwingUtilities.invokeAndWait(workspace::dispose);
    WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
        .completion()
        .get(5, TimeUnit.SECONDS);
  }

  private static void expectRetry(WorkspaceView workspace, String text) throws Exception {
    awaitState(
        () ->
            workspace.statusBar().message().contains(text)
                && "Retry rollback comparison".equals(workspace.statusBar().actionLabel(VERIFY)),
        text);
    assertNull(onEdt(() -> workspace.unavailableReason(VERIFY)));
  }

  private static Map<String, Object> expectedQuery() {
    return Map.of(
        "plan_id",
        PLAN,
        "server",
        "main",
        "snapshot",
        SNAPSHOT,
        "receipts",
        List.of(Map.of("receipt_id", REVERSAL, "rolls_back", ORIGINAL, "request", REQUEST)));
  }

  private static void awaitComparisonCalls(Path site, int expected) throws Exception {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (comparisonCalls(site).size() < expected && System.nanoTime() < until) {
      Thread.sleep(10);
    }
    assertEquals(expected, comparisonCalls(site).size());
  }

  private static List<Map<String, Object>> comparisonCalls(Path site) throws Exception {
    return Files.readAllLines(site.resolve("comparison-calls")).stream()
        .filter(line -> line.endsWith("}"))
        .map(Json::parse)
        .map(Json::object)
        .toList();
  }

  private static Fixture install(Path folder) throws Exception {
    var root = folder.toRealPath();
    var site = Files.createDirectory(root.resolve("site"));
    var executable = root.resolve("ae");
    Files.writeString(
        executable,
        """
        #!/bin/sh
        if [ "$1" = serve ]; then
          exec python3 ../compare.py
        fi
        echo "$3" >> calls
        case "$3" in
          snapshot) path=.ae/manifests/%s.json ;;
          registry)
            test -f ready || exit 1
            path=.ae/registry/%s.json ;;
          *) exit 2 ;;
        esac
        echo "{\\"event\\":\\"started\\",\\"command\\":\\"fetch $3\\",\\"server\\":\\"main\\"}"
        echo "{\\"event\\":\\"finished\\",\\"path\\":\\"$path\\"}"
        """
            .formatted(SNAPSHOT, REGISTRY));
    assertTrue(executable.toFile().setExecutable(true));
    return new Fixture(
        new Engine(executable), site, Files.writeString(root.resolve("servers.json"), "{}"));
  }

  private static void installComparisonServer(Path folder) throws Exception {
    Files.writeString(
        folder.resolve("compare.py"),
        """
        import json, sys

        def receive():
          headers = {}
          while True:
            line = sys.stdin.buffer.readline()
            if not line: sys.exit(0)
            if line == b'\\r\\n': break
            name, value = line.decode().split(':', 1)
            headers[name.lower()] = value.strip()
          return json.loads(sys.stdin.buffer.read(int(headers['content-length'])))

        def reply(request, result):
          body = json.dumps({'jsonrpc': '2.0', 'id': request['id'], 'result': result}).encode()
          sys.stdout.buffer.write(f'Content-Length: {len(body)}\\r\\n\\r\\n'.encode() + body)
          sys.stdout.buffer.flush()

        context = {'generation': 0, 'snapshot': None, 'registry': None}
        while True:
          request = receive()
          method = request['method']
          if method == 'initialize':
            reply(request, {'capabilities': {'positionEncoding': 'utf-16'}})
          elif method == 'ae/elements':
            reply(request, {'elements': [], 'versions': {}, 'stale': True, 'snapshot': None})
          elif method == 'ae/setContext':
            for key, value in request['params'].items():
              context[key] = {'selector': value, 'origin': 'stored'} if value else None
            context['generation'] += 1
            reply(request, context)
          elif method == 'ae/receipts/compareRollback':
            params = request['params']
            with open('comparison-calls', 'a') as calls:
              calls.write(json.dumps(params) + '\\n')
            with open('comparison-mode') as mode:
              behavior = mode.read()
            if behavior == 'timeout':
              continue
            result = dict(params, outcome='compared', dimension='minecraft:overworld',
                          tick=88, compared=2, different=1, left=3, examples=[[-1, 63, 8]])
            if behavior == 'malformed':
              result['snapshot'] = '0' * 64
            reply(request, result)
          elif method == 'shutdown':
            reply(request, None)
          elif method == 'exit':
            sys.exit(0)
        """);
  }

  private record Fixture(Engine engine, Path site, Path config) {
    List<Invocation> reads() {
      return FetchWorld.invocations(engine, site, config, "main", DIMENSION, "0,0,10,10");
    }

    Operation operation() throws Exception {
      return new Operation(
          false,
          "main",
          reads(),
          List.of(REVERSAL),
          engine.executable(),
          site,
          PLAN,
          null,
          new ReadTarget(digest(engine.executable()), digest(config)),
          List.of(new Receipt(REVERSAL, ORIGINAL, Optional.of(REQUEST))));
    }
  }

  private static String digest(Path path) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
  }

  private static ReadResult read(OperationReadRunner runner, List<Invocation> reads, String staged)
      throws Exception {
    var result = new CompletableFuture<ReadResult>();
    SwingUtilities.invokeAndWait(() -> runner.read(reads, staged, result::complete));
    return result.get(10, TimeUnit.SECONDS);
  }
}
