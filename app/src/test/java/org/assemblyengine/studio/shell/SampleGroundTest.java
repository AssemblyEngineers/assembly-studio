package org.assemblyengine.studio.shell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The sample's picture was rendered on Dark's canvas. Welcome lifts it off that ground so the
/// thumbnail sits on the canvas color of the theme in use, without a dark fringe on Light.
class SampleGroundTest {
  private static final Color GROUND = new Color(0x13, 0x15, 0x18);
  private static final Color ROOF = new Color(0x40, 0xa0, 0x80);

  @Test
  void groundClearsAndAnOutlineBlendKeepsTheShapesColorAtItsShare() {
    // A 7 by 7 picture: ground on the left two columns, a blend half way between ground and roof
    // in the third, and roof from the fourth on.
    var picture = new BufferedImage(7, 7, BufferedImage.TYPE_INT_RGB);
    var half =
        new Color(
            (GROUND.getRed() + ROOF.getRed()) / 2,
            (GROUND.getGreen() + ROOF.getGreen()) / 2,
            (GROUND.getBlue() + ROOF.getBlue()) / 2);
    for (int y = 0; y < 7; y++) {
      for (int x = 0; x < 7; x++) {
        var color = x < 2 ? GROUND : x == 2 ? half : ROOF;
        picture.setRGB(x, y, color.getRGB());
      }
    }

    var lifted = SampleGround.lift(picture, GROUND);

    assertEquals(0, lifted.getRGB(0, 3) >>> 24, "the ground is clear");
    var edge = new Color(lifted.getRGB(2, 3), true);
    assertTrue(Math.abs(edge.getAlpha() - 128) <= 3, "the blend keeps half: " + edge.getAlpha());
    assertTrue(Math.abs(edge.getGreen() - ROOF.getGreen()) <= 3, "the blend is roof colored");
    assertEquals(ROOF.getRGB(), lifted.getRGB(5, 3), "the roof is untouched");
  }

  @Test
  void theThumbnailGroundIsTheCanvasOfTheThemeInUse() throws Exception {
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var preview = new SamplePreview();
        preview.setSize(preview.getPreferredSize());
        var image =
            new BufferedImage(preview.getWidth(), preview.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        preview.paint(g);
        g.dispose();
        // The recorded picture's top left is open sky, well inside the rounded outline.
        int inset = StudioTheme.px("space-8");
        assertEquals(
            StudioTheme.color("surface-canvas").getRGB(),
            image.getRGB(inset, inset),
            theme + " shows its own canvas behind the pavilion");
      });
    }
  }
}
