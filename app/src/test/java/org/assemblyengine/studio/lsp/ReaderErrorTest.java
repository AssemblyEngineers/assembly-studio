package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.ThreadErrorGuard;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An `Error` while reading `ae serve` or handling what it said ends the connection, wherever on
/// the reader thread it is thrown, and the engine isn't started again to meet it a second time.
class ReaderErrorTest {
  private static final String MEMORY = "The engine’s reply needs more memory than Studio has.";
  private static final String FAILED = "Studio failed while reading from the engine.";
  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final String SNAPSHOT = "a".repeat(64);
  // In every error thrown here. The reader thread dies of it, which the guard would report.
  private static final String THROWN = "thrown by ReaderErrorTest";

  @TempDir Path site;
  private final LinkedBlockingQueue<ControlledServe> launched = new LinkedBlockingQueue<>();
  private final AtomicBoolean armed = new AtomicBoolean();
  private ControlledServe serve;
  private LiveLanguageServer server;

  @BeforeEach
  void expectTheReaderToDie() {
    ThreadErrorGuard.forgive(THROWN);
  }

  @AfterEach
  void endTheProcess() throws Exception {
    if (server == null) return;
    server.close();
    if (serve != null) serve.exit(0);
    assertTrue(LiveLanguageServer.awaitClosed(WAIT), "every engine process ended");
  }

  @Test
  void runningOutOfMemoryOverAReplyEndsTheConnection() throws Exception {
    ready();
    var asked = server.request("ae/test", Map.of());
    serve.next("ae/test");

    var log = new CapturedLog();
    serve.failRead(new OutOfMemoryError(THROWN));

    assertEnded(asked, MEMORY);
    log.await(
        "engine read failed generation="
            + server.connectionGeneration()
            + " error=OutOfMemoryError");
    assertFalse(log.text().contains(THROWN), "the log takes no message");
    assertTrue(
        server.exit().orElseThrow().stderr().stream().anyMatch(line -> line.contains(THROWN)));
  }

  /// The connection a restart replaced is read until its process ends, and what is thrown there is
  /// no reason to give up the one that replaced it.
  @Test
  void anErrorOnAReplacedConnectionLeavesTheNewOne() throws Exception {
    ready();
    var old = serve;
    long replaced = server.connectionGeneration();
    server.restart();
    old.next("shutdown");

    var log = new CapturedLog();
    old.failRead(new OutOfMemoryError(THROWN));
    // Still Studio's own error, so it is recorded though the connection was given up already.
    log.await("engine read failed generation=" + replaced + " error=OutOfMemoryError");
    old.exit(0);
    connect();

    assertEquals(Optional.empty(), server.notice());
    var asked = server.request("ae/test", Map.of());
    serve.reply(serve.next("ae/test"), "taken");
    assertEquals("taken", asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
  }

  @Test
  void anErrorOverACellsReplyEndsTheConnection() throws Exception {
    published();
    server.cellDecoding =
        (key, value) -> {
          throw new AssertionError(THROWN);
        };
    var asked = server.request("ae/test", Map.of());
    var cells = server.elementCells(new LanguageServer.ElementKey("pad.ae", 0, 0, SNAPSHOT));

    serve.reply(serve.next("ae/elementCells"), Map.of());

    assertEnded(asked, FAILED);
    assertEnds(cells);
  }

  /// Background readers have their own path for the same reply.
  @Test
  void anErrorOverABackgroundCellsReplyEndsTheConnection() throws Exception {
    published();
    server.cellDecoding =
        (key, value) -> {
          throw new AssertionError(THROWN);
        };
    var asked = server.request("ae/test", Map.of());
    var cells = server.boundElementCells().orElseThrow().read("pad");

    serve.reply(serve.next("ae/elementCells"), Map.of());

    assertEnded(asked, FAILED);
    assertEnds(cells);
  }

  /// The engine is asked for its elements as soon as it is ready, so a reply to that which Studio
  /// can't take comes back with every start.
  @Test
  void aRestartMeetsTheSameReplyAndStopsOnceMore() throws Exception {
    ready();
    serve.next("ae/elements");
    serve.failRead(new OutOfMemoryError(THROWN));
    assertTrue(serve.awaitKilled());
    awaitStopped();
    assertNull(launched.poll());

    server.restart();
    connect();
    assertEquals(Optional.empty(), server.notice());
    serve.next("ae/elements");
    var asked = server.request("ae/test", Map.of());
    serve.failRead(new OutOfMemoryError(THROWN));

    assertEnded(asked, MEMORY);
  }

  @Test
  void anErrorFromHandlingANotificationEndsTheConnection() throws Exception {
    ready();
    server.subscribe(
        "ae/job/progress",
        params -> {
          throw new OutOfMemoryError(THROWN);
        });
    var asked = server.request("ae/test", Map.of());
    serve.next("ae/test");

    serve.notify("ae/job/progress", Map.of());

    assertEnded(asked, MEMORY);
  }

  @Test
  void anErrorOverTheHandshakeReplyEndsTheConnection() throws Exception {
    start();
    var initialize = serve.next("initialize");
    throwOnceWhen(() -> server.state() == LanguageServer.State.READY);
    armed.set(true);

    serve.reply(initialize, Map.of("capabilities", Map.of("positionEncoding", "utf-16")));

    assertTrue(serve.awaitKilled());
    awaitStopped();
    assertEquals(Optional.of(FAILED), server.notice());
  }

  /// A reply is handled by what its future runs next, which keeps an `Error` to itself.
  @Test
  void anErrorOverTheElementsReplyEndsTheConnection() throws Exception {
    ready();
    var elements = EngineWaits.elementsRequests(server, serve).getLast();
    var asked = server.request("ae/test", Map.of());
    throwOnceWhen(() -> server.elementsSnapshot().isPresent());
    armed.set(true);

    serve.reply(elements, elements());

    assertEnded(asked, FAILED);
  }

  @Test
  void anErrorOverTheReplyToChosenInputsEndsTheConnection() throws Exception {
    ready();
    var chosen =
        server.setContext(LanguageContext.Change.select(SNAPSHOT), LanguageContext.Change.KEEP);
    var request = serve.next("ae/setContext");
    var asked = server.request("ae/test", Map.of());
    throwOnceWhen(() -> server.chosenContext().isPresent());
    armed.set(true);
    var selected = Map.of("selector", SNAPSHOT, "origin", "client");

    serve.reply(request, Map.of("generation", 1, "snapshot", selected));

    assertEnded(asked, FAILED);
    assertEnds(chosen);
  }

  /// The connection is gone, no other is started, and what the maintainer reads says why.
  private void assertEnded(CompletableFuture<Object> asked, String sentence) throws Exception {
    assertThrows(ExecutionException.class, () -> asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
    assertTrue(serve.awaitKilled());
    // The request failed after the process's end was handled, restart or not.
    assertEquals(LanguageServer.State.STOPPED, server.state());
    assertEquals(Optional.of(sentence), server.notice());
    assertNull(launched.poll());
  }

  /// Waits for the caller's future to end. The reader thread ends it only once it has logged the
  /// error, which can be after the request that `assertEnded` waits for has failed.
  private static void assertEnds(CompletableFuture<?> future) throws Exception {
    future.handle((value, failure) -> value).get(WAIT.toNanos(), TimeUnit.NANOSECONDS);
  }

  /// Throws from the first change `when` holds for, once armed, as an `Error` in what handles a
  /// reply would be thrown.
  private void throwOnceWhen(BooleanSupplier when) {
    server.onChange(() -> {
      if (when.getAsBoolean() && armed.compareAndSet(true, false)) throw new AssertionError(THROWN);
    });
  }

  private static Map<String, Object> elements() {
    var start = Map.of("line", 0, "character", 0);
    var element =
        Map.of(
            "name", "pad",
            "kind", "cells",
            "component", "kernel",
            "path", "pad.ae",
            "range", Map.of("start", start, "end", start),
            "lowered", true);
    return Map.of(
        "elements", List.of(element), "versions", Map.of(), "stale", false, "snapshot", SNAPSHOT);
  }

  private void start() throws Exception {
    server =
        new LiveLanguageServer(
            List.of("ae", "serve"),
            site,
            null,
            null,
            Clock.systemUTC(),
            builder -> {
              var process = new ControlledServe();
              launched.add(process);
              return process;
            },
            (slow, expired) -> () -> {},
            new ManualEngineTimer().timers().get(),
            new SavedDocumentWrites());
    serve = launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS);
  }

  private void ready() throws Exception {
    start();
    serve.initialize();
    EngineWaits.awaitReady(server);
  }

  /// Ready, with the one element listed.
  private void published() throws Exception {
    ready();
    serve.reply(EngineWaits.elementsRequests(server, serve).getLast(), elements());
    EngineWaits.await(server, () -> server.elementsSnapshot().isPresent(), "the elements");
  }

  private void connect() throws Exception {
    serve = launched.poll(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    serve.initialize();
    EngineWaits.awaitReady(server);
  }

  private void awaitStopped() throws Exception {
    EngineWaits.await(server, () -> server.state() == LanguageServer.State.STOPPED, "stopped");
  }
}
