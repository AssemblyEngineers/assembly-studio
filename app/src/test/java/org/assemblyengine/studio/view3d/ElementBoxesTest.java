package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.junit.jupiter.api.Test;

/// The boxes of an element's cells, which must grow into the same shape the cells grow into.
class ElementBoxesTest {
  private static Run run(int x, int y, int z, int length) {
    return new Run(y, z, x, length, "clear", "minecraft:air");
  }

  @Test
  void aStraightRunIsOneBoxAndTakenCellsAreLeftOut() {
    var runs = new ArrayList<Run>();
    for (int y = 0; y < 5; y++) for (int z = 0; z < 5; z++) runs.add(run(0, y, z, 200));
    runs.add(new Run(20, 0, 0, 4, "write", "minecraft:stone", "later"));
    assertEquals(List.of(new Box(0, 0, 0, 199, 4, 4)), ElementBoxes.of(runs));
  }

  @Test
  void runsJoinAcrossAGapThatGrowingClosesAndNoWider() {
    assertEquals(
        List.of(new Box(0, 0, 0, 9, 0, 0)),
        ElementBoxes.of(List.of(run(0, 0, 0, 2), run(8, 0, 0, 2))));
    assertEquals(
        List.of(new Box(0, 0, 0, 1, 0, 0), new Box(9, 0, 0, 10, 0, 0)),
        ElementBoxes.of(List.of(run(9, 0, 0, 2), run(0, 0, 0, 2))));
  }

  @Test
  void theGrownBoxesCoverExactlyWhatTheGrownCellsCover() {
    var random = new Random(183);
    for (int trial = 0; trial < 40; trial++) {
      var runs = new ArrayList<Run>();
      for (int i = 0; i < 25; i++)
        runs.add(
            run(
                random.nextInt(24),
                random.nextInt(3) * random.nextInt(9),
                random.nextInt(3) * random.nextInt(9),
                1 + random.nextInt(5)));
      var cells =
          runs.stream()
              .map(r -> new Box(r.x(), r.y(), r.z(), r.x() + r.length() - 1, r.y(), r.z()))
              .toList();
      var boxes = ElementBoxes.of(runs);
      for (int sample = 0; sample < 4000; sample++) {
        double x = random.nextDouble() * 40 - 6;
        double y = random.nextDouble() * 30 - 6;
        double z = random.nextDouble() * 30 - 6;
        assertEquals(
            covers(cells, x, y, z),
            covers(boxes, x, y, z),
            "trial " + trial + " at " + x + " " + y + " " + z);
      }
    }
  }

  private static boolean covers(List<Box> boxes, double x, double y, double z) {
    double m = SeeThroughDepth.MARGIN;
    return boxes.stream()
        .anyMatch(box ->
            x > box.minX() - m
                && x < box.maxX() + 1 + m
                && y > box.minY() - m
                && y < box.maxY() + 1 + m
                && z > box.minZ() - m
                && z < box.maxZ() + 1 + m);
  }
}
