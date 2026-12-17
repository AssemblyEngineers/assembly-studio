package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Checks that the picture beside the sample on Welcome is small and the shape Welcome lays out.
///
/// It does not compare the picture with what the 3D preview draws now: a headless render of the
/// scene is neither cheap nor stable enough to compare pixel for pixel. The checked-in picture is
/// `shell/sample-preview.png` in the application resources. To regenerate it from the preview, run
/// this test with `STUDIO_WRITE_SAMPLE_PREVIEW` set to that file's path; it renders the recorded
/// Pavilion sample in the dark theme and overwrites the file before checking it.
class SamplePreviewPictureSizeTest {
  private static final Path STARTER =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/starter");
  private static final Path PICTURE =
      Path.of(System.getProperty("studio.root", "."))
          .resolve("app/src/main/resources/org/assemblyengine/studio/shell/sample-preview.png");
  private static final int WIDTH = 240;
  private static final int HEIGHT = 140;
  // The pane draws a tab strip above the scene and a status line below it. The picture is the
  // scene.
  private static final int TOP_CHROME = 30;
  private static final int BOTTOM_CHROME = 26;
  private static final long LIMIT_BYTES = 40_000;

  @Test
  void theCheckedInPictureIsSmallAndTheRightShape() throws Exception {
    var written = System.getenv("STUDIO_WRITE_SAMPLE_PREVIEW");
    if (written != null) Files.write(Path.of(written), render());
    var bytes = Files.readAllBytes(PICTURE);
    assertTrue(bytes.length < LIMIT_BYTES, "picture is " + bytes.length + " bytes");
    var image = ImageIO.read(PICTURE.toFile());
    assertEquals(WIDTH, image.getWidth());
    assertEquals(HEIGHT, image.getHeight());
  }

  private static byte[] render() throws Exception {
    var site = DemoSite.openSample(STARTER.resolve("sites/pavilion"), Path.of("pavilion.ae"));
    try (var scene = site.recording().orElseThrow().openScene()) {
      scene.loaded().get(10, TimeUnit.SECONDS);
      var camera =
          Camera.framing(
              new double[] {2, 0, 3},
              new double[] {13, 9, 12},
              Math.toRadians(145),
              Math.toRadians(28));
      var pane = new View3dPane[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        pane[0] = new View3dPane(scene, text -> {}, camera);
        pane[0].setSize(WIDTH, TOP_CHROME + HEIGHT + BOTTOM_CHROME);
        View3dPaneTest.layoutAfresh(pane[0]);
        pane[0].startForTest();
      });
      View3dPaneTest.awaitFrame(pane[0]);
      Thread.sleep(1500);
      var image = View3dPaneTest.paint(pane[0]).getSubimage(0, TOP_CHROME, WIDTH, HEIGHT);
      var out = new ByteArrayOutputStream();
      ImageIO.write(image, "png", out);
      return out.toByteArray();
    }
  }
}
