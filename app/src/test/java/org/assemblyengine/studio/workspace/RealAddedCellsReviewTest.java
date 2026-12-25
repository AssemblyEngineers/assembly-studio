package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/// An agent's added platform is drawn and framed in the comparison.
class RealAddedCellsReviewTest extends RealAddedCellsReviewSupport {
  @Test
  void anAgentsAddedPlatformIsDrawnAndFramedAfter() throws Exception {
    try (var review = open(true)) {
      review.platformIsDrawnAndFramed();
      assertEquals(
          "",
          edt(() -> review.pane().reviewSaysForTest(true)),
          () ->
              "the checkpoint kept cells: "
                  + proposals(review.view().proposals()).review().beforeUnread());
      review.selectingAnElementFramesItInBothViews();
    }
    noEngineLeftRunning();
  }
}
