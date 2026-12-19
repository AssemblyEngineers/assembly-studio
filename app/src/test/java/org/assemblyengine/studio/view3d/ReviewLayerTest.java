package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.junit.jupiter.api.Test;

class ReviewLayerTest {
  private static ReviewLayer.Box box(
      String element,
      int index,
      ReviewLayer.Kind kind,
      int x,
      int y,
      int z,
      int length,
      int depth) {
    return new ReviewLayer.Box(element, index, kind, x, y, z, length, depth);
  }

  private static void built(ReviewLayer layer, boolean any) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (layer.meshes().isEmpty() == any && System.nanoTime() < deadline) Thread.sleep(2);
    assertEquals(any, !layer.meshes().isEmpty());
  }

  private static Ray down(double x, double z) {
    return new Ray(new double[] {x, 100, z}, new double[] {0, -1, 0});
  }

  @Test
  void drawsEachKindOfChangeInItsOwnSwatchAndHatchesTheRemovedOnes() throws Exception {
    try (var layer = new ReviewLayer(() -> {})) {
      layer.showChanges(
          List.of(
              box("deck", 0, ReviewLayer.Kind.ADDED, 0, 5, 0, 2, 1),
              box("deck", 1, ReviewLayer.Kind.REMOVED, 10, 5, 0, 2, 1),
              box("rail", 0, ReviewLayer.Kind.CHANGED, 20, 5, 0, 2, 1)));
      built(layer, true);

      var vertices = LayerMeshes.vertices(layer.meshes());
      var added = vertices.stream().filter(v -> v.red() == MarkStyle.ADDED).toList();
      var removed = vertices.stream().filter(v -> v.red() == MarkStyle.REMOVED).toList();
      var changed = vertices.stream().filter(v -> v.red() == MarkStyle.CHANGED).toList();
      // Six quads of four vertices for each of the three boxes.
      assertEquals(24, added.size());
      assertEquals(24, removed.size());
      assertEquals(24, changed.size());
      assertTrue(vertices.stream().allMatch(v -> v.mark() == HighlightMesh.LAYER));
      assertTrue(added.stream().allMatch(v -> v.blue() == 0));
      assertTrue(changed.stream().allMatch(v -> v.blue() == 0));
      assertTrue(removed.stream().allMatch(v -> v.blue() == 255), "removed cells are hatched");
    }
  }

  @Test
  void aBoxIsAsDeepAsItsRowsAndLiesOnItsCells() throws Exception {
    try (var layer = new ReviewLayer(() -> {})) {
      layer.showChanges(List.of(box("deck", 0, ReviewLayer.Kind.ADDED, 3, 5, -2, 4, 3)));
      built(layer, true);

      var extent = LayerMeshes.extent(layer.meshes());

      assertEquals(3, extent[0], 0.2);
      assertEquals(5, extent[1], 0.2);
      assertEquals(-2, extent[2], 0.2);
      assertEquals(7, extent[3], 0.2);
      assertEquals(6, extent[4], 0.2);
      assertEquals(1, extent[5], 0.2);
    }
  }

  @Test
  void designCellsTakeTheDesignLayersMarks() throws Exception {
    try (var layer = new ReviewLayer(() -> {})) {
      layer.showCells(
          List.of(
              new Run(0, 0, 0, 2, Role.WRITE, List.of("deck"), "minecraft:stone", false, false),
              new Run(5, 0, 0, 2, Role.WRITE, List.of("deck"), "minecraft:stone", false, true),
              new Run(10, 0, 0, 2, Role.WRITE, List.of("shed"), "minecraft:stone", true, false),
              new Run(15, 0, 0, 2, Role.CLEAR, List.of("shed"), "minecraft:air", false, false),
              new Run(20, 0, 0, 2, Role.CONFLICT, List.of("deck", "shed"), "", false, false)));
      built(layer, true);

      var vertices = LayerMeshes.vertices(layer.meshes());
      for (int mark = 1; mark <= 5; mark++) {
        int swatch = mark;
        var of = vertices.stream().filter(v -> v.red() == swatch).toList();
        assertEquals(24, of.size(), "mark " + mark);
        // Held out and cleared cells are hatched, as the design layer hatches them.
        assertEquals(mark == 3 || mark == 4, of.getFirst().blue() == 255, "mark " + mark);
      }
    }
  }

  @Test
  void aClickPicksTheBoxItEntersFirstAndIgnoresCellsAboveTheCut() throws Exception {
    try (var layer = new ReviewLayer(() -> {})) {
      layer.showChanges(
          List.of(
              box("deck", 0, ReviewLayer.Kind.ADDED, 0, 5, 0, 2, 1),
              box("deck", 1, ReviewLayer.Kind.CHANGED, 0, 9, 0, 2, 1),
              box("rail", 0, ReviewLayer.Kind.REMOVED, 10, 5, 4, 1, 2)));
      built(layer, true);

      assertEquals(Optional.of(1), layer.pick(down(0.5, 0.5), null).map(ReviewLayer.Box::index));
      assertEquals(
          Optional.of(0),
          layer.pick(down(0.5, 0.5), CutRegion.above(6)).map(ReviewLayer.Box::index));
      assertEquals(
          Optional.of("rail"), layer.pick(down(10.5, 5.5), null).map(ReviewLayer.Box::element));
      assertEquals(Optional.empty(), layer.pick(down(6.5, 6.5), null));
    }
  }

  @Test
  void aBoxHalfInsideARegionIsPickedOnlyThroughItsVisibleHalf() throws Exception {
    try (var layer = new ReviewLayer(() -> {})) {
      layer.showChanges(List.of(box("deck", 0, ReviewLayer.Kind.ADDED, 0, 5, 0, 2, 1)));
      built(layer, true);
      // The region takes the cell at x 0 of the two the deck holds.
      var cut = CutRegion.over(0, 0, 5, 0, 0);

      assertEquals(Optional.empty(), layer.pick(down(0.5, 0.5), cut), "through the hidden cell");
      assertEquals(
          Optional.of("deck"), layer.pick(down(1.5, 0.5), cut).map(ReviewLayer.Box::element));
    }
  }

  @Test
  void aHiddenLayerDrawsAndPicksNothingAndAClearedOneIsEmpty() throws Exception {
    try (var layer = new ReviewLayer(() -> {})) {
      layer.showChanges(List.of(box("deck", 0, ReviewLayer.Kind.ADDED, 0, 5, 0, 2, 1)));
      built(layer, true);

      layer.setVisible(false);
      assertTrue(layer.meshes().isEmpty());
      assertTrue(layer.pick(down(0.5, 0.5), null).isEmpty());
      layer.setVisible(true);
      assertFalse(layer.meshes().isEmpty());

      layer.clear();
      assertTrue(layer.meshes().isEmpty());
      assertTrue(layer.boxes().isEmpty());
    }
  }

  @Test
  void aLaterCallSupersedesTheEarlierOne() throws Exception {
    try (var layer = new ReviewLayer(() -> {})) {
      layer.showChanges(List.of(box("deck", 0, ReviewLayer.Kind.ADDED, 0, 5, 0, 2, 1)));
      layer.showCells(
          List.of(
              new Run(40, 0, 0, 2, Role.WRITE, List.of("shed"), "minecraft:stone", false, false)));
      built(layer, true);
      Thread.sleep(50);

      var extent = LayerMeshes.extent(layer.meshes());
      assertEquals(40, extent[0], 0.2);
      assertEquals(List.of("shed"), layer.boxes().stream().map(ReviewLayer.Box::element).toList());
      assertEquals(-1, layer.boxes().getFirst().index());
    }
  }
}
