package org.assemblyengine.studio.schematic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.serve.Point;
import org.junit.jupiter.api.Test;

class SchematicLevelPickTest {
  private static SchematicView top() {
    var view = new SchematicView();
    view.setSize(420, 320);
    // Design cells at the cut, Y -62, two below the ground at -60.
    view.setSlice(
        new Box(0, -70, 0, 15, -55, 15),
        Map.of("area", List.of(new Run(-62, 5, 4, 8, "write", "stone"))),
        null);
    view.setMode(SchematicView.Mode.PLAN);
    view.setLayerY(-62);
    view.doLayout();
    return view;
  }

  private static Point pick(
      SchematicView view, long x, java.util.function.BiFunction<Long, Long, Point> ground) {
    var at = view.placementPixel(x, -62, 5);
    return view.levelCell((int) at[0], (int) at[1], ground);
  }

  @Test
  void aPickInTopOffTheCellsTakesTheGroundNotTheCut() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = top();
      assertEquals(
          new Point(13, -60, 5),
          pick(view, 13, (x, z) -> new Point(x, -60, z)),
          "ground, not the cut two blocks below it");
    });
  }

  @Test
  void aPickOnAShownCellKeepsTheCellsSurface() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = top();
      assertEquals(new Point(6, -62, 5), pick(view, 6, (x, z) -> new Point(x, -60, z)));
    });
  }

  @Test
  void aWorldPatchHeightIsTheFacePlaneSoTheLevelIsTheCellUnderIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = top();
      var heights = new int[16 * 16];
      java.util.Arrays.fill(heights, -60);
      view.setWorld(
          List.of(
              new SchematicView.WorldPatch(
                  0,
                  0,
                  new java.awt.image.BufferedImage(
                      16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB),
                  heights)));
      assertEquals(new Point(13, -61, 5), pick(view, 13, null));
    });
  }

  @Test
  void withNoGroundKnownThereIsNoLevelToPick() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = top();
      assertNull(pick(view, 13, (x, z) -> null));
      assertNull(pick(view, 13, null));
    });
  }
}
