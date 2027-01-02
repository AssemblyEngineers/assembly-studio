package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The built-in scene under a cut region, a plain cutaway height and a section, in every theme. The
/// assertions read the scene's own pixels and picks at fixed places, never the status line that
/// names the cut: the brick tower under the region is shorter and the tower beside it is whole, and
/// the cell a ray finds follows what is drawn.
class CutRegionScreenshotTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));

  // Where the scene shows, in the pane's pixels, from the camera set below. The nearer tower is
  // seven blocks tall and the farther one five.
  private static final int[] NEAR_TOWER_TOP = {325, 240};
  private static final int[] FAR_TOWER_TOP = {458, 178};
  private static final int[] RED_CUBE = {293, 348};
  private static final Rectangle FAR_TOWER = new Rectangle(430, 165, 60, 75);

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aRegionOpensOneTowerAHeightOpensBothAndASectionOpensASide(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var scene = new TestScene();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(scene);
      pane[0].moveTo(new Camera(14, 3, 8, Math.toRadians(215), Math.toRadians(35), 26));
    });
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane[0]);
      for (int i = 0; i < View3dPaneTest.DRAWS_BEFORE_COMPARING; i++) {
        cut(pane[0], i % 2 == 0 ? CutRegion.above(1000) : null);
      }
      var none = shoot(pane[0], "cut-region-none-" + theme.id());
      assertTower(pane[0], scene, NEAR_TOWER_TOP, true);
      assertTower(pane[0], scene, FAR_TOWER_TOP, true);
      // What shows where no cell is: the canvas and the ground grid, which a cut never takes, so a
      // pixel of a cut tower is compared with the same pixel of a frame with every cell cut.
      cut(pane[0], CutRegion.above(-1000));
      var stage = shoot(pane[0], "cut-region-stage-" + theme.id());
      assertNotEquals(at(stage, NEAR_TOWER_TOP), at(none, NEAR_TOWER_TOP), "the nearer tower");
      assertNotEquals(at(stage, FAR_TOWER_TOP), at(none, FAR_TOWER_TOP), "the farther tower");
      assertNotEquals(at(stage, RED_CUBE), at(none, RED_CUBE), "the red cube shows");

      // The nearer tower stands at x 8 to 9 and z 8 to 9. Cut it from level 4.
      cut(pane[0], CutRegion.over(8, 9, 4, 8, 9));
      var region = shoot(pane[0], "cut-region-tower-" + theme.id());
      assertEquals(
          at(stage, NEAR_TOWER_TOP),
          at(region, NEAR_TOWER_TOP),
          "the cut tower lost its upper part");
      assertEquals(
          crop(none, FAR_TOWER), crop(region, FAR_TOWER), "the tower beside it is untouched");
      assertEquals(at(none, RED_CUBE), at(region, RED_CUBE), "so is the red cube");
      assertTower(pane[0], scene, NEAR_TOWER_TOP, false);
      assertTower(pane[0], scene, FAR_TOWER_TOP, true);

      // The old cutaway height cuts both towers, and so does a region as wide as the scene.
      cut(pane[0], CutRegion.above(3));
      var height = shoot(pane[0], "cut-region-height-" + theme.id());
      assertEquals(at(stage, NEAR_TOWER_TOP), at(height, NEAR_TOWER_TOP));
      assertEquals(
          at(stage, FAR_TOWER_TOP), at(height, FAR_TOWER_TOP), "the farther tower is cut too");
      assertNotEquals(crop(none, FAR_TOWER), crop(height, FAR_TOWER));
      assertEquals(at(none, RED_CUBE), at(height, RED_CUBE), "the cube is below the height");
      assertTower(pane[0], scene, FAR_TOWER_TOP, false);
      cut(pane[0], CutRegion.over(-1000, 1000, 4, -1000, 1000));
      var wide = shoot(pane[0], "cut-region-wide-" + theme.id());
      assertEquals(at(stage, FAR_TOWER_TOP), at(wide, FAR_TOWER_TOP));
      assertEquals(
          crop(height, FAR_TOWER), crop(wide, FAR_TOWER), "a height is a region open on x and z");

      // The section takes the side of the scene nearest the camera, from z 9 on.
      cut(pane[0], null);
      SwingUtilities.invokeAndWait(() -> pane[0].cutSection());
      View3dPaneTest.awaitCurrentSceneFrame(pane[0]);
      var section = shoot(pane[0], "cut-region-section-" + theme.id());
      assertTrue(pane[0].cutRegion().aboveLevel().isEmpty(), "a section is no cutaway height");
      assertNotEquals(at(none, RED_CUBE), at(section, RED_CUBE), "the red cube was on that side");
      assertEquals(
          crop(none, FAR_TOWER), crop(section, FAR_TOWER), "the other tile is on the far side");
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  // What a ray through a pixel of the nearer tower finds: a cell of its upper part while it stands,
  // and nothing of it once the region takes that part.
  private static void assertTower(View3dPane pane, TestScene scene, int[] pixel, boolean standing)
      throws Exception {
    var ray = new Ray[1];
    SwingUtilities.invokeAndWait(() -> ray[0] = pane.rayAt(pixel[0], pixel[1]));
    var hit = WorldCellPick.pick(ray[0], pane.cutRegion(), scene.meshes());
    if (standing) {
      assertNotNull(hit, "a ray at " + Arrays.toString(pixel) + " finds the tower");
      assertTrue(hit.cell().y() >= 4, "it finds the upper part: " + hit.cell());
    } else {
      assertTrue(
          hit == null || hit.cell() == null || hit.cell().y() < 4,
          "it finds nothing of the upper part: " + (hit == null ? null : hit.cell()));
    }
  }

  // Waits for the frame with this cut. Counting frames would take a late frame of the cut before.
  private static void cut(View3dPane pane, CutRegion region) throws Exception {
    SwingUtilities.invokeAndWait(() -> pane.cutRegion(region));
    View3dPaneTest.awaitCurrentSceneFrame(pane);
  }

  private static BufferedImage shoot(View3dPane pane, String name) throws Exception {
    var image = View3dPaneTest.paint(pane);
    Files.createDirectories(OUT);
    ImageIO.write(image, "png", OUT.resolve(name + ".png").toFile());
    return image;
  }

  private static int at(BufferedImage image, int[] pixel) {
    return image.getRGB(pixel[0], pixel[1]);
  }

  private static int crop(BufferedImage image, Rectangle area) {
    return Arrays.hashCode(
        image.getRGB(area.x, area.y, area.width, area.height, null, 0, area.width));
  }
}
