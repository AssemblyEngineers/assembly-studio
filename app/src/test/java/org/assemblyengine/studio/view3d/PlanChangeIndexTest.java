package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCells.Content;
import org.junit.jupiter.api.Test;

class PlanChangeIndexTest {
  private static final Content AIR = new Content("minecraft:air", Map.of(), null);
  private static final Content STONE = new Content("minecraft:stone", Map.of(), null);

  private static Change cell(String element, int x, int y, int z) {
    return new Change(x, y, z, element, AIR, STONE);
  }

  @Test
  void cellsOfOneElementThatTouchEvenAtACornerAreOneGroup() {
    var index =
        PlanChangeIndex.of(
            List.of(cell("path", 0, 0, 0), cell("path", 1, 1, 1), cell("path", 3, 1, 1)));

    assertEquals(
        List.of(
            new PlanChangeIndex.Group("path", new SliceSource.Extent(0, 0, 0, 1, 1, 1), 2),
            new PlanChangeIndex.Group("path", new SliceSource.Extent(3, 1, 1, 3, 1, 1), 1)),
        index.groups());
    assertEquals(new SliceSource.Extent(0, 0, 0, 3, 1, 1), index.extent());
  }

  @Test
  void elementsThatTouchStayApartAndTheOneThatChangesMostComesFirst() {
    var index =
        PlanChangeIndex.of(
            List.of(
                cell("post", 0, 0, 0),
                cell("deck", 1, 0, 0),
                cell("deck", 2, 0, 0),
                cell(null, 0, 0, 1)));

    var elements = new ArrayList<String>();
    for (var group : index.groups()) elements.add(group.element());
    var expected = new ArrayList<String>();
    expected.add("deck");
    expected.add(null);
    expected.add("post");
    assertEquals(expected, elements);
  }

  @Test
  void aBentGroupIsFollowedBackToCellsBeforeItsFirst() {
    // The cell first in order is the end of one arm, and the other arm is reached only through the
    // row above.
    var cells = new ArrayList<Change>();
    for (int x = 0; x < 6; x++) cells.add(cell("wall", x, 1, 0));
    cells.add(cell("wall", 5, 0, 0));
    cells.add(cell("wall", 0, 0, 0));

    assertEquals(1, PlanChangeIndex.of(cells).groups().size());
  }

  @Test
  void aRayFindsTheFirstChangeItAcceptsFromAnySide() {
    var index =
        PlanChangeIndex.of(
            List.of(cell("a", -3, 64, 2), cell("b", -1, 64, 2), cell("c", 4, 64, 2)));
    var east = new Ray(new double[] {-10, 64.5, 2.5}, new double[] {1, 0, 0});
    var west = new Ray(new double[] {10, 64.5, 2.5}, new double[] {-2, 0, 0});

    var first = index.first(east, change -> true);
    assertEquals("a", first.change().element());
    assertEquals(7, first.distance(), 1e-9);
    assertEquals(
        "b", index.first(east, change -> !change.element().equals("a")).change().element());
    var back = index.first(west, change -> true);
    assertEquals("c", back.change().element());
    assertEquals(2.5, back.distance(), 1e-9);
    assertNull(
        index.first(
            new Ray(new double[] {-10, 65.5, 2.5}, new double[] {1, 0, 0}), change -> true));
  }

  @Test
  void aSlantedRayPassesThroughEveryCellOnItsWay() {
    var index = PlanChangeIndex.of(List.of(cell("floor", 5, 0, 5), cell("floor", 0, 0, 0)));
    var down = new Ray(new double[] {0.5, 10.5, 0.5}, new double[] {0.5, -1, 0.5});

    var hit = index.first(down, change -> true);
    assertEquals(5, hit.change().x());
    assertEquals(9.5, hit.distance(), 1e-9);
  }

  @Test
  void aCellIsFoundOnlyWhereThePlanChangesIt() {
    var index = PlanChangeIndex.of(List.of(cell("a", 7, -60, 30_000_000)));

    assertEquals("a", index.at(7, -60, 30_000_000).element());
    assertNull(index.at(8, -60, 30_000_000));
    assertNull(PlanChangeIndex.of(List.of()).at(0, 0, 0));
    assertNull(PlanChangeIndex.of(List.of()).extent());
  }
}
