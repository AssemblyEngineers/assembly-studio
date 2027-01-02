package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.site.SiteMemory;

/// Gives each scenario its own site and consent while using the pinned engine with local inputs.
record EarthworksWorkspaceFixture(EarthworksSite fixture, StudioPreferences preferences) {
  static final Path DESIGN = Path.of("grade.ae");
  static final Path WORLD_DESIGN = Path.of("bay").resolve(DESIGN);

  static EarthworksWorkspaceFixture copy(Path temporary) throws IOException {
    return copyTo(temporary.resolve("site"), temporary.resolve("state"));
  }

  static EarthworksWorkspaceFixture copyTo(Path site, Path state) throws IOException {
    var fixture = EarthworksSite.copyAsBuiltTo(site);
    return new EarthworksWorkspaceFixture(fixture, fixture.preferences(state));
  }

  /// A `site.ae` folder, for a test that converts it itself or needs what only a site holds.
  static EarthworksWorkspaceFixture copySite(Path temporary) throws IOException {
    return copySite(temporary.resolve("site"), temporary.resolve("state"));
  }

  static EarthworksWorkspaceFixture copySite(Path site, Path state) throws IOException {
    var fixture = EarthworksSite.copyTo(site);
    return new EarthworksWorkspaceFixture(fixture, fixture.preferences(state));
  }

  /// Restore a world whose conversion notice was seen in the previous session.
  static StudioPreferences restoredPreferences(Path temporary) throws Exception {
    var fixture = EarthworksSite.copyRequiredAsBuiltTo(temporary.resolve("site"));
    var state = temporary.resolve("state");
    var preferences = fixture.preferences(state);
    var root = fixture.site();
    if (Files.exists(root.resolve("site.ae"))) WorldServeFixture.convert(fixture.engine(), root);
    var scope = WorldServeFixture.scope(fixture.engine(), root);
    SiteMemory.prepare(preferences.siteStatesDirectory(), scope)
        .store()
        .rememberConversionNotice(scope.inspection().format());
    preferences.rememberOpenSites(List.of(new StudioPreferences.RecentSite(root, null, false)));
    preferences.flushWrites().get(5, TimeUnit.SECONDS);
    return StudioPreferences.deferred(state.resolve("preferences.properties"));
  }

  /// Nothing is solved yet. A setup edit finds its file with `FixtureSite.inAssembly`, since an
  /// older fixture is a site until `world` converts it.
  static EarthworksWorkspaceFixture copyUnsolved(Path temporary) throws IOException {
    var fixture =
        EarthworksSite.copyAsBuiltTo(temporary.resolve("site"), EarthworksSite.Contents.UNSOLVED);
    return new EarthworksWorkspaceFixture(fixture, fixture.preferences(temporary.resolve("state")));
  }

  /// The same site, opened as it is by the last Engine that serves one.
  EarthworksWorkspaceFixture withOldSiteEngine() throws IOException {
    var old = fixture.withOldSiteEngine();
    preferences.setEnginePath(old.engine());
    return new EarthworksWorkspaceFixture(old, preferences);
  }

  /// Apply any changes to the fixture before opening. Reopening the same world only inspects it.
  DemoSite world() throws IOException {
    return world(fixture);
  }

  static DemoSite world(EarthworksSite fixture) throws IOException {
    var root = fixture.site();
    if (Files.exists(root.resolve("site.ae"))) WorldServeFixture.convert(fixture.engine(), root);
    return DemoSite.openWorld(WorldServeFixture.scope(fixture.engine(), root).inspection());
  }

  void connect(LanguageServerSession session) throws IOException {
    WorldServeFixture.scope(executable(), site()).connect(session, Engine.of(executable()));
  }

  Path site() {
    return fixture.site();
  }

  Path executable() {
    return fixture.engine();
  }

  WorkspaceView open(Theme theme, DemoSite model) throws Exception {
    return open(theme, model, executable(), new SessionOperations());
  }

  WorkspaceView open(Theme theme, DemoSite model, Path launcher, SessionOperations operations)
      throws Exception {
    if (!launcher.equals(executable())) preferences.setEnginePath(launcher);
    return onEdt(() -> {
      StudioTheme.install(theme);
      var runs = new MutationRuns();
      return WorkspaceView.of(model)
          .changeTheme(changedTheme -> {})
          .preferences(preferences)
          .mutationRuns(runs)
          .operations(operations)
          .build();
    });
  }

  /// Opens the window with a test's answers to what it asks, in place of its dialogs.
  WorkspaceView open(
      Theme theme, DemoSite model, Path launcher, SessionOperations operations, StandIns standIns)
      throws Exception {
    if (!launcher.equals(executable())) preferences.setEnginePath(launcher);
    return onEdt(() -> {
      StudioTheme.install(theme);
      var runs = new MutationRuns();
      return WorkspaceView.of(model)
          .changeTheme(changedTheme -> {})
          .preferences(preferences)
          .mutationRuns(runs)
          .operations(operations)
          .prompts(standIns.prompts())
          .deliveries(standIns.deliveries())
          .build();
    });
  }

  void selectStoredInputs(LanguageServerSession engine) throws Exception {
    EngineWaits.awaitResponsive(engine, 60);
    savedInputs().select(engine);
  }

  void selectWorldInputs(LanguageServerSession engine) throws Exception {
    EngineWaits.awaitResponsive(engine, 60);
    worldInputs().select(engine);
  }

  static void awaitGrade(LanguageServerSession engine, int timeoutSeconds)
      throws InterruptedException {
    awaitElement(engine, "grade", timeoutSeconds);
  }

  static void awaitWorldGrade(LanguageServerSession engine, int timeoutSeconds)
      throws InterruptedException {
    awaitElement(engine, "bay.grade", timeoutSeconds);
  }

  private static void awaitElement(LanguageServerSession engine, String name, int timeoutSeconds)
      throws InterruptedException {
    EngineWaits.await(
        engine,
        () -> engine.elements().stream().anyMatch(element -> element.name().equals(name)),
        Duration.ofSeconds(timeoutSeconds),
        () -> "The engine did not publish " + name);
  }

  void editDesign(UnaryOperator<String> edit) throws IOException {
    var design = FixtureSite.inAssembly(site(), DESIGN.toString());
    Files.writeString(design, edit.apply(Files.readString(design)));
  }

  Inputs savedInputs() throws IOException {
    return inputs(".ae");
  }

  Inputs worldInputs() throws IOException {
    return inputs(".ae-world");
  }

  private Inputs inputs(String store) throws IOException {
    return new Inputs(
        EarthworksSite.selector(site().resolve(store).resolve("snapshots")),
        EarthworksSite.selector(site().resolve(store).resolve("registry")));
  }

  static String selector(Path file) {
    return file.getFileName().toString().substring(0, 12);
  }

  record Inputs(String snapshot, String registry) {
    void select(LanguageServerSession engine) throws Exception {
      try {
        engine
            .setContext(
                LanguageContext.Change.select(snapshot), LanguageContext.Change.select(registry))
            .get(60, TimeUnit.SECONDS);
      } catch (ExecutionException rejected) {
        if (rejected.getCause() instanceof ServeRefusal reason)
          throw new AssertionError(reason.details(), rejected);
        throw rejected;
      }
    }
  }
}
