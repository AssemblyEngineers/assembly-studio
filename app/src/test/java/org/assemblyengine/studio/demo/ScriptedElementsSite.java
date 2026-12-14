package org.assemblyengine.studio.demo;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assemblyengine.studio.lsp.LanguageServer;

/// A recorded site whose engine reports the elements a test gives it, and says whether they are of
/// the design as it is now, so a test can stand in for a check that failed and left the engine's
/// last good one.
public final class ScriptedElementsSite {
  private final DemoSite site;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final LanguageServer recorded;
  private volatile List<LanguageServer.Element> added = List.of();
  private volatile boolean current = true;

  private ScriptedElementsSite(Path root) {
    recorded = DemoSite.open(root).lsp();
    var proxy =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (instance, method, arguments) -> {
                  switch (method.getName()) {
                    case "elements", "shownElements" -> {
                      if (arguments == null || arguments.length == 0) return elements();
                    }
                    case "designCurrent" -> {
                      return current;
                    }
                    case "onChange" -> {
                      if (arguments.length == 1) listeners.add((Runnable) arguments[0]);
                    }
                    default -> {}
                  }
                  try {
                    return method.invoke(recorded, arguments);
                  } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                  }
                });
    site = new DemoSite(root, proxy, true, DemoSite.open(root).designFiles());
  }

  public static ScriptedElementsSite open(Path root) {
    return new ScriptedElementsSite(root);
  }

  public DemoSite site() {
    return site;
  }

  private List<LanguageServer.Element> elements() {
    var all = new ArrayList<>(recorded.elements());
    all.addAll(added);
    return all;
  }

  /// Reports the recorded elements and `more`, from a check of the design as it is now when
  /// `current`, and tells every listener that the report changed.
  public void report(List<LanguageServer.Element> more, boolean current) {
    added = List.copyOf(more);
    this.current = current;
    for (var listener : listeners) listener.run();
  }
}
