package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The local 3D scene against the pinned Engine, on a copy of a site with real terrain.
class RealLocalSceneTest {
  private static final Path RUNTIME = TestEngine.runtime();
  private static final Path AE = RUNTIME.resolve("ae");
  private static final Path SITE = RealTerrainFixture.localSite();
  private static final Path ARCHIVE = RealTerrainFixture.archive();
  private static final String SNAPSHOT = "276b5a7c77be";

  @TempDir Path temp;

  @Test
  void aLocalSiteWithASnapshotAndAnArchiveDrawsRealTerrain() throws Exception {
    RealTerrainFixture.requireLocalCapture();
    assertTrue(Files.isExecutable(AE), "Install the pinned Engine runtime at " + AE);
    assertTrue(Files.isRegularFile(ARCHIVE), RealTerrainFixture.instructions());

    // A clone of the site, so the engine's writes under `.ae` never touch the original. The site is
    // 323 MB, and `cp -cR` makes it with copy-on-write on APFS.
    var site = temp.resolve("click-site");
    var copy =
        new ProcessBuilder("cp", "-cR", SITE.toString(), site.toString()).inheritIO().start();
    assertEquals(0, copy.waitFor(), "cp -cR");

    var session = new LanguageServerSession();
    var pane = new AtomicReference<View3dPane>();
    var scene = new AtomicReference<LocalScene>();
    var unsubscribe =
        session.onChange(() ->
            SwingUtilities.invokeLater(() -> {
              if (scene.get() != null) scene.get().reconcile();
            }));
    try {
      session.connect(List.of(AE.toString(), "serve"), site);
      await(() ->
          session.state() == LanguageServer.State.READY
              || session.state() == LanguageServer.State.PAUSED);
      session
          .setContext(LanguageContext.Change.select(SNAPSHOT), LanguageContext.Change.KEEP)
          .get(120, TimeUnit.SECONDS);
      assertTrue(session.context().orElseThrow().snapshot().selector().startsWith(SNAPSHOT));
      var captureExtent =
          SnapshotExtent.initial(site, session.context().orElseThrow().snapshot().selector())
              .orElseThrow();

      var store = new AssetArchiveStore(temp.resolve("config/asset-archives/click.txt"));
      var savedArchive = new AtomicReference<CompletableFuture<Void>>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var switching = new SwitchingScene(null);
        pane.set(new View3dPane(switching, text -> {}));
        var local =
            new LocalScene(
                site,
                session,
                store,
                pane.get(),
                switching,
                LocalScene.Streamers.over(session),
                20);
        local.chooseWith(() -> Optional.of(ARCHIVE));
        savedArchive.set(local.chooseArchive());
        scene.set(local);
      });
      savedArchive.get().get(5, TimeUnit.SECONDS);
      assertEquals(Optional.of(ARCHIVE), store.read());

      // The first pose frames the admitted design, or the captured area when there is no design.
      var made = new AtomicReference<TileStreamer>();
      await(() -> {
        SwingUtilities.invokeAndWait(() -> made.set(scene.get().streamer().orElse(null)));
        return made.get() != null && !made.get().meshes().isEmpty();
      });
      var streamer = made.get();
      var camera = new AtomicReference<org.assemblyengine.studio.view3d.Camera>();
      var target = new AtomicReference<SnapshotExtent>();
      await(() -> {
        SwingUtilities.invokeAndWait(() -> camera.set(pane.get().camera()));
        SwingUtilities.invokeAndWait(
            () -> target.set(SnapshotExtent.design(session.elements()).orElse(captureExtent)));
        return session.designCurrent() && camera.get().x() == target.get().centerX();
      });
      assertEquals(target.get().centerZ(), camera.get().z());
      assertFalse(pane.get().cameraMoved());
      var meshes = streamer.meshes();
      assertTrue(meshes.stream().mapToInt(m -> m.quadCount()).sum() > 0, "real quads arrived");
      System.out.printf(
          "real scene: %d meshes, %d quads, %d cached bytes, camera %s%n",
          meshes.size(),
          meshes.stream().mapToInt(m -> m.quadCount()).sum(),
          streamer.cachedBytes(),
          camera.get());
      SwingUtilities.invokeAndWait(scene.get()::close);
      assertTrue(streamer.isClosed());
    } finally {
      unsubscribe.run();
      SwingUtilities.invokeAndWait(() -> {
        if (scene.get() != null) scene.get().close();
        if (pane.get() != null) pane.get().close();
      });
      session.close();
    }
  }

  private static void await(Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
    while (!condition.holds()) {
      if (System.nanoTime() > deadline) throw new AssertionError("The condition never held.");
      Thread.sleep(50);
    }
  }

  @FunctionalInterface
  private interface Condition {
    boolean holds() throws Exception;
  }
}
