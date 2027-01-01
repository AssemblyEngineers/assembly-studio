package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LiveLanguageServer.RequestFailure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The lifetimes inside Studio's connection to `ae serve`: the process and its handshake, each
/// request, and the order of a shutdown. The engine is played by hand, so every interleaving here
/// is one the test chose, not one a scheduler happened to produce.
class ConnectionLifetimeTest {
  private static final Duration WAIT = Duration.ofSeconds(10);

  @TempDir Path site;
  private final LinkedBlockingQueue<ControlledServe> launched = new LinkedBlockingQueue<>();
  private final ManualEngineTimer time = new ManualEngineTimer();
  private final List<ControlledServe> started = new CopyOnWriteArrayList<>();
  private LiveLanguageServer server;

  @AfterEach
  void endEveryProcess() throws Exception {
    if (server != null) server.close();
    for (var serve : started) serve.exit(0);
    assertTrue(LiveLanguageServer.awaitClosed(WAIT), "every engine process ended");
  }

  private LiveLanguageServer start() {
    return start(builder -> {
      var serve = new ControlledServe();
      started.add(serve);
      launched.add(serve);
      return serve;
    });
  }

  private LiveLanguageServer start(LiveLanguageServer.ProcessStarter starter) {
    server =
        new LiveLanguageServer(
            List.of("ae", "serve"),
            site,
            null,
            null,
            Clock.systemUTC(),
            starter,
            (slow, expired) -> () -> {},
            time.timers().get(),
            new SavedDocumentWrites());
    return server;
  }

  private ControlledServe launched() throws InterruptedException {
    var serve = launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    if (serve == null) throw new AssertionError("Studio didn’t start an engine process");
    return serve;
  }

  private ControlledServe ready() throws Exception {
    start();
    var serve = launched();
    serve.initialize();
    EngineWaits.awaitReady(server);
    return serve;
  }

  private static Throwable failure(CompletableFuture<?> future) throws Exception {
    try {
      future.get(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    } catch (ExecutionException failed) {
      return failed.getCause();
    }
    throw new AssertionError("The request succeeded");
  }

  private static ConnectionEnding ending(CompletableFuture<?> future) throws Exception {
    var failure = assertInstanceOf(RequestFailure.class, failure(future));
    return failure
        .ending()
        .orElseThrow(() -> new AssertionError("Not an ended result: " + failure));
  }

  @Test
  void aRestartEndsTheRequestsInFlightAndTheirLateRepliesCompleteNothing() throws Exception {
    var old = ready();
    var asked = server.request("ae/test", Map.of());
    var streamed = server.backgroundRequest("ae/stream", Map.of());
    var question = old.next("ae/test");
    old.next("ae/stream");

    server.restart();

    assertEquals(ConnectionEnding.REPLACED, ending(asked));
    assertEquals(ConnectionEnding.REPLACED, ending(streamed));
    // The old process still answers while it is shut down. Its answer has no caller left.
    old.reply(question, "late");
    old.reply(old.next("shutdown"), null);
    old.next("exit");
    old.exit(0);

    var fresh = launched();
    fresh.initialize();
    EngineWaits.awaitReady(server);
    var current = server.request("ae/test", Map.of());
    var asking = fresh.next("ae/test");
    // A reply that reuses an old connection's id is not the answer to anything asked now.
    fresh.reply(question, "stray");
    fresh.reply(asking, "current");
    assertEquals("current", current.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
    assertEquals(ConnectionEnding.REPLACED, ending(asked));
  }

  /// A replaced engine can write a lot while it shuts down. Studio keeps reading what it writes, so
  /// a full pipe never holds it until the kill deadline.
  @Test
  void aReplacedEnginesShutdownOutputIsStillRead() throws Exception {
    var old = ready();

    server.restart();
    var shutdown = old.next("shutdown");
    old.stderr("saving tiles");
    assertTrue(old.awaitErrorsRead(), "the first line was read");
    old.stderr("still saving tiles");

    assertTrue(old.awaitErrorsRead(), "Studio stopped reading the replaced engine's errors");
    old.reply(shutdown, null);
    old.next("exit");
    old.exit(0);
    assertFalse(old.killed().isDone());
  }

  @Test
  void theExitOfAReplacedEngineIsLogged() throws Exception {
    var log = new CapturedLog();
    var old = ready();

    server.restart();
    var shutdown = old.next("shutdown");
    old.reply(shutdown, null);
    old.next("exit");
    old.exit(0);

    log.await("engine exited status=0 generation=1 pid=");
    assertExitLevel(log, "status=0 generation=1", " INFO ");
  }

  @Test
  void anExitNobodyAskedForIsLoggedAsAWarning() throws Exception {
    var log = new CapturedLog();
    var serve = ready();

    serve.exit(3);

    log.await("engine exited status=3 generation=1 pid=");
    assertExitLevel(log, "status=3 generation=1", " WARN ");
  }

  @Test
  void anEngineStoppedBecauseItsOutputEndedSaysSoOnce() throws Exception {
    var log = new CapturedLog();
    var serve = ready();

    serve.endOutput();

    log.await("engine exited status=137 generation=1 pid=");
    assertStop(log, "output ended");
  }

  /// A crash closes the pipes before Java has the exit status, and is not a stop of Studio's.
  @Test
  void anEngineThatIsEndingByItselfIsNotStoppedInTheLog() throws Exception {
    var log = new CapturedLog();
    var serve = ready();

    serve.endOutput();
    Thread.sleep(50);
    serve.exit(3);

    log.await("engine exited status=3 generation=1 pid=");
    assertExitLevel(log, "status=3 generation=1", " WARN ");
    var text = log.text();
    assertFalse(text.contains("ending engine after"), () -> text);
  }

  @Test
  void anEngineStoppedBecauseAWriteFailedSaysSoOnce() throws Exception {
    var log = new CapturedLog();
    var serve = ready();

    serve.breakInput();
    server.request("ae/test", Map.of());

    log.await("engine exited status=137 generation=1 pid=");
    assertStop(log, "write failure");
    var text = log.text();
    assertTrue(text.contains("java.io.IOException: Broken pipe"), () -> text);
  }

  @Test
  void anEngineStoppedForAWatchOverflowSaysSoOnce() throws Exception {
    var log = new CapturedLog();
    var serve = ready();

    server.watchedChanges().fault(1, serve, null);
    server.watchedChanges().fault(1, serve, null);

    log.await("engine exited status=137 generation=1 pid=");
    assertStop(log, "watch overflow");
  }

  @Test
  void aFailedWatchKeepsTheMessageOfAFileFailureOnly() throws Exception {
    var log = new CapturedLog();
    var serve = ready();

    server.watchedChanges().fault(1, serve, new IOException("Too many open files"));

    log.await("engine exited status=137 generation=1 pid=");
    assertStop(log, "watch failure");
    var text = log.text();
    assertTrue(text.contains("java.io.IOException: Too many open files"), () -> text);

    var second = launched();
    second.initialize();
    EngineWaits.awaitReady(server);
    server.watchedChanges().fault(2, second, new IllegalStateException("quoted design text"));

    log.await("engine exited status=137 generation=2 pid=");
    var later = log.text();
    assertTrue(later.contains("java.lang.IllegalStateException"), () -> later);
    assertFalse(later.contains("quoted design text"), () -> later);
  }

  @Test
  void theKillAfterARefusedStartIsNotAWarning() throws Exception {
    var log = new CapturedLog();
    start();
    var serve = launched();

    serve.refuse(serve.next("initialize"), -32603, "refused", Map.of());

    log.await("engine exited status=137 generation=1 pid=");
    assertExitLevel(log, "status=137 generation=1", " INFO ");
    var text = log.text();
    assertTrue(text.contains("engine startup failed generation=1 pid="), () -> text);
  }

  @Test
  void aProgramTheSystemCannotStartIsLoggedWithTheSystemsReason() throws Exception {
    var log = new CapturedLog();
    var why = "Cannot run program \"ae\": error=13, Permission denied";

    start(builder -> {
      throw new IOException(why);
    });

    log.await("engine startup failed generation=1 pid=not started: " + why);
    var text = log.text();
    assertTrue(text.contains("engine startup error type=IOException: " + why), () -> text);
  }

  @Test
  void anyOtherStartFailureIsLoggedWithoutItsMessage() throws Exception {
    var log = new CapturedLog();

    start(builder -> {
      throw new IllegalStateException("quoted reply");
    });

    log.await("engine startup failed generation=1 pid=not started");
    var text = log.text();
    assertTrue(text.contains("engine startup error type=IllegalStateException"), () -> text);
    assertFalse(text.contains("quoted reply"), () -> text);
  }

  /// One line names the reason, and the exit it caused is no warning.
  private static void assertStop(CapturedLog log, String cause) throws Exception {
    var text = log.text();
    var stops = text.lines().filter(l -> l.contains("ending engine after")).toList();
    var first = stops.stream().filter(l -> l.contains("generation=1 ")).toList();
    assertEquals(1, first.size(), () -> text);
    assertTrue(first.getFirst().contains("ending engine after " + cause + " generation=1 pid="));
    assertTrue(first.getFirst().contains(" WARN "), first::getFirst);
    assertExitLevel(log, "status=137 generation=1", " INFO ");
  }

  private static void assertExitLevel(CapturedLog log, String exit, String level) throws Exception {
    var line = log.text().lines().filter(l -> l.contains("engine exited " + exit)).findFirst();
    assertTrue(line.orElseThrow().contains(level), line::orElseThrow);
  }

  @Test
  void aCancelBeforeTheReplyTellsTheEngineAndTheReplyIsDropped() throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    var question = serve.next("ae/test");

    assertTrue(asked.cancel(false));
    var cancel = serve.next("$/cancelRequest");
    assertEquals(Map.of("id", question.get("id")), cancel.get("params"));
    serve.reply(question, "too late");

    var next = server.request("ae/test", Map.of());
    serve.reply(serve.next("ae/test"), "next");
    assertEquals("next", next.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
    assertTrue(asked.isCancelled());
  }

  @Test
  void aReplyBeforeTheCancelWinsAndNoCancelIsSent() throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    serve.reply(serve.next("ae/test"), "answered");
    assertEquals("answered", asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));

    assertFalse(asked.cancel(false));
    var next = server.request("ae/after", Map.of());
    serve.reply(serve.next("ae/after"), "after");
    assertEquals("after", next.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
    assertFalse(serve.unread().contains("$/cancelRequest"), "sent: " + serve.unread());
  }

  @Test
  void aReplyAfterCloseReachesNoCaller() throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    var question = serve.next("ae/test");

    server.close();

    assertEquals(ConnectionEnding.CLOSED, ending(asked));
    serve.reply(question, "after close");
    serve.reply(serve.next("shutdown"), null);
    serve.next("exit");
    serve.exit(0);
    EngineWaits.await(
        server,
        () -> server.state() == LanguageServer.State.STOPPED,
        WAIT,
        () -> "the closed engine to stop");
    assertEquals(ConnectionEnding.CLOSED, ending(asked));
    assertEquals(
        ConnectionEnding.CLOSED, ending(server.request("ae/test", Map.of())), "a request now");
  }

  @Test
  void aHandshakeThatNeverCompletesHoldsNoCallerAndEndsWithTheConnection() throws Exception {
    start();
    var silent = launched();
    silent.next("initialize");

    var early = server.request("ae/test", Map.of());
    assertTrue(early.isCompletedExceptionally(), "a request before the handshake is refused");
    var context = server.setContext(LanguageContext.Change.KEEP, LanguageContext.Change.KEEP);
    assertTrue(context.isCompletedExceptionally(), "a choice before the handshake is refused");

    server.restart();
    assertTrue(silent.awaitKilled(), "the silent process is killed, not asked to shut down");
    var second = launched();
    second.next("initialize");

    server.close();
    assertTrue(second.awaitKilled());
    EngineWaits.await(
        server,
        () -> server.state() == LanguageServer.State.STOPPED,
        WAIT,
        () -> "the engine to stop");
    assertFalse(second.unread().contains("shutdown"), "sent: " + second.unread());
  }

  @Test
  void aServerThatExitsDuringShutdownEndsTheConnectionWithoutAnExit() throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    serve.next("ae/test");

    server.close();
    serve.next("shutdown");
    serve.exit(3);

    assertEquals(ConnectionEnding.CLOSED, ending(asked));
    EngineWaits.await(
        server,
        () -> server.state() == LanguageServer.State.STOPPED,
        WAIT,
        () -> "the engine to stop");
    assertTrue(LiveLanguageServer.awaitClosed(WAIT));
    // The shutdown deadline finds the process gone and has nothing left to kill.
    time.advance(Duration.ofSeconds(2));
    assertFalse(serve.killed().isDone());
    assertFalse(serve.unread().contains("exit"), "sent: " + serve.unread());
  }

  @Test
  void shutdownEndsRequestsThenAsksTheEngineToShutDownThenExitsThenKillsAtTheDeadline()
      throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    serve.next("ae/test");

    server.close();

    // 1. Callers hear that the connection closed, and nothing new is accepted.
    assertEquals(ConnectionEnding.CLOSED, ending(asked));
    assertEquals(ConnectionEnding.CLOSED, ending(server.request("ae/test", Map.of())));
    // 2. The engine is asked to shut down, and only after its reply is it told to exit.
    var shutdown = serve.next("shutdown");
    assertFalse(serve.unread().contains("exit"), "exit before the shutdown reply");
    serve.reply(shutdown, null);
    serve.next("exit");
    // 3. A process that does not exit by the deadline is killed.
    assertFalse(serve.killed().isDone());
    time.advance(Duration.ofSeconds(2));
    assertTrue(serve.awaitKilled());
    EngineWaits.await(
        server,
        () -> server.state() == LanguageServer.State.STOPPED,
        WAIT,
        () -> "the engine to stop");
  }

  @Test
  void anUnansweredShutdownIsKilledAtTheDeadlineWithoutAnExit() throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    serve.next("ae/test");

    server.restart();

    assertEquals(ConnectionEnding.REPLACED, ending(asked));
    serve.next("shutdown");
    assertFalse(serve.killed().isDone(), "a polite end waits for the deadline");
    time.advance(Duration.ofSeconds(2));
    assertTrue(serve.awaitKilled());
    assertFalse(serve.unread().contains("exit"), "sent: " + serve.unread());
    launched().initialize();
    EngineWaits.awaitReady(server);
  }

  @Test
  void aRequestPastItsTimeoutFailsAndTellsTheEngineToCancel() throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    var question = serve.next("ae/test");

    time.advance(Duration.ofSeconds(150));

    assertInstanceOf(LiveLanguageServer.RequestTimeout.class, failure(asked));
    // The elements queries the handshake began are unanswered too, and time out with it. There can
    // be two of them, and the cancellations of requests that time out together come in no set
    // order, so read them until the question's comes. The wait for each fails if it never does.
    var cancelled = new ArrayList<Object>();
    while (!cancelled.contains(question.get("id")))
      cancelled.add(Json.object(serve.next("$/cancelRequest").get("params")).get("id"));
    assertTrue(cancelled.size() <= 3, "cancelled: " + cancelled);
    serve.reply(question, "too late");
    var next = server.request("ae/test", Map.of());
    serve.reply(serve.next("ae/test"), "next");
    assertEquals("next", next.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
  }

  @Test
  void anExitWithRequestsInFlightEndsThemAsExited() throws Exception {
    var serve = ready();
    var asked = server.request("ae/test", Map.of());
    serve.next("ae/test");
    serve.exit(1);
    assertEquals(ConnectionEnding.EXITED, ending(asked));
    launched().initialize();
    EngineWaits.await(
        server,
        () -> server.connectionGeneration() == 2 && server.state() == LanguageServer.State.READY,
        WAIT,
        () -> "the replacement");
  }
}
