package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.PlanChanges.add;
import static org.assemblyengine.studio.view3d.PlanChanges.loaded;
import static org.assemblyengine.studio.view3d.PlanChanges.remove;
import static org.assemblyengine.studio.view3d.PlanChanges.replace;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.junit.jupiter.api.Test;

class PlanLayerTest {
  /// A scene whose textures and tiles the test replaces.
  private static final class Scene implements SceneSource {
    volatile AtlasBuilder atlas = AtlasBuilder.flat("first", 0x808080);
    volatile List<TileMesh> tiles = List.of();

    @Override
    public TextureAtlas atlas() {
      return atlas.atlas();
    }

    @Override
    public List<TileMesh> meshes() {
      return tiles;
    }

    @Override
    public BlockMeshes blocks() {
      return atlas.blocks();
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private static PlanLayer layer() {
    return new PlanLayer(new Scene(), () -> {});
  }

  private static void await(BooleanSupplier ready) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(2);
    assertTrue(ready.getAsBoolean(), "the plan was read");
  }

  private static PlanLayer.State load(PlanLayer layer, PlanLayer.Loaded loaded) throws Exception {
    layer.load("p-test", () -> loaded);
    await(() -> layer.state() != null);
    return layer.state();
  }

  /// The swatches of the marks of a side.
  private static Collection<Integer> swatches(List<TileMesh> marks) {
    return LayerMeshes.vertices(marks).stream()
        .map(LayerMeshes.Vertex::red)
        .collect(Collectors.toSet());
  }

  @Test
  void isEmptyWithNoPlanSelected() {
    try (var layer = layer()) {
      assertSame(SceneComparison.NONE, layer.comparison());
      assertNull(layer.state());
    }
  }

  @Test
  void afterHoldsWhatThePlanWritesAndMarksEachKindOfChange() throws Exception {
    try (var layer = layer()) {
      load(layer, loaded(add(1, 5, 2), replace(4, 5, 2), remove(8, 5, 2)));

      var drawn = layer.comparison();
      var blocks = LayerMeshes.extent(drawn.afterBlocks());
      assertEquals(1, blocks[0], 0.01);
      assertEquals(5, blocks[3], 0.01, "the removed cell has no block");
      assertEquals(
          java.util.Set.of(MarkStyle.ADDED, MarkStyle.CHANGED, MarkStyle.REMOVED),
          swatches(drawn.afterMarks()));
      // The ghost of a removed block is hatched, so it is told apart by pattern as well as by hue.
      assertTrue(
          LayerMeshes.vertices(drawn.afterMarks()).stream()
              .anyMatch(v -> v.red() == MarkStyle.REMOVED && v.blue() == 255));
    }
  }

  @Test
  void beforeIsTheWorldAsItStandsWithNothingYetAdded() throws Exception {
    try (var layer = layer()) {
      load(layer, loaded(add(1, 5, 2), replace(4, 5, 2), remove(8, 5, 2)));

      var drawn = layer.comparison();
      assertTrue(drawn.worldIsBefore());
      assertEquals(List.of(), drawn.beforeBlocks());
      assertEquals(
          java.util.Set.of(MarkStyle.CHANGED, MarkStyle.REMOVED), swatches(drawn.beforeMarks()));
    }
  }

  @Test
  void beforeDrawsTheRecordedBlocksWhenTheWorldIsAnotherSnapshot() throws Exception {
    try (var layer = layer()) {
      var cells = List.<Change>of(add(1, 5, 2), replace(4, 5, 2), remove(8, 5, 2));
      var state = load(layer, new PlanLayer.Loaded(cells, false, false, null));

      var drawn = layer.comparison();
      assertFalse(state.worldIsBefore());
      assertFalse(drawn.worldIsBefore());
      var blocks = LayerMeshes.extent(drawn.beforeBlocks());
      assertEquals(4, blocks[0], 0.01, "nothing was in the added cell");
      assertEquals(9, blocks[3], 0.01);
    }
  }

  @Test
  void theWorldLeavesOutTheChangedCells() throws Exception {
    try (var layer = layer()) {
      load(layer, loaded(add(1, 5, 2), replace(2, 5, 2), remove(8, 5, 2)));

      var hidden = layer.comparison().hidden();
      for (int x : new int[] {1, 2, 8}) assertTrue(hidden.contains(x, 5, 2), "cell " + x);
      for (int x : new int[] {0, 3, 7, 9}) assertFalse(hidden.contains(x, 5, 2), "cell " + x);
    }
  }

  @Test
  void stateCountsTheKindsAndSaysWhereTheCellsAre() throws Exception {
    try (var layer = layer()) {
      var state =
          load(layer, loaded(add(1, 2, 3), add(5, 4, 3), replace(2, 2, 3), remove(-2, 9, 7)));

      assertEquals(2, state.added());
      assertEquals(1, state.replaced());
      assertEquals(1, state.removed());
      assertFalse(state.truncated());
      assertEquals(new SliceSource.Extent(-2, 2, 3, 5, 9, 7), state.extent());
    }
  }

  @Test
  void clearingEmptiesTheLayer() throws Exception {
    try (var layer = layer()) {
      load(layer, loaded(add(0, 0, 0)));

      layer.clear();

      assertSame(SceneComparison.NONE, layer.comparison());
      assertNull(layer.state());
    }
  }

  @Test
  void hidingKeepsThePlanAndShowingBringsItBack() throws Exception {
    try (var layer = layer()) {
      load(layer, loaded(add(0, 0, 0)));

      layer.setVisible(false);
      assertSame(SceneComparison.NONE, layer.comparison());
      assertNotNull(layer.state());
      layer.setVisible(true);
      assertNotSame(SceneComparison.NONE, layer.comparison());
    }
  }

  @Test
  void aReadThatTruncatedIsReportedAsTruncated() throws Exception {
    try (var layer = layer()) {
      var state = load(layer, new PlanLayer.Loaded(List.of(add(0, 0, 0)), true, true, null));

      assertTrue(state.truncated());
    }
  }

  @Test
  void aReadThatAnotherRequestSupersedesIsInterrupted() throws Exception {
    try (var layer = layer()) {
      var started = new CountDownLatch(1);
      var interrupted = new CountDownLatch(1);
      layer.load(
          "p-slow",
          () -> {
            started.countDown();
            try {
              Thread.sleep(30_000);
            } catch (InterruptedException stopped) {
              interrupted.countDown();
              // Left set, as a reader that only reports the failure leaves it.
              Thread.currentThread().interrupt();
            }
            return loaded(add(9, 0, 0));
          });
      assertTrue(started.await(5, TimeUnit.SECONDS));

      var carried = new AtomicBoolean(true);
      layer.load(
          "p-next",
          () -> {
            carried.set(Thread.currentThread().isInterrupted());
            return loaded(add(0, 0, 0));
          });

      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      await(() -> layer.state() != null);
      assertEquals("p-next", layer.state().plan());
      assertFalse(carried.get(), "the next read starts uninterrupted");
    }
  }

  @Test
  void clearingInterruptsARead() throws Exception {
    try (var layer = layer()) {
      var started = new CountDownLatch(1);
      var interrupted = new CountDownLatch(1);
      layer.load(
          "p-slow",
          () -> {
            started.countDown();
            try {
              Thread.sleep(30_000);
            } catch (InterruptedException stopped) {
              interrupted.countDown();
            }
            return loaded(add(9, 0, 0));
          });
      assertTrue(started.await(5, TimeUnit.SECONDS));

      layer.clear();

      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      assertNull(layer.state());
    }
  }

  @Test
  void aFailedReadDrawsNothingAndSaysWhy() throws Exception {
    try (var layer = layer()) {
      var state = load(layer, PlanLayer.Loaded.failed("The plan has no cell files."));

      assertEquals("The plan has no cell files.", state.failure());
      assertSame(SceneComparison.NONE, layer.comparison());
    }
  }

  @Test
  void pastTheBoxLimitItSaysTheDrawingIsPartial() throws Exception {
    // Every other cell, so no two merge into a run: ten boxes against a limit of four.
    var cells = new ArrayList<Change>();
    for (int i = 0; i < 10; i++) cells.add(add(i * 2, 0, 0));
    try (var layer = new PlanLayer(new Scene(), () -> {}, 4)) {
      assertFalse(load(layer, new PlanLayer.Loaded(cells, false, true, null)).drawnInFull());
    }
  }

  @Test
  void aLaterLoadSupersedesAnEarlierOneStillRunning() throws Exception {
    var release = new CountDownLatch(1);
    try (var layer = layer()) {
      layer.load(
          "p-slow",
          () -> {
            try {
              release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            return loaded(add(0, 0, 0));
          });
      layer.load("p-fast", () -> loaded(remove(9, 9, 9)));
      release.countDown();

      await(() -> layer.state() != null);

      assertEquals("p-fast", layer.state().plan());
      assertEquals(1, layer.state().removed());
      assertEquals(0, layer.state().added());
    }
  }

  @Test
  void newTexturesDrawTheBlocksAgainWhileTheOldOnesStay() throws Exception {
    var scene = new Scene();
    try (var layer = new PlanLayer(scene, () -> {})) {
      load(layer, loaded(add(0, 0, 0)));
      var first = layer.comparison();

      scene.atlas = AtlasBuilder.flat("second", 0x404040);
      layer.worldChanged();
      assertNotSame(SceneComparison.NONE, layer.comparison());

      await(() -> layer.comparison() != first);
      assertNotNull(layer.state(), "the plan is still the one selected");
    }
  }

  /// A site's tiles come in after its plan does. The faces next to a removed block are known only
  /// from the tile that holds them, and a tile elsewhere says nothing of them.
  @Test
  void aTileThatArrivesOverThePlanAddsTheFacesTheRemovalUncovers() throws Exception {
    var scene = new Scene();
    try (var layer = new PlanLayer(scene, () -> {})) {
      load(layer, loaded(remove(4, 5, 6)));
      var first = layer.comparison();
      assertEquals(List.of(), first.afterBlocks());

      scene.tiles = List.of(WorldTile.empty(64, 0));
      layer.worldChanged();
      assertSame(first, layer.comparison());

      scene.tiles = List.of(WorldTile.empty(64, 0), WorldTile.empty(0, 0));
      layer.worldChanged();
      await(() -> layer.comparison() != first);
      assertEquals(6, LayerMeshes.quads(layer.comparison().afterBlocks()));
    }
  }
}
