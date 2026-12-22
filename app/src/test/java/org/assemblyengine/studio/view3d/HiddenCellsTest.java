package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.junit.jupiter.api.Test;

class HiddenCellsTest {
  static Run run(int x, int y, int z, int length) {
    return new Run(x, y, z, length, Role.WRITE, List.of(), "", false, false);
  }

  @Test
  void holdsExactlyTheCellsOfItsRuns() {
    var random = new Random(7);
    var runs = new ArrayList<Run>();
    var expected = new HashSet<List<Integer>>();
    for (int i = 0; i < 400; i++) {
      var run =
          run(random.nextInt(-60, 60), random.nextInt(-20, 20), random.nextInt(-60, 60), 1 + i % 9);
      runs.add(run);
      for (int x = run.x(); x <= run.lastX(); x++) expected.add(List.of(x, run.y(), run.z()));
    }

    var hidden = HiddenCells.of(runs);

    for (int x = -70; x < 80; x++)
      for (int y = -22; y < 22; y++)
        for (int z = -62; z < 62; z++)
          assertEquals(
              expected.contains(List.of(x, y, z)),
              hidden.contains(x, y, z),
              "cell " + x + ", " + y + ", " + z);
  }

  @Test
  void holdsCellsAtTheEdgeOfTheWorld() {
    var hidden = HiddenCells.of(List.of(run(-29_999_984, -64, 29_999_983, 2)));

    assertTrue(hidden.contains(-29_999_984, -64, 29_999_983));
    assertTrue(hidden.contains(-29_999_983, -64, 29_999_983));
    assertFalse(hidden.contains(-29_999_982, -64, 29_999_983));
    assertFalse(hidden.contains(-29_999_984, -63, 29_999_983));
  }

  @Test
  void noCellsHideNothing() {
    assertTrue(HiddenCells.of(List.of()).isEmpty());
    assertFalse(HiddenCells.NONE.contains(0, 0, 0));
  }
}
