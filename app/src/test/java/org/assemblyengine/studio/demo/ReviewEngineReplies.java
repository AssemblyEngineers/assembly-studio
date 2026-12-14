package org.assemblyengine.studio.demo;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.lsp.LanguageServer;

/// Holds review replies after the real engine has written their cells. The test controls when the
/// workspace sees engine notifications so a refresh timer cannot supersede the read under test.
public final class ReviewEngineReplies {
  public static final class Held implements AutoCloseable {
    private final CompletableFuture<String> compile = new CompletableFuture<>();
    private final CompletableFuture<Void> released = new CompletableFuture<>();

    private Held() {}

    public CompletableFuture<String> compile() {
      return compile;
    }

    public void deliver() {
      released.complete(null);
    }

    @Override
    public void close() {
      deliver();
    }
  }

  private volatile Held held;
  private volatile boolean manualRefresh;

  public DemoSite site(Path root, LanguageServer engine) {
    var proxy =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (instance, method, args) -> {
                  if (method.getName().equals("onChange") && args[0] instanceof Runnable listener)
                    return engine.onChange(() -> {
                      if (!manualRefresh) listener.run();
                    });
                  try {
                    var result = method.invoke(engine, args);
                    if (method.getName().equals("request")
                        && "ae/scene/designCells".equals(args[0])
                        && args[1] instanceof Map<?, ?> params
                        && params.get("compile") instanceof String compile
                        && result instanceof CompletableFuture<?> reply)
                      return delay(compile, reply);
                    return result;
                  } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                  }
                });
    return new DemoSite(root, proxy, false, DemoSite.scanFiles(root));
  }

  private CompletableFuture<?> delay(String compile, CompletableFuture<?> reply) {
    var waiting = held;
    if (waiting == null) return reply;
    return reply.thenCompose(value -> {
      waiting.compile().complete(compile);
      return waiting.released.thenApply(ignored -> value);
    });
  }

  public Held hold() {
    var next = new Held();
    held = next;
    return next;
  }

  public void manualRefresh() {
    manualRefresh = true;
  }
}
