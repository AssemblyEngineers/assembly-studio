package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/// What the live connection does when the pipe is slow and when the process dies, against a
/// stand-in that logs what it receives.
///
/// The stand-in stops reading when asked to stall, which fills the pipe and blocks the writer
/// thread without a sleep in the test. A file the test creates lets it read on.
class LiveLanguageServerRecoveryTest {
  private static final String FULL = "a".repeat(64);
  @RegisterExtension final FakeServers servers = new FakeServers();
  @TempDir Path dir;
  private Path script;
  private Path log;
  private Path gate;
  private Path stalled;
  private Path crashing;
  private Path initializeBehavior;

  /// A clock the test moves, so the crash window needs no waiting.
  private static final class MovingClock extends Clock {
    private volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @BeforeEach
  void standIn() throws Exception {
    log = dir.resolve("received.jsonl");
    gate = dir.resolve("gate");
    stalled = dir.resolve("stalled");
    crashing = dir.resolve("crashing");
    initializeBehavior = dir.resolve("initialize-behavior");
    script = dir.resolve("serve.py");
    Files.writeString(
        script,
        """
        import sys,json,os,time
        log,gate,stalled,crashing,initialize_behavior=sys.argv[1:6]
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
        ctx={'generation':0,'snapshot':None,'registry':None}
        opened=None; behavior=None
        while True:
          m=recv(); method=m.get('method'); i=m.get('id'); p=m.get('params') or {}
          td=p.get('textDocument') or {}
          text=td.get('text')
          if text is None and p.get('contentChanges'): text=p['contentChanges'][0]['text']
          entry={'method':method,'uri':os.path.basename(td.get('uri','')),'version':td.get('version'),'length':len(text) if text is not None else None,'tail':text[-12:] if text else None}
          with open(log,'a') as f: f.write(json.dumps(entry)+'\\n')
          if method=='initialize':
            if os.path.exists(initialize_behavior):
              with open(initialize_behavior) as behavior_file: behavior=behavior_file.read()
              if behavior in ('wait','first-elements'):
                while not os.path.exists(gate): time.sleep(0.01)
              elif behavior=='exit': os._exit(9)
              elif behavior=='bad-reply':
                send({'jsonrpc':'2.0','id':i,'result':{}}); continue
              elif behavior=='bad-frame':
                sys.stdout.buffer.write(b'Content-Length: wrong\\r\\n\\r\\n')
                sys.stdout.buffer.flush(); continue
            send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16','experimental':{'ae':{'serve':{'namespaces':[]}}}}}})
          elif method=='initialized':
            if os.path.exists(crashing): os._exit(3)
          elif method=='textDocument/didOpen':
            opened=(entry['uri'],entry['version'])
          elif method=='ae/setContext':
            for name in ('snapshot','registry'):
              if name in p: ctx[name]=None if p[name] is None else {'selector':p[name].ljust(64,p[name][0]),'origin':'client'}
            ctx['generation']+=1
            send({'jsonrpc':'2.0','id':i,'result':ctx})
          elif method=='ae/elements':
            if behavior=='first-elements' and opened:
              name,version=opened
              span=dict(start=dict(line=0,character=0),end=dict(line=0,character=3))
              element=dict(name='pad',kind='cells',component='kernel',path=name,range=span,lowered=True)
              result=dict(elements=[element],versions={name:version},stale=False,snapshot='a'*64)
            else:
              result=dict(elements=[],versions={},stale=True,snapshot=None)
            send({'jsonrpc':'2.0','id':i,'result':result})
          elif method=='test/stall':
            open(stalled,'w').close()
            while not os.path.exists(gate): time.sleep(0.01)
          elif method=='test/fork-stall':
            import signal
            holder=os.fork()
            if holder == 0:
              while True: signal.pause()
            with open(stalled, 'w') as pid: pid.write(str(holder))
            while True: signal.pause()
          elif method=='test/crash': os._exit(7)
          elif method=='test/echo': send({'jsonrpc':'2.0','id':i,'result':p})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """);
  }

  private List<String> command() {
    return List.of(
        "python3",
        script.toString(),
        log.toString(),
        gate.toString(),
        stalled.toString(),
        crashing.toString(),
        initializeBehavior.toString());
  }

  private List<Map<String, Object>> received() throws Exception {
    if (!Files.exists(log)) return List.of();
    return Files.readAllLines(log).stream().map(line -> Json.object(Json.parse(line))).toList();
  }

  private List<Map<String, Object>> received(String method) throws Exception {
    return received().stream().filter(m -> method.equals(m.get("method"))).toList();
  }

  /// What the process received about one document, in order, as `method:version`.
  private List<String> about(String file) throws Exception {
    return received().stream()
        .filter(m -> file.equals(m.get("uri")))
        .map(m -> m.get("method") + ":" + m.get("version"))
        .toList();
  }

  /// Fills the pipe so the writer thread blocks, and returns once it has been asked to. Everything
  /// queued after this waits in the outbox until [#release].
  private void stall(LiveLanguageServer server) throws Exception {
    await(() -> server.state() != LanguageServer.State.RELOADING);
    server.openDocument(Path.of("pad.ae"), "pad");
    server.request("test/stall", Map.of());
    await(() -> Files.exists(stalled));
    server.changeDocument(Path.of("pad.ae"), "p".repeat(2_000_000));
  }

  private void release() throws Exception {
    Files.createFile(gate);
  }

  @Test
  void restartInitializesReplacementBeforeTheOldFullPipeCanDrain() throws Exception {
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      stall(server);
      var previousGeneration = server.connectionGeneration();
      var replacement = new CountDownLatch(1);
      server.onChange(() -> {
        if (server.connectionGeneration() > previousGeneration
            && (server.state() == LanguageServer.State.READY
                || server.state() == LanguageServer.State.PAUSED)) {
          replacement.countDown();
        }
      });
      SwingUtilities.invokeAndWait(server::restart);
      assertTrue(
          replacement.await(5, TimeUnit.SECONDS), "the old generation held up initialization");
      assertFalse(Files.exists(gate), "the original reader never resumed");
      assertEquals(2, received("initialize").size());
      assertEquals(
          "echo",
          ((Map<?, ?>) server.request("test/echo", Map.of("v", "echo")).get(5, TimeUnit.SECONDS))
              .get("v"));
    }
  }

  @Test
  void startupDeadlineCoversSpawnAndKillsAProcessReturnedAfterExpiration() throws Exception {
    var entered = new CountDownLatch(1);
    var advance = new CompletableFuture<Void>();
    var spawned = new CompletableFuture<Process>();
    var expire = new AtomicReference<Runnable>();
    var stopped = new CountDownLatch(1);
    try (var server =
        servers.track(
            new LiveLanguageServer(
                command(),
                dir,
                null,
                null,
                Clock.systemUTC(),
                builder -> {
                  entered.countDown();
                  advance.join();
                  var child = builder.start();
                  spawned.complete(child);
                  return child;
                },
                (slow, task) -> {
                  expire.set(task);
                  return () -> {};
                }))) {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTrue(server.request("test/echo", Map.of()).isCompletedExceptionally());
      server.onChange(() -> {
        if (server.state() == LanguageServer.State.STOPPED) stopped.countDown();
      });
      expire.get().run();
      assertTrue(stopped.await(5, TimeUnit.SECONDS));
      assertEquals("Studio couldn’t start the engine.", server.notice().orElseThrow());
      assertFalse(spawned.isDone());
      advance.complete(null);
      var late = spawned.get(5, TimeUnit.SECONDS);
      assertTrue(late.waitFor(5, TimeUnit.SECONDS));
      assertTrue(received("initialize").isEmpty());
      assertEquals(LanguageServer.State.STOPPED, server.state());
    } finally {
      advance.complete(null);
    }
  }

  @Test
  void aLiveHandshakeSurvivesTheLaunchDeadlineAndBecomesReadyWithoutIntervention()
      throws Exception {
    Files.writeString(initializeBehavior, "wait");
    var slow = new AtomicReference<Runnable>();
    var expire = new AtomicReference<Runnable>();
    try (var server =
        servers.track(
            new LiveLanguageServer(
                command(),
                dir,
                null,
                null,
                Clock.systemUTC(),
                ProcessBuilder::start,
                (late, deadline) -> {
                  slow.set(late);
                  expire.set(deadline);
                  return () -> {};
                }))) {
      await(() -> !received("initialize").isEmpty());
      long generation = server.connectionGeneration();
      slow.get().run();
      expire.get().run();
      assertTrue(server.startingSlowly());
      release();
      await(() -> !received("initialized").isEmpty());
      assertEquals(
          Map.of("value", "ready"),
          server.request("test/echo", Map.of("value", "ready")).get(5, TimeUnit.SECONDS));
      assertFalse(server.startingSlowly());
      assertEquals(generation, server.connectionGeneration());
      assertEquals(1, received("initialize").size());
    }
  }

  @Test
  void theFirstDesignQueryIsQueuedBeforeListenersCanOpenAnotherDocument() throws Exception {
    Files.writeString(initializeBehavior, "first-elements");
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      var checking = new CountDownLatch(1);
      var resume = new CompletableFuture<Void>();
      server.onChange(() -> {
        if (server.checkingDesign() && checking.getCount() > 0) {
          checking.countDown();
          resume.join();
        }
      });
      try {
        release();
        assertTrue(checking.await(5, TimeUnit.SECONDS));
        // The reader is still in the checking callback. The independent writer must already
        // be able to send the query, or a document opened now could supersede it out of order.
        await(() -> received("ae/elements").size() == 1);
        server.openDocument(Path.of("pad.ae"), "pad");
        await(() -> received("ae/elements").size() == 2);
      } finally {
        resume.complete(null);
      }
      await(server::designCurrent);
      assertEquals(
          List.of("pad"), server.elements().stream().map(LanguageServer.Element::name).toList());
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"exit", "bad-reply", "bad-frame"})
  void anExitOrBrokenHandshakeStopsWithoutWaitingForTheDeadline(String behavior) throws Exception {
    Files.writeString(initializeBehavior, behavior);
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      await(() -> server.state() == LanguageServer.State.STOPPED);
      assertTrue(server.exit().isPresent());
      assertEquals(1, received("initialize").size());
      assertTrue(received("initialized").isEmpty());
    }
  }

  @Test
  @org.junit.jupiter.api.condition.EnabledOnOs({
    org.junit.jupiter.api.condition.OS.MAC,
    org.junit.jupiter.api.condition.OS.LINUX
  })
  void aRejectedFrameNeverWaitsForTheWriterOnTheEventThread() throws Exception {
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      server.request("test/fork-stall", Map.of());
      await(() -> Files.exists(stalled) && Files.size(stalled) > 0);
      var child = ProcessHandle.of(Long.parseLong(Files.readString(stalled))).orElseThrow();
      try {
        server.openDocument(Path.of("pad.ae"), "p".repeat(2_000_000));
        await(() ->
            Thread.getAllStackTraces().entrySet().stream()
                .anyMatch(entry ->
                    entry.getKey().getName().equals("ae-lsp-writer")
                        && java.util.Arrays.stream(entry.getValue())
                            .anyMatch(frame -> frame.getMethodName().equals("writeBytes"))));
        var sent = new CompletableFuture<CompletableFuture<Object>>();
        var oversize = "p".repeat(LspFrames.MAX_BODY);
        SwingUtilities.invokeLater(
            () -> sent.complete(server.request("test/echo", Map.of("v", oversize))));
        assertTrue(sent.get(3, TimeUnit.SECONDS).isCompletedExceptionally());
        await(() -> server.state() == LanguageServer.State.STOPPED);
        child.onExit().get(5, TimeUnit.SECONDS);
      } finally {
        child.destroyForcibly();
      }
    }
  }

  @Test
  void aBurstOfChangesSendsOnlyTheLatestText() throws Exception {
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      stall(server);
      var file = Path.of("a.ae");
      server.openDocument(file, "start");
      for (int i = 1; i <= 20; i++) server.changeDocument(file, "text " + i);
      assertTrue(server.unsent() <= 4, "unsent: " + server.unsent());
      release();
      await(() -> about("a.ae").size() == 2);
      assertEquals(List.of("textDocument/didOpen:1", "textDocument/didChange:21"), about("a.ae"));
      var change =
          received("textDocument/didChange").stream()
              .filter(m -> "a.ae".equals(m.get("uri")))
              .findFirst()
              .orElseThrow();
      assertEquals("text 20", String.valueOf(change.get("tail")));
      assertEquals("text 20", server.buffer(file).orElseThrow());
    }
  }

  @Test
  void aChangeKeepsItsPlaceAmongTheSavesAndClosesOfItsDocument() throws Exception {
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      stall(server);
      var file = Path.of("a.ae");
      server.openDocument(file, "one");
      server.changeDocument(file, "two");
      server.changeDocument(file, "three");
      server.saveDocument(file, "three");
      server.changeDocument(file, "four");
      server.changeDocument(file, "five");
      server.closeDocument(file);
      release();
      await(() -> about("a.ae").size() == 5);
      assertEquals(
          List.of(
              "textDocument/didOpen:1",
              "textDocument/didChange:3",
              "textDocument/didSave:null",
              "textDocument/didChange:5",
              "textDocument/didClose:null"),
          about("a.ae"));
    }
  }

  @Test
  void aRequestCancelledBeforeItsTurnIsNeverSent() throws Exception {
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      stall(server);
      var cancelled = server.request("test/echo", Map.of("v", "cancelled"));
      assertTrue(cancelled.cancel(false));
      release();
      // The stand-in reads in order, so once this answer is back everything queued earlier was
      // either written or dropped.
      server.request("test/echo", Map.of("v", "kept")).get(5, TimeUnit.SECONDS);
      assertEquals(1, received("test/echo").size());
    }
  }

  @Test
  void typingNeverWaitsOnABlockedPipe() throws Exception {
    var session = new LanguageServerSession();
    try {
      var file = Path.of("a.ae");
      session.openDocument(file, "start");
      session.connect(command(), dir);
      await(() -> session.state() != LanguageServer.State.RELOADING);
      session.request("test/stall", Map.of());
      await(() -> Files.exists(stalled));
      // Each text is larger than any pipe buffer, so the writer thread is stuck in a write from the
      // second change on. The calls are timed one by one: a lock held across the write would make
      // one of them wait for the pipe.
      long slowest = 0;
      for (int i = 0; i < 40; i++) {
        String text = ("line " + i + "\n").repeat(200_000);
        long begin = System.nanoTime();
        session.changeDocument(file, text);
        session.saveDocument(file, text);
        slowest = Math.max(slowest, System.nanoTime() - begin);
      }
      assertTrue(
          slowest < TimeUnit.MILLISECONDS.toNanos(500),
          "slowest call took " + TimeUnit.NANOSECONDS.toMillis(slowest) + " ms");
      assertNotEquals(LanguageServer.State.STOPPED, session.state());
    } finally {
      release();
      session.close();
    }
  }

  @Test
  void aCrashStartsTheProcessAgainWithDocumentsAndContext() throws Exception {
    try (var server = servers.track(new LiveLanguageServer(command(), dir))) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      var a = Path.of("a.ae");
      var b = Path.of("b.ae");
      server.openDocument(a, "alpha");
      server.openDocument(b, "beta");
      server.changeDocument(a, "alpha 2");
      server.changeDocument(a, "alpha 3");
      server
          .setContext(LanguageContext.Change.select("aaaa"), LanguageContext.Change.KEEP)
          .get(5, TimeUnit.SECONDS);
      long before = server.connectionGeneration();

      var inFlight = server.request("test/crash", Map.of());
      // Read in the completion, the earliest a caller can act on the failure: by then the crashed
      // connection is no longer the current one, so nothing it handed out looks valid.
      var generationAtFailure = inFlight.handle((v, e) -> server.connectionGeneration());
      var failure = assertThrows(ExecutionException.class, () -> inFlight.get(5, TimeUnit.SECONDS));
      assertInstanceOf(java.io.IOException.class, failure.getCause());
      assertTrue(generationAtFailure.get(5, TimeUnit.SECONDS) > before);

      await(() ->
          received("initialize").size() == 2
              && server.context().isPresent()
              && received("textDocument/didOpen").size() == 4);
      assertTrue(server.connectionGeneration() > before);
      var reopened =
          received("textDocument/didOpen").stream()
              .skip(2)
              .map(m -> m.get("uri") + ":" + m.get("version") + ":" + m.get("tail"))
              .toList();
      assertEquals(List.of("a.ae:3:alpha 3", "b.ae:1:beta"), reopened);
      assertEquals(FULL, server.context().orElseThrow().snapshot().selector());
      assertEquals(2, received("ae/setContext").size());
      assertEquals(Map.of("a.ae", 3, "b.ae", 1), server.fileVersions());
      assertEquals(
          "echo",
          ((Map<?, ?>) server.request("test/echo", Map.of("v", "echo")).get(5, TimeUnit.SECONDS))
              .get("v"));
      assertTrue(server.notice().isEmpty());

      // A change after the restart continues the count, so the version never goes back.
      server.changeDocument(a, "alpha 4");
      await(() -> about("a.ae").stream().anyMatch(s -> s.equals("textDocument/didChange:4")));
    }
  }

  @Test
  void threeCrashesInAMinuteStopTheRetries() throws Exception {
    Files.createFile(crashing);
    var clock = new MovingClock();
    try (var server = servers.track(new LiveLanguageServer(command(), dir, null, clock))) {
      server.openDocument(Path.of("a.ae"), "kept");
      await(() -> server.state() == LanguageServer.State.STOPPED && server.notice().isPresent());
      assertEquals(3, received("initialize").size());
      assertTrue(server.notice().isPresent());
      assertEquals(3, server.exit().orElseThrow().status());
      assertEquals("kept", server.buffer(Path.of("a.ae")).orElseThrow());

      // The decision was made inside the exit that gave up, so nothing more is coming.
      assertEquals(LanguageServer.State.STOPPED, server.state());
      assertEquals(3, received("initialize").size());

      // Asking for a restart is deliberate, clears the notice and starts the count again.
      Files.delete(crashing);
      server.restart();
      await(() -> received("initialize").size() == 4);
      await(() -> server.state() != LanguageServer.State.RELOADING);
      assertTrue(server.notice().isEmpty());
    }
  }

  @Test
  void crashesFurtherApartThanTheWindowAreNotCounted() throws Exception {
    var clock = new MovingClock();
    try (var server = servers.track(new LiveLanguageServer(command(), dir, null, clock))) {
      await(() -> server.state() != LanguageServer.State.RELOADING);
      // Two crashes close together, then a minute passes, so the third finds the first two aged out
      // and the count starts at one. The fourth and fifth follow at once: the fifth is the third in
      // a minute.
      for (int crash = 1; crash <= 4; crash++) {
        if (crash == 3) clock.advance(Duration.ofSeconds(61));
        crashAndAwaitRestart(server);
        assertTrue(server.notice().isEmpty(), "crash " + crash);
      }
      server.request("test/crash", Map.of());
      await(() -> server.state() == LanguageServer.State.STOPPED && server.notice().isPresent());
      assertEquals(5, received("initialize").size());
    }
  }

  private void crashAndAwaitRestart(LiveLanguageServer server) throws Exception {
    int starts = received("initialize").size();
    server.request("test/crash", Map.of());
    await(() -> received("initialize").size() == starts + 1);
    await(() -> server.state() != LanguageServer.State.RELOADING);
  }

  @Test
  void aCloseOrARestartIsNotACrash() throws Exception {
    var clock = new MovingClock();
    var server = servers.track(new LiveLanguageServer(command(), dir, null, clock));
    await(() ->
        server.state() == LanguageServer.State.READY
            || server.state() == LanguageServer.State.PAUSED);
    for (int i = 2; i <= 5; i++) {
      int starts = i;
      server.restart();
      await(() -> received("initialize").size() == starts);
      await(() -> server.state() != LanguageServer.State.RELOADING);
    }
    assertTrue(server.notice().isEmpty());
    assertNotEquals(LanguageServer.State.STOPPED, server.state());

    server.close();
    await(() -> server.state() == LanguageServer.State.STOPPED);
    assertEquals(5, received("initialize").size());
    assertTrue(server.notice().isEmpty());
    assertEquals(0, server.exit().orElseThrow().status());
  }

  @Test
  void aCloseDuringAStalledWriteStillEndsTheProcess() throws Exception {
    var server = servers.track(new LiveLanguageServer(command(), dir));
    stall(server);
    server.openDocument(Path.of("a.ae"), "x");
    server.close();
    // The unsent document messages are dropped, and the stuck write ends when the process is
    // killed.
    await(() -> server.state() == LanguageServer.State.STOPPED);
    assertEquals(1, received("initialize").size());
    release();
  }

  private static void await(ThrowingCondition condition) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(15),
        () -> {
          while (!condition.test()) Thread.sleep(10);
        });
  }

  private interface ThrowingCondition {
    boolean test() throws Exception;
  }
}
