package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// What the status bar says while a trusted site starts its service on its own.
class WorkspaceStartupStatusTest {
  @TempDir Path temp;

  @Test
  void aReadyEngineIsQuietAndRemovingTrustNamesTheDecision() throws Exception {
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var installed =
        StandInServe.install(
            preferences.runtimesDirectory().resolve("one"), temp, temp.resolve("received.jsonl"));
    var view = new AtomicReference<WorkspaceView>();
    var localSite = DemoSite.openLocal(site);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new MutationRuns();
      view.set(
          new WorkspaceView(
              localSite,
              ignored -> {},
              StudioTheme::switchTo,
              null,
              preferences,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              (path, session, stored, engines, parent, report) ->
                  new LanguageStartup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a trusted site is not asked"),
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report),
              WorkspaceEngine.fixed(installed)));
      // Before the service starts, the bar says so.
      assertTrue(statusText(view.get()).contains("Engine stopped"), statusText(view.get()));
    });
    try {
      await(() -> localSite.lsp().state() == LanguageServer.State.PAUSED);
      var text = onEventThread(() -> statusText(view.get()));
      assertFalse(text.contains("Engine"), text);

      SwingUtilities.invokeAndWait(() -> view.get().run("language.forget-trust"));
      var after = onEventThread(() -> statusText(view.get()));
      assertTrue(after.contains("Site not trusted"), after);
    } finally {
      SwingUtilities.invokeAndWait(() -> view.get().dispose());
    }
  }

  @Test
  void untrustedStatusShowsNamedKeyboardReachableEngineDetails() throws Exception {
    var site = Files.createDirectories(temp.resolve("untrusted")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new MutationRuns();
      var view =
          new WorkspaceView(
              DemoSite.openLocal(site),
              ignored -> {},
              StudioTheme::switchTo,
              null,
              preferences,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              (path, session, stored, engines, parent, report) ->
                  new LanguageStartup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a declined site must not prompt itself"),
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report),
              WorkspaceEngine.none());
      try {
        var engine = engineButton(view.statusBar());
        assertTrue(engine.isEnabled());
        assertTrue(engine.isFocusable());
        assertTrue(engine.getText().equals("Site not trusted"));
        assertTrue(engine.getIcon() != null);
        assertTrue("engine.details".equals(engine.getClientProperty("studio.actionId")));
        assertTrue(view.unavailableReason("language.trust") == null);
        assertTrue(view.unavailableReason("language.restart") != null);
      } finally {
        view.dispose();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aSavedFileProblemStaysInTheStatusBarUntilRetrySucceeds(Theme theme) throws Exception {
    var site = Files.createDirectories(temp.resolve("failed-site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var store = site.resolve(".ae/snapshots");
    Files.createDirectories(store);
    var rejectFirstRead = new java.util.concurrent.atomic.AtomicBoolean(true);
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var installed =
        StandInServe.install(temp.resolve("engine"), temp, temp.resolve("received.jsonl"));
    var local = DemoSite.openLocal(site);
    var view =
        onEventThread(() -> {
          StudioTheme.install(theme);
          var runs = new MutationRuns();
          return new WorkspaceView(
              local,
              ignored -> {},
              StudioTheme::switchTo,
              null,
              preferences,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              (path, session, stored, engines, parent, report) ->
                  new LanguageStartup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a trusted site is not asked"),
                      task -> {
                        if (rejectFirstRead.getAndSet(false))
                          throw new java.util.concurrent.RejectedExecutionException(
                              "Saved file read");
                        task.run();
                      },
                      SwingUtilities::invokeLater,
                      report),
              WorkspaceEngine.fixed(installed));
        });
    try {
      await(
          () -> onEventThread(() -> view.unavailableReason("language.retry-saved-files") == null));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.unavailableReason("language.problem-details") == null);
        assertTrue(statusText(view).contains("Details"));
        String failure = view.statusBar().message();
        assertTrue(failure.contains(site.getFileName().toString()), failure);
        view.statusBar().progress("Working");
        view.statusBar().progress(null);
        view.statusBar().message(null);
        assertTrue(view.statusBar().message().equals(failure));
      });
      ReviewScreenshotTest.shoot(
          "status-saved-files-failure",
          theme,
          view.statusBar(),
          new java.awt.Dimension(960, view.statusBar().getPreferredSize().height));
      var digest = "a".repeat(64);
      Files.writeString(store.resolve(digest + ".json"), "{}");
      SwingUtilities.invokeAndWait(() -> view.run("language.retry-saved-files"));
      await(() ->
          onEventThread(() ->
              view.unavailableReason("language.problem-details") != null
                  && local
                      .lsp()
                      .context()
                      .map(c -> c.snapshot() != null && digest.equals(c.snapshot().selector()))
                      .orElse(false)));
      assertTrue(onEventThread(() -> view.unavailableReason("language.retry-saved-files") != null));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static JButton engineButton(Component root) {
    if (root instanceof JButton button && "engineStatus".equals(button.getName())) return button;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = engineButton(child);
        if (found != null) return found;
      }
    return null;
  }

  private static <T> T onEventThread(java.util.function.Supplier<T> read) {
    var result = new AtomicReference<T>();
    try {
      SwingUtilities.invokeAndWait(() -> result.set(read.get()));
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
    return result.get();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) fail("Timed out waiting");
      Thread.sleep(20);
    }
  }

  /// Every piece of text in the status bar, left to right.
  private static String statusText(WorkspaceView view) {
    var text = new StringBuilder();
    collect(view.statusBar(), text);
    return text.toString();
  }

  private static void collect(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof JButton button && button.getText() != null && !button.getText().isEmpty())
      text.append(button.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }
}
