package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;
import static org.lwjgl.opengl.GL11C.glFinish;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// What the renderer draws of a comparison: which cells the world leaves out, and which side of the
/// divider shows Before and which After.
@EnabledOnOs(OS.MAC)
class GlSceneComparisonTest {
  private static final int SIZE = 64;
  private static final int CELLS = 8;
  private static final List<TileMesh> NONE = List.of();
  private static final int RED = 0xFFFF0000;
  private static final int GREEN = 0xFF00FF00;
  private static final int BLUE = 0xFF0000FF;

  /// One quad over the tops of `length` cells of the row at the tile's corner, as an engine that
  /// merges faces would give it.
  private static TileMesh tops(String key, int tileX, int first, int length, int rgb) {
    return tops(key, tileX, first, length, rgb, 0);
  }

  private static TileMesh tops(String key, int tileX, int first, int length, int rgb, int mark) {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    int flags = VertexLayout.flags(VertexLayout.FLAG_UNTEXTURED, mark, 255);
    int[][] corners = {{first, 0}, {first, 1}, {first + length, 1}, {first + length, 0}};
    for (var c : corners)
      vertices
          .putShort((short) (c[0] * VertexLayout.UNITS))
          .putShort((short) VertexLayout.UNITS)
          .putShort((short) (c[1] * VertexLayout.UNITS))
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) flags)
          .put((byte) (rgb >> 16))
          .put((byte) (rgb >> 8))
          .put((byte) rgb)
          .put((byte) 255);
    return new TileMesh(
        key,
        0,
        vertices.flip(),
        1,
        new Bounds(tileX, 0, 0, 1, tileX + first, tileX + first + (long) length, 0, 1));
  }

  /// Looks straight down on the row, whose eight cells fill the picture from left to right.
  private static float[] down(int tileX) {
    var m = new float[16];
    m[0] = 2f / CELLS;
    m[9] = -2f;
    m[6] = -0.25f;
    m[12] = (float) -((tileX + CELLS / 2.0) * m[0]);
    m[13] = 1;
    m[15] = 1;
    return m;
  }

  private static void withScene(BiConsumer<GlScene, FrameBuffer> work) {
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        scene.warmUp();
        work.accept(scene, surface);
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  /// The color in the middle of each cell, from left to right.
  private static List<Integer> cells(
      GlScene scene, FrameBuffer surface, int tileX, SceneComparison comparison, double split) {
    return cells(scene, surface, tileX, comparison, new ComparisonLook(split, false));
  }

  private static List<Integer> cells(
      GlScene scene,
      FrameBuffer surface,
      int tileX,
      SceneComparison comparison,
      ComparisonLook look) {
    var world = List.of(tops("world", tileX, 0, CELLS, RED));
    for (int i = 0; i < 4; i++)
      scene.sync(null, world, NONE, NONE, NONE, NONE, NONE, false, comparison);
    return drawn(scene, surface, tileX, look);
  }

  private static List<Integer> design(GlScene scene, FrameBuffer surface, List<TileMesh> design) {
    for (int i = 0; i < 4; i++)
      scene.sync(null, NONE, design, NONE, NONE, NONE, NONE, false, SceneComparison.NONE);
    return drawn(scene, surface, 0, ComparisonLook.AFTER);
  }

  private static List<Integer> drawn(
      GlScene scene, FrameBuffer surface, int tileX, ComparisonLook look) {
    glClearColor(0, 0, 1, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    scene.compareAs(look, SIZE, SIZE);
    scene.draw(
        down(tileX),
        new double[] {tileX, 5, 0},
        null,
        new float[3 * GlScene.MARKS],
        GlScene.SeeThrough.OFF,
        2f / SIZE,
        2f / SIZE);
    surface.issue(false, System.nanoTime());
    glFinish();
    var ready = surface.newest();
    var image = ready.newImage();
    surface.copy(ready, image);
    return java.util.stream.IntStream.range(0, CELLS)
        .mapToObj(cell -> image.getRGB((2 * cell + 1) * SIZE / (2 * CELLS), SIZE / 2))
        .toList();
  }

  @Test
  void theWorldLeavesOutTheComparedCellsAndNoOthersHoweverFarOut() {
    withScene((scene, surface) -> {
      for (int tileX : new int[] {0, -64, 20_032, 600_000 / 64 * 64, 29_999_872}) {
        var hidden = HiddenCells.of(List.of(HiddenCellsTest.run(tileX + 2, 0, 0, 3)));
        assertEquals(
            List.of(RED, RED, BLUE, BLUE, BLUE, RED, RED, RED),
            cells(
                scene,
                surface,
                tileX,
                new SceneComparison(true, NONE, NONE, NONE, NONE, hidden),
                0),
            "at " + tileX);
      }
    });
  }

  @Test
  void aCellAboveOrBesideAComparedOneStays() {
    withScene((scene, surface) -> {
      var beside =
          HiddenCells.of(
              List.of(HiddenCellsTest.run(0, 1, 0, CELLS), HiddenCellsTest.run(0, 0, 1, CELLS)));
      assertEquals(
          java.util.Collections.nCopies(CELLS, RED),
          cells(scene, surface, 0, new SceneComparison(true, NONE, NONE, NONE, NONE, beside), 0));
    });
  }

  @Test
  void eachSideOfTheDividerDrawsItsOwnBlocks() {
    withScene((scene, surface) -> {
      var after = List.of(tops("after", 0, 1, 6, GREEN));
      var hidden = HiddenCells.of(List.of(HiddenCellsTest.run(0, 0, 0, CELLS)));
      var fromWorld = new SceneComparison(true, NONE, NONE, after, NONE, hidden);
      assertEquals(
          List.of(BLUE, GREEN, GREEN, GREEN, GREEN, GREEN, GREEN, BLUE),
          cells(scene, surface, 0, fromWorld, 0));
      assertEquals(
          List.of(RED, RED, RED, RED, GREEN, GREEN, GREEN, BLUE),
          cells(scene, surface, 0, fromWorld, 0.5));
      assertEquals(
          java.util.Collections.nCopies(CELLS, RED), cells(scene, surface, 0, fromWorld, 1));

      // A Before with blocks of its own takes the world's out on its side too.
      var before = List.of(tops("before", 0, 0, 2, GREEN));
      assertEquals(
          List.of(GREEN, GREEN, BLUE, BLUE, BLUE, BLUE, BLUE, BLUE),
          cells(
              scene, surface, 0, new SceneComparison(false, before, NONE, NONE, NONE, hidden), 1));
    });
  }

  @Test
  void onlyTheWorldThePlanLeavesAloneIsFaded() {
    withScene((scene, surface) -> {
      var after = List.of(tops("after", 0, 2, 2, GREEN));
      var hidden = HiddenCells.of(List.of(HiddenCellsTest.run(2, 0, 0, 2)));
      var comparison = new SceneComparison(true, NONE, NONE, after, NONE, hidden);
      for (double split : new double[] {0, 1}) {
        var row = cells(scene, surface, 0, comparison, new ComparisonLook(split, true));
        int changed = split == 0 ? GREEN : RED;
        assertEquals(List.of(changed, changed), row.subList(2, 4), "split " + split);
        assertNotEquals(RED, row.get(0), "split " + split);
        assertEquals(java.util.Collections.nCopies(4, row.get(0)), row.subList(4, 8));
      }
      assertEquals(
          java.util.Collections.nCopies(CELLS, RED),
          cells(scene, surface, 0, SceneComparison.NONE, new ComparisonLook(0, true)),
          "with no plan there is nothing to fade behind");
    });
  }

  /// A plan that adds the third and fourth cells, with the marks that say so.
  private static SceneComparison addedCells() {
    var run = HiddenCellsTest.run(2, 0, 0, 2);
    var after = List.of(tops("after", 0, 2, 2, GREEN));
    var box = new ReviewLayer.Box("roof", -1, ReviewLayer.Kind.ADDED, 2, 0, 0, 2, 1);
    var marks =
        ComparedCells.draw("after:", List.of(run), List.of(box), ComparedCells.PLAIN).marks();
    assertFalse(marks.isEmpty());
    return new SceneComparison(true, NONE, NONE, after, marks, HiddenCells.of(List.of(run)));
  }

  @Test
  void withoutTheHighlightASideHasNoMarksAndNothingIsFaded() {
    withScene((scene, surface) -> {
      var comparison = addedCells();

      var highlighted = cells(scene, surface, 0, comparison, new ComparisonLook(0, true));
      assertNotEquals(GREEN, highlighted.get(2), "the mark tints the changed cell");
      assertEquals(
          List.of(RED, RED, GREEN, GREEN, RED, RED, RED, RED),
          cells(scene, surface, 0, comparison, new ComparisonLook(0, false)));
    });
  }

  @Test
  void tilesWhoseMeshesWereReleasedAreDrawnAndTheirMarksStillLeftOut() {
    withScene((scene, surface) -> {
      var plain = new ComparisonLook(0, false);
      cells(scene, surface, 0, addedCells(), plain);

      scene.releaseMeshesForTest();

      assertEquals(
          List.of(RED, RED, GREEN, GREEN, RED, RED, RED, RED), drawn(scene, surface, 0, plain));
      var highlighted = drawn(scene, surface, 0, new ComparisonLook(0, true));
      assertNotEquals(GREEN, highlighted.get(2), "the mark tints the changed cell");
    });
  }

  /// The numbers are the marks a tile gives its cells: written, in place, then held out.
  @Test
  void aBlockOfTheDesignIsDrawnInItsOwnColor() {
    withScene((scene, surface) -> {
      var design =
          List.of(
              tops("written", 0, 0, 2, GREEN, 1),
              tops("in-place", 0, 2, 2, GREEN, 2),
              tops("held", 0, 4, 2, GREEN, 3));
      var row = design(scene, surface, design);
      assertEquals(List.of(GREEN, GREEN, GREEN, GREEN), row.subList(0, 4));
      assertNotEquals(GREEN, row.get(4), "a cell that will not be a block keeps its mark");
    });
  }

  @Test
  void withNoComparisonTheWorldIsWhole() {
    withScene((scene, surface) -> {
      var hidden = HiddenCells.of(List.of(HiddenCellsTest.run(0, 0, 0, CELLS)));
      cells(scene, surface, 0, new SceneComparison(true, NONE, NONE, NONE, NONE, hidden), 0);
      assertEquals(
          java.util.Collections.nCopies(CELLS, RED),
          cells(scene, surface, 0, SceneComparison.NONE, 0));
    });
  }
}
