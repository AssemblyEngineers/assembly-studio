package org.assemblyengine.studio.workspace.drawing;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.ServeChannel;
import org.jspecify.annotations.Nullable;

/// A check or reconnect can intervene while the session reads the editor buffer or publishes its
/// starting state. A fresh start has to pass catalog eligibility at the send boundary too.
/// Operations on a bound drawing use the session's own pin.
///
/// `starting` is set only for the duration of [#startWith], on the EDT. That works because the tool
/// session sends its begin or scratch request synchronously inside the call it is given. A start
/// sent later, from a callback, would go out unchecked.
final class StartChannel implements ServeChannel {
  private final ServeChannel delegate;
  private final DrawingToolCatalog catalog;
  private DrawingToolCatalog.@Nullable Choice starting;

  StartChannel(ServeChannel delegate, DrawingToolCatalog catalog) {
    this.delegate = delegate;
    this.catalog = catalog;
  }

  void startWith(DrawingToolCatalog.Choice choice, Runnable start) {
    var previous = starting;
    starting = choice;
    try {
      start.run();
    } finally {
      starting = previous;
    }
  }

  @Override
  public long generation() {
    return delegate.generation();
  }

  @Override
  public CompletableFuture<List<String>> dateDesigns() {
    return delegate.dateDesigns();
  }

  @Override
  public CompletableFuture<Object> request(String method, @Nullable Map<String, Object> params) {
    return delegate.request(method, params);
  }

  @Override
  public CompletableFuture<Object> request(
      String method, @Nullable Map<String, Object> params, long generation) {
    if (starting != null) {
      if (starting.workerGeneration() != generation)
        return CompletableFuture.failedFuture(new LanguageServer.EngineRestartedException());
      var reason = catalog.refusal(starting);
      if (reason != null) return CompletableFuture.failedFuture(new IllegalStateException(reason));
    }
    return delegate.request(method, params, generation);
  }

  @Override
  public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
    return delegate.notify(method, params, coalesceKey);
  }

  @Override
  public boolean notify(
      String method, Map<String, Object> params, Object coalesceKey, long generation) {
    return delegate.notify(method, params, coalesceKey, generation);
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener) {
    return delegate.subscribe(method, listener);
  }

  @Override
  public Runnable subscribeWithGeneration(
      String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
    return delegate.subscribeWithGeneration(method, listener);
  }
}
