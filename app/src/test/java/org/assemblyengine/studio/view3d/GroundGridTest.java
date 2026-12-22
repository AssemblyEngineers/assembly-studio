package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Where the ground grid lies. The world bounds below are the ones the bundled samples' world tiles
/// report: the pavilion's synthetic meadow reaches from -4 to 1, and the recorded neotrains terrain
/// from the bottom of the world to the sea at 63, beside a synthetic tile from 48 to 101. The
/// design bounds are made up to lie on that ground.
class GroundGridTest {
  @Test
  void aSampleOnShallowGroundKeepsTheGridUnderItsLowestCell() {
    var meadow = new Bounds(0, 0, -4, 1);
    var pavilion = new Bounds(0, 0, 1, 10);

    assertEquals(
        Optional.of(new GroundGrid.Floor(-4, false)),
        GroundGrid.floor(List.of(meadow), List.of(pavilion)));
  }

  @Test
  void aDesignWithNoWorldKeepsTheGridUnderItsLowestCell() {
    assertEquals(
        Optional.of(new GroundGrid.Floor(3, false)),
        GroundGrid.floor(List.of(), List.of(new Bounds(0, 0, 3, 9))));
  }

  @Test
  void capturedTerrainPutsTheGridOnItsLowestSurfaceBehindTheScene() {
    // Under the bottom of the world, at -64, the grid's fade ended before the canvas around the
    // terrain, so the neotrains view showed none.
    var terrain =
        List.of(
            new Bounds(64, -64, -64, 63),
            new Bounds(128, -64, -64, 63),
            new Bounds(64, 0, -64, 63),
            new Bounds(128, 0, -64, 63),
            new Bounds(128, -128, 48, 101));
    var design = List.of(new Bounds(64, -64, 60, 68));

    assertEquals(Optional.of(new GroundGrid.Floor(63, true)), GroundGrid.floor(terrain, design));
  }

  /// A line is a framebuffer pixel wide, so it is twice as heavy on a display of scale 1 as on one
  /// of scale 2 unless it is drawn with half the ink.
  @Test
  void aLineKeepsItsWeightWhateverTheDisplayScale() {
    assertEquals(0.5f, GroundGrid.weight(1));
    assertEquals(0.75f, GroundGrid.weight(1.5f));
    assertEquals(1f, GroundGrid.weight(2));
    assertEquals(1f, GroundGrid.weight(3));
  }

  @Test
  void noTilesMeansNoGrid() {
    assertEquals(Optional.empty(), GroundGrid.floor(List.of(), List.of()));
  }
}
