package org.assemblyengine.studio.lsp;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/// Waits for a language server publication on the test thread.
public final class EngineWaits {
  private EngineWaits() {}

  public static void awaitReady(LanguageServer server) throws InterruptedException {
    await(
        server,
        () -> server.state() == LanguageServer.State.READY,
        Duration.ofSeconds(5),
        () -> "The engine did not become ready");
  }

  /// Takes the requests for elements a ready engine has been sent, once its watch of the site is
  /// registered. A watch that registers after the engine is ready asks again, which outdates the
  /// request before, so only the last is current.
  static List<Map<String, Object>> elementsRequests(
      LiveLanguageServer server, ControlledServe serve) throws Exception {
    server.watchedBatchProcessedForTest((observed, forwarded) -> {}).get(10, TimeUnit.SECONDS);
    // Messages are written in order, so those the watch caused are read once this one is.
    server.request("ae/sync", Map.of());
    serve.next("ae/sync");
    return serve.drain("ae/elements");
  }

  /// A connection can still report READY between its process exiting and Studio seeing that exit.
  public static void awaitReplacement(LanguageServer server, long generation)
      throws InterruptedException {
    await(
        server,
        () ->
            server.connectionGeneration() > generation
                && server.state() == LanguageServer.State.READY,
        Duration.ofSeconds(5),
        () -> "The engine did not replace connection " + generation);
  }

  /// Pausing automatic checks still allows requests on an established session.
  public static void awaitResponsive(LanguageServer server, long timeoutSeconds)
      throws InterruptedException {
    await(
        server,
        () -> {
          var state = server.state();
          return state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED;
        },
        Duration.ofSeconds(timeoutSeconds),
        () -> "The engine did not start");
  }

  public static void await(LanguageServer server, BooleanSupplier reached, String expected)
      throws InterruptedException {
    await(server, reached, Duration.ofMinutes(1), () -> "Timed out waiting for " + expected);
  }

  public static void await(
      LanguageServer server, BooleanSupplier reached, Duration timeout, Supplier<String> failure)
      throws InterruptedException {
    var published = new CompletableFuture<Void>();
    Runnable observe =
        () -> {
          if (published.isDone()) return;
          try {
            if (reached.getAsBoolean()) published.complete(null);
          } catch (RuntimeException | Error problem) {
            published.completeExceptionally(problem);
          }
        };
    // Observe after subscribing so a publication during registration cannot be missed.
    var unsubscribe = server.onChange(observe);
    try {
      observe.run();
      published.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException timeoutFailure) {
      throw new AssertionError(
          failure.get()
              + ". Engine: "
              + server.state()
              + ", last check: "
              + server.completedDesignCheck()
              + ", findings: "
              + server.diagnostics(),
          timeoutFailure);
    } catch (ExecutionException observationFailure) {
      switch (observationFailure.getCause()) {
        case Error error -> throw error;
        case RuntimeException error -> throw error;
        default ->
            throw new AssertionError(
                "Engine state observation failed", observationFailure.getCause());
      }
    } finally {
      unsubscribe.run();
    }
  }
}
