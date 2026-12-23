package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.DoublePredicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Where along a ray see-through dims the world, which is where picking looks past a face.
class SeeThroughRayTest {
  private static final Ray DOWN = down(4.5, 4.5);

  // A bent tunnel is several boxes, and the ray may cross them in any order of the list.
  @Test
  void anElementOfSeveralBoxesDimsAsFarAsTheFarthestOfThem() {
    var boxes = List.of(new Box(4, 30, 4, 4, 30, 4), box(10), box(20));
    var dimmed = new GlScene.SeeThrough(0, 0, 0, 0, boxes).dimmed(DOWN);
    // The farthest box ends at y 10, and grown by the margin it is left at a distance of 93.
    assertTrue(dimmed.test(92.5));
    assertFalse(dimmed.test(93.5));
  }

  @Test
  void nearbySeeThroughDimsASphereAboutTheCamerasTarget() throws Exception {
    var dimmed = new DoublePredicate[5];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new TestScene(), text -> {});
      try {
        pane.moveTo(new Camera(4.5, 40, 4.5, 0, 1, 60));
        pane.setSeeThrough(true);
        dimmed[0] = pane.dimmedAlong(DOWN);
        dimmed[1] = pane.dimmedAlong(down(4.5 + 23.9, 4.5));
        dimmed[2] = pane.dimmedAlong(down(4.5 - 23.9, 4.5));
        dimmed[3] = pane.dimmedAlong(down(4.5, 4.5 + 23.9));
        dimmed[4] = pane.dimmedAlong(down(4.5, 4.5 - 23.9));
      } finally {
        pane.close();
      }
    });
    // Down through the target the sphere runs from y 64 to y 16.
    assertFalse(dimmed[0].test(35.9));
    assertTrue(dimmed[0].test(36.1));
    assertTrue(dimmed[0].test(83.9));
    assertFalse(dimmed[0].test(84.1));
    // Its sides are 24 blocks from the target, level with it.
    for (int side = 1; side < dimmed.length; side++) assertTrue(dimmed[side].test(60), "" + side);
  }

  private static Box box(int y) {
    return new Box(4, y, 4, 4, y, 4);
  }

  private static Ray down(double x, double z) {
    return new Ray(new double[] {x, 100, z}, new double[] {0, -1, 0});
  }
}
