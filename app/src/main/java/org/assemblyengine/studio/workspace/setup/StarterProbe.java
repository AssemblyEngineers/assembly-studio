package org.assemblyengine.studio.workspace.setup;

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
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.ColumnProbeClient;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.jspecify.annotations.Nullable;

/// Reads the ground of a newly created, trusted site using its already selected engine.
@FunctionalInterface
interface StarterProbe {
  /// Call off the event thread. Interrupt the calling worker to cancel the read. A local read
  /// reports cancellation as [InterruptedIOException] and preserves the interrupt flag.
  ///
  /// An older engine's method-not-found refusal keeps JSON-RPC code `-32601` in the
  /// [org.assemblyengine.studio.serve.ServeError] from the typed client.
  Result read(Engine engine, Path site, Query query) throws IOException;

  @FunctionalInterface
  interface Reader {
    Result read(Query query) throws IOException;
  }

  @FunctionalInterface
  interface SessionWork<T> {
    T run(Reader reader) throws IOException;
  }

  /// The borrowed reader belongs to one attempt. Use it on the calling thread during `work`. The
  /// local implementation pins all batches to the first connection and retires it on return.
  default <T> T withSession(Engine engine, Path site, SessionWork<T> work) throws IOException {
    return work.run(query -> read(engine, site, query));
  }

  default <T> T withSession(Engine engine, World world, SessionWork<T> work) throws IOException {
    return withSession(engine, world.format().root(), work);
  }

  static StarterProbe local() {
    return local(Duration.ofSeconds(30));
  }

  static StarterProbe local(Duration timeout) {
    long budget = timeout.toNanos();
    if (budget <= 0)
      throw new IllegalArgumentException("The ground read must have a positive timeout.");
    return new StarterProbe() {
      @Override
      public Result read(Engine engine, Path site, Query query) throws IOException {
        return withSession(engine, site, reader -> reader.read(query));
      }

      @Override
      public <T> T withSession(Engine engine, Path site, SessionWork<T> work) throws IOException {
        if (SwingUtilities.isEventDispatchThread())
          throw new IllegalStateException("Read the ground off the event thread.");
        if (!site.isAbsolute())
          throw new IllegalArgumentException("The site path must be absolute.");
        try (var session = new LocalSession(engine, site, null, budget)) {
          return work.run(session);
        }
      }

      @Override
      public <T> T withSession(Engine engine, World world, SessionWork<T> work) throws IOException {
        if (SwingUtilities.isEventDispatchThread())
          throw new IllegalStateException("Read the ground off the event thread.");
        try (var session = new LocalSession(engine, world.format().root(), world, budget)) {
          return work.run(session);
        }
      }
    };
  }

  final class LocalSession implements Reader, AutoCloseable {
    private final Engine engine;
    private final Path site;
    private final long budget;
    private final @Nullable World world;
    private @Nullable LanguageServerSession server;
    private long generation;
    private @Nullable ColumnProbeClient client;
    private boolean closed;

    private LocalSession(Engine engine, Path site, @Nullable World world, long budget) {
      this.engine = engine;
      this.site = site;
      this.world = world;
      this.budget = budget;
    }

    @Override
    public Result read(Query query) throws IOException {
      if (closed) throw new IllegalStateException("The ground read session has ended.");
      Objects.requireNonNull(query);
      // Each batch has a read deadline. The first also spends it on the handshake.
      long deadline = System.nanoTime() + budget;
      try {
        remaining(deadline);
        var ready = readyClient(deadline);
        remaining(deadline);
        return await(ready.probe(query), deadline);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        var cancelled = new InterruptedIOException("Reading the ground was cancelled.");
        cancelled.initCause(interrupted);
        throw cancelled;
      } catch (TimeoutException late) {
        throw new IOException("The engine took too long to read the ground.", late);
      }
    }

    private ColumnProbeClient readyClient(long deadline)
        throws IOException, InterruptedException, TimeoutException {
      if (server == null) {
        var command = List.of(engine.executable().toString(), "serve");
        server = new LanguageServerSession();
        if (world == null) server.connect(command, site, engine.environment());
        else server.connectWorld(command, site, engine.environment(), world, WorldInspect::new);
        generation = server.connectionGeneration();
      }
      if (client == null) {
        awaitReady(server, generation, deadline);
        // Recovery belongs to the managed connection. An attempt keeps its first generation.
        var channel = ServeChannel.pinned(ServeChannel.over(server), generation, () -> {});
        client = new ColumnProbeClient(channel);
      }
      return client;
    }

    @Override
    public void close() {
      closed = true;
      if (server != null) server.close();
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
