package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.junit.jupiter.api.Test;

class ExampleDesignTest {
  @Test
  void theExampleFloorSitsJustAboveTheGroundInTheMiddleOfTheSite() {
    var bounds = new SnapshotExtent.SiteBounds(new Point(-32, -64, 16), new Point(31, 90, 47));
    var asked = new ArrayList<String>();
    var grounded =
        ExampleDesign.text(
            bounds,
            (x, z) -> {
              asked.add(x + "," + z);
              return x == 1 && z == 33 ? 74 : 70;
            });
    assertTrue(grounded.contains("box = { min = [-3, 75, 29] max = [1, 75, 33] }"), grounded);
    assertEquals(25, asked.size(), "every column under the floor");
    var unloaded = ExampleDesign.text(bounds, (x, z) -> null);
    assertTrue(unloaded.contains("min = [-3, -64, 29]"), unloaded);
    var narrow = new SnapshotExtent.SiteBounds(new Point(0, 0, 0), new Point(2, 5, 1));
    var low = ExampleDesign.text(narrow, (x, z) -> null);
    assertTrue(low.contains("box = { min = [0, 0, 0] max = [2, 0, 1] }"), low);
    assertTrue(low.contains("cells example_floor {"), low);
    var buried = ExampleDesign.text(narrow, (x, z) -> 100);
    assertTrue(buried.contains("min = [0, 5, 0]"), "kept inside the bounds: " + buried);
  }

  @Test
  void narrowBoundsCanTouchBothCoordinateLimits() {
    long west = Long.MIN_VALUE;
    long south = Long.MAX_VALUE;
    var bounds =
        new SnapshotExtent.SiteBounds(new Point(west, -2, south - 1), new Point(west, 2, south));
    var columns = new ArrayList<Point>();
    var example =
        ExampleDesign.text(
            bounds,
            (x, z) -> {
              assertTrue(columns.size() < 2, "only the two columns within the site can be sampled");
              columns.add(new Point(x, 0, z));
              return Integer.MAX_VALUE;
            });
    assertEquals(List.of(new Point(west, 0, south - 1), new Point(west, 0, south)), columns);
    assertTrue(example.contains("min = [" + west + ", 2, " + (south - 1) + "]"), example);
    assertTrue(example.contains("max = [" + west + ", 2, " + south + "]"), example);
  }

  @Test
  void aSiteSpanningTheEntireCoordinateRangeHasASmallFloorAtItsCenter() {
    var bounds =
        new SnapshotExtent.SiteBounds(
            new Point(Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE),
            new Point(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE));
    var example =
        ExampleDesign.text(
            bounds,
            (x, z) -> {
              assertTrue(x >= -3 && x <= 1 && z >= -3 && z <= 1);
              return Integer.MAX_VALUE;
            });
    assertTrue(
        example.contains("box = { min = [-3, 2147483648, -3] max = [1, 2147483648, 1] }"), example);
  }

  @Test
  void withoutBoundsTheExampleUsesTheOriginWithoutSamplingTerrain() {
    var example = ExampleDesign.text(null, (x, z) -> fail("no bounds to sample"));
    assertTrue(example.contains("box = { min = [0, 0, 0] max = [4, 0, 4] }"), example);
  }
}
