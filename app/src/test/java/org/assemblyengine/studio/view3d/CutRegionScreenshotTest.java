package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The built-in scene with a cut region over one tower and a section from one side, in every theme.
/// The screenshots are for looking at: the tower under the region is shorter, the one beside it is
/// whole. The assertions say the pictures differ and that the picks follow the region.
class CutRegionScreenshotTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aRegionOpensOneTowerAndASectionOpensASide(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].moveTo(new Camera(14, 3, 8, Math.toRadians(215), Math.toRadians(35), 26));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var whole = shoot(pane[0], "cut-region-none-" + theme.id());

      // The brick tower stands at x 8 to 9 and z 8 to 9, seven blocks tall. Cut it from level 4.
      var region = CutRegion.over(8, 9, 4, 8, 9);
      long frames = pane[0].framesDrawn();
      SwingUtilities.invokeAndWait(() -> pane[0].cutRegion(region));
      View3dPaneTest.awaitFrames(pane[0], frames + 1);
      var opened = shoot(pane[0], "cut-region-tower-" + theme.id());
      assertNotEquals(pixels(whole), pixels(opened), "the tower changed");

      // The old cutaway height and a region that is bounded far beyond the scene draw alike.
      frames = pane[0].framesDrawn();
      SwingUtilities.invokeAndWait(() -> pane[0].cutAbove(3));
      View3dPaneTest.awaitFrames(pane[0], frames + 1);
      var height = shoot(pane[0], "cut-region-height-" + theme.id());
      frames = pane[0].framesDrawn();
      SwingUtilities.invokeAndWait(
          () -> pane[0].cutRegion(CutRegion.over(-1000, 1000, 4, -1000, 1000)));
      View3dPaneTest.awaitFrames(pane[0], frames + 1);
      var wide = shoot(pane[0], "cut-region-wide-" + theme.id());
      assertEquals(sceneOf(height), sceneOf(wide), "a height is the region open on x and z");

      frames = pane[0].framesDrawn();
      SwingUtilities.invokeAndWait(() -> pane[0].cutSection());
      View3dPaneTest.awaitFrames(pane[0], frames + 1);
      var section = shoot(pane[0], "cut-region-section-" + theme.id());
      assertNotEquals(pixels(opened), pixels(section), "the section changed the picture");
      assertTrue(pane[0].cutRegion().aboveLevel().isEmpty(), "a section is no cutaway height");
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static BufferedImage shoot(View3dPane pane, String name) throws Exception {
    var image = View3dPaneTest.paint(pane);
    Files.createDirectories(OUT);
    ImageIO.write(image, "png", OUT.resolve(name + ".png").toFile());
    return image;
  }

  // The scene without the header and the status line, whose text names the cut.
  private static int sceneOf(BufferedImage image) {
    int top = 40;
    int rows = image.getHeight() - top - 40;
    return java.util.Arrays.hashCode(
        image.getRGB(0, top, image.getWidth(), rows, null, 0, image.getWidth()));
  }

  private static int pixels(BufferedImage image) {
    return java.util.Arrays.hashCode(
        image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()));
  }
}
