package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.view3d.View3dPane.Shown;
import org.junit.jupiter.api.Test;

/// What the selection messages and Reveal say about a cut region, and what Reveal moves.
class SelectionObstructionRegionTest {
  // A house at x 10 to 20, z 5 to 9, from level 64 to 70.
  private static final Shown HOUSE = new Shown("house", 64, 70, false, 10, 20, 5, 9);

  @Test
  void theOldCutawayKeepsItsWording() {
    var hidden = SelectionObstruction.at(HOUSE, CutRegion.above(60), false);

    assertEquals("The 3D cutaway at Y 60 hides house, which starts at Y 64.", hidden.message());
    assertEquals("Reveal above cutaway", hidden.revealLabel());
  }

  @Test
  void aRegionHidesASelectionOnlyWhenItCoversTheWholeSelection() {
    assertTrue(HOUSE.hiddenByCut(CutRegion.over(0, 30, 64, 0, 30)));
    assertFalse(HOUSE.hiddenByCut(CutRegion.over(0, 30, 68, 0, 30)), "the base still shows");
    assertFalse(HOUSE.hiddenByCut(CutRegion.over(12, 30, 64, 0, 30)), "a wall still shows");
    assertFalse(HOUSE.hiddenByCut(null));
  }

  @Test
  void aNeighbourCutLeavesTheSelectionUnobstructed() {
    assertNull(SelectionObstruction.at(HOUSE, CutRegion.over(40, 50, 0, 40, 50), false));
  }

  @Test
  void aRegionMessageNamesTheRegionAndTheLabelSaysItMovesIt() {
    var region = CutRegion.over(0, 30, 64, 0, 30);
    var hidden = SelectionObstruction.at(HOUSE, region, false);

    assertEquals("The 3D cutaway (X 0 to 30, Y from 64, Z 0 to 30) hides house.", hidden.message());
    assertEquals("Move cutaway off selection", hidden.revealLabel());
    assertEquals(
        "Show design and move cutaway", SelectionObstruction.at(HOUSE, region, true).revealLabel());
  }

  @Test
  void revealMovesOnlyTheActiveFaceJustClearOfTheSelection() {
    var raised = HOUSE.revealedFrom(CutRegion.over(0, 30, 64, 0, 30));
    assertEquals(CutRegion.over(0, 30, 71, 0, 30), raised);

    var oldCut = HOUSE.revealedFrom(CutRegion.above(60));
    assertEquals(CutRegion.above(70), oldCut, "the old cutaway rises to the selection's top");

    var section =
        new CutRegion(
            CutRegion.OPEN_LOW,
            40,
            CutRegion.OPEN_LOW,
            CutRegion.OPEN_HIGH,
            CutRegion.OPEN_LOW,
            CutRegion.OPEN_HIGH,
            CutRegion.Face.MAX_X);
    assertEquals(9, HOUSE.revealedFrom(section).maxX());
  }

  @Test
  void aRevealThatLeavesNoCellsClearsTheCut() {
    var capped = new CutRegion(0, 30, 64, 70, 0, 30, CutRegion.Face.MIN_Y);

    assertNull(HOUSE.revealedFrom(capped));
  }

  @Test
  void revealRemainsOnlyForWhatStillHidesTheSelection() {
    var region = CutRegion.over(0, 30, 64, 0, 30);
    var original = SelectionObstruction.at(HOUSE, region, true);
    var now = SelectionObstruction.at(HOUSE, region, false);

    var left = now.remainingFrom(original);
    assertEquals(region, left.cut());
    assertFalse(left.designHidden());
  }
}
