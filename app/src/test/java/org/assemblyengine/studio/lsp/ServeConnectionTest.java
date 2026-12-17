package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/// How Studio talks to `ae serve`, against a stand-in that logs what it receives and sends what the
/// serve contract says it may.
class ServeConnectionTest {
  private static final String FULL = "a".repeat(64);
  private static final String WIRE =
      """
      import sys,json,time
      from pathlib import Path
      log=sys.argv[1]
      def send(v):
        b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
      def recv():
        h={}
        while True:
          l=sys.stdin.buffer.readline()
          if not l: sys.stderr.write('stdin closed\\n'); sys.exit(0)
          if l in (b'\\r\\n',b'\\n'): break
          k,v=l.decode().split(':',1); h[k.lower()]=v.strip()
        return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
      """;
  private static final String HANDLERS =
      """
      ctx={'generation':0,'snapshot':None,'registry':None}
      published=False
      replay=False
      versions={}
      output_number=0
      def outputs():
        global output_number
        output_number+=1
        for name in ('.ae/jobs/serve-1/compile.json','.ae/scene/tiles/tile.json','.ae/studio/annotations.json'):
          path=Path(name)
          path.parent.mkdir(parents=True,exist_ok=True)
          path.write_text(json.dumps({'output':output_number}))
      def status(compile):
        send({'jsonrpc':'2.0','method':'ae/status','params':{'compile':compile,'context':ctx['generation'],'versions':versions,'checks':[{'name':'source','state':'passed'},{'name':'world','state':'passed'}]}})
      def error(i,code,message,data=None):
        e={'code':code,'message':message}
        if data is not None: e['data']=data
        send({'jsonrpc':'2.0','id':i,'error':e})
      while True:
        m=recv(); method=m.get('method'); i=m.get('id'); p=m.get('params') or {}
        with open(log,'a') as f: f.write(json.dumps(m)+'\\n')
        if method=='initialize':
          send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16','experimental':{'ae':{'protocol':1,'status':True,'serve':{'namespaces':['job','scene','tool','workspace'],'protocol':1}}}}}})
        elif method=='ae/setContext':
          selector=p.get('snapshot')
          while selector and Path('hold-'+selector).exists(): time.sleep(0.01)
          if p.get('snapshot')=='dead':
            error(i,-32803,'Context rejected',{'problems':[{'input':'snapshot','selector':'dead','cause':'no_stored_file','candidates':[]}]})
          elif p.get('snapshot')=='a'*64 and Path('refuse-reselection').exists():
            error(i,-32000,'Saved selection not available right now')
          else:
            for name in ('snapshot','registry'):
              if name in p: ctx[name]=None if p[name] is None else {'selector':p[name].ljust(64,p[name][0]),'origin':'client'}
            ctx['generation']+=1
            send({'jsonrpc':'2.0','id':i,'result':ctx})
        elif method=='ae/elements':
          send({'jsonrpc':'2.0','id':i,'result':{'elements':[],'versions':versions if published else {},'stale':not published,'snapshot':'a'*64 if published else None}})
        elif method=='test/published':
          published=True
          send({'jsonrpc':'2.0','method':'ae/status','params':{'compile':1,'context':ctx['generation'],'checks':[]}})
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='textDocument/didOpen':
          document=p['textDocument']
          versions[Path(document['uri']).name]=document['version']
        elif method=='workspace/didChangeWatchedFiles' and replay:
          outputs()
          status(output_number+2)
        elif method=='test/real-published':
          replay=True
          status(1)
          published=True
          outputs()
          status(2)
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='test/emit':
          send({'jsonrpc':'2.0','method':'ae/unknown/notification','params':{}})
          send({'jsonrpc':'2.0','id':900,'method':'workspace/applyEdit','params':{}})
          send({'jsonrpc':'2.0','method':p['kind'],'params':p['params']})
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='test/refuse': error(i,-32803,'Compile stopped',{'reason':'overflow'})
        elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='exit': sys.exit(0)
      """;

  @RegisterExtension final FakeServers servers = new FakeServers();
  @TempDir Path dir;
  private Path script;
  private Path log;

  @BeforeEach
  void standIn() throws Exception {
    log = dir.resolve("received.jsonl");
    script = dir.resolve("serve.py");
    Files.writeString(script, WIRE + HANDLERS);
  }

  private LiveLanguageServer connect() {
    return servers.track(new LiveLanguageServer(command(), dir));
  }

  private List<Map<String, Object>> received() throws Exception {
    if (!Files.exists(log)) return List.of();
    return Files.readAllLines(log).stream().map(line -> Json.object(Json.parse(line))).toList();
  }

  private Optional<Map<String, Object>> reply() throws Exception {
    return received().stream().filter(m -> Long.valueOf(900).equals(m.get("id"))).findFirst();
  }

  private Map<String, Object> first(String method) throws Exception {
    return received().stream()
        .filter(m -> method.equals(m.get("method")))
        .findFirst()
        .orElseThrow();
  }

  /// A listener that hears of new inputs never sees them beside the old compile's findings as if
  /// those were a check with them: the check has started, and the last compile is of other inputs.
  @Test
  void newInputsAreNeverSeenWithTheOldCheckAsCurrent() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      await(() -> server.status().isPresent() && !server.elementsStale());
      assertTrue(server.checkedWithChosenInputs(), "no inputs are chosen, so nothing is behind");
      var seen = new CopyOnWriteArrayList<String>();
      server.onChange(() -> {
        var chosen = server.context();
        if (chosen.isPresent() && chosen.get().generation() == 1)
          seen.add(
              "checking="
                  + server.checkingDesign()
                  + " current="
                  + server.checkedWithChosenInputs());
      });
      server
          .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      await(() -> !seen.isEmpty());
      assertEquals("checking=true current=false", seen.get(0));
      assertFalse(server.checkedWithChosenInputs());

      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      await(server::checkedWithChosenInputs);
    }
  }

  /// Through a session too, a listener first hears of new inputs with their check started, and it
  /// hears again once their request is answered, so whoever shows the answer is not left waiting.
  @Test
  void aSessionTellsItsListenersOfNewInputsAndAgainOnceTheirRequestIsAnswered() throws Exception {
    try (var session = new LanguageServerSession()) {
      session.connect(List.of("python3", script.toString(), log.toString()), dir);
      await(() -> session.connected() && session.state() != LanguageServer.State.RELOADING);
      session.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      await(() -> !session.elementsStale());
      var seen = new CopyOnWriteArrayList<String>();
      session.onChange(() -> {
        var chosen = session.context();
        if (chosen.isPresent() && chosen.get().generation() == 1)
          seen.add(
              "checking="
                  + session.checkingDesign()
                  + " current="
                  + session.checkedWithChosenInputs());
      });
      session
          .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      await(() -> seen.size() >= 2);
      assertEquals("checking=true current=false", seen.get(0));
    }
  }

  @Test
  void aStatusListenerCanRestartWithoutRefreshingTheReplacementForTheOldCompile() throws Exception {
    try (var server = connect()) {
      await(() -> initialized(server) && server.elementsRevision() > 0 && !server.checkingDesign());
      long oldEpoch = server.connectionGeneration();
      long oldRefresh = server.elementsRevision();
      var reader = new AtomicReference<Thread>();
      var replacementRefresh = new AtomicLong();
      server.onChange(() -> {
        if (server.connectionGeneration() != oldEpoch || server.status().isEmpty()) return;
        if (!reader.compareAndSet(null, Thread.currentThread())) return;
        server.restart();
        await(() ->
            initialized(server)
                && server.elementsRevision() > oldRefresh
                && !server.checkingDesign());
        replacementRefresh.set(server.elementsRevision());
      });
      server.request("test/published", Map.of());
      await(() -> reader.get() != null);
      // Wait for the old reader to return from the listener and finish handling its status.
      assertTrue(reader.get().join(Duration.ofSeconds(10)));
      assertEquals(oldRefresh + 1, replacementRefresh.get());
      assertEquals(replacementRefresh.get(), server.elementsRevision());
      assertTrue(server.status().isEmpty());
    }
  }

  @Test
  void initializeAsksForStatusAndStartsWithNoContext() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var params = Json.object(first("initialize").get("params"));
      var ae =
          Json.object(
              Json.object(Json.object(params.get("capabilities")).get("experimental")).get("ae"));
      assertEquals(Boolean.TRUE, ae.get("status"));
      var serve =
          Json.object(
              Json.object(Json.object(params.get("initializationOptions")).get("ae")).get("serve"));
      assertEquals(120L, serve.get("compileLimit"));
      assertEquals(List.of("job", "scene", "tool", "workspace"), server.serveNamespaces());
      assertTrue(server.context().isEmpty());
      assertTrue(received().stream().noneMatch(m -> "ae/setContext".equals(m.get("method"))));
    }
  }

  @Test
  void aSettingOfTheContextIsAcceptedOrRefusedAsServeSaysAndKeptAcrossRestart() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var accepted =
          server
              .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.CLEAR)
              .get(5, TimeUnit.SECONDS);
      assertEquals(1, accepted.generation());
      assertEquals(new LanguageContext.Input(FULL, "client"), accepted.snapshot());
      assertNull(accepted.registry());
      assertEquals(accepted, server.context().orElseThrow());
      var set = Json.object(first("ae/setContext").get("params"));
      assertEquals("aaaa", set.get("snapshot"));
      assertTrue(set.containsKey("registry") && set.get("registry") == null);

      var refused =
          assertThrows(
              ExecutionException.class,
              () ->
                  server
                      .setContext(
                          LanguageContext.Change.select("dead"), LanguageContext.Change.KEEP)
                      .get(5, TimeUnit.SECONDS));
      var refusal = assertInstanceOf(ServeRefusal.class, refused.getCause());
      assertEquals(-32803, refusal.code());
      assertEquals("snapshot", refusal.failedInput());
      assertFalse(refusal.describe().contains("dead"));
      assertTrue(refusal.details().contains("dead"));
      assertEquals(accepted, server.context().orElseThrow());

      server.restart();
      await(() ->
          received().stream().filter(m -> "ae/setContext".equals(m.get("method"))).count() == 3);
      var again =
          Json.object(
              received().stream()
                  .filter(m -> "ae/setContext".equals(m.get("method")))
                  .reduce((a, b) -> b)
                  .orElseThrow()
                  .get("params"));
      assertEquals(FULL, again.get("snapshot"));
      assertFalse(again.containsKey("registry"));
    }
  }

  @Test
  void aFailedReselectionSurvivesACompileAndRetriesTheSameFiles() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      server
          .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      var refuse = Files.createFile(dir.resolve("refuse-reselection"));
      server.restart();
      await(() -> server.savedInputFailure().isPresent());
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      assertTrue(server.savedInputFailure().isPresent());
      assertTrue(server.context().isEmpty());
      assertTrue(server.canRetrySavedInputs());

      Files.delete(refuse);
      server.retrySavedInputs();
      await(() -> server.context().isPresent() && server.savedInputFailure().isEmpty());
      assertEquals(FULL, server.context().orElseThrow().snapshot().selector());
      assertFalse(server.canRetrySavedInputs());
      assertEquals(
          3L, received().stream().filter(m -> "ae/setContext".equals(m.get("method"))).count());
    }
  }

  @Test
  void retryingSavedInputsCannotOvertakeASnapshotChoice() throws Exception {
    try (var server = connect()) {
      await(() -> initialized(server));
      server
          .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      var refuse = Files.createFile(dir.resolve("refuse-reselection"));
      server.restart();
      await(server::canRetrySavedInputs);

      var hold = Files.createFile(dir.resolve("hold-bbbb"));
      var choice =
          server.setContext(LanguageContext.Change.select("bbbb"), LanguageContext.Change.KEEP);
      await(() -> contextRequests().size() == 3);
      Files.delete(refuse);
      server.retrySavedInputs();
      Files.delete(hold);

      var accepted = choice.get(5, TimeUnit.SECONDS);
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      assertEquals(accepted, server.context().orElseThrow());
      assertEquals(3, contextRequests().size());
      assertTrue(server.savedInputFailure().isEmpty());
    }
  }

  @Test
  void aRefusedNewChoiceLeavesTheSavedInputFailureAvailableForRetry() throws Exception {
    var inherited = new LanguageContext(1, new LanguageContext.Input(FULL, "client"), null);
    var hold = Files.createFile(dir.resolve("hold-" + FULL));
    Files.createFile(dir.resolve("refuse-reselection"));
    try (var server = servers.track(new LiveLanguageServer(command(), dir, inherited))) {
      await(() -> initialized(server) && server.selectingSavedInputs());
      var choice =
          server.setContext(LanguageContext.Change.select("dead"), LanguageContext.Change.KEEP);
      Files.delete(hold);
      var failure = assertThrows(ExecutionException.class, () -> choice.get(5, TimeUnit.SECONDS));
      assertEquals(
          "snapshot", assertInstanceOf(ServeRefusal.class, failure.getCause()).failedInput());
      assertTrue(server.canRetrySavedInputs());
      assertEquals(inherited, server.chosenContext().orElseThrow());
      assertTrue(server.context().isEmpty());
    }
  }

  @Test
  void overlappingPartialChoicesConfirmEachEngineReplyInOrder() throws Exception {
    try (var server = connect()) {
      await(() -> initialized(server));
      var first = Files.createFile(dir.resolve("hold-aaaa"));
      var second = Files.createFile(dir.resolve("hold-bbbb"));
      try {
        var a =
            server.setContext(
                LanguageContext.Change.select("aaaa"), LanguageContext.Change.select("cccc"));
        var b =
            server.setContext(LanguageContext.Change.select("bbbb"), LanguageContext.Change.KEEP);
        Files.delete(first);
        var acceptedA = a.get(5, TimeUnit.SECONDS);
        assertEquals(FULL, acceptedA.snapshot().selector());
        assertEquals(acceptedA, server.context().orElseThrow());
        assertFalse(b.isDone());

        Files.delete(second);
        var acceptedB = b.get(5, TimeUnit.SECONDS);
        assertEquals(acceptedA.generation() + 1, acceptedB.generation());
        assertEquals("b".repeat(64), acceptedB.snapshot().selector());
        assertEquals(acceptedA.registry(), acceptedB.registry());
        assertEquals(acceptedB, server.context().orElseThrow());
      } finally {
        Files.deleteIfExists(first);
        Files.deleteIfExists(second);
      }
    }
  }

  @Test
  void cancellingTheWaitKeepsTheChoiceTheEngineAccepted() throws Exception {
    try (var server = connect()) {
      await(() -> initialized(server));
      var hold = Files.createFile(dir.resolve("hold-aaaa"));
      try {
        var choice =
            server.setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP);
        await(() -> contextRequests().size() == 1);
        assertTrue(choice.cancel(false));
      } finally {
        Files.deleteIfExists(hold);
      }
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      assertEquals(FULL, server.context().orElseThrow().snapshot().selector());
      assertTrue(server.checkedWithChosenInputs());
    }
  }

  @Test
  void aCompileAfterATimedOutChoiceDoesNotConfirmTheInputs() throws Exception {
    var time = new ManualEngineTimer();
    try (var server =
        servers.track(new LiveLanguageServer(command(), dir, null, null, time.timers().get()))) {
      await(() -> initialized(server));
      var hold = Files.createFile(dir.resolve("hold-bbbb"));
      try {
        var choice =
            server.setContext(LanguageContext.Change.select("bbbb"), LanguageContext.Change.KEEP);
        await(() -> contextRequests().size() == 1);
        time.advance(Duration.ofSeconds(150));
        var failure = assertThrows(ExecutionException.class, () -> choice.get(5, TimeUnit.SECONDS));
        assertInstanceOf(LiveLanguageServer.RequestTimeout.class, failure.getCause());
      } finally {
        Files.deleteIfExists(hold);
      }
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);

      assertEquals(1, server.status().orElseThrow().context());
      assertFalse(server.checkedWithChosenInputs());
      assertTrue(server.context().isEmpty());
      server.restart();
      await(() -> initialized(server));
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      assertEquals(0, server.status().orElseThrow().context());
      assertEquals(1, contextRequests().size());
    }
  }

  @Test
  void reconnectingDoesNotBringBackInputsClearedAfterAnEarlierConnection() throws Exception {
    try (var session = new LanguageServerSession()) {
      session.connect(command(), dir);
      await(() -> initialized(session));
      session
          .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      session.disconnect();
      assertEquals(FULL, session.chosenContext().orElseThrow().snapshot().selector());

      session.connect(command(), dir);
      await(() -> session.context().isPresent());
      session
          .setContext(LanguageContext.Change.CLEAR, LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      session.restart();
      await(() -> initialized(session));
      assertTrue(session.chosenContext().isEmpty());

      session.connect(command(), dir);
      await(() -> initialized(session));
      session.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      assertTrue(session.context().isEmpty());
      assertEquals(3, contextRequests().size());
    }
  }

  @Test
  void changingTheConnectionKeepsAnOutstandingBlockListAfterAPartialChoice() throws Exception {
    try (var session = new LanguageServerSession()) {
      session.connect(command(), dir);
      await(() -> initialized(session));
      var original =
          session
              .setContext(
                  LanguageContext.Change.select("aaaa"), LanguageContext.Change.select("cccc"))
              .get(5, TimeUnit.SECONDS);
      Files.createFile(dir.resolve("refuse-reselection"));
      session.restart();
      await(() -> session.savedInputFailure().isPresent());
      var partial =
          session
              .setContext(LanguageContext.Change.select("bbbb"), LanguageContext.Change.KEEP)
              .get(5, TimeUnit.SECONDS);
      assertNull(partial.registry());
      assertEquals(Optional.of(LanguageServer.SavedInput.BLOCK_LIST), session.unchosenSavedInput());

      session.connect(command(), dir);
      await(() -> session.context().isPresent());
      var replayed = session.context().orElseThrow();
      assertEquals(partial.snapshot(), replayed.snapshot());
      assertEquals(original.registry(), replayed.registry());
      assertTrue(session.unchosenSavedInput().isEmpty());
    }
  }

  private List<String> command() {
    return List.of("python3", script.toString(), log.toString());
  }

  private List<Map<String, Object>> contextRequests() throws Exception {
    return received().stream().filter(m -> "ae/setContext".equals(m.get("method"))).toList();
  }

  private static boolean initialized(LanguageServer server) {
    var state = server.state();
    return state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED;
  }

  @Test
  void aNewConnectionSelectsTheInheritedFilesAgain() throws Exception {
    var inherited =
        new LanguageContext(
            3,
            new LanguageContext.Input(FULL, "client"),
            new LanguageContext.Input("b".repeat(64), "client"));
    try (var server =
        servers.track(
            new LiveLanguageServer(
                List.of("python3", script.toString(), log.toString()), dir, inherited))) {
      await(() -> server.context().isPresent());
      var set = Json.object(first("ae/setContext").get("params"));
      assertEquals(FULL, set.get("snapshot"));
      assertEquals("b".repeat(64), set.get("registry"));
    }
  }

  @Test
  void completedCompileRefreshesElementsWithoutAnyDiagnosticNotification() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      long before = received().stream().filter(m -> "ae/elements".equals(m.get("method"))).count();
      server
          .setContext(LanguageContext.Change.select(FULL), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      await(() ->
          received().stream().filter(m -> "ae/elements".equals(m.get("method"))).count() > before);
      assertTrue(server.elementsStale());
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      await(() -> !server.elementsStale());
      assertEquals(LanguageServer.State.READY, server.state());
      assertEquals(FULL, server.elementsSnapshot().orElseThrow());
      assertTrue(server.diagnostics().isEmpty());
    }
  }

  @Test
  void publishingACheckRefreshesElementsAndRetryingStartsAnotherCheck() throws Exception {
    try (var server = connect()) {
      await(() -> server.elementsRevision() > 0 && !server.checkingDesign());
      var check = server.designCheckRevision();
      var elements = server.elementsRevision();
      emit(
          server,
          "textDocument/publishDiagnostics",
          Map.of("uri", dir.resolve("design.ae").toUri().toString(), "diagnostics", List.of()));
      assertTrue(server.elementsRevision() > elements);
      assertEquals(check, server.designCheckRevision());

      elements = server.elementsRevision();
      server.request("test/published", Map.of()).get(5, TimeUnit.SECONDS);
      await(() -> !server.elementsStale());
      assertTrue(server.elementsRevision() > elements);
      assertEquals(check, server.designCheckRevision());

      emit(server, "ae/compile/stopped", Map.of("reason", "exited"));
      assertTrue(server.canRetryDesignChecks());
      server.retryDesignChecks();
      assertEquals(check + 1, server.designCheckRevision());
    }
  }

  @Test
  void realEnginePublicationDoesNotWatchItsOwnJobsAndPreviewOutputs() throws Exception {
    for (String name : List.of(".ae/jobs/serve-1", ".ae/scene/tiles", ".ae/studio"))
      Files.createDirectories(dir.resolve(name));
    Files.writeString(dir.resolve("site.ae"), "site demo {}");
    Files.writeString(dir.resolve("interchange.ae"), "# Design");
    try (var server = connect()) {
      server.openDocument(Path.of("site.ae"), "site demo {}");
      server.openDocument(Path.of("interchange.ae"), "# Design");
      await(() -> server.state() != LanguageServer.State.RELOADING);
      server
          .setContext(
              LanguageContext.Change.select(FULL), LanguageContext.Change.select("b".repeat(64)))
          .get(5, TimeUnit.SECONDS);
      server.request("test/real-published", Map.of()).get(5, TimeUnit.SECONDS);
      await(() -> !server.elementsStale());
      assertEquals(Map.of("site.ae", 1, "interchange.ae", 1), server.elementVersions());
      // A source event is a barrier proving the watcher inspected the preceding engine outputs.
      Files.writeString(dir.resolve("settled.ae"), "# New source");
      await(() ->
          received().stream()
              .filter(m -> "workspace/didChangeWatchedFiles".equals(m.get("method")))
              .flatMap(m -> Json.array(Json.object(m.get("params")).get("changes")).stream())
              .anyMatch(
                  change -> Json.object(change).get("uri").toString().endsWith("settled.ae")));
      await(() -> !server.elementsStale());
      assertTrue(
          received().stream()
              .filter(m -> "workspace/didChangeWatchedFiles".equals(m.get("method")))
              .flatMap(m -> Json.array(Json.object(m.get("params")).get("changes")).stream())
              .noneMatch(change -> {
                String uri = Json.object(change).get("uri").toString();
                return uri.contains("/.ae/jobs")
                    || uri.contains("/.ae/scene")
                    || uri.contains("/.ae/studio");
              }));
      assertEquals(FULL, server.elementsSnapshot().orElseThrow());
      assertEquals(LanguageServer.State.READY, server.state());
      assertTrue(server.diagnostics().isEmpty());
    }
  }

  @Test
  void notificationsGoThroughOneTableAndServerRequestsAreRefused() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      emit(
          server,
          "ae/compile/stopped",
          Map.of("reason", "time_limit", "seconds", 120, "versions", Map.of()));
      assertTrue(server.notice().isPresent());
      assertTrue(server.noticeDetails().orElseThrow().contains("120"));
      assertFalse(server.canRetryDesignChecks());
      assertEquals(LanguageServer.State.PAUSED, server.state());
      assertTrue(server.elementsStale());

      // The refusal is written by the writer thread, so the stand-in may not have logged it yet.
      await(() -> reply().isPresent());
      var reply = reply();
      assertEquals(-32601L, Json.object(reply.get().get("error")).get("code"));

      emit(
          server,
          "ae/worker/stopped",
          Map.of("reason", "unresponsive", "sessions", List.of(), "jobs", List.of()));
      assertTrue(server.noticeDetails().orElseThrow().contains("time_limit"));

      emit(
          server,
          "ae/status",
          Map.of(
              "compile",
              4,
              "context",
              1,
              "versions",
              Map.of(),
              "checks",
              List.of(
                  Map.of("name", "source", "state", "passed"),
                  Map.of(
                      "name", "world", "state", "unavailable", "missing", List.of("snapshot")))));
      assertTrue(server.noticeDetails().orElseThrow().contains("unresponsive"));
      var status = server.status().orElseThrow();
      assertEquals(4, status.compile());
      assertEquals("unavailable", status.checks().get("world"));
    }
  }

  /// Review reads the stop of the check of the inputs chosen now. A stopped tool is not one, and a
  /// stop from before a choice was accepted is not one of the check that choice started.
  @Test
  void aCheckStopIsOfTheCompileAndDoesNotOutliveAnAcceptedChoice() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      emit(
          server,
          "ae/worker/stopped",
          Map.of("reason", "unresponsive", "sessions", List.of(), "jobs", List.of()));
      assertTrue(server.notice().isPresent());
      assertTrue(server.checkStop().isEmpty(), "a stopped tool is not a stopped check");

      emit(
          server,
          "ae/compile/stopped",
          Map.of("reason", "time_limit", "seconds", 120, "versions", Map.of()));
      var stop = server.checkStop().orElseThrow();
      assertEquals("time_limit", stop.reason());
      assertEquals(
          "Design checks stopped because they took too long. They run again once the design,"
              + " world snapshot or block list changes.",
          stop.sentence());
      assertFalse(stop.retry());

      server
          .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      assertTrue(server.checkStop().isEmpty(), "that stop was of a check of other inputs");
    }
  }

  @Test
  void aRefusedRequestKeepsItsCodeAndMessage() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      server.openDocument(Path.of("test.ae"), "x");
      var failed =
          assertThrows(
              ExecutionException.class,
              () -> server.request("test/refuse", Map.of()).get(5, TimeUnit.SECONDS));
      var refusal = assertInstanceOf(ServeRefusal.class, failed.getCause());
      assertTrue(refusal.compileStopped());
      assertEquals("overflow", refusal.data().get("reason"));
      assertTrue(refusal.details().contains("overflow"));
    }
  }

  /// The tiles and cells of a far view once took every place the connection has for unanswered
  /// requests, and the cells read of an agent's checkpoint was refused as busy. Background streams
  /// now hold a few places at most, and never the last ones.
  @Test
  void backgroundStreamsLeaveRoomForTheRequestsSomeoneWaitsOn() throws Exception {
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      server.openDocument(Path.of("test.ae"), "x");
      // The stand-in answers none of these, so each keeps its place.
      var tiles = new ArrayList<CompletableFuture<Object>>();
      for (int i = 0; i < LiveLanguageServer.MAX_BACKGROUND; i++)
        tiles.add(server.backgroundRequest("ae/scene/tiles", Map.of()));
      for (var request : tiles) assertFalse(request.isDone(), "sent and waiting");
      assertBusy(server.backgroundRequest("ae/scene/tiles", Map.of()));

      var cells = server.request("ae/scene/designCells", Map.of());
      await(
          () -> received().stream().anyMatch(m -> "ae/scene/designCells".equals(m.get("method"))));
      assertFalse(cells.isDone(), "the checkpoint's cells read was sent");
      server.request("ae/elements", Map.of()).get(5, TimeUnit.SECONDS);

      // A stream's place comes back when it gives a request up.
      tiles.getFirst().cancel(false);
      var again = server.backgroundRequest("ae/scene/tiles", Map.of());
      assertFalse(again.isDone(), "a stream that gave a place back may use it");
      again.cancel(false);
      for (var request : tiles) request.cancel(false);

      // With the places but the reserve taken, a stream gets none and a waited-on request does.
      for (int i = 0; i < LiveLanguageServer.MAX_PENDING - LiveLanguageServer.RESERVED + 5; i++)
        assertFalse(server.request("test/hold", Map.of()).isDone());
      assertBusy(server.backgroundRequest("ae/scene/tiles", Map.of()));
      server.request("ae/elements", Map.of()).get(5, TimeUnit.SECONDS);
    }
  }

  private static void assertBusy(CompletableFuture<Object> request) {
    var refused = assertThrows(ExecutionException.class, () -> request.get(5, TimeUnit.SECONDS));
    assertEquals("The engine is busy.", refused.getCause().getMessage());
  }

  @Test
  void pendingSolvesAreInformationAndUseTheEngineElementCount() throws Exception {
    Files.writeString(dir.resolve("test.ae"), "earthwork grade {}");
    try (var server = connect()) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var range =
          Map.of(
              "start",
              Map.of("line", 0, "character", 10),
              "end",
              Map.of("line", 0, "character", 15));
      emit(
          server,
          "textDocument/publishDiagnostics",
          Map.of(
              "uri", dir.resolve("test.ae").toUri().toString(),
              "diagnostics",
                  List.of(
                      Map.of(
                          "range",
                          range,
                          "code",
                          "AE3005",
                          "message",
                          "Stale result",
                          "severity",
                          3,
                          "data",
                          Map.of("cause", "stale", "standing", "pending")),
                      Map.of(
                          "range",
                          range,
                          "code",
                          "AE3005",
                          "message",
                          "Missing result",
                          "severity",
                          3,
                          "data",
                          Map.of("cause", "absent", "standing", "pending")),
                      Map.of(
                          "range",
                          range,
                          "code",
                          "AE3005",
                          "message",
                          "Unreadable result",
                          "severity",
                          1,
                          "data",
                          Map.of("cause", "invalid")))));
      var findings = server.diagnostics();
      assertEquals(
          List.of(SolveStanding.STALE, SolveStanding.ABSENT, SolveStanding.NONE),
          findings.stream().map(SolveStanding::of).toList());
      assertFalse(SolveStanding.designError(findings.getFirst()));
      assertTrue(SolveStanding.designError(findings.getLast()));
      assertTrue(server.pendingSolveCount().isEmpty());

      emit(
          server,
          "ae/status",
          Map.of(
              "compile",
              1,
              "context",
              0,
              "checks",
              List.of(),
              "counts",
              Map.of("errors", 1, "warnings", 0, "pendingSolves", 1)));
      assertEquals(1, server.pendingSolveCount().orElseThrow());
    }
  }

  private void emit(LiveLanguageServer server, String method, Map<String, Object> params)
      throws Exception {
    server.request("test/emit", Map.of("kind", method, "params", params)).get(5, TimeUnit.SECONDS);
  }

  private static void await(ThrowingCondition condition) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () -> {
          while (!condition.test()) Thread.sleep(10);
        });
  }

  private interface ThrowingCondition {
    boolean test() throws Exception;
  }
}
