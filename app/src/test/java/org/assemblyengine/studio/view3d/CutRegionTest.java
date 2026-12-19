package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.junit.jupiter.api.Test;

/// The cut region value, the cutaway height it replaces, and the picks and tile rules that read it.
class CutRegionTest {
  @Test
  void theOldCutawayHeightIsTheRegionOpenOnXAndZFromJustAboveIt() {
    var region = CutRegion.above(70);

    assertEquals(71, region.minY());
    assertEquals(CutRegion.OPEN_HIGH, region.maxY());
    assertEquals(CutRegion.OPEN_LOW, region.minX());
    assertEquals(CutRegion.Face.MIN_Y, region.active());
    assertEquals(70, region.aboveLevel().getAsInt());
    assertEquals("above Y 70", region.describe());
    assertFalse(region.hidesCell(5, 70, 5), "the block at the cut level stays");
    assertTrue(region.hidesCell(-900, 71, 4000));
  }

  @Test
  void aHeightWithNoRoomAboveItIsNoRegion() {
    assertNull(CutRegion.above(Integer.MAX_VALUE));
  }

  @Test
  void aBoundedRegionIsNotTheOldCutawayAndNamesItsBounds() {
    var region = CutRegion.over(10, 20, 64, 5, 9);

    assertTrue(region.aboveLevel().isEmpty());
    assertEquals("X 10 to 20, Y from 64, Z 5 to 9", region.describe());
    assertTrue(region.hidesCell(15, 80, 7));
    assertFalse(region.hidesCell(21, 80, 7), "a neighbour beside it stays whole");
    assertFalse(region.hidesCell(15, 63, 7));
  }

  @Test
  void aPointOnTheEdgeOfAClosedSideIsNotInside() {
    var region = CutRegion.over(10, 20, 64, 5, 9);

    assertTrue(region.hidesPoint(10.5, 70, 7));
    assertFalse(region.hidesPoint(10.0, 70, 7));
    assertFalse(region.hidesPoint(21.0, 70, 7), "the region's far edge is at max + 1");
    assertFalse(region.hidesPoint(15, 64.0, 7), "the face of the cell below the region stays");
  }

  @Test
  void aSectionHidesOneSideOfAPlaneAndStepsByBlock() {
    var section = CutRegion.section(CutRegion.Face.MIN_Z, 40);

    assertTrue(section.hidesCell(0, 0, 40));
    assertFalse(section.hidesCell(0, 0, 39));
    assertEquals(41, section.stepped(1).activeAt());
    assertEquals(39, section.stepped(-1).activeAt());
    assertEquals(CutRegion.Face.MIN_Z, section.stepped(1).active());
  }

  @Test
  void steppingTheActiveFacePastTheOppositeBoundLeavesNoRegion() {
    var thin = new CutRegion(0, 4, 10, 10, 0, 4, CutRegion.Face.MIN_Y);

    assertNull(thin.stepped(1));
    assertEquals(9, thin.stepped(-1).minY());
  }

  @Test
  void aRegionNeedsCellsAndABoundedActiveFace() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new CutRegion(5, 4, 0, 1, 0, 1, CutRegion.Face.MIN_X));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CutRegion(
                CutRegion.OPEN_LOW, CutRegion.OPEN_HIGH, 0, 1, 0, 1, CutRegion.Face.MIN_X));
  }

  @Test
  void theRendererCornersAreOpenFarOutAndEmptyWithNoRegion() {
    var above = CutRegion.above(70);

    assertEquals(71f, above.lowCorner()[1]);
    assertTrue(above.lowCorner()[0] < -1e8f);
    assertTrue(above.highCorner()[1] > 1e8f);
    assertTrue(CutRegion.noLowCorner()[1] > CutRegion.noHighCorner()[1], "no point is inside");
  }

  @Test
  void aTileIsOpenedUpOnlyWhereTheRegionCoversItsColumns() {
    var reveal =
        new TilePlan.Reveal(Optional.empty(), Optional.of(CutRegion.over(0, 20, 64, 0, 20)));

    assertTrue(TilePlan.full(0, 0, reveal, java.util.OptionalInt.of(80)));
    assertFalse(TilePlan.full(1, 0, reveal, java.util.OptionalInt.of(80)), "a neighbour tile");
    assertFalse(TilePlan.full(0, 0, reveal, java.util.OptionalInt.of(63)), "nothing at the cut");
    assertTrue(TilePlan.full(0, 0, reveal, java.util.OptionalInt.empty()), "top not known yet");
  }

  @Test
  void aDesignPickSkipsTheCellsInsideTheRegionAndStopsAtTheOnesBesideIt() {
    var index = new DesignIndex();
    index.add(
        new DesignCellsFile(
            new Span(new Point(0, -512, 0), new Point(63, 511, 63)),
            List.of(
                new Run(
                    0, 5, 3, 10, Role.WRITE, List.of("row"), "minecraft:stone", false, false))));

    // The region takes x 4 to 6 of the run: a ray over x 5 falls through, one over x 2 and x 8
    // hits.
    var cut = new CutRegion(4, 6, 5, 5, 3, 3, CutRegion.Face.MIN_X);
    assertTrue(index.pick(ray(5.5), cut).isEmpty());
    assertEquals(2, index.pick(ray(2.5), cut).orElseThrow().x());
    assertEquals(8, index.pick(ray(8.5), cut).orElseThrow().x());
    assertEquals(5, index.pick(ray(5.5), null).orElseThrow().x());
  }

  private static Ray ray(double x) {
    return new Ray(new double[] {x, 20, 3.5}, new double[] {0, -1, 0});
  }
}
