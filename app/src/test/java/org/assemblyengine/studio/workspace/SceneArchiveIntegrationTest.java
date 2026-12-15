package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The workspace's normal archive commands, with a synthetic saved world and texture pack.
class SceneArchiveIntegrationTest {
  private static final String SNAPSHOT =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String BLOCK_LIST =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final String ASSETS =
      "sha256:5bfeac6b3091e878888dc76a9d6ba78ac96998845f80141e872b24f561524db5";
  private static final int STONE_RGBA = 0x7D7D7DFF;
  private static final Path RESOURCES = TestEngine.projectRoot().resolve("app/src/test/resources");

  @TempDir Path temp;

  @Test
  void choosingTexturesAfterOpeningWithoutThemFeedsThePreviewAndRenderDefault() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "The pinned Engine is required");
    var root = syntheticSite();
    var archive =
        Files.copy(
            RESOURCES.resolve("org/assemblyengine/studio/view3d/scene-tiles/assets.zip"),
            temp.resolve("Synthetic textures.zip"));
    var preferences = new StudioPreferences(temp.resolve("preferences/studio.properties"));
    preferences.setSiteTrust(root, true);
    preferences.setEnginePath(engine);
    var site = DemoSite.openLocal(root);
    var session = (LanguageServerSession) site.lsp();
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(site, file -> {}, theme -> {}, null, preferences);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitResponsive(session, 30);
      session
          .setContext(Change.select(SNAPSHOT), Change.select(BLOCK_LIST))
          .get(30, TimeUnit.SECONDS);
      var untextured = awaitWorld(view, false);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.localScene().offeringAssets());
        view.localScene().chooseWith(() -> Optional.of(archive));
        view.run("scene.choose-assets");
      });
      var textured = awaitWorld(view, true);
      assertTrue(untextured.isClosed());
      assertStoneInAtlas(textured);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Optional.of(archive), view.localScene().selectedArchive());
        assertFalse(view.localScene().offeringAssets());
      });
      assertEquals(
          archive.toString(), CommandDefaults.LocalFiles.read(root, preferences).archive());
      SwingUtilities.invokeAndWait(() -> view.run("scene.clear-assets"));
      awaitWorld(view, false);
      assertTrue(textured.isClosed());
      assertEquals("", CommandDefaults.LocalFiles.read(root, preferences).archive());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertStoneInAtlas(TileStreamer streamer) {
    var atlas = streamer.atlas();
    assertEquals(ASSETS, atlas.lineage());
    var pixels = atlas.rgba().duplicate().order(ByteOrder.BIG_ENDIAN);
    assertTrue(
        IntStream.range(0, atlas.filled() * atlas.width())
            .anyMatch(pixel -> pixels.getInt(pixel * Integer.BYTES) == STONE_RGBA),
        "the synthetic stone texture reached the atlas");
  }

  private Path syntheticSite() throws IOException {
    var source = RESOURCES.resolve("contracts/plan-directory/one-box");
    var root = Files.createDirectory(temp.resolve("Synthetic site")).toRealPath();
    Files.copy(source.resolve("site.ae"), root.resolve("site.ae"));
    copyInput(source, root, "snapshots", SNAPSHOT);
    copyInput(source, root, "registry", BLOCK_LIST);
    return root;
  }

  private static void copyInput(Path source, Path root, String folder, String digest)
      throws IOException {
    var directory = Path.of(".ae", folder);
    var file = directory.resolve(digest + ".json");
    Files.createDirectories(root.resolve(directory));
    Files.copy(source.resolve(file), root.resolve(file));
  }

  private static TileStreamer awaitWorld(WorkspaceView view, boolean textured) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    do {
      var current = edt(() -> view.localScene().streamer());
      if (current.isPresent() && hasWorld(current.get(), textured)) return current.get();
      Thread.sleep(20);
    } while (System.nanoTime() < deadline);
    throw new AssertionError(
        "Timed out waiting for " + (textured ? "textured" : "untextured") + " terrain");
  }

  private static boolean hasWorld(TileStreamer streamer, boolean textured) {
    var meshes = streamer.meshes();
    if (meshes.isEmpty()) return false;
    return meshes.stream()
        .flatMapToInt(mesh -> {
          var vertices = mesh.vertices();
          return IntStream.range(0, mesh.quadCount())
              .map(quad ->
                  vertices.getShort(
                      quad * VertexLayout.BYTES_PER_QUAD + VertexLayout.OFFSET_FLAGS));
        })
        .filter(flags -> (flags & VertexLayout.FLAG_BACKSTOP) == 0)
        .anyMatch(flags -> ((flags & VertexLayout.FLAG_UNTEXTURED) == 0) == textured);
  }
}
