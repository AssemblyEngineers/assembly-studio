package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/// Layout sizes at representative window widths.
class WorkspaceFitTest {
  private static final int[][] ROWS = {
    {960, 640, 0, 496, 418, 0, 157},
    {1024, 680, 0, 496, 482, 0, 167},
    {1280, 800, 284, 496, 448, 0, 196},
    {1440, 900, 284, 508, 596, 0, 221},
    {1920, 983, 240, 590, 692, 340, 241},
  };

  @Test
  void matchesTheDefaultFitTable() {
    for (var row : ROWS) {
      var fit = WorkspaceFit.of(row[0], row[1]);
      assertEquals(
          new WorkspaceFit(row[2], row[3], row[4], row[5], row[6]), fit, row[0] + " × " + row[1]);
    }
  }

  @Test
  void matchesTheExceptions() {
    assertEquals(520, WorkspaceFit.of(1670, 900).preview());
    assertEquals(512, WorkspaceFit.of(1670, 900).editor());
    var plan = WorkspaceFit.of(960, 640, WorkspaceFit.Mode.PLAN, 0);
    assertEquals(360, plan.left());
    assertEquals(554, plan.preview());
    assertEquals(0, plan.editor());
    assertEquals(484, WorkspaceFit.of(960, 640, WorkspaceFit.Mode.REVIEW, 0).editor());
    assertEquals(430, WorkspaceFit.of(960, 640, WorkspaceFit.Mode.REVIEW, 0).preview());
    var review = WorkspaceFit.of(960, 640, WorkspaceFit.Mode.REVIEW, 280);
    assertEquals(308, review.editor());
    assertEquals(320, review.preview());
  }

  @Test
  void everyWidthAddsUpAndKeepsTheMinima() {
    for (int width = 960; width <= 1920; width++)
      for (var mode : WorkspaceFit.Mode.values()) {
        var fit = WorkspaceFit.of(width, 640, mode, 0);
        boolean pair = mode != WorkspaceFit.Mode.PLAN;
        int dividers = (pair ? 1 : 0) + (fit.left() > 0 ? 1 : 0) + (fit.right() > 0 ? 1 : 0);
        assertEquals(
            width,
            fit.left() + fit.right() + fit.editor() + fit.preview() + 40 + 6 * dividers,
            mode + " at " + width);
        int minPreview = mode == WorkspaceFit.Mode.REVIEW || width < 1260 ? 320 : 420;
        assertTrue(fit.preview() >= minPreview, mode + " at " + width);
        if (pair) assertTrue(fit.editor() >= 300, mode + " at " + width);
        assertTrue(640 - 44 - 24 - fit.drawer() - 6 >= 260, "the drawer leaves the pair its floor");
      }
  }
}
