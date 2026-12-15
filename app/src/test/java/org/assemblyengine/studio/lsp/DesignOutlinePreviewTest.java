package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.lsp.DesignState.Cells;
import org.assemblyengine.studio.lsp.DesignState.Facts;
import org.assemblyengine.studio.lsp.DesignState.OutlinePreview;
import org.junit.jupiter.api.Test;

class DesignOutlinePreviewTest {
  private final Facts declared = Facts.empty().withShapes(1);

  @Test
  void aPreviewOfDeclarationsNamesWhatTheCutCanDraw() {
    var design = new DesignState(declared, false);
    assertEquals(
        "Showing design outlines. No compiled cells are shown.",
        design.preview(OutlinePreview.HERE).orElseThrow());
    assertEquals(
        "No design outlines here. No compiled cells are shown.",
        design.preview(OutlinePreview.ELSEWHERE).orElseThrow());
    assertEquals(
        "Design outlines are hidden. No compiled cells are shown.",
        design.preview(OutlinePreview.HIDDEN).orElseThrow());
  }

  @Test
  void aCellReadingStillDistinguishesAnEmptyDesignFromAnEmptyLayer() {
    assertEquals("The shapes make no cells.", new DesignState(declared).preview().orElseThrow());
    var otherLayers = new DesignState(declared.withCells(Cells.ELSEWHERE));
    assertEquals("No cells on this layer.", otherLayers.preview(OutlinePreview.HERE).orElseThrow());
  }

  @Test
  void theOutlineCaptionDoesNotDisplaceFindingsOrReviews() {
    var blocked = new DesignState(declared.withErrors(1, "design.ae"));
    assertEquals(
        "A finding in design.ae blocks the preview.",
        blocked.preview(OutlinePreview.HERE).orElseThrow());
    assertTrue(new DesignState(declared.withReview(true)).preview(OutlinePreview.HERE).isEmpty());
  }
}
