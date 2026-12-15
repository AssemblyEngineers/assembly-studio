package org.assemblyengine.studio.view3d;

import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.workspace.WorkspaceView;

/// Exercises the installed workspace and its real offscreen renderer without mounting a window.
public final class SamplePreviewCapture {
  private static final Dimension COMPACT = new Dimension(960, 640);
  private static final Dimension ROOMY = new Dimension(1440, 900);

  private SamplePreviewCapture() {}

  public static void checkFraming(WorkspaceView workspace, View3dPane view, Extent extent)
      throws Exception {
    for (var size :
        List.of(
            COMPACT,
            new Dimension(1024, 680),
            new Dimension(1280, 800),
            ROOMY,
            new Dimension(1920, 1080),
            COMPACT)) {
      onEdt(() -> {
        resize(workspace, size);
        var area = view.editBounds();
        var projection =
            new SceneProjection(view.camera(), view.getWidth(), view.getHeight(), area);
        if (!view.isVisible() || !projection.fits(extent, 0))
          throw new AssertionError("The sample frame clips at " + size);
        return null;
      });
    }
  }

  public static void write(
      WorkspaceView workspace, View3dPane view, Path directory, Dimension size, Theme theme)
      throws Exception {
    Files.createDirectories(directory);
    onEdt(() -> {
      resize(workspace, size);
      view.startForTest();
      return null;
    });
    var file = "pavilion-" + size.width + "x" + size.height + "-" + theme.id();
    awaitFrame(view);
    write(directory.resolve(file + "-3d.png"), onEdt(() -> paint(workspace)));
    var top =
        onEdt(() -> {
          workspace.run("scene.mode-plan");
          layout(workspace);
          return view.sliceView();
        });
    // WorldSlices publishes the recorded terrain on the EDT after projecting the visible cut.
    await(
        () ->
            onEdt(() -> {
              var pixel = top.placementPixel(2, top.layerY(), 8);
              var ground = top.levelCell((int) pixel[0], (int) pixel[1], null);
              return ground != null && ground.y() < 0;
            }),
        "the recorded terrain in Top");
    write(directory.resolve(file + "-top.png"), onEdt(() -> paint(workspace)));
  }

  private static void awaitFrame(View3dPane view) throws Exception {
    await(
        () ->
            onEdt(() -> {
              if (view.failure() != null) throw new AssertionError(view.failure());
              return view.hasFrame() && !view.showsEmptyState();
            }),
        "the recorded 3D frame");
    if (!view.awaitRest(5000)) throw new AssertionError("The sample render did not settle");
  }

  /// Picks the finished roof in the actual viewport. Its top face is at Y 10.
  public static void pickRoof(WorkspaceView workspace, View3dPane view) throws Exception {
    onEdt(() -> {
      workspace.run("scene.mode-3d");
      layout(workspace);
      int width = view.getWidth(), height = view.getHeight();
      var matrix = view.camera().viewProjection((double) width / height);
      double x = 8.5, y = 10, z = 8;
      double depth = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
      double px = (matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / depth;
      double py = (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / depth;
      view.click((int) ((1 + px) * width / 2), (int) ((1 - py) * height / 2));
      return null;
    });
  }

  private static void await(Callable<Boolean> done, String description) throws Exception {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (!done.call()) {
      if (System.nanoTime() >= deadline)
        throw new AssertionError("Timed out waiting for " + description);
      Thread.sleep(20);
    }
  }

  private static void resize(WorkspaceView workspace, Dimension size) {
    workspace.setSize(size);
    layout(workspace);
  }

  public static void layout(Container root) {
    for (int pass = 0; pass < 3; pass++) layoutChildren(root);
  }

  private static void layoutChildren(Container root) {
    root.doLayout();
    for (var child : root.getComponents())
      if (child.isVisible() && child instanceof Container nested) layoutChildren(nested);
  }

  private static BufferedImage paint(WorkspaceView workspace) {
    var image =
        new BufferedImage(workspace.getWidth(), workspace.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      workspace.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void write(Path file, BufferedImage image) throws Exception {
    if (!ImageIO.write(image, "png", file.toFile())) throw new AssertionError("No PNG writer");
  }

  private static <T> T onEdt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
