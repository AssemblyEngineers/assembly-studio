package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SceneSource.DesignCells;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OutlinePreviewWorkspaceTest {
  private static final Path FIXTURE =
      TestEngine.projectRoot().resolve("app/src/test/resources/contracts/plan-directory/one-box");
  private static final String SNAPSHOT =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String BLOCK_LIST =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final String WORLD = "scene.toggle-world";
  private static final String DESIGN = "scene.toggle-design";
  private static final String OUTLINES = "scene.toggle-outlines";
  private static final String NOTICE = "previewOutlineSetup";
  private static final String NO_SNAPSHOT = "Outlines only. No world snapshot selected.";
  private static final Camera CAMERA = new Camera(7.5, 5.5, 7.5, 2.5, 0.45, 26);

  @TempDir Path temporary;

  @Test
  void aCheckedDesignShowsOutlinesUntilTheSiteUsesASavedSnapshot() throws Exception {
    var root = createSite();
    var engine = TestEngine.runtime().resolve("ae");
    WorldServeFixture.convert(engine, root);
    var site = DemoSite.openWorld(WorldServeFixture.scope(engine, root).inspection());
    var session = (LanguageServerSession) site.lsp();
    var view = open(site);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitResponsive(session, 30);
      setContext(session, Change.KEEP, Change.select(BLOCK_LIST));
      awaitState(
          () ->
              session.designCurrent()
                  && new SliceSource.Extent(3, 3, 3, 11, 7, 11)
                      .equals(view.view3dPane().outlinesExtent()),
          "the checked declaration outlines",
          30);
      assertEngineHasNoDesignCells(session);
      SwingUtilities.invokeAndWait(() -> checkOutlines(view));
      awaitState(
          () -> view.elementInspector().currentMembers() != null, "the inspected outline", 30);
      ReviewScreenshotTest.shootEveryTheme("outline-preview-wide", view, new Dimension(1440, 900));
      ReviewScreenshotTest.shootEveryTheme(
          "outline-preview-compact", view, new Dimension(1100, 760));
      SwingUtilities.invokeAndWait(() -> checkUnavailableCommands(view));

      copyFixtureInput(root, ".ae-world", "snapshots", SNAPSHOT);
      setContext(session, Change.select(SNAPSHOT), Change.KEEP);
      var streamer = awaitDrawnLayers(view);
      SwingUtilities.invokeAndWait(() -> checkDrawnLayers(view, streamer));

      setContext(session, Change.CLEAR, Change.KEEP);
      awaitState(
          () -> streamer.isClosed() && view.localScene().streamer().isEmpty(),
          "the released tile scene",
          30);
      SwingUtilities.invokeAndWait(() -> {
        assertMissingLayers(view);
        assertEquals(
            NO_SNAPSHOT,
            visibleComponent(view, NOTICE).map(JLabel.class::cast).orElseThrow().getText());
        assertEquals(CAMERA, view.view3dPane().camera());
        assertEquals("bay.post", view.previewSlice().selected());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void checkOutlines(WorkspaceView view) {
    assertMissingLayers(view);
    assertTrue(view.localScene().streamer().isEmpty());
    assertEquals(
        NO_SNAPSHOT,
        visibleComponent(view, NOTICE).map(JLabel.class::cast).orElseThrow().getText());
    assertTrue(visibleComponent(view, "previewPointerCoordinates").isPresent());
    assertNull(view.unavailableReason("scene.select-at-target"));

    view.run(OUTLINES);
    assertTrue(visibleComponent(view, NOTICE).isEmpty());
    view.run(OUTLINES);
    assertTrue(visibleComponent(view, NOTICE).isPresent());
    view.run("view.inspector");
    view.reveal("bay.post");
    view.view3dPane().moveTo(CAMERA);
  }

  private static void checkUnavailableCommands(WorkspaceView view) {
    view.run(WORLD);
    view.run(DESIGN);
    assertTrue(view.localScene().worldShown());
    assertTrue(view.localScene().designShown());
  }

  private static void checkDrawnLayers(WorkspaceView view, TileStreamer streamer) {
    assertTrue(visibleComponent(view, NOTICE).isEmpty());
    assertLayer(view, WORLD, null, true);
    assertLayer(view, DESIGN, null, true);
    assertEquals(CAMERA, view.view3dPane().camera());
    assertEquals("bay.post", view.previewSlice().selected());
    assertTrue(view.localScene().selectedArchive().isEmpty(), "an archive is optional");
    view.run(WORLD);
    assertLayer(view, WORLD, null, false);
    assertTrue(streamer.meshes().isEmpty());
    assertFalse(streamer.designMeshes().isEmpty());
    view.run(DESIGN);
    assertLayer(view, DESIGN, null, false);
    assertEquals(DesignCells.NONE, streamer.designCells());
    view.run(DESIGN);
    view.run(WORLD);
    assertEquals(DesignCells.CURRENT, streamer.designCells());
    assertFalse(streamer.meshes().isEmpty());
  }

  private static void assertMissingLayers(WorkspaceView view) {
    assertLayer(view, WORLD, "No world snapshot is selected.", false);
    assertLayer(
        view, DESIGN, "Showing design blocks needs a world snapshot and block list.", false);
    assertLayer(view, OUTLINES, null, true);
  }

  private static void assertLayer(WorkspaceView view, String id, String reason, boolean selected) {
    assertEquals(reason, view.unavailableReason(id), id);
    assertEquals(selected, view.isActionSelected(id), id);
  }

  private static TileStreamer awaitDrawnLayers(WorkspaceView view) throws Exception {
    awaitState(
        () ->
            view.localScene().streamer().filter(OutlinePreviewWorkspaceTest::drawsBoth).isPresent(),
        "the engine's world and design meshes",
        30);
    return onEdt(() -> view.localScene().streamer().orElseThrow());
  }

  private static boolean drawsBoth(TileStreamer streamer) {
    return !streamer.meshes().isEmpty()
        && streamer.designCells() == DesignCells.CURRENT
        && streamer.designMeshes().stream().anyMatch(mesh -> mesh.quadCount() > 0);
  }

  private static void assertEngineHasNoDesignCells(LanguageServerSession session) {
    var client = new SceneClient(ServeChannel.inBackground(session));
    var compile = session.elementsSnapshot().orElseThrow();
    var region = new Span(new Point(0, 0, 0), new Point(15, 15, 15));
    var refusal =
        assertThrows(
            ExecutionException.class,
            () -> client.designCells(compile, region).get(30, TimeUnit.SECONDS));
    assertTrue(assertInstanceOf(ServeError.Rejected.class, refusal.getCause()).noDesign());
  }

  private static void setContext(LanguageServerSession session, Change snapshot, Change blockList)
      throws Exception {
    session.setContext(snapshot, blockList).get(30, TimeUnit.SECONDS);
  }

  private WorkspaceView open(DemoSite site) throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assertTrue(Files.isExecutable(engine), "The pinned Engine runtime is required");
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    preferences.setSiteTrust(site.root(), true);
    preferences.setEnginePath(engine);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      return WorkspaceView.of(site).changeTheme(theme -> {}).preferences(preferences).build();
    });
  }

  private Path createSite() throws IOException {
    var root = Files.createDirectory(temporary.resolve("Preview site")).toRealPath();
    Files.copy(FIXTURE.resolve("site.ae"), root.resolve("site.ae"));
    copyFixtureInput(root, ".ae", "registry", BLOCK_LIST);
    Files.writeString(
        root.resolve("platform.ae"),
        """
        cells deck {
          box = { min = [3, 7, 3] max = [11, 7, 11] }
          block = "minecraft:stone"
        }

        cells post {
          box = { min = [3, 3, 3] max = [3, 6, 3] }
          block = "minecraft:stone"
        }
        """);
    return root;
  }

  private static void copyFixtureInput(Path root, String store, String folder, String selector)
      throws IOException {
    var path = Path.of(".ae", folder, selector + ".json");
    var target = root.resolve(store).resolve(folder).resolve(path.getFileName());
    Files.createDirectories(target.getParent());
    Files.copy(FIXTURE.resolve(path), target);
  }

  private static Optional<Component> visibleComponent(Component root, String name) {
    if (!root.isVisible()) return Optional.empty();
    if (name.equals(root.getName())) return Optional.of(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var match = visibleComponent(child, name);
        if (match.isPresent()) return match;
      }
    }
    return Optional.empty();
  }
}
