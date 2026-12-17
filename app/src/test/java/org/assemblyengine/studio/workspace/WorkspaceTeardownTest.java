package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A closing window releases its parts in a fixed order, and the language session goes last.
class WorkspaceTeardownTest {
  @TempDir Path site;

  /// Everything that reads the design, plan requests among them, stops before the session closes,
  /// so no part of a closed window hears from it again.
  @Test
  void theLanguageSessionClosesLastAndOnce() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var listeners = new CopyOnWriteArrayList<Runnable>();
    var closes = new ArrayList<Integer>();
    var unavailable = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "onChange", "onDesignChange" -> {
                        var listener = (Runnable) args[0];
                        listeners.add(listener);
                        yield (Runnable) () -> listeners.remove(listener);
                      }
                      case "close" -> {
                        closes.add(listeners.size());
                        yield null;
                      }
                      default -> method.invoke(unavailable, args);
                    });
    var root = site.toRealPath();
    var view = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view.set(
          new WorkspaceView(
              DemoSiteFixture.localWithFakeLanguage(root, language, List.of(Path.of("site.ae")))));
    });
    WorkspaceTestSupport.awaitLoaded(view.get());
    assertTrue(!listeners.isEmpty(), "the window listens to the session");

    SwingUtilities.invokeAndWait(view.get()::dispose);
    SwingUtilities.invokeAndWait(view.get()::dispose);

    assertEquals(List.of(0), closes, "closed once, with no listener left");
    assertEquals(
        List.of(
            "stop new work",
            "stop reading the site",
            "retire extensions",
            "close panes while their content is still there",
            "close command windows and runs",
            "release rendering",
            "release the design session"),
        view.get().teardownOrder());
  }

  /// A window whose construction stops partway releases what it had already opened, the language
  /// session among it, and reports the failure that stopped it.
  @Test
  void aWindowThatFailsToOpenReleasesWhatItBuilt() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var closes = new ArrayList<String>();
    var unavailable = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      // The window subscribes to the session late in its construction.
                      case "onChange" -> throw new IllegalStateException("subscription refused");
                      case "close" -> {
                        closes.add("language");
                        yield null;
                      }
                      default -> method.invoke(unavailable, args);
                    });
    var root = site.toRealPath();
    var failure = new AtomicReference<Throwable>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try {
        new WorkspaceView(
            DemoSiteFixture.localWithFakeLanguage(root, language, List.of(Path.of("site.ae"))));
      } catch (RuntimeException expected) {
        failure.set(expected);
      }
    });
    assertEquals("subscription refused", rootCause(failure.get()).getMessage());
    assertEquals(List.of("language"), closes);
  }

  private static Throwable rootCause(Throwable failure) {
    while (failure.getCause() != null) failure = failure.getCause();
    return failure;
  }
}
