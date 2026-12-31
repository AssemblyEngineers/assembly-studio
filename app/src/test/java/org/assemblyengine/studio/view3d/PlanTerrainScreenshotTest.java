package org.assemblyengine.studio.view3d;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A plan over real ground with the game's textures: a pit, a path laid in the grass and a deck.
class PlanTerrainScreenshotTest {
  private static final Path SITE = RealTerrainFixture.regionWorld();

  private record Terrain(AtlasBuilder builder, List<TileMesh> meshes) implements SceneSource {
    @Override
    public TextureAtlas atlas() {
      return builder.atlas();
    }

    @Override
    public BlockMeshes blocks() {
      return builder.blocks();
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  // Enough of the capture's tiles to find one that is mostly land, without reading them all.
  private static final int LOOKED_AT = 12;

  /// The tile with the least water of the first few of the capture.
  private static Terrain terrain() throws IOException {
    RealTerrainFixture.requireRegionCapture();
    List<Path> files;
    try (var all = Files.list(SITE.resolve(".ae-world/scene/tiles"))) {
      files =
          all.filter(file -> file.getFileName().toString().endsWith(".json"))
              .sorted(Comparator.naturalOrder())
              .limit(LOOKED_AT)
              .toList();
    }
    SceneTile chosen = null;
    for (var file : files) {
      var tile = SceneTile.read(SITE, SITE.relativize(file).toString());
      if (tile.detail() != TilePlan.ENGINE_DETAIL || tile.layer() != SceneTile.Layer.WORLD)
        continue;
      if (chosen == null || water(tile) < water(chosen)) chosen = tile;
    }
    var atlas =
        new AtlasBuilder(chosen.assets().orElse("none"), Optional.of(RealTerrainFixture.archive()));
    var mesh = MeshBuilder.build("world", chosen, atlas, MeshBuilder.Form.FULL).mesh();
    return new Terrain(atlas, List.of(mesh));
  }

  private static int water(SceneTile tile) {
    int water = 0;
    for (int q = 0; q < tile.quads().count(); q++) water += tile.quads().translucent(q);
    return water;
  }

  private static int ground(Terrain terrain, int x, int z) {
    var down = new Ray(new double[] {x + 0.5, 400, z + 0.5}, new double[] {0, -1, 0});
    var hit = WorldCellPick.pick(down, null, terrain.meshes());
    return (int) hit.cell().y();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theChangedBlocksAreDrawnInPlaceOfTheWorlds(Theme theme) throws Exception {
    var terrain = terrain();
    var bounds = terrain.meshes().getFirst().bounds();
    int x0 = bounds.ox() + 26;
    int z0 = bounds.oz() + 26;
    var cells = new ArrayList<Change>();
    for (int x = x0; x < x0 + 6; x++)
      for (int z = z0; z < z0 + 5; z++) {
        int top = ground(terrain, x, z);
        for (int y = top - 3; y <= top; y++) cells.add(PlanChanges.remove(x, y, z));
      }
    for (int x = x0 - 4; x < x0 + 12; x++)
      for (int z = z0 + 7; z < z0 + 9; z++)
        cells.add(PlanChanges.replace(x, ground(terrain, x, z), z));
    int deck = ground(terrain, x0 + 9, z0) + 3;
    for (int x = x0 + 8; x < x0 + 13; x++)
      for (int z = z0; z < z0 + 5; z++) cells.add(PlanChanges.add(x, deck, z));

    var scene = new LayeredScene(terrain);
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(scene);
      pane[0].frameCamera(
          new Camera(x0 + 4, deck - 3, z0 + 4, Math.toRadians(150), Math.toRadians(48), 24));
    });
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane[0]);
      var before = View3dPaneTest.paint(pane[0]);
      View3dPaneTest.write(before, name("before", theme));
      scene.plan().load("p-terrain", () -> new PlanLayer.Loaded(cells, false, true, null));
      long deadline = System.nanoTime() + 20_000_000_000L;
      while (scene.comparison() == SceneComparison.NONE && System.nanoTime() < deadline)
        Thread.sleep(10);
      var after = changedFrom(pane[0], before);
      View3dPaneTest.write(after, name("after", theme));
      var state = scene.plan().state();
      SwingUtilities.invokeAndWait(() -> {
        pane[0].planChanges().show(state, true);
        View3dPaneTest.layoutAfresh(pane[0]);
      });
      var opened = changedFrom(pane[0], after);
      View3dPaneTest.write(opened, name("opened", theme));
      SwingUtilities.invokeAndWait(() -> pane[0].planChanges().toggleHighlight());
      var plain = changedFrom(pane[0], opened);
      View3dPaneTest.write(plain, name("plain", theme));
      SwingUtilities.invokeAndWait(() -> pane[0].planChanges().toggleHighlight());
      View3dPaneTest.awaitCurrentSceneFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> pane[0].planChanges().flip());
      var flipped = changedFrom(pane[0], opened);
      View3dPaneTest.write(flipped, name("flipped", theme));
      SwingUtilities.invokeAndWait(() -> {
        pane[0].planChanges().choose(PlanChangesView.Side.SPLIT);
        View3dPaneTest.layoutAfresh(pane[0]);
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane[0]);
      View3dPaneTest.write(changedFrom(pane[0], flipped), name("split", theme));
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
      scene.close();
    }
  }

  /// Waits for a picture that is not `last`, since a frame is drawn on a thread of its own.
  private static BufferedImage changedFrom(View3dPane pane, BufferedImage last) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (System.nanoTime() < deadline) {
      var next = View3dPaneTest.paint(pane);
      if (LayersScreenshotTest.differing(last, next) >= 4000) return next;
      Thread.sleep(20);
    }
    throw new AssertionError("The view did not change");
  }

  private static String name(String side, Theme theme) {
    return "view3d-plan-terrain-" + side + "-" + theme.name().toLowerCase(Locale.ROOT);
  }
}
