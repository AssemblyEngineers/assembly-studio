package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.extension.ExtensionEdits;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

public final class ExtensionUiFixture {
  record Open(DemoSite site, WorkspaceView view) {}

  private ExtensionUiFixture() {}

  static Open open(Path temporary, Theme theme) throws Exception {
    return open(temporary, theme, (Path) null);
  }

  /// Opens the window with a test's answers to what it asks, in place of its dialogs.
  static Open open(Path temporary, Theme theme, StandIns standIns) throws Exception {
    return open(temporary, theme, null, null, standIns.prompts(), standIns.deliveries());
  }

  static Open open(Path temporary, Theme theme, Path earthworksComponent) throws Exception {
    return open(temporary, theme, earthworksComponent, null);
  }

  static Open open(Path temporary, Theme theme, Path earthworksComponent, Path engine)
      throws Exception {
    return open(
        temporary,
        theme,
        earthworksComponent,
        engine,
        WorkspacePrompts.DIALOGS,
        WorkspaceDeliveries.IMMEDIATE);
  }

  private static Open open(
      Path temporary,
      Theme theme,
      Path earthworksComponent,
      Path engine,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries)
      throws Exception {
    Path site = copySite(temporary.resolve("site"));
    if (earthworksComponent != null) {
      byte[] component = Files.readAllBytes(earthworksComponent);
      String digest =
          java.util.HexFormat.of()
              .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(component));
      Files.write(site.resolve(".ae/components/" + digest + ".jar"), component);
      var lock = Json.object(Json.read(site.resolve("ae.lock")));
      Json.object(lock.get("components")).put("earthworks", "sha256:" + digest);
      Files.writeString(site.resolve("ae.lock"), Json.encode(lock));
      Files.createDirectories(temporary.resolve("state/extension-consent"));
      Files.writeString(
          temporary.resolve("state/extension-consent/" + digest + ".decision"), "allowed\n");
    }
    Path state = temporary.resolve("state");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    if (engine != null) preferences.setEnginePath(engine);
    rememberConsent(site, state);
    return openSite(site, preferences, theme, engine, prompts, deliveries);
  }

  static Open openWorld(Path temporary, Theme theme, Path engine) throws Exception {
    var site = copySite(temporary.resolve("site"));
    return openWorldSite(site, temporary.resolve("state"), theme, engine);
  }

  static Open openWorldSite(Path site, Path state, Theme theme, Path engine) throws Exception {
    return openWorld(
        site,
        state,
        theme,
        engine,
        WorkspacePrompts.DIALOGS,
        WorkspaceDeliveries.IMMEDIATE);
  }

  static Open openWorld(Path site, Path state, Theme theme, Path engine, StandIns standIns)
      throws Exception {
    return openWorld(site, state, theme, engine, standIns.prompts(), standIns.deliveries());
  }

  private static Open openWorld(
      Path site,
      Path state,
      Theme theme,
      Path engine,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries)
      throws Exception {
    rememberConsent(site, state);
    WorldServeFixture.convert(engine, site);
    var model = DemoSite.openWorld(WorldServeFixture.scope(engine, site).inspection());
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setEnginePath(engine);
    return awaitModules(startSite(model, preferences, theme, engine, prompts, deliveries));
  }

  /// Opens a window on a site the test has prepared, which it trusts, and waits for its modules.
  static Open openSite(
      Path site, StudioPreferences preferences, Theme theme, Path engine, StandIns standIns)
      throws Exception {
    return openSite(site, preferences, theme, engine, standIns.prompts(), standIns.deliveries());
  }

  private static Open openSite(
      Path site,
      StudioPreferences preferences,
      Theme theme,
      Path engine,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries)
      throws Exception {
    return awaitModules(startSite(site, preferences, theme, engine, prompts, deliveries));
  }

  private static Open awaitModules(Open open) throws Exception {
    edt(open.view()::extensionSession).ready().get(10, TimeUnit.SECONDS);
    return open;
  }

  /// As [#openSite], without waiting for the modules, for a test that holds a question open.
  static Open startSite(Path site, StudioPreferences preferences, Theme theme, StandIns standIns)
      throws Exception {
    return startSite(site, preferences, theme, null, standIns.prompts(), standIns.deliveries());
  }

  private static Open startSite(
      Path site,
      StudioPreferences preferences,
      Theme theme,
      Path engine,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries)
      throws Exception {
    return startSite(DemoSite.openLocal(site), preferences, theme, engine, prompts, deliveries);
  }

  private static Open startSite(
      DemoSite model,
      StudioPreferences preferences,
      Theme theme,
      Path engine,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries)
      throws Exception {
    preferences.setSiteTrust(model.root(), true);
    WorkspaceView view =
        edt(() -> {
          StudioTheme.install(theme);
          var runs = new MutationRuns();
          return WorkspaceView.of(model)
              .onQuit(() -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .engine(engine == null ? WorkspaceEngine.none() : null)
              .prompts(prompts)
              .deliveries(deliveries)
              .build();
        });
    return new Open(model, view);
  }

  static Path copySite(Path site) throws Exception {
    Path source = Path.of(System.getProperty("studio.root"), "fixtures/test-extension/site");
    try (var files = Files.walk(source)) {
      for (Path file : files.toList()) {
        Path destination = site.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(destination);
        else Files.copy(file, destination);
      }
    }
    return site;
  }

  static void rememberConsent(Path site, Path state) throws Exception {
    String fingerprint =
        (String)
            Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"))
                .get("fixture.test");
    Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        state.resolve("extension-consent/" + fingerprint.substring(7) + ".decision"), "allowed\n");
  }

  static ModuleContext extra(Open open, String componentId) {
    return extra(open, componentId, open.view().extensionPresentation());
  }

  static ModuleContext extra(Open open, String componentId, ExtensionPresentation presentation) {
    var owner = open.view();
    var navigation = owner.extensionSession().loadedModules().getFirst().context();
    var jobs =
        new ExtensionJobs(
            componentId,
            open.site().lsp(),
            owner.editorPanel(),
            owner.runLog(),
            owner.proposals().previews(),
            owner::status,
            problem -> {
              if (problem != null) owner.status(problem.message());
            },
            owner.proposals()::offerJob,
            owner::refreshExtensionAvailability);
    var edits =
        new ExtensionEdits(
            componentId,
            open.site().root(),
            open.site().lsp(),
            owner.editorPanel(),
            owner.proposals(),
            owner::applyDesignEdit,
            tool -> owner.extensionHost().activeToolOwnership(componentId, tool),
            problem -> owner.status(problem.message()));
    var services =
        new ModuleContext.Services(
            componentId,
            open.site().lsp(),
            owner.editorPanel()::openDesignText,
            jobs,
            edits,
            tool -> owner.registerAuthoringTool(componentId, tool),
            owner.proposals()::registerCheckpointStore,
            owner.extensionHost()::appliedReceipt,
            owner.extensionHost()::openReceipt,
            request ->
                owner
                    .view3dPane()
                    .pickElement(
                        request.prompt(),
                        name ->
                            ExtensionWorkspace.referenceByName(name, open.site().lsp())
                                .map(request.accepts()::test)
                                .orElse(false),
                        name ->
                            ExtensionWorkspace.referenceByName(name, open.site().lsp())
                                .filter(request.accepts())
                                .ifPresentOrElse(request.picked(), request.cancelled()),
                        request.cancelled()),
            ExtensionWorkspace.shapeServices(
                owner.extensionHost(), componentId, navigation.selection(), open.site().lsp()),
            ExtensionWorkspace.hostActions(owner.extensionHost()),
            owner.extensionHost()::showQuestion,
            () -> {
              try {
                edits.close();
              } finally {
                jobs.close();
              }
            });
    var context =
        new ModuleContext(
            open.site().root(),
            navigation.selection(),
            navigation.camera(),
            services,
            problem -> owner.status(problem.message()));
    // After the site's own modules.
    presentation.mount(componentId, Integer.MAX_VALUE, context);
    return context;
  }

  public static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        Component found = named(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  static RSyntaxTextArea currentEditor(EditorPanel editor) {
    var tabs = ofType(editor, JTabbedPane.class);
    return ofType(tabs.getSelectedComponent(), RSyntaxTextArea.class);
  }

  private static <T extends Component> T ofType(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = ofType(child, type);
        if (found != null) return found;
      }
    return null;
  }

  public static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
