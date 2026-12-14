package org.assemblyengine.studio.demo;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.lsp.LanguageServer;

/// A recorded site whose server subscription and refresh calls can be observed by lifecycle tests.
public final class WorkspaceDisposalSite {
  private final DemoSite site;
  private final List<Runnable> activeListeners = new CopyOnWriteArrayList<>();
  private final AtomicInteger subscriptions = new AtomicInteger();
  private final AtomicInteger unsubscriptions = new AtomicInteger();
  private final AtomicInteger diagnosticReads = new AtomicInteger();
  private final AtomicInteger serverReads = new AtomicInteger();

  private WorkspaceDisposalSite(Path root) {
    var recorded = DemoSite.open(root);
    var proxy =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (instance, method, arguments) -> {
                  if (method.getName().equals("onChange")) {
                    var listener = (Runnable) arguments[0];
                    activeListeners.add(listener);
                    subscriptions.incrementAndGet();
                    return (Runnable)
                        () -> {
                          if (activeListeners.remove(listener)) unsubscriptions.incrementAndGet();
                        };
                  }
                  serverReads.incrementAndGet();
                  if (method.getName().equals("diagnostics")) diagnosticReads.incrementAndGet();
                  try {
                    return method.invoke(recorded.lsp(), arguments);
                  } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                  }
                });
    site = new DemoSite(recorded.root(), proxy, true, recorded.designFiles());
  }

  public static WorkspaceDisposalSite open(Path root) {
    return new WorkspaceDisposalSite(root);
  }

  public DemoSite site() {
    return site;
  }

  public int subscriptions() {
    return subscriptions.get();
  }

  public int unsubscriptions() {
    return unsubscriptions.get();
  }

  public int activeListeners() {
    return activeListeners.size();
  }

  public int diagnosticReads() {
    return diagnosticReads.get();
  }

  /// Every current observer, captured before disposal so tests can replay all stale callbacks.
  public List<Runnable> registeredListeners() {
    return List.copyOf(activeListeners);
  }

  /// All delegated server calls, including tool/catalog reads that do not read diagnostics.
  public int serverReads() {
    return serverReads.get();
  }
}
