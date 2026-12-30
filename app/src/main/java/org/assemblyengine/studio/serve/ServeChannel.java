package org.assemblyengine.studio.serve;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// What the namespace clients need of a connection to `ae serve`: requests, the one kind of
/// notification a client sends, and the notifications it receives.
///
/// [#over] adapts a live connection. The demo implementation replays recorded replies through the
/// same interface, so the parsing and schema checks that run on live replies run on the demo's.
///
/// Futures complete on the thread that reads the connection, and a [#subscribe] listener runs there
/// too. Neither is the event dispatch thread, so a caller that touches Swing moves to it.
public interface ServeChannel {
  /// Sends a request. The future holds the JSON result as [org.assemblyengine.studio.json.Json]
  /// reads it, or fails with a [org.assemblyengine.studio.lsp.ServeRefusal] for an error reply.
  CompletableFuture<Object> request(String method, @Nullable Map<String, Object> params);

  /// Sends a notification, replacing an unsent one that has the same `coalesceKey`. Returns false
  /// when nothing was queued.
  boolean notify(String method, Map<String, Object> params, Object coalesceKey);

  /// Listens for a notification, and returns what removes the listener.
  Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener);

  /// As [#subscribe], also giving the listener the [#generation] of the connection the notification
  /// was read from.
  default Runnable subscribeWithGeneration(
      String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
    return subscribe(method, params -> listener.accept(params, generation()));
  }

  /// The connection messages go to now. It changes whenever that connection is replaced, and ids
  /// `ae serve` handed out on one connection, such as tool sessions and jobs, mean nothing on the
  /// next. A channel that never replaces its connection keeps 0.
  default long generation() {
    return 0;
  }

  /// As [LanguageServer#dateDesigns], for a run about to be asked of the engine. A channel with no
  /// site completes at once.
  default CompletableFuture<List<String>> dateDesigns() {
    return CompletableFuture.completedFuture(List.of());
  }

  /// Sends a request only on connection `generation`, and fails it unsent with
  /// [LanguageServer.EngineRestartedException] on any other.
  default CompletableFuture<Object> request(
      String method, @Nullable Map<String, Object> params, long generation) {
    return generation() == generation
        ? request(method, params)
        : CompletableFuture.failedFuture(new LanguageServer.EngineRestartedException());
  }

  /// Sends a notification only on connection `generation`, and returns false unsent on any other.
  default boolean notify(
      String method, Map<String, Object> params, Object coalesceKey, long generation) {
    return generation() == generation && notify(method, params, coalesceKey);
  }

  /// A view of `channel` that keeps to connection `generation`, for ids handed out on it. A request
  /// or notification for a later connection is refused without being sent, and a reply that arrives
  /// once the connection was replaced is dropped as a failure. `stale` runs, on the thread that
  /// found it, each time one is refused or dropped, before the caller hears of it. Listeners are
  /// not pinned: one that holds ids from several connections tells them apart with
  /// [#subscribeWithGeneration].
  static ServeChannel pinned(ServeChannel channel, long generation, Runnable stale) {
    return new ServeChannel() {
      @Override
      public long generation() {
        return generation;
      }

      @Override
      public CompletableFuture<Object> request(
          String method, @Nullable Map<String, Object> params) {
        if (channel.generation() != generation) return refused();
        var sent = channel.request(method, params, generation);
        var result =
            sent.handle(
                    (value, failure) -> {
                      if (channel.generation() != generation
                          || failure instanceof LanguageServer.EngineRestartedException)
                        return refused();
                      return failure == null
                          ? CompletableFuture.completedFuture(value)
                          : CompletableFuture.<Object>failedFuture(failure);
                    })
                .thenCompose(reply -> reply);
        // A caller that gives up on the reply cancels the request on the wire, as without a pin.
        result.whenComplete((value, failure) -> {
          if (result.isCancelled()) sent.cancel(false);
        });
        return result;
      }

      private CompletableFuture<Object> refused() {
        stale.run();
        return CompletableFuture.failedFuture(new LanguageServer.EngineRestartedException());
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
        if (channel.notify(method, params, coalesceKey, generation)) return true;
        if (channel.generation() != generation) stale.run();
        return false;
      }

      @Override
      public CompletableFuture<List<String>> dateDesigns() {
        return channel.dateDesigns();
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener) {
        return channel.subscribe(method, listener);
      }

      @Override
      public Runnable subscribeWithGeneration(
          String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
        return channel.subscribeWithGeneration(method, listener);
      }
    };
  }

  /// The channel of a language server connection, which sends with its request path, timeouts and
  /// outbox.
  static ServeChannel over(LanguageServer server) {
    return over(server, false);
  }

  /// As [#over], for the stream of requests a view makes in the background, which may hold only
  /// some of the connection's places ([LanguageServer#backgroundRequest]).
  static ServeChannel inBackground(LanguageServer server) {
    return over(server, true);
  }

  private static ServeChannel over(LanguageServer server, boolean background) {
    return new ServeChannel() {
      @Override
      public CompletableFuture<Object> request(
          String method, @Nullable Map<String, Object> params) {
        return background
            ? server.backgroundRequest(method, params)
            : server.request(method, params);
      }

      @Override
      public long generation() {
        return server.connectionGeneration();
      }

      @Override
      public CompletableFuture<List<String>> dateDesigns() {
        return server.dateDesigns();
      }

      @Override
      public Runnable subscribeWithGeneration(
          String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
        return server.subscribeWithGeneration(method, listener);
      }

      @Override
      public CompletableFuture<Object> request(
          String method, @Nullable Map<String, Object> params, long generation) {
        return server.request(method, params, generation);
      }

      @Override
      public boolean notify(
          String method, Map<String, Object> params, Object coalesceKey, long generation) {
        return server.notify(method, params, coalesceKey, generation);
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
        return server.notify(method, params, coalesceKey);
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener) {
        return server.subscribe(method, listener);
      }
    };
  }
}
