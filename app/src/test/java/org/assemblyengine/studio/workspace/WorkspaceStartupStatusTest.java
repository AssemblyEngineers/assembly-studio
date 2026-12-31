package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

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
          WorkspaceView.of(localSite)
              .preferences(preferences)
              .mutationRuns(runs)
              .startups((path, session, stored, engines, parent, report) ->
                  EngineTestHooks.startup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a trusted site is not asked"),
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report))
              .engine(WorkspaceEngine.fixed(installed))
              .build());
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
          WorkspaceView.of(DemoSite.openLocal(site))
              .preferences(preferences)
              .mutationRuns(runs)
              .startups((path, session, stored, engines, parent, report) ->
                  EngineTestHooks.startup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a declined site must not prompt itself"),
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report))
              .engine(WorkspaceEngine.none())
              .build();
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
    var rejectFirstRead = new AtomicBoolean(true);
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var installed =
        StandInServe.install(temp.resolve("engine"), temp, temp.resolve("received.jsonl"));
    var local = DemoSite.openLocal(site);
    var view =
        onEventThread(() -> {
          StudioTheme.install(theme);
          var runs = new MutationRuns();
          return WorkspaceView.of(local)
              .preferences(preferences)
              .mutationRuns(runs)
              .startups((path, session, stored, engines, parent, report) ->
                  EngineTestHooks.startup(
                      path,
                      session,
                      stored,
                      engines,
                      (asked, reply) -> fail("a trusted site is not asked"),
                      task -> {
                        if (rejectFirstRead.getAndSet(false))
                          throw new RejectedExecutionException("Saved file read");
                        task.run();
                      },
                      SwingUtilities::invokeLater,
                      report))
              .engine(WorkspaceEngine.fixed(installed))
              .build();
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
          new Dimension(960, view.statusBar().getPreferredSize().height));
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

  @Test
  void aToolbarRefusalDeliveredAfterTheWindowClosesShowsNothing() throws Exception {
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var initial = "a".repeat(64);
    var store = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.writeString(store.resolve(initial + ".json"), "{}");
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var installed =
        StandInServe.install(temp.resolve("engine"), temp, temp.resolve("received.jsonl"));
    var local = DemoSite.openLocal(site);
    var foreground = new PausedForeground();
    var view = openWithForeground(local, preferences, WorkspaceEngine.fixed(installed), foreground);
    try {
      await(() -> uses(local.lsp(), initial));
      var laterReply =
          onEventThread(() -> {
            foreground.pause();
            view.chooseSnapshot(CommandTestHooks.stored("e".repeat(64), "snapshot", Instant.EPOCH));
            // The stand-in replies in request order, so the refusal has arrived once this has.
            return local.lsp().request("ae/elements", Map.of());
          });
      laterReply.get(10, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(view::dispose);
      SwingUtilities.invokeAndWait(foreground::resume);
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() ->
          assertFalse(
              view.statusBar().hasAction("language.problem-details"),
              "A refusal answered after the window closed must not reach its status bar"));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        foreground.resume();
        view.dispose();
      });
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aToolbarRefusalDeliveredAfterEngineReplacementDoesNotBecomeItsProblem(boolean disconnect)
      throws Exception {
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var initial = "a".repeat(64);
    var later = "b".repeat(64);
    var store = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.writeString(store.resolve(initial + ".json"), "{}");
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var installed =
        StandInServe.install(temp.resolve("engine"), temp, temp.resolve("received.jsonl"));
    var local = DemoSite.openLocal(site);
    var foreground = new PausedForeground();
    var view = openWithForeground(local, preferences, WorkspaceEngine.fixed(installed), foreground);
    try {
      await(() -> uses(local.lsp(), initial));
      var previous = local.lsp().connectionGeneration();
      var laterReply =
          onEventThread(() -> {
            foreground.pause();
            view.chooseSnapshot(CommandTestHooks.stored("e".repeat(64), "snapshot", Instant.EPOCH));
            // The stand-in replies in request order. This reply fences the refusal, while the
            // foreground queue keeps LanguageStartup from delivering it to the toolbar.
            return local.lsp().request("ae/elements", Map.of());
          });
      laterReply.get(10, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        if (disconnect) view.run("language.disconnect");
        view.run("language.restart");
      });
      await(() -> local.lsp().connectionGeneration() != previous && uses(local.lsp(), initial));

      SwingUtilities.invokeAndWait(foreground::resume);
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(
            view.unavailableReason("language.problem-details"),
            "The replaced connection's refusal must not become the Engine problem");
        assertFalse(view.statusBar().hasAction("language.problem-details"));
        view.chooseSnapshot(CommandTestHooks.stored(later, "snapshot", Instant.EPOCH));
      });
      await(() ->
          preferences.siteContext(site).map(input -> later.equals(input.snapshot())).orElse(false));
      assertTrue(uses(local.lsp(), later));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        foreground.resume();
        view.dispose();
      });
    }
  }

  private DemoSite world() throws Exception {
    var root = Files.createDirectory(temp.resolve("project")).toRealPath();
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [0,0,0] } }");
    Files.writeString(
        Files.createDirectory(root.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var origin = new WorldInspection.Point(0, 0, 0);
    return DemoSite.openWorld(
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", origin, origin),
            new WorldInspection.Pending(
                ".ae-world/ownership/pending.json", "index", "ae world settle")));
  }

  @Test
  void invalidHeadersNeverReachDiskEvenAfterAnApprovedOverwrite() throws Exception {
    var site = world();
    var root = site.root();
    var header = Path.of("world.ae");
    var document = StudioDocument.openWorld(site, header);
    var original = document.text();
    for (var candidate :
        java.util.List.of(
            "world other { format = 2 language = 1 }",
            "world hall { format = 3 language = 1 }",
            "world hall { format = 2 language = 1 uses = [\"a\",\"a\"] }",
            "world hall { format = 2 language = 1 } world hall {}")) {
      document.setText(candidate);
      assertThrows(IOException.class, document::save);
      assertEquals(original, Files.readString(root.resolve(header)));
    }
    Files.writeString(root.resolve(header), original + "\n");
    document.setText(original + "# valid candidate\n");
    var approved = document.trySave().orElseThrow();
    document.setText("world other { format = 2 language = 1 }");
    assertThrows(IOException.class, () -> document.tryOverwrite(approved));
    assertEquals(original + "\n", Files.readString(root.resolve(header)));
    var assembly = Path.of("bay", "assembly.ae");
    var local = StudioDocument.openWorld(site, assembly);
    var before = local.text();
    for (var candidate :
        java.util.List.of(
            before.replace("assembly bay", "assembly other"),
            before.replace("minecraft:overworld", "invalid"),
            before.replace("min = [0,0,0]", "min = [1,0,0]"),
            before.replace("max = [0,0,0]", "max = [0,0]"))) {
      local.setText(candidate);
      assertThrows(IOException.class, local::save);
      assertEquals(before, Files.readString(root.resolve(assembly)));
    }
    var changed = before.replace("minecraft:overworld", "minecraft:the_nether");
    local.setText(changed);
    assertEquals(StudioDocument.SaveResult.SAVED, local.save());
    Files.createDirectories(root.resolve(".ae-world/history/entries/r-000000000001"));
    local.setText(before);
    assertThrows(IOException.class, local::save);
    assertEquals(changed, Files.readString(root.resolve(assembly)));
    local.setText(changed + "\n");
    assertEquals(StudioDocument.SaveResult.SAVED, local.save());
  }

  @Test
  void inspectedDocumentsKeepTheirScopeAcrossSavesAndReloads() throws Exception {
    var site = world();
    var root = site.root();
    var design = Path.of("bay", "floor.ae");
    Files.writeString(root.resolve(design), "before");
    site = DemoSite.openWorld(site.world().orElseThrow());
    for (var file : site.documentFiles()) {
      var document = StudioDocument.openWorld(site, file);
      var text = document.text() + "\n";
      document.setText(text);
      assertEquals(StudioDocument.SaveResult.SAVED, document.save());
      assertEquals(text, Files.readString(root.resolve(file)));
    }
    var inspected = site;
    for (var file :
        java.util.List.of("bay/../world.ae", ".ae-world/format.json", "bay/data/solved/input.ae")) {
      assertThrows(IOException.class, () -> StudioDocument.openWorld(inspected, Path.of(file)));
    }
    assertThrows(IOException.class, () -> StudioDocument.openInSite(root, design));
    var document = StudioDocument.openWorld(site, design);
    document.setText("unsafe");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"other\"}");
    assertThrows(IOException.class, document::save);
    assertThrows(IOException.class, document::readReload);
    assertEquals("before\n", Files.readString(root.resolve(design)));
  }

  @Test
  void withoutCheckpointsNoManualStartCanLaunchAnInspectedWorld() throws Exception {
    var local = world();
    var installed =
        StandInServe.install(temp.resolve("engine"), temp, temp.resolve("received.jsonl"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = WorkspaceView.of(local).engine(WorkspaceEngine.fixed(installed)).build();
      try {
        var reason = view.proposals().restoreReason();
        assertTrue(reason.contains("no folder for checkpoints"));
        var rename = "Renaming elements isn’t available in a world yet.";
        assertEquals(rename, view.unavailableReason(ElementRenameWorkflow.ACTION));
        view.run(ElementRenameWorkflow.ACTION);
        assertEquals(rename, view.statusBar().message());
        for (var id :
            java.util.List.of("language.start", "language.restart", "checkpoint.recover")) {
          assertEquals(reason, view.unavailableReason(id));
          view.run(id);
        }
        var panel = view.engineConnection();
        try {
          for (var id : java.util.List.of("language.start", "language.trust")) {
            var button = actionButton(panel, id);
            assertNotNull(button);
            assertFalse(Buttons.acts(button));
            assertEquals(reason, button.getToolTipText());
            button.doClick(0);
          }
          assertFalse(((LanguageServerSession) local.lsp()).connected());
        } finally {
          EngineTestHooks.close(panel);
        }
      } finally {
        view.dispose();
      }
    });
  }

  private static JButton actionButton(Component component, String id) {
    if (component instanceof JButton button
        && id.equals(button.getClientProperty("studio.actionId"))) return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var button = actionButton(child, id);
        if (button != null) return button;
      }
    return null;
  }

  private static String visibleStartMessage(Component component) {
    if (!component.isVisible()) return null;
    if (component instanceof JTextArea text && "languageEngineStartReason".equals(text.getName()))
      return text.getText();
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var message = visibleStartMessage(child);
        if (message != null) return message;
      }
    return null;
  }

  @Test
  void failedWorldOpenCannotRecoverAndDispatchRechecksSettlement() throws Exception {
    var local = world();
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(local.root(), true);
    // The declaration changed between inspection and opening the checkpoint.
    Files.writeString(
        local.root().resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"other\"}");
    var view =
        openWithForeground(local, preferences, WorkspaceEngine.none(), SwingUtilities::invokeLater);
    try {
      await(() ->
          onEventThread(() -> {
            var reason = view.proposals().restoreReason();
            return reason != null && reason.contains("unavailable");
          }));
      SwingUtilities.invokeAndWait(() -> {
        var reason = view.proposals().restoreReason();
        assertEquals(reason, view.proposals().unavailableReason("checkpoint.recover"));
        view.proposals().run("checkpoint.recover");
        assertEquals(reason, view.unavailableReason("language.trust"));
        view.run("language.trust");
        assertEquals(reason, view.statusBar().message());
        assertStartReason(view, reason);
        for (var id : java.util.List.of("server.rollback", "server.apply", "plan.again")) {
          var settlement = view.unavailableReason(id);
          assertTrue(settlement.contains("ae world settle"));
          view.run(id);
          assertEquals(settlement, view.statusBar().message());
        }
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aRecoveredWorldWithoutAnEngineOffersEngineSelection() throws Exception {
    var local = world();
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(local.root(), true);
    var view =
        openWithForeground(local, preferences, WorkspaceEngine.none(), SwingUtilities::invokeLater);
    try {
      await(() -> onEventThread(() -> view.proposals().restoreReason() == null));
      SwingUtilities.invokeAndWait(() -> assertStartReason(view, "Choose an engine in Settings."));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertStartReason(WorkspaceView view, String reason) {
    var panel = view.engineConnection();
    try {
      var start = actionButton(panel, "language.start");
      assertNotNull(start);
      assertFalse(Buttons.acts(start));
      assertEquals(reason, start.getToolTipText());
      assertEquals(reason, visibleStartMessage(panel));
    } finally {
      EngineTestHooks.close(panel);
    }
  }

  private static WorkspaceView openWithForeground(
      DemoSite local, StudioPreferences preferences, WorkspaceEngine engines, Executor foreground) {
    return onEventThread(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new MutationRuns();
      return WorkspaceView.of(local)
          .preferences(preferences)
          .mutationRuns(runs)
          .startups((path, session, stored, chosen, parent, report) ->
              EngineTestHooks.startup(
                  path,
                  session,
                  stored,
                  chosen,
                  (asked, reply) -> fail("a trusted site is not asked"),
                  Runnable::run,
                  foreground,
                  report))
          .engine(engines)
          .build();
    });
  }

  private static boolean uses(LanguageServer language, String digest) {
    return language
        .context()
        .map(context -> context.snapshot())
        .map(snapshot -> digest.equals(snapshot.selector()))
        .orElse(false);
  }

  private static final class PausedForeground implements Executor {
    private final Queue<Runnable> held = new ArrayDeque<>();
    private boolean paused;

    synchronized void pause() {
      paused = true;
    }

    synchronized void resume() {
      paused = false;
      held.forEach(SwingUtilities::invokeLater);
      held.clear();
    }

    @Override
    public synchronized void execute(Runnable task) {
      if (paused) held.add(task);
      else SwingUtilities.invokeLater(task);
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

  private static <T> T onEventThread(Supplier<T> read) {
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
