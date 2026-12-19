package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class FindingLayerTest {
  private static FindingLayer.Marker marker(int id, String severity, FindingLayer.Cell... cells) {
    return new FindingLayer.Marker(id, severity, List.of(cells));
  }

  private static FindingLayer.Cell cell(int x, int y, int z) {
    return new FindingLayer.Cell(x, y, z);
  }

  private static void built(FindingLayer layer, int quads) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (LayerMeshes.quads(layer.meshes()) != quads && System.nanoTime() < deadline)
      Thread.sleep(2);
    assertEquals(quads, LayerMeshes.quads(layer.meshes()));
  }

  /// A ray straight down onto the middle of a cell's top.
  private static Ray down(double x, double z) {
    return new Ray(new double[] {x, 100, z}, new double[] {0, -1, 0});
  }

  @Test
  void drawsABoxOnEachCellAFindingNames() throws Exception {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(List.of(marker(0, "error", cell(3, 5, -2), cell(10, 5, -2))));

      built(layer, 12);
      var box = LayerMeshes.extent(layer.meshes());
      assertEquals(3, box[0], 0.2);
      assertEquals(5, box[1], 0.2);
      assertEquals(-2, box[2], 0.2);
      assertEquals(11, box[3], 0.2);
      assertEquals(6, box[4], 0.2);
      assertEquals(-1, box[5], 0.2);
    }
  }

  @Test
  void coloursEachMarkerBySeverity() throws Exception {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(
          List.of(
              marker(0, "error", cell(0, 0, 0)),
              marker(1, "warning", cell(5, 0, 0)),
              marker(2, "info", cell(10, 0, 0)),
              marker(3, "unspecified", cell(15, 0, 0))));

      built(layer, 24);
      var swatches =
          LayerMeshes.vertices(layer.meshes()).stream()
              .map(LayerMeshes.Vertex::red)
              .distinct()
              .sorted()
              .toList();
      assertEquals(List.of(7, 8, 9, 10), swatches);
      assertEquals(MarkStyle.severitySwatch("error"), 7);
      assertTrue(
          LayerMeshes.vertices(layer.meshes()).stream()
              .allMatch(v -> v.mark() == HighlightMesh.LAYER));
    }
  }

  @Test
  void aFindingWithNoCellsHasNoMarker() throws Exception {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(List.of(marker(0, "error")));

      assertEquals(0, layer.count());
      assertTrue(layer.focus(0).isEmpty());
      assertTrue(layer.pick(down(0.5, 0.5), null).isEmpty());
    }
  }

  @Test
  void aRayThroughACellPicksItsFinding() throws Exception {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(List.of(marker(4, "error", cell(3, 5, -2)), marker(9, "warning", cell(8, 5, 0))));
      built(layer, 12);

      assertEquals(Optional.of(4), layer.pick(down(3.5, -1.5), null));
      assertEquals(Optional.of(9), layer.pick(down(8.5, 0.5), null));
      assertEquals(Optional.empty(), layer.pick(down(6.5, 6.5), null));
    }
  }

  @Test
  void ofTwoMarkersOnARayTheNearerIsPicked() throws Exception {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(List.of(marker(1, "error", cell(0, 2, 0)), marker(2, "error", cell(0, 8, 0))));
      built(layer, 12);

      assertEquals(Optional.of(2), layer.pick(down(0.5, 0.5), null));
    }
  }

  @Test
  void aCutHidesTheMarkersAboveItFromPicking() throws Exception {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(List.of(marker(1, "error", cell(0, 2, 0)), marker(2, "error", cell(0, 8, 0))));
      built(layer, 12);

      assertEquals(Optional.of(1), layer.pick(down(0.5, 0.5), CutRegion.above(5)));
    }
  }

  @Test
  void hiddenMarkersAreNeitherDrawnNorPicked() throws Exception {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(List.of(marker(0, "error", cell(0, 0, 0))));
      built(layer, 6);

      layer.setVisible(false);

      assertTrue(layer.meshes().isEmpty());
      assertTrue(layer.pick(down(0.5, 0.5), null).isEmpty());
      layer.setVisible(true);
      assertFalse(layer.meshes().isEmpty());
    }
  }

  @Test
  void focusIsTheFindingsLowestCell() {
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(List.of(marker(7, "error", cell(1, 2, 3), cell(4, 5, 6))));

      assertEquals(Optional.of(cell(1, 2, 3)), layer.focus(7));
      assertEquals(Optional.empty(), layer.focus(8));
    }
  }

  @Test
  void pastTheCellLimitItBuildsTheLimitAndCountsWhatItLeftOut() throws Exception {
    var markers = new ArrayList<FindingLayer.Marker>();
    // One cell each, 5 apart so no two merge, 100 more than the limit.
    for (int i = 0; i < FindingLayer.MAX_CELLS + 100; i++)
      markers.add(marker(i, "error", cell(i * 5 % 4000, i / 800, i / 800 * 5)));
    try (var layer = new FindingLayer(() -> {})) {
      layer.show(markers);

      assertEquals(100, layer.omitted());
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      while (layer.meshes().isEmpty() && System.nanoTime() < deadline) Thread.sleep(5);
      assertTrue(LayerMeshes.quads(layer.meshes()) <= FindingLayer.MAX_CELLS * 6);
    }
  }
}
