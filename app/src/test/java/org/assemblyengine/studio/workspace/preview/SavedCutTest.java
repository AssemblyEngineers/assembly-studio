package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.view3d.CutRegion;
import org.junit.jupiter.api.Test;

/// The mapping between saved cut state and the cut region, including a site saved with only a
/// height.
class SavedCutTest {
  private static SiteState.View view(Integer height, SiteState.CutBox box) {
    return new SiteState.View(null, null, "SCENE", false, height, null, null, null, box);
  }

  @Test
  void aSavedHeightOpensAsTheOldCutaway() {
    assertEquals(CutRegion.above(72), PreviewPresentation.savedCut(view(72, null)));
  }

  @Test
  void aSavedHeightIsWrittenBackAsAHeightAndNotABox() {
    var region = CutRegion.above(72);

    assertEquals(72, PreviewPresentation.savedHeight(region));
    assertNull(PreviewPresentation.savedBox(region));
  }

  @Test
  void aBoundedRegionRoundTripsThroughABox() {
    var region = CutRegion.over(10, 20, 64, 5, 9);

    var box = PreviewPresentation.savedBox(region);
    assertNull(PreviewPresentation.savedHeight(region));
    assertEquals(region, PreviewPresentation.savedCut(view(null, box)));
  }

  @Test
  void aBoxWinsOverAHeightAndABadBoxLeavesTheViewUncut() {
    var region = CutRegion.over(10, 20, 64, 5, 9);

    assertEquals(
        region, PreviewPresentation.savedCut(view(50, PreviewPresentation.savedBox(region))));
    assertNull(
        PreviewPresentation.savedCut(
            view(50, new SiteState.CutBox(9, 3, null, null, null, null, "MIN_X"))));
    assertNull(
        PreviewPresentation.savedCut(
            view(null, new SiteState.CutBox(1, 3, null, null, null, null, "SIDEWAYS"))));
  }

  @Test
  void noSavedCutIsNoCut() {
    assertNull(PreviewPresentation.savedCut(view(null, null)));
  }
}
