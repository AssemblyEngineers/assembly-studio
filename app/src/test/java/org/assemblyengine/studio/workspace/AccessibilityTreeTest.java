package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.AccessibleTreeProbe;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.EngineChoice;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineCheck;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.shell.WelcomePanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A screen reader walks the accessibility tree, and a component that is not showing must say
/// nothing in it. The walk covers the whole workspace, the Settings window and the welcome window
/// in their ordinary states, and fails on every text a hidden component would still speak.
class AccessibilityTreeTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Dimension WINDOW = new Dimension(1440, 900);
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theWorkspaceSaysNothingFromAHiddenComponent(Theme theme) throws Exception {
    var open = ExtensionUiFixture.open(temporary, theme);
    try {
      sized(open.view());
      WorkspaceTestSupport.awaitLoaded(open.view());
      assertSilent("workspace", open.view());
    } finally {
      SwingUtilities.invokeAndWait(open.view()::dispose);
    }
  }

  @Test
  void theWorkspaceOfARealEngineSaysNothingFromAHiddenComponent() throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to walk a real workspace");
    var site = temporary.resolve("earthworks");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var state = Files.createDirectories(temporary.resolve("earthworks-state"));
    Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        state
            .resolve("extension-consent")
            .resolve(((String) pins.get("earthworks")).substring(7) + ".decision"),
        "allowed\n");
    var model = DemoSite.openLocal(site);
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    var engine = (LanguageServerSession) model.lsp();
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    try {
      sized(view);
      WorkspaceTestSupport.awaitLoaded(view);
      assertSilent("workspace while the engine starts", view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
      while (engine.state() != LanguageServer.State.READY
          && engine.state() != LanguageServer.State.PAUSED) {
        assertTrue(
            System.nanoTime() < deadline,
            "The engine did not start: " + engine.state() + " " + engine.exit());
        Thread.sleep(50);
      }
      engine
          .setContext(
              LanguageContext.Change.select(selector(site.resolve(".ae/snapshots"))),
              LanguageContext.Change.select(selector(site.resolve(".ae/registry"))))
          .get(60, TimeUnit.SECONDS);
      while (engine.elements().stream().noneMatch(element -> element.name().equals("grade"))) {
        assertTrue(
            System.nanoTime() < deadline,
            "The engine did not publish grade: " + engine.diagnostics());
        Thread.sleep(50);
      }
      SwingUtilities.invokeAndWait(() -> view.reveal("grade"));
      Thread.sleep(500);
      assertSilent("workspace with a real engine", view);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theSettingsWindowSaysNothingFromAHiddenComponent(Theme theme) throws Exception {
    var engine = new Engine(Path.of("/opt/example/assembly/runtime-49eb097c0/ae"));
    var found = new Engine(Path.of("/opt/example/assembly/runtime-05669b400/ae"));
    var ready =
        new EngineCheck.Result(true, "Build 49eb097c0, local integration build", null, null, null);
    var problems = new ArrayList<String>();
    for (var page : SettingsDialog.Page.values()) {
      for (var choice :
          List.of(
              new Choice(engine, ready, Optional.empty()),
              new Choice(engine, ready, Optional.of(found)),
              new Choice(null, null, Optional.empty()))) {
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var panel = SettingsDialog.createPanel(new Context(), choice, () -> null, page);
          panel.addNotify();
          try {
            panel.setSize(panel.getPreferredSize());
            problems.addAll(
                everything(panel).stream().map(leak -> "Settings " + page + ": " + leak).toList());
          } finally {
            panel.removeNotify();
          }
        });
      }
    }
    assertTrue(problems.isEmpty(), String.join("\n", problems));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theWelcomeWindowSaysNothingFromAHiddenComponent(Theme theme) throws Exception {
    var site = Files.createDirectories(temporary.resolve("recent"));
    var recents = List.of(new RecentSite(site, Instant.parse("2026-11-18T12:45:24Z"), false));
    var problems = new ArrayList<String>();
    for (var history : List.of(List.<RecentSite>of(), recents)) {
      var panel = new java.util.concurrent.atomic.AtomicReference<WelcomePanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(new WelcomePanel(history, new Context()));
      });
      panel.get().recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() ->
          problems.addAll(
              everything(panel.get()).stream()
                  .map(leak -> "Welcome with " + history.size() + " recent: " + leak)
                  .toList()));
    }
    assertTrue(problems.isEmpty(), String.join("\n", problems));
  }

  private static String selector(Path directory) throws Exception {
    try (var entries = Files.list(directory)) {
      return entries
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 12);
    }
  }

  private static void sized(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(WINDOW);
      view.doLayout();
    });
  }

  /// Walks the workspace as it stands, then once more with each pane brought to the front, since a
  /// pane's own hidden states only matter while the pane is the one a screen reader is in. A
  /// control a screen reader meets has to carry a name, and a value that shows has to be readable.
  private static void assertSilent(String what, WorkspaceView view) throws Exception {
    var leaks = new ArrayList<String>(edt(() -> everything(view)));
    for (var pane : edt(() -> view.extensionPanes().panes())) {
      edt(() -> {
        view.dockHost().showPane(pane.id());
        view.doLayout();
        return null;
      });
      for (var leak : edt(() -> everything(view))) {
        leaks.add("with the " + pane.id() + " pane in front: " + leak);
      }
    }
    for (var action : edt(view::viewPaneActions)) {
      edt(() -> {
        view.run(action);
        view.doLayout();
        return null;
      });
      for (var leak : edt(() -> everything(view))) {
        leaks.add("after " + action + ": " + leak);
      }
    }
    assertTrue(leaks.isEmpty(), what + ":\n" + String.join("\n", leaks));
  }

  private static List<String> everything(Component root) {
    var found = new ArrayList<String>(AccessibleTreeProbe.leaks(root));
    found.addAll(AccessibleTreeProbe.unnamed(root));
    found.addAll(AccessibleTreeProbe.unvalued(root));
    return found;
  }

  private static final class Context implements ActionContext {
    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }

  /// An engine choice with a fixed answer, so a page shows an ordinary state without a program.
  private static final class Choice implements EngineChoice {
    private final Engine current;
    private final EngineCheck.Result result;
    private final Optional<Engine> installed;

    Choice(Engine current, EngineCheck.Result result, Optional<Engine> installed) {
      this.current = current;
      this.result = result;
      this.installed = installed;
    }

    @Override
    public Optional<Engine> current() {
      return Optional.ofNullable(current);
    }

    @Override
    public boolean searching() {
      return false;
    }

    @Override
    public void findInstalled(Consumer<Optional<Engine>> found) {
      found.accept(installed);
    }

    @Override
    public void use(Engine engine) {}

    @Override
    public void usePath(Path picked, Consumer<Optional<String>> done) {
      done.accept(Optional.of("There is no engine to change."));
    }

    @Override
    public void check(Engine engine, Consumer<EngineCheck.Result> done) {
      done.accept(result);
    }

    @Override
    public Optional<String> saveProblem() {
      return Optional.empty();
    }

    @Override
    public boolean retrySave() {
      return false;
    }

    @Override
    public Runnable onChange(Runnable listener) {
      return () -> {};
    }
  }
}
