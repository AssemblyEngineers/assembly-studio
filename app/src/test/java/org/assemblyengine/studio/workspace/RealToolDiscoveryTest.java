package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.drawing.ToolPanel;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The external builder alone sees Engine classes. Discovery uses the installed serve transport.
class RealToolDiscoveryTest {
  private static final Path RUNTIME = TestEngine.runtime();
  private static final String TOOLS = "ae/tool/list";
  private static final String RESHAPE = declaredId("tools.start", "reshape");
  private static final String TRACE = declaredId("tools.solve", "trace");
  private static final Path PIECE = Path.of("bay/piece.ae");
  @TempDir Path temp;

  @Test
  void earthworksStartsTheSelectedToolAfterOpeningACheckedDesignTab() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temp);
    var model = fixture.world();
    var view = fixture.open(Theme.DARK, model);
    var engine = (LanguageServerSession) model.lsp();
    var design = EarthworksWorkspaceFixture.WORLD_DESIGN;
    var original = Files.readString(fixture.site().resolve(design));
    try {
      view.extensionSession().ready().get(15, TimeUnit.SECONDS);
      WorkspaceTestSupport.awaitLoaded(view);
      fixture.selectWorldInputs(engine);
      EarthworksWorkspaceFixture.awaitWorldGrade(engine, 60);
      showSiteFileWithDesignClosed(view, design);
      var action =
          onEdt(() ->
              view.siteActions().actions().stream()
                  .filter(candidate -> candidate.id().startsWith("extension.earthworks.action."))
                  .filter(candidate -> candidate.name().equals("Water body"))
                  .findFirst()
                  .orElseThrow()
                  .id());
      awaitState(() -> view.unavailableReason(action) == null, "the Earthworks water tool", 20);
      SwingUtilities.invokeAndWait(() -> MenuBars.dispatch(view, action));
      awaitWaterDrawing(view, engine, action);
      assertEquals(design, onEdt(() -> view.editorPanel().currentFile()));
      assertTrue(engine.fileVersions().containsKey(design.toString()));
      SwingUtilities.invokeAndWait(() -> MenuBars.dispatch(view, "tools.cancel"));
      awaitState(() -> view.toolsForTest().session().tool() == null, "drawing cancellation", 20);
      assertEquals(original, Files.readString(fixture.site().resolve(design)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void awaitWaterDrawing(
      WorkspaceView view, LanguageServerSession engine, String action) throws Exception {
    try {
      awaitState(() -> view.ownsActiveTool("earthworks", "water"), "a bound water drawing", 10);
    } catch (AssertionError failure) {
      throw new AssertionError(
          onEdt(() -> {
            var session = view.toolsForTest().session();
            return "Earthworks drawing did not start. "
                + "Action: "
                + action
                + " ("
                + view.unavailableReason(action)
                + "). "
                + "Current file: "
                + view.editorPanel().currentFile()
                + ". "
                + "Catalog: "
                + view.unavailableReason("tools.scratch")
                + ". "
                + "Engine: "
                + engine.state()
                + ", check "
                + engine.completedDesignCheck()
                + ". "
                + "Drawing: "
                + session.tool()
                + ", "
                + session.message()
                + ", "
                + session.notice();
          }),
          failure);
    }
  }

  private static void showSiteFileWithDesignClosed(WorkspaceView view, Path design)
      throws Exception {
    var siteFile = Path.of("world.ae");
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(siteFile));
    awaitState(() -> siteFile.equals(editor.currentFile()), "the site file", 20);
    SwingUtilities.invokeAndWait(() -> {
      if (editor.selectPath(design)) {
        assertTrue(editor.closeCurrent());
        assertTrue(editor.selectPath(siteFile));
      }
      view.selectElementForTest(null);
    });
  }

  @Test
  void pinnedRuntimeRediscoversUnsavedVersionsAndRestoredDocumentsAfterRestart() throws Exception {
    var site = buildSite();
    var original = Files.readString(site.resolve(PIECE));
    try (var server = WorldServeFixture.connect(RUNTIME.resolve("ae"), site);
        var ui = new DiscoveryUi(server)) {
      openDocuments(server, site);
      long generation = server.connectionGeneration();
      ui.awaitCatalog(1, generation);
      ui.selectCurrentElement();
      ui.assertActionsAvailable();

      String changed = original;
      for (int version = 2; version <= 5; version++) {
        changed = original + "\n# Unsaved discovery version " + version + "\n";
        server.changeDocument(PIECE, changed);
        ui.awaitCatalog(version, generation);
        ui.selectCurrentElement();
        ui.assertActionsAvailable();
        assertEquals(changed, server.buffer(PIECE).orElseThrow());
      }
      var context = server.context();
      server.restart();
      // The retained document changes while shutdown and the next initialization are in flight.
      changed = original + "\n# Unsaved change during restart\n";
      server.changeDocument(PIECE, changed);
      ui.awaitCatalog(6, generation + 1);
      assertTrue(server.connectionGeneration() > generation);
      ui.selectCurrentElement();
      ui.assertActionsAvailable();
      assertEquals(
          context.map(LanguageContext::snapshot), server.context().map(LanguageContext::snapshot));
      assertEquals(
          context.map(LanguageContext::registry), server.context().map(LanguageContext::registry));
      assertEquals(changed, server.buffer(PIECE).orElseThrow());
      assertEquals(original, Files.readString(site.resolve(PIECE)));
    }
  }

  @Test
  void pinnedRuntimeRecoversDiscoveryWhenDocumentsChangeDuringStartup() throws Exception {
    var site = buildSite();
    var original = Files.readString(site.resolve(PIECE));
    try (var server = WorldServeFixture.connect(RUNTIME.resolve("ae"), site);
        var ui = new DiscoveryUi(server)) {
      server.openDocument(Path.of("world.ae"), Files.readString(site.resolve("world.ae")));
      server.openDocument(
          Path.of("bay/assembly.ae"), Files.readString(site.resolve("bay/assembly.ae")));
      server.openDocument(PIECE, original);
      String changed = original + "\n# Startup document change\n";
      server.changeDocument(PIECE, changed);
      server.openDocument(
          Path.of("bay/settings.ae"), Files.readString(site.resolve("bay/settings.ae")));
      // A refusal is timing-dependent; recovery and the latest retained versions are not.
      ui.awaitCatalog(2, server.connectionGeneration());
      ui.selectCurrentElement();
      ui.assertActionsAvailable();
      assertEquals(changed, server.buffer(PIECE).orElseThrow());
      assertEquals(original, Files.readString(site.resolve(PIECE)));
    }
  }

  private Path buildSite() throws Exception {
    var ae = RUNTIME.resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var site = temp.resolve("site");
    var log = temp.resolve("build.log");
    var fixture =
        Path.of(System.getProperty("studio.root", "..")).resolve("fixtures/test-extension");
    var build =
        new ProcessBuilder(
                "python3",
                fixture.resolve("build.py").toString(),
                "--runtime",
                RUNTIME.toString(),
                "--world",
                "--site",
                site.toString())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    try {
      assertTrue(build.waitFor(120, TimeUnit.SECONDS), "fixture build timed out");
      assertEquals(0, build.exitValue(), () -> read(log));
    } finally {
      build.destroyForcibly();
    }
    return site;
  }

  private static void openDocuments(LanguageServerSession server, Path site) throws IOException {
    for (String name : List.of("world.ae", "bay/assembly.ae", "bay/piece.ae", "bay/settings.ae"))
      server.openDocument(Path.of(name), Files.readString(site.resolve(name)));
  }

  private static String read(Path path) {
    try {
      return Files.readString(path);
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private static String declaredId(String prefix, String name) {
    return prefix
        + ".x"
        + HexFormat.of().formatHex(("fixture.test\0" + name).getBytes(StandardCharsets.UTF_8));
  }

  private record CatalogKey(long generation, Map<String, Integer> versions, String snapshot) {
    static CatalogKey of(LanguageServerSession server) {
      return new CatalogKey(
          server.connectionGeneration(),
          server.fileVersions(),
          server.elementsSnapshot().orElse(null));
    }
  }

  private record Discovery(String method, CatalogKey key, String failure) {}

  private record State(
      CatalogKey key,
      LanguageServer.State service,
      boolean stale,
      Map<String, Integer> retainedVersions,
      boolean sourcePassed,
      boolean loading,
      boolean reshape,
      String scratchReason,
      String status,
      List<Discovery> discoveries) {
    boolean available(int version, long minimumGeneration) {
      var versions =
          Map.of(
              "world.ae", 1, "bay/assembly.ae", 1, "bay/piece.ae", version, "bay/settings.ae", 1);
      return key.generation() >= minimumGeneration
          && service == LanguageServer.State.READY
          && !stale
          && sourcePassed
          && key.snapshot() != null
          && versions.equals(key.versions())
          && versions.equals(retainedVersions)
          && !loading
          && reshape
          && scratchReason == null
          && discovered(TOOLS);
    }

    private boolean discovered(String method) {
      return discoveries.stream()
          .anyMatch(d -> method.equals(d.method()) && key.equals(d.key()) && d.failure() == null);
    }
  }

  private static final class DiscoveryUi implements AutoCloseable {
    private final LanguageServerSession server;
    private final ConcurrentLinkedQueue<Discovery> discoveries = new ConcurrentLinkedQueue<>();
    private final AtomicReference<State> latest = new AtomicReference<>();
    private final ServeChannel channel;
    private final Runnable unsubscribe;
    private SiteActions actions;
    private View3dPane view;
    private ToolPanel panel;
    private ActionContext context;
    private String status;
    private Predicate<State> condition;
    private CompletableFuture<State> awaited;
    private boolean closed;

    DiscoveryUi(LanguageServerSession server) throws Exception {
      this.server = server;
      var transport = ServeChannel.over(server);
      channel =
          new ServeChannel() {
            @Override
            public CompletableFuture<Object> request(String method, Map<String, Object> params) {
              if (!TOOLS.equals(method)) return transport.request(method, params);
              var key = CatalogKey.of(server);
              return transport
                  .request(method, params)
                  .whenComplete((result, failure) -> {
                    discoveries.add(
                        new Discovery(method, key, failure == null ? null : failure.toString()));
                    SwingUtilities.invokeLater(DiscoveryUi.this::publish);
                  });
            }

            @Override
            public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
              return transport.notify(method, params, coalesceKey);
            }

            @Override
            public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
              return transport.subscribe(method, listener);
            }
          };
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        actions = new SiteActions();
        view = new View3dPane(new SwitchingScene(null), message -> status = message);
        context =
            new ActionContext() {
              @Override
              public void run(String id) {
                if (id.equals("scene.mode-3d")) view.setMode(ViewMode.SCENE);
                else if (actions.has(id)) actions.run(id);
                else DrawingTestHooks.run(panel, id);
              }

              @Override
              public String commandLine(String id) {
                return null;
              }

              @Override
              public void status(String message) {
                status = message;
                publish();
              }

              @Override
              public SiteActions siteActions() {
                return actions;
              }

              @Override
              public String unavailableReason(String id) {
                return actions.has(id)
                    ? actions.unavailableReason(id)
                    : DrawingTestHooks.unavailableReason(panel, id);
              }
            };
        panel =
            new ToolPanel(
                server,
                channel,
                actions,
                context,
                view,
                path -> server.buffer(Path.of(path)).orElse(null),
                (edit, done) -> {
                  throw new AssertionError("Discovery must not edit documents");
                });
        panel.onStateChanged(this::publish);
      });
      unsubscribe = server.onChange(() -> SwingUtilities.invokeLater(this::publish));
    }

    void awaitCatalog(int version, long minimumGeneration) throws Exception {
      var future = new CompletableFuture<State>();
      SwingUtilities.invokeAndWait(() -> {
        condition = state -> state.available(version, minimumGeneration);
        awaited = future;
        publish();
      });
      try {
        future.get(120, TimeUnit.SECONDS);
      } catch (TimeoutException failure) {
        fail(
            "Discovery did not recover for piece version " + version + ": " + latest.get(),
            failure);
      } finally {
        SwingUtilities.invokeAndWait(() -> {
          awaited = null;
          condition = null;
        });
      }
    }

    void selectCurrentElement() throws Exception {
      var position = new WorkspaceEdit.Position(0, 0);
      var members =
          new WorkspaceClient(channel).members("bay/piece.ae", position).get(120, TimeUnit.SECONDS);
      assertEquals("fixture.test", members.element().component());
      assertEquals("test_piece", members.element().kind());
      assertFalse(members.retained().stale());
      SwingUtilities.invokeAndWait(() ->
          panel.select(
              InspectorTestHooks.memberSelection(
                  new WorkspaceClient.ElementTarget("bay/piece.ae", position), members, false)));
    }

    void assertActionsAvailable() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(panel.loading());
        assertTrue(actions.has(RESHAPE));
        assertFalse(actions.has(TRACE));
        assertNull(context.unavailableReason(RESHAPE));
        assertNull(context.unavailableReason("tools.scratch"));
      });
    }

    private void publish() {
      assertTrue(SwingUtilities.isEventDispatchThread());
      if (closed || panel == null) return;
      var state =
          new State(
              CatalogKey.of(server),
              server.state(),
              server.elementsStale(),
              server.elementVersions(),
              server.completedDesignCheck().filter(LanguageServer.DesignCheck::bound).isPresent(),
              panel.loading(),
              actions.has(RESHAPE),
              context.unavailableReason("tools.scratch"),
              status,
              List.copyOf(discoveries));
      latest.set(state);
      if (awaited != null && condition.test(state)) awaited.complete(state);
    }

    @Override
    public void close() {
      unsubscribe.run();
      try {
        SwingUtilities.invokeAndWait(() -> {
          closed = true;
          panel.close();
          view.close();
          actions.close();
        });
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted while closing discovery UI", failure);
      } catch (java.lang.reflect.InvocationTargetException failure) {
        throw new AssertionError("Could not close discovery UI", failure.getCause());
      }
    }
  }
}
