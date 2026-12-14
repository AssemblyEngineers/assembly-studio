package org.assemblyengine.studio.lsp;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/// Bounded waits on the exact state of a language server, for tests that replace its engine.
public final class EngineWaits {
  private EngineWaits() {}

  /// Waits until the server is ready.
  public static void awaitReady(LanguageServer server) throws Exception {
    await(server, () -> server.state() == LanguageServer.State.READY);
  }

  /// Waits until a connection newer than `generation` is ready. Ready alone is not enough after a
  /// crash: it also describes the connection that crashed until Studio notices the exit.
  public static void awaitReplacement(LanguageServer server, long generation) throws Exception {
    await(
        server,
        () ->
            server.connectionGeneration() > generation
                && server.state() == LanguageServer.State.READY);
  }

  private static void await(LanguageServer server, java.util.function.BooleanSupplier condition)
      throws Exception {
    var met = new CompletableFuture<Void>();
    Runnable observe =
        () -> {
          if (condition.getAsBoolean()) met.complete(null);
        };
    var unsubscribe = server.onChange(observe);
    try {
      observe.run();
      met.get(5, TimeUnit.SECONDS);
    } finally {
      unsubscribe.run();
    }
  }
}
