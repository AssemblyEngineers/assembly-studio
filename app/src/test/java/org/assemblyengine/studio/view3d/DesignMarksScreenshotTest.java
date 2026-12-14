package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The design layer drawn over a world floor, in each theme: one square for each mark, which lie in
/// the floor's own plane as a design cell lies in a world block's, and the highlight over two of
/// them. The screenshots are for looking at; the assertions say the marks and the highlight reach
/// the screen at all.
class DesignMarksScreenshotTest {
  @TempDir Path site;

  /// A square of untextured grey, as a world cell or a design cell of a block with no texture.
  private static TestTiles.Quad square(int mark, int tint, int cellX, int cellZ, int cells) {
    return TestTiles.flat(mark, 0, -1, tint, cellX * 64, 0, cellZ * 64, cells * 64);
  }

  private TileMesh mesh(String layer, long tx, List<TestTiles.Quad> quads, AtlasBuilder atlas)
      throws IOException {
    var tile = TestTiles.read(site, TestTiles.json(layer, null, 0, tx, 0, List.of(), quads));
    return MeshBuilder.build(layer + tx, tile, atlas).mesh();
  }

  /// A scene whose highlight can change while it is drawn.
  private static final class Scene implements SceneSource {
    private final TextureAtlas atlas;
    private final List<TileMesh> world;
    private final List<TileMesh> design;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile List<TileMesh> highlight = List.of();

    Scene(TextureAtlas atlas, List<TileMesh> world, List<TileMesh> design) {
      this.atlas = atlas;
      this.world = world;
      this.design = design;
    }

    void highlight(List<TileMesh> meshes) {
      highlight = meshes;
      listeners.forEach(Runnable::run);
    }

    @Override
    public TextureAtlas atlas() {
      return atlas;
    }

    @Override
    public List<TileMesh> meshes() {
      return world;
    }

    @Override
    public List<TileMesh> designMeshes() {
      return design;
    }

    @Override
    public List<TileMesh> highlightMeshes() {
      return highlight;
    }

    @Override
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }
  }

  private static int differing(BufferedImage a, BufferedImage b) {
    int count = 0;
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) count++;
    return count;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void everyMarkAndTheHighlightReachTheScreenInEachTheme(Theme theme) throws Exception {
    var atlas = new AtlasBuilder("none", Optional.empty());
    var floor = new ArrayList<TestTiles.Quad>();
    for (int z = 0; z < 8; z++)
      for (int x = 0; x < 14; x++) floor.add(square(0, 0x6a6e74, x, z, 1));
    // Marks 1 to 5, a 2 by 2 square each, with the tints the engine gives a block of no texture, a
    // clear cell and a conflict cell.
    var marks = new ArrayList<TestTiles.Quad>();
    int[] tints = {0x9aa0a8, 0x9aa0a8, 0x9aa0a8, 0x33cc66, 0xe53935};
    for (int mark = 1; mark <= 5; mark++)
      marks.add(square(mark, tints[mark - 1], 1 + (mark - 1) * 2 + (mark > 3 ? 0 : 0), 3, 2));
    var scene =
        new Scene(
            atlas.atlas(),
            List.of(mesh("world", 0, floor, atlas)),
            List.of(mesh("design", 0, marks, atlas)));

    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(scene);
      pane[0].frameCamera(new Camera(5.5, 0, 3.5, Math.toRadians(180), Math.toRadians(60), 11));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      long drawn = pane[0].framesDrawn();
      var plain = View3dPaneTest.paint(pane[0]);
      View3dPaneTest.write(plain, "view3d-design-" + theme.name().toLowerCase(Locale.ROOT));
      assertTrue(View3dPaneTest.distinctColors(plain) > 8, "the marks are told apart by color");

      var selected =
          HighlightMesh.build(
              "selected",
              List.of(
                  new Run(1, 0, 3, 2, Role.WRITE, List.of("sel"), "minecraft:stone", false, false),
                  new Run(7, 0, 3, 2, Role.CONFLICT, List.of("sel", "other"), "", false, false)));
      scene.highlight(selected);
      View3dPaneTest.awaitFrames(pane[0], drawn + 1);
      var marked = View3dPaneTest.paint(pane[0]);
      View3dPaneTest.write(
          marked, "view3d-design-selected-" + theme.name().toLowerCase(Locale.ROOT));
      assertTrue(differing(plain, marked) > 500, "the highlight tints the cells of the element");
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }
}
