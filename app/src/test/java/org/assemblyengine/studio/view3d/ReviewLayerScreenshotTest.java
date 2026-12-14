package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoChanges;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The review layer drawn by the renderer in each theme: the cells of the demo's edit as added,
/// removed and changed boxes, and the design cells before and after it. The screenshots are for
/// looking at; the assertions say each view reaches the screen and that the views differ.
class ReviewLayerScreenshotTest {
  private static final Path DEMO = Path.of("..", "demo", "sites", "neotrains-east");

  private static int differing(BufferedImage a, BufferedImage b) {
    int count = 0;
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) count++;
    return count;
  }

  private static BufferedImage paintUntilDiffers(View3dPane pane, BufferedImage before, int pixels)
      throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var image = View3dPaneTest.paint(pane);
    while (differing(before, image) <= pixels && System.nanoTime() < deadline) {
      Thread.sleep(20);
      image = View3dPaneTest.paint(pane);
    }
    return image;
  }

  private static void await(java.util.function.BooleanSupplier ready) throws InterruptedException {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
    assertTrue(ready.getAsBoolean(), "the layer was built");
  }

  private static List<ReviewLayer.Box> boxes() throws Exception {
    var all = new ArrayList<ReviewLayer.Box>();
    for (var element : DemoChanges.changes(DEMO).elements()) {
      for (int i = 0; i < element.cells().size(); i++) {
        var cells = element.cells().get(i);
        all.add(
            new ReviewLayer.Box(
                element.name(),
                i,
                ReviewLayer.Kind.valueOf(cells.kind().name()),
                (int) cells.x(),
                (int) cells.y(),
                (int) cells.z(),
                cells.length(),
                cells.depth()));
      }
    }
    return all;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theChangesAndTheDesignBeforeAndAfterInEachTheme(Theme theme) throws Exception {
    var scene = new LayeredScene(new TestScene());
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(scene);
      // Where the demo's edit is, which the built-in scene is not near.
      pane[0].frameCamera(new Camera(120, 64, -34, Math.toRadians(150), Math.toRadians(45), 70));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var plain = View3dPaneTest.paint(pane[0]);
      var name = theme.name().toLowerCase(Locale.ROOT);

      scene.review().showChanges(boxes());
      await(() -> !scene.review().meshes().isEmpty());
      var changes = paintUntilDiffers(pane[0], plain, 1000);
      View3dPaneTest.write(changes, "view3d-review-changes-" + name);
      assertTrue(differing(plain, changes) > 1000, "the changed cells reach the screen");

      scene.review().showCells(DemoChanges.before(DEMO).runs());
      await(() -> !scene.review().meshes().isEmpty());
      var before = paintUntilDiffers(pane[0], changes, 1000);
      View3dPaneTest.write(before, "view3d-review-before-" + name);
      assertTrue(differing(changes, before) > 1000, "the design before is not the changes");

      scene.review().showCells(DemoChanges.after(DEMO).runs());
      await(() -> !scene.review().meshes().isEmpty());
      var after = paintUntilDiffers(pane[0], before, 200);
      View3dPaneTest.write(after, "view3d-review-after-" + name);
      assertTrue(differing(before, after) > 200, "the design after is not the design before");
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
      scene.close();
    }
  }
}
