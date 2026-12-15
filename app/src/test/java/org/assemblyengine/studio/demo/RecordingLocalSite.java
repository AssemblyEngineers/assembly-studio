package org.assemblyengine.studio.demo;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;

/// A local site whose engine is a stand-in that records what Studio tells it about files, so a test
/// can see the reports a connected engine would receive.
public final class RecordingLocalSite {
  private final DemoSite site;
  private final List<String> reports = new CopyOnWriteArrayList<>();

  private RecordingLocalSite(Path directory) {
    var local = DemoSite.openLocal(directory);
    var silent = new UnavailableLanguageServer();
    var versions = new ConcurrentHashMap<String, Integer>();
    var proxy =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (instance, method, arguments) -> {
                  switch (method.getName()) {
                    case "watchedFileChanged" ->
                        reports.add("watched " + arguments[1] + " " + arguments[0]);
                    case "openDocument" -> {
                      versions.put(arguments[0].toString(), 1);
                      reports.add("open " + arguments[0] + " [" + arguments[1] + "]");
                    }
                    case "changeDocument" ->
                        versions.computeIfPresent(
                            arguments[0].toString(), (file, version) -> version + 1);
                    case "closeDocument" -> versions.remove(arguments[0].toString());
                    case "fileVersions" -> {
                      return Map.copyOf(versions);
                    }
                    default -> {}
                  }
                  try {
                    return method.invoke(silent, arguments);
                  } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                  }
                });
    site = new DemoSite(local.root(), proxy, false, local.designFiles());
  }

  public static RecordingLocalSite open(Path directory) {
    return new RecordingLocalSite(directory);
  }

  public DemoSite site() {
    return site;
  }

  /// What the engine was told, in order: `watched CREATED platform.ae` for a file event and `open
  /// platform.ae [text]` for an opened document.
  public List<String> reports() {
    return List.copyOf(reports);
  }
}
