package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;
import org.assemblyengine.studio.schematic.ChangeColors;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.junit.jupiter.api.Test;

class ReviewCellsTest {
  /// A scene whose textures the test replaces.
  private static final class Scene implements SceneSource {
    volatile AtlasBuilder atlas = AtlasBuilder.flat("first", 0x808080);

    @Override
    public TextureAtlas atlas() {
      return atlas.atlas();
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public BlockMeshes blocks() {
      return atlas.blocks();
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private static Run run(int x, String block) {
    var role = block.equals("air") ? Role.CLEAR : Role.WRITE;
    return new Run(x, 0, 0, 1, role, List.of("wall"), "minecraft:" + block, false, false, Map.of());
  }

  private static ReviewLayer.Box box(ReviewLayer.Kind kind, int x) {
    return new ReviewLayer.Box("wall", 0, kind, x, 0, 0, 1, 1);
  }

  private static void await(BooleanSupplier ready) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(2);
    assertTrue(ready.getAsBoolean(), "the cells were built");
  }

  @Test
  void bothSidesAreDrawnOverTheWorldsOwnBlocks() throws Exception {
    try (var cells = new ReviewCells(new Scene(), () -> {})) {
      cells.show(
          List.of(run(0, "dirt"), run(9, "stone")),
          List.of(run(1, "stone"), run(9, "stone")),
          List.of(box(ReviewLayer.Kind.REMOVED, 0), box(ReviewLayer.Kind.ADDED, 1)));
      await(() -> cells.state() != null);
      var drawn = cells.comparison();
      assertTrue(drawn.hidden().isEmpty(), "the design does not say what the world holds");
      assertFalse(drawn.worldIsBefore(), "the checkpoint has blocks of its own");
      assertFalse(drawn.beforeBlocks().isEmpty());
      assertFalse(drawn.afterBlocks().isEmpty());
      assertFalse(drawn.beforeMarks().isEmpty());
    }
  }

  @Test
  void theOutlinesTakeTheColorsOfTheLegend() {
    assertEquals(ChangeColors.token(Kind.ADDED), MarkStyle.TOKENS.get(MarkStyle.ADDED - 1));
    assertEquals(ChangeColors.token(Kind.REPLACED), MarkStyle.TOKENS.get(MarkStyle.CHANGED - 1));
    assertEquals(ChangeColors.token(Kind.REMOVED), MarkStyle.TOKENS.get(MarkStyle.REMOVED - 1));
  }

  @Test
  void aDesignThatDidNotChangeIsStillDrawn() throws Exception {
    try (var cells = new ReviewCells(new Scene(), () -> {})) {
      cells.show(List.of(run(0, "dirt")), List.of(run(0, "dirt")), List.of());
      await(() -> cells.state() != null);
      assertFalse(cells.comparison().afterBlocks().isEmpty());
      assertTrue(cells.comparison().afterMarks().isEmpty());
      assertTrue(cells.state().changes().groups().isEmpty());
    }
  }

  @Test
  void eachChangedCellHasTheBlockOfBothSides() {
    var compared =
        new ComparisonBuild.Compared(
            List.of(run(0, "dirt"), run(1, "dirt")),
            List.of(run(1, "stone"), run(2, "stone"), run(3, "air")),
            List.of(
                box(ReviewLayer.Kind.REMOVED, 0),
                box(ReviewLayer.Kind.CHANGED, 1),
                box(ReviewLayer.Kind.ADDED, 2),
                box(ReviewLayer.Kind.ADDED, 3)),
            false,
            true);
    assertEquals(
        List.of("Dirt removed", "Stone replaces dirt", "Stone added", "Cell cleared"),
        ReviewCells.changes(compared, 10).stream().map(PlanChangeText::of).toList());
    assertEquals(2, ReviewCells.changes(compared, 2).size(), "a huge review is cut short");
  }

  /// A mesh points into the atlas it was built with, so new textures need new meshes, and a scene
  /// change that keeps the textures must not build a large design again. The cells on show stay
  /// until the next are ready, or every check of the design would blink.
  @Test
  void theCellsStayUntilTheNextAreReady() throws Exception {
    var scene = new Scene();
    try (var cells = new ReviewCells(scene, () -> {})) {
      cells.show(List.of(), List.of(run(0, "dirt")), List.of());
      await(() -> cells.state() != null);
      var first = cells.comparison();
      cells.worldChanged();
      assertSame(first, cells.comparison());

      cells.show(List.of(), List.of(run(5, "dirt")), List.of());
      assertNotSame(SceneComparison.NONE, cells.comparison());
      await(() -> cells.comparison() != first);

      var second = cells.comparison();
      scene.atlas = AtlasBuilder.flat("second", 0x808080);
      cells.worldChanged();
      await(() -> cells.comparison() != second);
      assertFalse(cells.comparison().afterBlocks().isEmpty());
    }
  }
}
