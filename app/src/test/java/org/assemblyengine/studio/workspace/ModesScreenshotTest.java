package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Top, Side and the separate recorded profile in each theme: the recorded design cells, selected
/// plan cells and the test feeder's lines. The assertions check the views drew data.
class ModesScreenshotTest {
  private static final String PLAN = "p-6078b9ce6df0ac89";
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));

  private static BufferedImage capture(WorkspaceView view) throws Exception {
    var pane = view.view3dPane();
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      WorkspaceModesTest.layoutAll(pane);
      var g = image.createGraphics();
      pane.paint(g);
      g.dispose();
    });
    return image;
  }

  private static void write(BufferedImage image, String name, Theme theme) throws Exception {
    Files.createDirectories(OUT);
    ImageIO.write(
        image,
        "png",
        OUT.resolve(name + "-" + theme.name().toLowerCase(Locale.ROOT) + ".png").toFile());
  }

  private static int distinctColors(BufferedImage image) {
    var colors = new HashSet<Integer>();
    for (int y = 0; y < image.getHeight(); y += 2)
      for (int x = 0; x < image.getWidth(); x += 2) colors.add(image.getRGB(x, y));
    return colors.size();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void topSideAndRecordedProfileInEachTheme(Theme theme) throws Exception {
    var site = DemoSite.open(Path.of("..", "demo", "sites", "neotrains-east"));
    var holder = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      holder[0] = new WorkspaceView(site);
      holder[0].view3dPane().setSize(960, 600);
    });
    var view = holder[0];
    try {
      var result = PlanInspection.inspect(site.root(), PLAN);

      // The layer and the section with the most cells, with one element selected.
      SwingUtilities.invokeAndWait(() -> {
        view.run("scene.mode-plan");
        var slice = view.view3dPane().sliceView();
        int layer = 0;
        int best = 0;
        for (int y = slice.yRange()[0]; y <= slice.yRange()[1]; y++) {
          slice.setLayerY(y);
          if (slice.visible().size() > best) {
            best = slice.visible().size();
            layer = y;
          }
        }
        slice.setLayerY(layer);
        assertTrue(best > 0, "the recorded design has cells");
        view.reveal(slice.visible().getFirst().element());
        assertEquals(ViewMode.PLAN, view.view3dPane().mode());
        assertEquals("Top", slice.getAccessibleContext().getAccessibleName());
        assertTrue(slice.getAccessibleContext().getAccessibleDescription().startsWith("Top at Y "));
      });
      var top = capture(view);
      write(top, "top-mode", theme);
      assertTrue(distinctColors(top) > 8, "Top draws more than a flat color");

      SwingUtilities.invokeAndWait(() -> {
        view.run("scene.mode-elevation");
        var slice = view.view3dPane().sliceView();
        int section = slice.zRange()[0];
        int best = 0;
        for (int z = slice.zRange()[0]; z <= slice.zRange()[1]; z++) {
          slice.setSectionZ(z);
          if (slice.visible().size() > best) {
            best = slice.visible().size();
            section = z;
          }
        }
        slice.setSectionZ(section);
        assertTrue(best > 0, "the recorded design has a section with cells");
        assertEquals(ViewMode.ELEVATION, view.view3dPane().mode());
        assertEquals("Side", slice.getAccessibleContext().getAccessibleName());
        assertTrue(
            slice.getAccessibleContext().getAccessibleDescription().startsWith("Side at Z "));
      });
      var side = capture(view);
      write(side, "side-mode", theme);
      assertTrue(distinctColors(side) > 8, "Side draws more than a flat color");

      SwingUtilities.invokeAndWait(() -> {
        view.showInspectedPlan(PLAN, result);
        view.run("scene.mode-plan");
        var slice = view.view3dPane().sliceView();
        assertFalse(slice.visible().isEmpty(), "the demo plan's cells are drawn in Top");
        slice.getActionMap().get("RIGHT").actionPerformed(null);
      });
      var planCells = capture(view);
      write(planCells, "top-mode-demo-plan", theme);
      assertTrue(distinctColors(planCells) > 8);

      SwingUtilities.invokeAndWait(() -> view.run("scene.mode-profile"));
      var profile = capture(view);
      write(profile, "profile-mode", theme);
      assertTrue(distinctColors(profile) > 8, "the profile draws the test feeder's lines");
      assertEquals(ViewMode.PROFILE, view.view3dPane().mode());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }
}
