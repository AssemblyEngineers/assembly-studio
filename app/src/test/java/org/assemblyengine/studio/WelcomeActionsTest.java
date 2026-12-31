package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shell.NewWorldDialog;
import org.assemblyengine.studio.shell.WelcomePanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.workspace.WorkspaceFrame;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.assemblyengine.studio.workspace.setup.NewWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WelcomeActionsTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String SERVER = "file.start-from-server";
  private static final String OPEN = "file.open-site";
  private static final String OPEN_RECENT = "file.open-recent-site";
  private static final String LOCATE = "file.locate-recent-site";
  @TempDir Path temp;

  @Test
  void worldCreationReportsRetainedPathsEvenAfterCancellation() {
    var corner = new Point(0, 0, 0);
    var request =
        new NewWorld(
            temp.resolve("hall"),
            "hall",
            new Assembly("bay", "minecraft:overworld", corner, corner));
    var creation = request.creation(new Engine(temp.resolve("ae")));
    creation.cancel();
    var stopped = assertThrows(NewWorld.Cancelled.class, creation::create);
    assertNull(Screens.worldCreationFailure(stopped));
    var path = request.root().resolve("bay/assembly.ae");
    stopped.addSuppressed(new java.io.IOException("Kept " + path));
    assertTrue(Screens.worldCreationFailure(stopped).contains(path.toString()));
  }

  @Test
  void welcomeRegistersWorldCommands() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    SwingUtilities.invokeAndWait(() -> {
      var actions =
          new Screens(ROOT, preferences)
          .new WelcomeActions(null, ignored -> {}, ignored -> Optional.empty());
      assertTrue(actions.siteActions().has(NewWorldDialog.ID));
      assertEquals("Open world or site…", actions.actionName(Actions.get(OPEN)));
      assertEquals("Open recent folder", actions.actionName(Actions.get(OPEN_RECENT)));
      assertEquals(
          "New world from a server…", actions.actionName(Actions.get("file.start-from-server")));
      for (var id : List.of("file.convert-world", "file.undo-conversion", "file.recover-world"))
        assertTrue(actions.siteActions().has(id));
      assertEquals(
          "Choose an engine before creating a world.",
          actions.unavailableReason(NewWorldDialog.ID));
    });
  }

  @Test
  void personalFirstRunDoesNotInheritTheRecordedDemoFixture() throws Exception {
    var personal = new AtomicReference<WelcomePanel>();
    var recorded = new AtomicReference<WelcomePanel>();
    var opened = new ArrayList<Path>();
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      personal.set(new Screens(ROOT, preferences).welcomePanel(opened::add));
      recorded.set(new Screens(ROOT).welcomePanel(opened::add));
    });
    recorded.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(personal.get().selectedRecent());
      assertTrue(recorded.get().selectedRecent().site().demo());
      button(recorded.get(), "openRecentSite").doClick();
      assertEquals(
          List.of(ROOT.resolve("demo/sites/neotrains-east").toAbsolutePath().normalize()), opened);
    });
  }

  @Test
  void startupReopensOnlyTheLastQuitWindowsAndCanBeTurnedOff() throws Exception {
    var file = temp.resolve("preferences.properties");
    var preferences = new StudioPreferences(file);
    assertTrue(preferences.reopenSitesAtStartup());
    var first = new StudioPreferences.RecentSite(temp.resolve("site-1"), null, false);
    var second = new StudioPreferences.RecentSite(temp.resolve("site-2"), null, true);
    Files.createDirectories(first.path());
    Files.createDirectories(second.path());
    preferences.recordSuccessfulOpen(temp.resolve("closed"), Instant.now(), false, null);
    preferences.rememberOpenSites(List.of(first, second));
    preferences.flushWrites().get(5, TimeUnit.SECONDS);
    var restarted = StudioPreferences.deferred(file);
    restarted.loaded().get(5, TimeUnit.SECONDS);
    assertEquals(List.of(first, second), launch(restarted));
    restarted.setReopenSitesAtStartup(false);
    assertEquals(List.of("Welcome"), launch(new StudioPreferences(file)));
    restarted.setReopenSitesAtStartup(true);
    var exited = new CompletableFuture<Void>();
    var screens = new Screens(ROOT, restarted, () -> exited.complete(null));
    SwingUtilities.invokeAndWait(screens::requestQuit);
    exited.get(5, TimeUnit.SECONDS);
    assertEquals(List.of("Welcome"), launch(new StudioPreferences(file)));
  }

  @Test
  void missingStartupSiteShowsWelcomeWithoutOpeningAnyWorkspace() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    var present =
        new StudioPreferences.RecentSite(
            Files.createDirectory(temp.resolve("present")), null, false);
    var missing = new StudioPreferences.RecentSite(temp.resolve("moved"), null, false);
    preferences.recordSuccessfulOpen(missing.path(), Instant.now(), false, null);
    preferences.rememberOpenSites(List.of(present, missing));
    preferences.flushWrites().get(5, TimeUnit.SECONDS);

    assertEquals(List.of("Welcome"), launch(preferences));
    assertTrue(
        preferences.recentSites().stream().anyMatch(site -> site.path().equals(missing.path())));
  }

  @Test
  void startupActivationWaitsForEveryRestoredWindowAndOnlyRequestsFocusOnce() {
    var calls = new AtomicInteger();
    var focused = new AtomicBoolean();
    var showing = new AtomicBoolean(true);
    var activation =
        new Screens.StartupActivation(focused::get, showing::get, calls::incrementAndGet);

    activation.starting();
    activation.starting();
    activation.launched();
    activation.opened();
    activation.finished();
    assertEquals(0, calls.get(), "another startup window is still opening");
    activation.finished();
    assertEquals(1, calls.get(), "an unfocused restored workspace needs native activation");
    activation.launched();
    assertEquals(1, calls.get(), "later events cannot reactivate the app");

    var alreadyFocused =
        new Screens.StartupActivation(() -> true, () -> true, calls::incrementAndGet);
    alreadyFocused.starting();
    alreadyFocused.opened();
    alreadyFocused.finished();
    alreadyFocused.launched();
    assertEquals(1, calls.get(), "do not steal focus from an existing Studio window");

    var welcome = new Screens.StartupActivation(() -> false, () -> false, calls::incrementAndGet);
    welcome.launched();
    assertEquals(1, calls.get(), "Welcome or a missing site does not activate a workspace");

    var closed = new Screens.StartupActivation(() -> false, () -> false, calls::incrementAndGet);
    closed.starting();
    closed.opened();
    closed.launched();
    closed.finished();
    assertEquals(1, calls.get(), "a workspace closed during startup is not activated");
  }

  private static List<Object> launch(StudioPreferences preferences) throws Exception {
    var opened = new ArrayList<Object>();
    var completed = new AtomicReference<CompletableFuture<Void>>();
    SwingUtilities.invokeAndWait(() ->
        completed.set(
            Screens.launchSavedSites(preferences, () -> opened.add("Welcome"), opened::add)));
    completed.get().get(5, TimeUnit.SECONDS);
    return opened;
  }

  @Test
  void theServerShortcutIsBlockedWithoutAnEngineButTheLocalShortcutStillWorks() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    var selected = temp.resolve("local-site");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var opened = new ArrayList<Screens.SiteSelection>();
      var actions =
          new Screens(ROOT, preferences)
          .new WelcomeActions(null, opened::add, ignored -> Optional.of(selected));
      var target = new JPanel();
      KeyBindings.install(target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, actions);
      assertEquals(
          "Choose an engine before fetching a region from a server.",
          actions.unavailableReason(SERVER));
      assertNull(actions.unavailableReason(OPEN));
      assertNull(actions.unavailableReason("file.open-plan"));
      assertNull(actions.unavailableReason("language.choose-engine"));
      invokeShortcut(target, SERVER);
      assertTrue(opened.isEmpty());
      invokeShortcut(target, OPEN);
      assertEquals(List.of(new Screens.SiteSelection(selected, false, null)), opened);
    });
  }

  @Test
  void settingsAndEngineCommandsOpenTheSettingsWindowOnTheirPage() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var actions =
          new Screens(ROOT, preferences)
          .new WelcomeActions(null, ignored -> {}, ignored -> Optional.empty());
      var opened = new ArrayList<SettingsDialog.Page>();
      actions.configureSettings(opened::add);

      // Settings itself always opens, so a missing preferences folder is explained on the
      // Engine page rather than by a command that does nothing.
      assertNull(actions.unavailableReason("engine.settings"));
      actions.run("app.settings");
      actions.run("engine.settings");
      actions.run("language.choose-engine");

      assertEquals(
          Arrays.asList(null, SettingsDialog.Page.ENGINE, SettingsDialog.Page.ENGINE), opened);
    });
  }

  @Test
  void withoutAPreferencesFolderSettingsStillOpensAndChoosingIsExplained() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var actions =
          new Screens(ROOT).new WelcomeActions(null, ignored -> {}, ignored -> Optional.empty());
      assertNull(actions.unavailableReason("engine.settings"));
      assertEquals(
          "Studio can’t save an engine choice without its settings folder.",
          actions.unavailableReason("language.choose-engine"));
    });
  }

  @Test
  void discoveryFindsARememberedEngineFolderAndEnablesTheServerRoute() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    var folder = Files.createDirectory(temp.resolve("installation"));
    var executable = Files.writeString(folder.resolve("ae"), "#!/bin/sh\nexit 1\n");
    assertTrue(executable.toFile().setExecutable(true));
    preferences.setEnginePath(folder);
    var found = new CompletableFuture<Void>();
    var panel = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var actions =
          new Screens(ROOT, preferences)
          .new WelcomeActions(null, ignored -> {}, ignored -> Optional.empty());
      panel.set(actions.createPanel());
      assertTrue(Buttons.isBlocked((AbstractButton) button(panel.get(), "startFromServer")));
      assertEquals("Looking for the engine…", actions.unavailableReason(SERVER));
      actions.onAvailabilityChanged(() -> {
        if (actions.unavailableReason(SERVER) == null) found.complete(null);
      });
    });
    found.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(
        () -> assertTrue(button(panel.get(), "startFromServer").isEnabled()));
    // The engine is remembered in memory the moment it is found and written to disk after, so the
    // file is only read once the write queue has drained.
    preferences.flushWrites().get(5, TimeUnit.SECONDS);
    assertEquals(
        executable.toRealPath(),
        new StudioPreferences(temp.resolve("preferences.properties")).enginePath().orElseThrow());
  }

  @Test
  void locatePassesTheOldPathOnlyWhenAReplacementIsChosenAndOpenKeepsDemoMode() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    var missing = temp.resolve("missing");
    var replacement = temp.resolve("replacement");
    var demo = ROOT.resolve("demo/sites/neotrains-east").toAbsolutePath().normalize();
    var moment = Instant.parse("2026-11-18T12:00:00Z");
    preferences.recordSuccessfulOpen(demo, moment.minusSeconds(60), true, null);
    preferences.recordSuccessfulOpen(missing, moment, false, null);
    var selections = new ArrayList<Screens.SiteSelection>();
    var picked = new AtomicReference<Path>();
    var actions = new AtomicReference<Screens.WelcomeActions>();
    var panel = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      actions.set(
          new Screens(ROOT, preferences)
          .new WelcomeActions(
              null,
              selections::add,
              original -> {
                assertEquals(missing, original);
                return Optional.ofNullable(picked.get());
              }));
      panel.set(actions.get().createPanel());
    });
    panel.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(actions.get().unavailableReason(LOCATE));
      assertNotNull(actions.get().unavailableReason(OPEN_RECENT));
      MenuBars.dispatch(actions.get(), LOCATE);
      assertTrue(selections.isEmpty(), "cancelling does not change history");
      picked.set(replacement);
      MenuBars.dispatch(actions.get(), LOCATE);
      button(panel.get(), "openRecentSite").doClick();
      assertEquals(
          List.of(
              new Screens.SiteSelection(replacement, false, missing),
              new Screens.SiteSelection(demo, true, null)),
          selections);
      assertNull(actions.get().unavailableReason(OPEN_RECENT));
      assertEquals("The folder is available.", actions.get().unavailableReason(LOCATE));
    });
    assertEquals(
        missing,
        preferences.recentSites().getFirst().path(),
        "only a successfully opened replacement changes history");
  }

  @Test
  void removeOneAndRemoveAllOnlyForgetTheMissingSitesShownByTheFilter() throws Exception {
    var settings = temp.resolve("preferences.properties");
    var preferences = new StudioPreferences(settings);
    var paths =
        List.of(
            Files.createDirectory(temp.resolve("north-one")),
            temp.resolve("north-two"),
            temp.resolve("north-three"),
            temp.resolve("south"));
    var marker = Files.writeString(paths.getFirst().resolve("notes.txt"), "Keep this file");
    var openedAt = Instant.parse("2026-11-23T10:00:00Z");
    for (int i = paths.size() - 1; i >= 0; i--)
      preferences.recordSuccessfulOpen(paths.get(i), openedAt.minusSeconds(i), false, null);
    var panel = new AtomicReference<WelcomePanel>();
    var filter = new AtomicReference<JTextField>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel.set(new Screens(ROOT, preferences).welcomePanel(ignored -> {}));
    });
    panel.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      var current = panel.get();
      filter.set(WorkspaceTestSupport.component(current, JTextField.class));
      filter.get().setText("north");
      button(current, "toggleMissingSites").doClick();
      button(current, "removeMissingSite").doClick();
    });
    SwingUtilities.invokeAndWait(() -> {
      var current = panel.get();
      assertEquals(paths.subList(1, paths.size()), recentPaths(preferences));
      assertEquals(paths.subList(1, 3), current.missingSites());
      button(current, "removeMissingSites").doClick();
    });
    SwingUtilities.invokeAndWait(() -> {
      var current = panel.get();
      assertEquals(List.of(paths.getLast()), recentPaths(preferences));
      assertTrue(current.missingSites().isEmpty());
    });
    // Welcome refreshes from memory before the preferences writer replaces the file.
    preferences.flushWrites().get(5, TimeUnit.SECONDS);
    assertEquals(List.of(paths.getLast()), recentPaths(new StudioPreferences(settings)));
    SwingUtilities.invokeAndWait(() -> {
      var current = panel.get();
      filter.get().setText("");
      button(current, "removeMissingSite").doClick();
    });
    SwingUtilities.invokeAndWait(() -> {
      var current = panel.get();
      assertNotNull(button(current, "openSiteFolder"));
      assertNull(filter.get().getParent(), "the first-run screen has no recent-site filter");
      assertNull(button(current, "removeMissingSite"));
      assertNull(button(current, "toggleMissingSites"));
    });
    preferences.flushWrites().get(5, TimeUnit.SECONDS);
    assertEquals(List.of(), recentPaths(new StudioPreferences(settings)));
    assertEquals("Keep this file", Files.readString(marker));
  }

  @Test
  void reopeningAnOpenEarthworksSiteRaisesItsOriginalWindow() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var fixture = EarthworksSite.source();
    var runtime = TestEngine.earthworksRuntime();
    assertTrue(Files.isRegularFile(fixture.resolve("ae.lock")), "Build the Earthworks fixture");
    assertTrue(Files.isExecutable(runtime.resolve("ae")), "Build the pinned Earthworks runtime");
    var site =
        WorldServeFixture.convert(
            runtime.resolve("ae"),
            FixtureSite.copy(fixture, temp.resolve("earthworks"), FixtureSite::travels));
    var alias = Files.createSymbolicLink(temp.resolve("same-site"), site);
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    preferences.setEnginePath(runtime.resolve("ae"));
    preferences.setSiteTrust(site, true);
    var exited = new CompletableFuture<Void>();
    var screens = new Screens(ROOT, preferences, () -> exited.complete(null));
    var welcome = new AtomicReference<JFrame>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        welcome.set(screens.welcome());
        welcome.get().setVisible(true);
        assertNull(button(welcome.get(), "openRecentSite"));
        screens.openWorkspace(site, null);
      });
      WorldWindowTest.dismissConvertedWorld();
      awaitOnEdt(() -> openWorkspace() != null);
      var frame = openWorkspace();
      WorkspaceTestSupport.awaitLoaded((WorkspaceView) frame.getContentPane());
      awaitOnEdt(() -> button(welcome.get(), "openRecentSite") != null);
      SwingUtilities.invokeAndWait(() -> {
        button(welcome.get(), "openRecentSite").doClick();
      });
      awaitOnEdt(() -> !welcome.get().isDisplayable());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(frame, openWorkspace());
        welcome.set(screens.welcome());
        welcome.get().setVisible(true);
        screens.openWorkspace(alias, welcome.get());
      });
      awaitOnEdt(() -> !welcome.get().isDisplayable());
      SwingUtilities.invokeAndWait(() -> assertEquals(frame, openWorkspace()));
      SwingUtilities.invokeAndWait(() -> {
        welcome.set(screens.welcome());
        welcome.get().setVisible(true);
      });
      awaitOnEdt(() -> button(welcome.get(), "openRecentSite") != null);
      SwingUtilities.invokeAndWait(frame::dispose);
      frame.writerShutdown().get(10, TimeUnit.SECONDS);
      assertTrue(LiveLanguageServer.awaitSite(site, Duration.ofSeconds(10)));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(frame.isDisplayable());
        assertTrue(welcome.get().isDisplayable());
        assertEquals(List.of(site), recentPaths(preferences), "closing does not forget a site");
        welcome.get().dispose();
      });

      assertMissingOnClose(screens, preferences, site);
    } finally {
      WorldWindowTest.quit(screens, exited);
    }
  }

  private void assertMissingOnClose(Screens screens, StudioPreferences preferences, Path site)
      throws Exception {
    var welcome = new AtomicReference<JFrame>();
    // Reopen without Engine writers. A fresh Welcome finishes its initial check before the
    // move, so only the workspace's windowClosed callback can discover the missing folder.
    preferences.setSiteTrust(site, false);
    SwingUtilities.invokeAndWait(() -> screens.openWorkspace(site, null));
    awaitOnEdt(() -> openWorkspace() != null);
    var readOnly = openWorkspace();
    WorkspaceTestSupport.awaitLoaded((WorkspaceView) readOnly.getContentPane());
    SwingUtilities.invokeAndWait(() -> {
      welcome.set(screens.welcome());
      welcome.get().setVisible(true);
    });
    var panel = (WelcomePanel) welcome.get().getContentPane();
    panel.recentsReady().toCompletableFuture().get(10, TimeUnit.SECONDS);
    awaitOnEdt(() -> button(welcome.get(), "openRecentSite") != null);
    Files.move(site, temp.resolve("moved-earthworks"));
    SwingUtilities.invokeAndWait(readOnly::dispose);
    readOnly.writerShutdown().get(10, TimeUnit.SECONDS);
    assertFalse(Files.exists(site));
    awaitOnEdt(() -> button(welcome.get(), "removeMissingSite") != null);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(welcome.get().isDisplayable());
      assertEquals(List.of(site), panel.missingSites());
      assertEquals(List.of(site), recentPaths(preferences));
      assertNull(button(welcome.get(), "openRecentSite"));
    });
  }

  @Test
  void openingANewerFormatSaysThatItNeedsANewerStudio() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var folder = ConvertedWorld.convert(temp.toRealPath().resolve("hall"));
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    Files.createDirectory(folder.resolve(".ae-world"));
    Files.writeString(
        folder.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":3,\"world\":\"hall\"}");
    var engine = temp.resolve("ae");
    Files.writeString(
        engine,
        """
        #!/bin/sh
        printf '%s\n' '{"assemblies":[],"engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"invalid","operation":null,"path":"world.ae","reason":"Unsupported format","settlement":null,"world":null}'
        """);
    assertTrue(engine.toFile().setExecutable(true));
    preferences.setEnginePath(engine);
    var exited = new CompletableFuture<Void>();
    var screens = new Screens(ROOT, preferences, () -> exited.complete(null));
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var welcome = screens.welcome();
        welcome.setVisible(true);
        screens.openWorkspace(folder, welcome);
      });
      awaitOnEdt(() -> dialogSaying(NewerWorld.TITLE) != null);
      SwingUtilities.invokeAndWait(() -> {
        var dialog = dialogSaying(NewerWorld.TITLE);
        var said = text(dialog.getContentPane());
        assertTrue(said.contains(NewerWorld.TEXT), said);
        assertFalse(said.contains("site.ae"), said);
        // Details hold the folder, not the trace of an exception.
        assertTrue(said.contains(folder.toString()), said);
        assertFalse(said.contains("Exception"), said);
        assertNull(button(dialog, "problemRetry"));
        dialog.dispose();
      });
    } finally {
      SwingUtilities.invokeAndWait(screens::requestQuit);
      exited.get(10, TimeUnit.SECONDS);
    }
  }

  static JDialog dialogSaying(String words) {
    for (var window : Window.getWindows()) {
      if (window instanceof JDialog dialog
          && dialog.isShowing()
          && text(dialog.getContentPane()).contains(words)) return dialog;
    }
    return null;
  }

  static String text(Container root) {
    var said = new StringBuilder();
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label) said.append(label.getText()).append('\n');
      if (child instanceof JTextComponent area) said.append(area.getText()).append('\n');
      if (child instanceof Container container) said.append(text(container));
    }
    return said.toString();
  }

  private static List<Path> recentPaths(StudioPreferences preferences) {
    return preferences.recentSites().stream().map(StudioPreferences.RecentSite::path).toList();
  }

  static WorkspaceFrame openWorkspace() {
    var windows =
        Arrays.stream(Window.getWindows())
            .filter(WorkspaceFrame.class::isInstance)
            .filter(Window::isDisplayable)
            .toList();
    assertTrue(windows.size() <= 1, "only one window should own the site's editor");
    return windows.isEmpty() ? null : (WorkspaceFrame) windows.getFirst();
  }

  static void awaitOnEdt(BooleanSupplier condition) throws Exception {
    var done = new AtomicReference<>(false);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!done.get() && System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> done.set(condition.getAsBoolean()));
      if (!done.get()) Thread.sleep(20);
    }
    assertTrue(done.get(), "site open did not finish");
  }

  private static void invokeShortcut(JComponent target, String id) {
    var key = Actions.get(id).keyStroke();
    var binding = target.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
    assertEquals(id, binding);
    target.getActionMap().get(binding).actionPerformed(null);
  }

  static JButton button(Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button && name.equals(button.getName())) return button;
      if (child instanceof Container container) {
        var found = button(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void aConvertedRecentSiteCanBeSelectedForInspection() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    var converted = ConvertedWorld.convert(temp.resolve("hall"));
    preferences.recordSuccessfulOpen(converted, Instant.parse("2026-11-18T12:00:00Z"), false, null);
    var actions = new AtomicReference<Screens.WelcomeActions>();
    var panel = new AtomicReference<WelcomePanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      actions.set(
          new Screens(ROOT, preferences)
          .new WelcomeActions(null, selection -> {}, original -> Optional.empty()));
      panel.set(actions.get().createPanel());
    });
    panel.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(actions.get().unavailableReason(OPEN_RECENT));
      assertTrue(panel.get().selectedRecent().available());
    });
  }

  /// A refused write reaches this dialog from many places, each with its own headline and retry.
  @Test
  void aRefusedWriteIsTitledForWhatItIsAndOffersNoRetry() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    SwingUtilities.invokeLater(() -> {
      StudioTheme.install(Theme.DARK);
      ProblemDetails.show(
          null,
          "Save",
          "Studio couldn’t save roads.ae.",
          new NewerWorld.Refused().getMessage(),
          new NewerWorld.Refused().toString(),
          "file.save",
          () -> {});
    });
    awaitOnEdt(() -> dialogSaying(NewerWorld.TITLE) != null);
    SwingUtilities.invokeAndWait(() -> {
      var dialog = dialogSaying(NewerWorld.TITLE);
      var said = text(dialog.getContentPane());
      assertTrue(said.contains(NewerWorld.TEXT), said);
      assertFalse(said.contains("roads.ae"), said);
      assertNull(button(dialog, "problemRetry"));
      dialog.dispose();
    });
  }
}
