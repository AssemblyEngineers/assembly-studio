package org.assemblyengine.studio.demo;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;

/// Holds a single Review reply for a named compile after the real engine has written its cells.
/// Tests can mute workspace notifications before a scenario that drives refreshes explicitly.
public final class ReviewEngineReplies {
  public final class Held implements AutoCloseable {
    private final String compile;
    private final CompletableFuture<Void> answered = new CompletableFuture<>();
    private final CompletableFuture<Void> released = new CompletableFuture<>();

    private Held(String compile) {
      this.compile = compile;
    }

    public CompletableFuture<Void> answered() {
      return answered;
    }

    private CompletableFuture<?> delay(CompletableFuture<?> reply) {
      return reply
          .whenComplete((value, failure) -> {
            if (failure == null) answered.complete(null);
            else answered.completeExceptionally(failure);
          })
          .thenCompose(value -> released.thenApply(ignored -> value));
    }

    public void deliver() {
      released.complete(null);
    }

    @Override
    public void close() {
      next.compareAndSet(this, null);
      deliver();
    }
  }

  private final AtomicReference<Held> next = new AtomicReference<>();
  private final List<String> asked = new CopyOnWriteArrayList<>();
  private volatile boolean manualRefresh;

  /// The compile of every pinned cells request so far, in dispatch order, for a test that has to
  /// say which read never came.
  public List<String> asked() {
    return List.copyOf(asked);
  }

  public DemoSite site(Path root, LanguageServer engine) {
    var proxy =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (instance, method, args) -> {
                  if (method.getName().equals("onChange") && args[0] instanceof Runnable listener)
                    return engine.onChange(() -> publishWorkspaceChange(listener));
                  var waiting = claim(method.getName(), args);
                  try {
                    var result = method.invoke(engine, args);
                    return waiting == null ? result : waiting.delay((CompletableFuture<?>) result);
                  } catch (InvocationTargetException failure) {
                    var cause = failure.getCause();
                    if (waiting != null) waiting.answered.completeExceptionally(cause);
                    throw cause;
                  }
                });
    return new DemoSite(root, proxy, false, DemoSite.scanFiles(root));
  }

  private void publishWorkspaceChange(Runnable listener) {
    if (manualRefresh) return;
    // Check again on the EDT so even a notice queued before manual mode cannot arm a timer later.
    SwingUtilities.invokeLater(() -> {
      if (!manualRefresh) listener.run();
    });
  }

  private Held claim(String method, Object[] args) {
    // Review asks on the pinned connection. Background scene reads use a separate request path.
    if (!method.equals("request")
        || args.length != 3
        || !"ae/scene/designCells".equals(args[0])
        || !(args[1] instanceof Map<?, ?> params)) return null;
    asked.add(String.valueOf(params.get("compile")));
    var waiting = next.get();
    // Claim at dispatch, before invoking the engine. An in-flight reply belongs to this hold
    // even if a test arms the next one before it receives the reply.
    if (waiting == null || !waiting.compile.equals(params.get("compile"))) return null;
    return next.compareAndSet(waiting, null) ? waiting : null;
  }

  public Held hold(String compile) {
    var waiting = new Held(compile);
    if (!next.compareAndSet(null, waiting))
      throw new IllegalStateException("Another Review reply is already expected.");
    return waiting;
  }

  public void manualRefresh() {
    manualRefresh = true;
  }
}
