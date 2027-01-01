package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.AbstractMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.ThreadErrorGuard;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An `Error` while writing to `ae serve` ends the connection as one while reading does. The writer
/// thread dies of it, and no later message would be sent.
class WriterErrorTest {
  private static final String MEMORY = "A message to the engine needs more memory than Studio has.";
  private static final String FAILED = "Studio failed while writing to the engine.";
  private static final Duration WAIT = Duration.ofSeconds(10);
  // In every error thrown here. The writer thread dies of it, which the guard would report.
  private static final String THROWN = "thrown by WriterErrorTest";

  @TempDir Path site;
  private final LinkedBlockingQueue<ControlledServe> launched = new LinkedBlockingQueue<>();
  private ControlledServe serve;
  private LiveLanguageServer server;

  @BeforeEach
  void expectTheWriterToDie() {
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
  void runningOutOfMemoryOverAWriteEndsTheConnection() throws Exception {
    ready();
    serve.failWrite(new OutOfMemoryError(THROWN));

    var log = new CapturedLog();
    assertEnded(new OutOfMemoryError(THROWN), MEMORY);
    log.await(
        "engine write failed generation="
            + server.connectionGeneration()
            + " error=OutOfMemoryError");
  }

  @Test
  void anotherErrorOverAWriteEndsTheConnection() throws Exception {
    ready();
    serve.failWrite(new AssertionError(THROWN));

    assertEnded(new AssertionError(THROWN), FAILED);
  }

  /// What is said of the error is built from it, which can run short again.
  @Test
  void theProcessIsSignalledBeforeAnythingIsBuiltFromTheError() throws Exception {
    ready();
    serve.failWrite(
        new OutOfMemoryError(THROWN) {
          @Override
          public String toString() {
            throw new OutOfMemoryError(THROWN);
          }
        });

    server.request("ae/test", Map.of());

    assertTrue(serve.awaitKilled());
  }

  /// A request is encoded on the thread that asks, which the error goes back to.
  @Test
  void anErrorOverEncodingARequestLeavesNoRequestHeld() throws Exception {
    ready();
    Map<String, Object> unencodable =
        new AbstractMap<>() {
          @Override
          public Set<Map.Entry<String, Object>> entrySet() {
            throw new OutOfMemoryError(THROWN);
          }
        };
    for (int i = 0; i < ServeTransport.MAX_PENDING; i++)
      assertThrows(OutOfMemoryError.class, () -> server.request("ae/test", unencodable));

    var asked = server.request("ae/sync", Map.of());

    serve.reply(serve.next("ae/sync"), "taken");
    assertEquals("taken", asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
  }

  /// A request that waits fails, no other engine is started, and the notice says why.
  private void assertEnded(Error error, String sentence) throws Exception {
    var asked = server.request("ae/test", Map.of());
    assertThrows(ExecutionException.class, () -> asked.get(WAIT.toNanos(), TimeUnit.NANOSECONDS));
    assertTrue(serve.awaitKilled());
    assertEquals(LanguageServer.State.STOPPED, server.state());
    assertEquals(Optional.of(sentence), server.notice());
    assertTrue(
        server.exit().orElseThrow().stderr().contains(error.toString()),
        "the error is kept with the engine's output");
    assertNull(launched.poll());
  }

  private void ready() throws Exception {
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
    serve.initialize();
    EngineWaits.awaitReady(server);
    // What a ready engine is asked for goes first, so that the error meets the test's own message.
    EngineWaits.elementsRequests(server, serve);
  }
}
