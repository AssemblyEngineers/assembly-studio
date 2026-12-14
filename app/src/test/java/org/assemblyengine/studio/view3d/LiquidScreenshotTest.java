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
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.TestTiles.Quad;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A pond of water over a checkered stone floor, with a stone pillar standing in it, drawn by the
/// real renderer in each theme. The floor and the pillar's foot must show through the water, the
/// pillar's top must stand clear of it, and the design layer and the see-through sphere must still
/// draw over and through it. The screenshots are for looking at; the assertions say the water is
/// drawn and does not hide what is under it.
class LiquidScreenshotTest {
  private static final int WATER_TINT = 0x3F76E4;
  // Texture indexes, in the ascending order a tile lists them.
  private static final int FLAT = 0;
  private static final int STONE = 1;
  private static final int WATER = 2;
  private static final int UNITS = 64;
  // The height of a water source, which is what the pond is.
  private static final int SURFACE = 57;

  @TempDir Path site;

  /// A scene whose design layer can change while it is drawn.
  private static final class Scene implements SceneSource {
    private final TextureAtlas atlas;
    private final List<TileMesh> world;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile List<TileMesh> design = List.of();

    Scene(TextureAtlas atlas, List<TileMesh> world) {
      this.atlas = atlas;
      this.world = world;
    }

    void design(List<TileMesh> meshes) {
      design = meshes;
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
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }
  }

  private static BufferedImage texture(int argbA, int argbB) {
    var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
    for (int y = 0; y < 16; y++)
      for (int x = 0; x < 16; x++) image.setRGB(x, y, ((x / 4 + y / 4) % 2 == 0) ? argbA : argbB);
    return image;
  }

  private Path archive() throws IOException {
    var zip = site.resolve("assets.zip");
    TestTiles.archive(
        zip,
        java.util.Map.of(
            "assets/minecraft/textures/block/flat_stone.png",
            texture(0xFF7D7D7D, 0xFF7D7D7D),
            "assets/minecraft/textures/block/stone.png",
            texture(0xFF8C8C8C, 0xFF3C3C3C),
            // As the game's water: a gray-blue texture the biome tint multiplies, at an alpha of
            // 160, which is in the band an alpha test would call opaque.
            "assets/minecraft/textures/block/water_still.png",
            texture(0xA0D0D8F0, 0xA0B8C0E0)));
    return zip;
  }

  private static Quad wallAlongX(int x0, int x1, int z, int top) {
    return new Quad(
        0,
        1,
        WATER,
        WATER_TINT,
        1,
        new int[] {x0, top, z, 0, 0, x0, 0, z, 0, 1024, x1, 0, z, 1024, 1024, x1, top, z, 1024, 0});
  }

  private static Quad wallAlongZ(int x, int z0, int z1, int top) {
    return new Quad(
        0,
        1,
        WATER,
        WATER_TINT,
        1,
        new int[] {x, top, z0, 0, 0, x, 0, z0, 0, 1024, x, 0, z1, 1024, 1024, x, top, z1, 1024, 0});
  }

  private static Quad stoneWallAlongX(int x0, int x1, int z, int top) {
    return new Quad(
        0,
        1,
        STONE,
        -1,
        new int[] {x0, top, z, 0, 0, x0, 0, z, 0, 1024, x1, 0, z, 1024, 1024, x1, top, z, 1024, 0});
  }

  private static Quad stoneWallAlongZ(int x, int z0, int z1, int top) {
    return new Quad(
        0,
        1,
        STONE,
        -1,
        new int[] {x, top, z0, 0, 0, x, 0, z0, 0, 1024, x, 0, z1, 1024, 1024, x, top, z1, 1024, 0});
  }

  /// The floor, the pillar and, when `water`, the pond. `flatFloor` swaps the checkers for one
  /// gray, so a render can tell whether the floor shows through the water.
  private TileMesh world(AtlasBuilder atlas, boolean water, boolean flatFloor) throws IOException {
    var quads = new ArrayList<Quad>();
    int floor = flatFloor ? FLAT : STONE;
    for (int z = 0; z < 8; z++)
      for (int x = 0; x < 14; x++)
        quads.add(TestTiles.flat(0, 1, floor, -1, x * UNITS, 0, z * UNITS, UNITS));
    // The pillar in cell (6, 3), two blocks tall.
    int px = 6 * UNITS;
    int pz = 3 * UNITS;
    quads.add(TestTiles.flat(0, 1, STONE, -1, px, 2 * UNITS, pz, UNITS));
    quads.add(stoneWallAlongX(px, px + UNITS, pz, 2 * UNITS));
    quads.add(stoneWallAlongX(px, px + UNITS, pz + UNITS, 2 * UNITS));
    quads.add(stoneWallAlongZ(px, pz, pz + UNITS, 2 * UNITS));
    quads.add(stoneWallAlongZ(px + UNITS, pz, pz + UNITS, 2 * UNITS));
    if (water) {
      // Cells 3 to 9 by 2 to 5, but for the pillar's.
      for (int z = 2; z <= 5; z++)
        for (int x = 3; x <= 9; x++)
          if (x != 6 || z != 3)
            quads.add(
                TestTiles.flat(0, 1, WATER, WATER_TINT, x * UNITS, SURFACE, z * UNITS, UNITS)
                    .water());
      for (int x = 3; x <= 9; x++) {
        quads.add(wallAlongX(x * UNITS, (x + 1) * UNITS, 2 * UNITS, SURFACE));
        quads.add(wallAlongX(x * UNITS, (x + 1) * UNITS, 6 * UNITS, SURFACE));
      }
      for (int z = 2; z <= 5; z++) {
        quads.add(wallAlongZ(3 * UNITS, z * UNITS, (z + 1) * UNITS, SURFACE));
        quads.add(wallAlongZ(10 * UNITS, z * UNITS, (z + 1) * UNITS, SURFACE));
      }
    }
    var tile =
        TestTiles.read(
            site,
            TestTiles.json(
                null,
                0,
                0,
                0,
                List.of(
                    "minecraft:block/flat_stone",
                    "minecraft:block/stone",
                    "minecraft:block/water_still"),
                quads));
    return MeshBuilder.build("world", tile, atlas).mesh();
  }

  /// Two cells of the design layer on the floor under the pond's middle.
  private TileMesh design(AtlasBuilder atlas) throws IOException {
    var quads = new ArrayList<Quad>();
    for (int x = 4; x <= 5; x++)
      quads.add(TestTiles.flat(1, 0, -1, 0x9aa0a8, x * UNITS, 0, 4 * UNITS, UNITS));
    var tile = TestTiles.read(site, TestTiles.json("design", null, 0, 0, 0, List.of(), quads));
    return MeshBuilder.build("design", tile, atlas).mesh();
  }

  private static View3dPane open(Scene scene, Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(scene);
      pane[0].frameCamera(new Camera(6.5, 0, 3.5, Math.toRadians(160), Math.toRadians(38), 13));
    });
    View3dPaneTest.awaitFrame(pane[0]);
    return pane[0];
  }

  private static BufferedImage render(Scene scene, Theme theme) throws Exception {
    var pane = open(scene, theme);
    try {
      return View3dPaneTest.paint(pane);
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static boolean[][] differing(BufferedImage a, BufferedImage b) {
    var mask = new boolean[a.getHeight()][a.getWidth()];
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++) mask[y][x] = a.getRGB(x, y) != b.getRGB(x, y);
    return mask;
  }

  private static int count(boolean[][] mask) {
    int n = 0;
    for (var row : mask) for (boolean on : row) if (on) n++;
    return n;
  }

  /// How many pixels inside `region` differ between two images.
  private static int differingWithin(BufferedImage a, BufferedImage b, boolean[][] region) {
    int n = 0;
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++)
        if (region[y][x] && a.getRGB(x, y) != b.getRGB(x, y)) n++;
    return n;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void waterShowsTheStoneUnderItAndLeavesThePillarsTopClearInEachTheme(Theme theme)
      throws Exception {
    var atlas = new AtlasBuilder("water-test", Optional.of(archive()));
    var dry = new Scene(null, List.of(world(atlas, false, false)));
    var wet = new Scene(null, List.of(world(atlas, true, false)));
    var wetFlat = new Scene(null, List.of(world(atlas, true, true)));
    // The atlas is complete once every mesh has placed its textures.
    var all = atlas.atlas();
    var dryImage = render(new Scene(all, dry.meshes()), theme);
    var wetImage = render(new Scene(all, wet.meshes()), theme);
    var wetFlatImage = render(new Scene(all, wetFlat.meshes()), theme);
    var name = theme.name().toLowerCase(Locale.ROOT);
    View3dPaneTest.write(dryImage, "view3d-water-dry-" + name);
    View3dPaneTest.write(wetImage, "view3d-water-" + name);

    var covered = differing(dryImage, wetImage);
    assertTrue(count(covered) > 2000, "the pond is drawn over the floor");
    // Where the water is, the floor's checkers still change the pixel: it is blended, not painted.
    assertTrue(
        differingWithin(wetImage, wetFlatImage, covered) > 300,
        "the stone under the water shows through it");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theDesignLayerAndTheSeeThroughSphereStillDrawWithWaterInTheScene(Theme theme)
      throws Exception {
    var atlas = new AtlasBuilder("water-test", Optional.of(archive()));
    var meshes = List.of(world(atlas, true, false));
    var designed = design(atlas);
    var scene = new Scene(atlas.atlas(), meshes);
    var pane = open(scene, theme);
    try {
      var plain = View3dPaneTest.paint(pane);
      long drawn = pane.framesDrawn();
      scene.design(List.of(designed));
      View3dPaneTest.awaitFrames(pane, drawn + 1);
      var marked = View3dPaneTest.paint(pane);
      var name = theme.name().toLowerCase(Locale.ROOT);
      View3dPaneTest.write(marked, "view3d-water-design-" + name);
      assertTrue(
          count(differing(plain, marked)) > 300, "design cells under the water show through it");

      drawn = pane.framesDrawn();
      SwingUtilities.invokeAndWait(() -> pane.setSeeThrough(true));
      View3dPaneTest.awaitFrames(pane, drawn + 1);
      var seen = View3dPaneTest.paint(pane);
      View3dPaneTest.write(seen, "view3d-water-seethrough-" + name);
      assertTrue(count(differing(marked, seen)) > 2000, "the see-through sphere changes the view");
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }
}
