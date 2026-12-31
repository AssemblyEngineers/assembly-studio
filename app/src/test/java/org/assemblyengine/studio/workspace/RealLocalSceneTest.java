package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.SharedEngine;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The local 3D scene against the pinned Engine, on a copy of a site with real terrain.
@SharedEngine.LargeTerrain
class RealLocalSceneTest {
  private static final Path RUNTIME = TestEngine.runtime();
  private static final Path AE = RUNTIME.resolve("ae");
  private static final Path SITE = RealTerrainFixture.localWorld();
  private static final Path ARCHIVE = RealTerrainFixture.archive();
  private static final String SNAPSHOT = "276b5a7c77be";

  @TempDir Path temp;

  @Test
  void aLocalSiteWithASnapshotAndAnArchiveDrawsRealTerrain() throws Exception {
    var site = WorldServeFixture.scope(AE, copyCapture());
    try (var session = WorldServeFixture.connect(AE, site.root())) {
      var captureExtent = selectCapture(session, site);
      var store = new AssetArchiveStore(temp.resolve("config/asset-archives/click.txt"));
      var preview = edt(() -> openPreview(site, session, store));
      try {
        preview.savedArchive().get(5, TimeUnit.SECONDS);
        assertEquals(Optional.of(ARCHIVE), store.read());

        var streamer = awaitTerrain(preview.scene());
        var camera = awaitInitialCamera(preview.pane(), session, captureExtent);
        var meshes = streamer.meshes();
        int quads = meshes.stream().mapToInt(mesh -> mesh.quadCount()).sum();
        assertTrue(quads > 0, "real quads arrived");
        System.out.printf(
            "real scene: %d meshes, %d quads, %d cached bytes, camera %s%n",
            meshes.size(), quads, streamer.cachedBytes(), camera);
        SwingUtilities.invokeAndWait(preview.scene()::close);
        assertTrue(streamer.isClosed());
      } finally {
        preview.unsubscribe().run();
        SwingUtilities.invokeAndWait(() -> {
          preview.scene().close();
          preview.pane().close();
        });
      }
    }
  }

  private Path copyCapture() throws Exception {
    RealTerrainFixture.requireLocalCapture();
    assertTrue(Files.isExecutable(AE), "Install the pinned Engine runtime at " + AE);
    assertTrue(Files.isRegularFile(ARCHIVE), RealTerrainFixture.instructions());

    // APFS copy-on-write keeps the Engine's changes under .ae-world away from the saved capture.
    var site = temp.resolve("click-site");
    var copy =
        new ProcessBuilder("cp", "-cR", SITE.toString(), site.toString()).inheritIO().start();
    assertEquals(0, copy.waitFor(), "cp -cR");
    return site;
  }

  private static SnapshotExtent selectCapture(LanguageServerSession session, SiteScope site)
      throws Exception {
    EngineWaits.awaitResponsive(session, 180);
    session
        .setContext(LanguageContext.Change.select(SNAPSHOT), LanguageContext.Change.KEEP)
        .get(120, TimeUnit.SECONDS);
    String selector = session.context().orElseThrow().snapshot().selector();
    assertTrue(selector.startsWith(SNAPSHOT), selector);
    return SnapshotExtent.read(site, selector)
        .or(() -> SnapshotExtent.extent(SnapshotExtent.readSiteBounds(site)))
        .orElseThrow();
  }

  private record Preview(
      View3dPane pane,
      LocalScene scene,
      CompletableFuture<Void> savedArchive,
      Runnable unsubscribe) {}

  private static Preview openPreview(
      SiteScope site, LanguageServerSession session, AssetArchiveStore store) {
    StudioTheme.install(Theme.DARK);
    var switching = new SwitchingScene(null);
    var pane = new View3dPane(switching, text -> {});
    var scene =
        new LocalScene(
            site,
            session,
            store,
            GameAssets.in(null),
            pane,
            switching,
            LocalScene.Streamers.over(session),
            20);
    var unsubscribe = session.onChange(() -> SwingUtilities.invokeLater(scene::reconcile));
    scene.chooseWith(() -> Optional.of(ARCHIVE));
    return new Preview(pane, scene, scene.chooseArchive(), unsubscribe);
  }

  private static TileStreamer awaitTerrain(LocalScene scene) throws Exception {
    return await(
        "real meshes",
        () -> edt(() -> scene.streamer().filter(streamer -> !streamer.meshes().isEmpty())));
  }

  private static Camera awaitInitialCamera(
      View3dPane pane, LanguageServerSession session, SnapshotExtent captureExtent)
      throws Exception {
    // The initial pose frames the admitted design, falling back to the capture.
    return await(
        "the first camera pose",
        () ->
            edt(() -> {
              var camera = pane.camera();
              var target = SnapshotExtent.design(session.elements()).orElse(captureExtent);
              if (!session.designCurrent() || camera.x() != target.centerX())
                return Optional.empty();
              assertEquals(target.centerZ(), camera.z());
              assertFalse(pane.cameraMoved());
              return Optional.of(camera);
            }));
  }

  private static <T> T await(String what, Callable<Optional<T>> observation) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
    while (true) {
      var result = observation.call();
      if (result.isPresent()) return result.orElseThrow();
      assertTrue(System.nanoTime() < deadline, "Timed out waiting for " + what);
      Thread.sleep(50);
    }
  }
}
