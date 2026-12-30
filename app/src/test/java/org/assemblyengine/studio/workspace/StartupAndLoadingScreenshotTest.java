package org.assemblyengine.studio.workspace;

import java.awt.Dimension;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.engine.ServerBanners;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The slow startup and startup failure banners, plus cancelling world loading from the status bar.
class StartupAndLoadingScreenshotTest {
  private static LanguageServer server(
      LanguageServer.State state,
      boolean slow,
      Optional<String> notice,
      Optional<LanguageServer.Exit> exit) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> state;
                  case "exit" -> exit;
                  case "notice" -> notice;
                  case "refusal" -> Optional.empty();
                  case "reloads" -> List.of();
                  case "startingSlowly" -> slow;
                  case "connectionGeneration" -> 1L;
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }

  private static final ActionContext ACTIONS =
      new ActionContext() {
        public void run(String id) {}

        public String commandLine(String id) {
          return null;
        }

        public void status(String text) {}
      };

  @ParameterizedTest
  @EnumSource(Theme.class)
  void slowStartAndItsFailure(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var slow =
        new ServerBanners(
                server(LanguageServer.State.RELOADING, true, Optional.empty(), Optional.empty()),
                finding -> {},
                false,
                null,
                ACTIONS)
            .bannerFor(Path.of("site.ae"));
    ReviewScreenshotTest.shoot("engine-start-slow", theme, slow, new Dimension(900, 90));
    var failed =
        new ServerBanners(
                server(
                    LanguageServer.State.STOPPED,
                    false,
                    Optional.of("The engine didn’t finish starting."),
                    Optional.of(
                        new LanguageServer.Exit("ae serve", "/sites/example", -1, List.of()))),
                finding -> {},
                false,
                null,
                ACTIONS)
            .bannerFor(Path.of("site.ae"));
    ReviewScreenshotTest.shoot("engine-start-failed", theme, failed, new Dimension(900, 160));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theStatusBarLoadingSentenceHasCancelLoading(Theme theme) throws Exception {
    var bar = new StatusBar[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      bar[0] = new StatusBar();
      bar[0].previewHidden(true);
      bar[0].siteOpening("Still loading the world after 20 s: 56%", 56, 100);
    });
    ReviewScreenshotTest.shoot("status-loading-cancel", theme, bar[0], new Dimension(1000, 28));
  }
}
