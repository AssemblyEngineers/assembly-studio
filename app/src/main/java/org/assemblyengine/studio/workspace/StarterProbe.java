package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.serve.ColumnProbeClient;
import org.assemblyengine.studio.serve.ServeChannel;

/// Reads the ground of a newly created, trusted site using its already selected engine.
@FunctionalInterface
interface StarterProbe {
  /// Call off the event thread. Interrupt the calling worker to cancel the read. A local read
  /// reports cancellation as [InterruptedIOException] and preserves the interrupt flag.
  ///
  /// An older engine's method-not-found refusal keeps JSON-RPC code `-32601` in the
  /// [org.assemblyengine.studio.serve.ServeError] from the typed client.
  ColumnProbeClient.Result read(Engine engine, Path site, ColumnProbeClient.Query query)
      throws IOException;

  static StarterProbe local() {
    return local(Duration.ofSeconds(30));
  }

  static StarterProbe local(Duration timeout) {
    long budget = timeout.toNanos();
    if (budget <= 0)
      throw new IllegalArgumentException("The ground read must have a positive timeout.");
    return (engine, site, query) -> readLocal(engine, site, query, budget);
  }

  private static ColumnProbeClient.Result readLocal(
      Engine engine, Path site, ColumnProbeClient.Query query, long budget) throws IOException {
    if (SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Read the ground off the event thread.");
    if (!site.isAbsolute()) throw new IllegalArgumentException("The site path must be absolute.");
    Objects.requireNonNull(query);
    long deadline = System.nanoTime() + budget;
    try {
      remaining(deadline);
      var command = List.of(engine.executable().toString(), "serve");
      try (var server = new LiveLanguageServer(command, site, engine.environment(), null)) {
        long generation = server.connectionGeneration();
        awaitReady(server, generation, deadline);
        // Recovery belongs to the managed connection. A ground read never follows a replacement.
        var channel = ServeChannel.pinned(ServeChannel.over(server), generation, () -> {});
        return await(new ColumnProbeClient(channel).probe(query), deadline);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      var cancelled = new InterruptedIOException("Reading the ground was cancelled.");
      cancelled.initCause(interrupted);
      throw cancelled;
    } catch (TimeoutException late) {
      throw new IOException("The engine took too long to read the ground.", late);
    }
  }

  private static void awaitReady(LanguageServer server, long generation, long deadline)
      throws IOException, InterruptedException, TimeoutException {
    var ready = new CompletableFuture<Void>();
    Runnable observe =
        () -> {
          var state = server.state();
          if (server.connectionGeneration() != generation)
            ready.completeExceptionally(new LanguageServer.EngineRestartedException());
          else if (EngineReadiness.accepts(state)) ready.complete(null);
          else if (state == LanguageServer.State.STOPPED)
            ready.completeExceptionally(
                new IOException(server.notice().orElse("The engine stopped while starting.")));
        };
    var unsubscribe = server.onChange(observe);
    try {
      // Subscribe before checking so a fast handshake is observed even if it already finished.
      observe.run();
      await(ready, deadline);
    } finally {
      unsubscribe.run();
    }
  }

  private static <T> T await(CompletableFuture<T> pending, long deadline)
      throws IOException, InterruptedException, TimeoutException {
    try {
      T result = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
      remaining(deadline);
      return result;
    } catch (ExecutionException failed) {
      if (failed.getCause() instanceof IOException io) throw io;
      throw new IOException("The engine couldn’t read the ground.", failed.getCause());
    } finally {
      // Cancel through the typed client so an abandoned request is removed from the transport.
      pending.cancel(false);
    }
  }

  private static long remaining(long deadline) throws InterruptedException, TimeoutException {
    // A completed future can return without noticing an interrupt or an elapsed deadline.
    if (Thread.interrupted()) throw new InterruptedException();
    long remaining = deadline - System.nanoTime();
    if (remaining <= 0) throw new TimeoutException();
    return remaining;
  }
}
