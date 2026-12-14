package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PlanLayerTest {
  private static PlanLayer.Cell write(int x, int y, int z) {
    return new PlanLayer.Cell(x, y, z, PlanLayer.Kind.WRITE);
  }

  private static PlanLayer.Cell clear(int x, int y, int z) {
    return new PlanLayer.Cell(x, y, z, PlanLayer.Kind.CLEAR);
  }

  /// Loads and waits for the boxes, which are published just after the state by the same build.
  private static PlanLayer.State load(PlanLayer layer, PlanLayer.Loaded loaded) throws Exception {
    layer.load("p-test", () -> loaded);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while ((layer.state() == null || (layer.meshes().isEmpty() && !loaded.cells().isEmpty()))
        && System.nanoTime() < deadline) Thread.sleep(2);
    assertNotNull(layer.state(), "the plan was read");
    return layer.state();
  }

  @Test
  void isEmptyWithNoPlanSelected() {
    try (var layer = new PlanLayer(() -> {})) {
      assertTrue(layer.meshes().isEmpty());
      assertNull(layer.state());
    }
  }

  @Test
  void drawsWrittenAndClearedCellsDistinctly() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      load(layer, new PlanLayer.Loaded(List.of(write(1, 5, 2), clear(8, 5, 2)), false, null));

      var vertices = LayerMeshes.vertices(layer.meshes());
      var written = vertices.stream().filter(v -> v.red() == MarkStyle.WRITE).toList();
      var cleared = vertices.stream().filter(v -> v.red() == MarkStyle.CLEAR).toList();
      // Six quads of four vertices for each of the two boxes.
      assertEquals(24, written.size());
      assertEquals(24, cleared.size());
      assertTrue(vertices.stream().allMatch(v -> v.mark() == HighlightMesh.LAYER));
      // Cleared cells are hatched and written ones are not, and the two differ in opacity.
      assertTrue(written.stream().allMatch(v -> v.blue() == 0));
      assertTrue(cleared.stream().allMatch(v -> v.blue() == 255));
      assertTrue(written.getFirst().green() != cleared.getFirst().green());
    }
  }

  @Test
  void theBoxesLieOnTheCellsTheyMark() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      load(layer, new PlanLayer.Loaded(List.of(write(3, 5, -2)), false, null));

      var box = LayerMeshes.extent(layer.meshes());

      // A box a little larger than its cell, so it does not fight the world block's faces.
      assertEquals(3, box[0], 0.1);
      assertEquals(5, box[1], 0.1);
      assertEquals(-2, box[2], 0.1);
      assertEquals(4, box[3], 0.1);
      assertEquals(6, box[4], 0.1);
      assertEquals(-1, box[5], 0.1);
    }
  }

  @Test
  void cellsNextToEachOtherShareOneBoxAndHideTheFacesBetween() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      load(
          layer,
          new PlanLayer.Loaded(
              List.of(write(0, 0, 0), write(1, 0, 0), write(2, 0, 0)), false, null));

      // One run of three cells is one box: six quads, not eighteen.
      assertEquals(6, LayerMeshes.quads(layer.meshes()));
    }
  }

  @Test
  void stateCountsTheKindsAndSaysWhereTheCellsAre() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      var state =
          load(
              layer,
              new PlanLayer.Loaded(
                  List.of(write(1, 2, 3), write(5, 4, 3), clear(-2, 9, 7)), false, null));

      assertEquals(2, state.written());
      assertEquals(1, state.cleared());
      assertFalse(state.truncated());
      assertEquals(new PlanLayer.Extent(-2, 2, 3, 5, 9, 7), state.extent());
    }
  }

  @Test
  void clearingEmptiesTheLayer() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      load(layer, new PlanLayer.Loaded(List.of(write(0, 0, 0)), false, null));

      layer.clear();

      assertTrue(layer.meshes().isEmpty());
      assertNull(layer.state());
    }
  }

  @Test
  void hidingKeepsThePlanAndShowingBringsItBack() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      load(layer, new PlanLayer.Loaded(List.of(write(0, 0, 0)), false, null));

      layer.setVisible(false);
      assertTrue(layer.meshes().isEmpty());
      assertNotNull(layer.state());
      layer.setVisible(true);
      assertFalse(layer.meshes().isEmpty());
    }
  }

  @Test
  void aReadThatTruncatedIsReportedAsTruncated() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      var state = load(layer, new PlanLayer.Loaded(List.of(write(0, 0, 0)), true, null));

      assertTrue(state.truncated());
    }
  }

  @Test
  void aFailedReadDrawsNothingAndSaysWhy() throws Exception {
    try (var layer = new PlanLayer(() -> {})) {
      var state =
          load(layer, new PlanLayer.Loaded(List.of(), false, "The plan has no cell files."));

      assertEquals("The plan has no cell files.", state.failure());
      assertTrue(layer.meshes().isEmpty());
    }
  }

  @Test
  void pastTheBoxLimitItBuildsTheLimitAndSaysTheDrawingIsPartial() throws Exception {
    // Every other cell, so no two merge into a run: ten boxes against a limit of four.
    var cells = new ArrayList<PlanLayer.Cell>();
    for (int i = 0; i < 10; i++) cells.add(write(i * 2, 0, 0));
    try (var layer = new PlanLayer(() -> {}, 4)) {
      var state = load(layer, new PlanLayer.Loaded(cells, false, null));

      assertFalse(state.drawnInFull());
      assertEquals(4 * 6, LayerMeshes.quads(layer.meshes()));
    }
  }

  @Test
  void aLaterLoadSupersedesAnEarlierOneStillRunning() throws Exception {
    var release = new CountDownLatch(1);
    try (var layer = new PlanLayer(() -> {})) {
      layer.load(
          "p-slow",
          () -> {
            try {
              release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            return new PlanLayer.Loaded(List.of(write(0, 0, 0)), false, null);
          });
      layer.load("p-fast", () -> new PlanLayer.Loaded(List.of(clear(9, 9, 9)), false, null));
      release.countDown();

      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (layer.state() == null && System.nanoTime() < deadline) Thread.sleep(2);

      assertEquals("p-fast", layer.state().plan());
      assertEquals(1, layer.state().cleared());
      assertEquals(0, layer.state().written());
    }
  }
}
