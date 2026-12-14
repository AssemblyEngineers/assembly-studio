package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import org.assemblyengine.studio.serve.Point;
import org.junit.jupiter.api.Test;

class ExampleDesignTest {
  /// A06: the example sits in the middle of the site, above the highest ground under it where the
  /// 3D view holds the world, and never past the site's edges, so a first plan of it has cells
  /// inside the site whatever its size.
  @Test
  void theExampleFloorSitsJustAboveTheGroundInTheMiddleOfTheSite() {
    var bounds = new SnapshotExtent.SiteBounds(new Point(-32, -64, 16), new Point(31, 90, 47));
    var asked = new ArrayList<String>();
    var grounded =
        WorkspaceView.exampleDesign(
            bounds,
            (x, z) -> {
              asked.add(x + "," + z);
              return x == 1 && z == 33 ? 74 : 70;
            });
    assertTrue(grounded.contains("box = { min = [-3, 75, 29] max = [1, 75, 33] }"), grounded);
    assertEquals(25, asked.size(), "every column under the floor");
    var unloaded = WorkspaceView.exampleDesign(bounds, (x, z) -> null);
    assertTrue(unloaded.contains("min = [-3, -64, 29]"), unloaded);
    var narrow = new SnapshotExtent.SiteBounds(new Point(0, 0, 0), new Point(2, 5, 1));
    var low = WorkspaceView.exampleDesign(narrow, (x, z) -> null);
    assertTrue(low.contains("box = { min = [0, 0, 0] max = [2, 0, 1] }"), low);
    assertTrue(low.contains("cells example_floor {"), low);
    var buried = WorkspaceView.exampleDesign(narrow, (x, z) -> 100);
    assertTrue(buried.contains("min = [0, 5, 0]"), "kept inside the bounds: " + buried);
  }
}
