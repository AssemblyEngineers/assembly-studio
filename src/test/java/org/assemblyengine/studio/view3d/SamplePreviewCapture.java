package org.assemblyengine.studio.view3d;

import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.workspace.WorkspaceView;

/// Exercises the installed workspace preview without mounting a window.
public final class SamplePreviewCapture {
  private static final Dimension COMPACT = new Dimension(960, 640);
  private static final Dimension ROOMY = new Dimension(1440, 900);
  private static final int SECTION_Z = 8;
  private static final Point RIDGE_CELL = new Point(8, 9, SECTION_Z);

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
    write(
        directory.resolve(file + "-3d.png"),
        onEdt(() -> {
          if (!framePublished(view))
            throw new AssertionError("The 3D frame changed before capture");
          return paint(workspace);
        }));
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
    writeSide(workspace, view, directory.resolve(file + "-side.png"));
  }

  private static void writeSide(WorkspaceView workspace, View3dPane view, Path file)
      throws Exception {
    var projected = new CompletableFuture<Void>();
    var slice = view.sliceView();
    PropertyChangeListener listener =
        event -> {
          if (slice.mode() == SchematicView.Mode.ELEVATION
              && event.getNewValue() instanceof List<?> patches
              && !patches.isEmpty()) projected.complete(null);
        };
    onEdt(() -> {
      slice.addPropertyChangeListener("worldPatches", listener);
      return null;
    });
    try {
      onEdt(() -> side(workspace, view));
      projected.get(10, TimeUnit.SECONDS);
      write(file, onEdt(() -> paint(workspace)));
    } finally {
      onEdt(() -> {
        slice.removePropertyChangeListener("worldPatches", listener);
        return null;
      });
    }
  }

  private static void awaitFrame(View3dPane view) throws Exception {
    await(() -> onEdt(() -> framePublished(view)), "the published 3D frame");
    if (!view.awaitRest(5000)) throw new AssertionError("The sample render did not settle");
  }

  private static boolean framePublished(View3dPane view) {
    if (view.failure() != null) throw new AssertionError(view.failure());
    return view.hasCurrentSceneFrame();
  }

  /// Moves and clicks at the same recorded ridge cell in the preview the distribution can draw.
  public static void pickRidge(WorkspaceView workspace, View3dPane view) throws Exception {
    // The distribution ships only macOS arm64 natives, and the renderer creates a CGL context.
    var arch = System.getProperty("os.arch", "");
    if (StudioAction.MAC && ("aarch64".equals(arch) || "arm64".equals(arch))) {
      pickRoof(workspace, view);
      return;
    }
    onEdt(() -> {
      var slice = side(workspace, view);
      var pixel = slice.placementPixel(RIDGE_CELL.x(), RIDGE_CELL.y(), RIDGE_CELL.z());
      int x = (int) pixel[0], y = (int) pixel[1];
      if (!slice.drawingBounds().contains(x, y))
        throw new AssertionError("The ridge is outside the Side drawing area");
      move(slice, x, y);
      checkRidgeReadout(view);
      click(slice, x, y);
      return null;
    });
  }

  /// Checks the pointer readout and picks the finished roof at the same screen position.
  public static void pickRoof(WorkspaceView workspace, View3dPane view) throws Exception {
    onEdt(() -> {
      workspace.run("scene.mode-3d");
      layout(workspace);
      // In a window the showing event starts the renderer. The packaged probe has no window.
      view.startForTest();
      return null;
    });
    awaitFrame(view);
    await(
        () ->
            onEdt(() -> {
              if (!framePublished(view)) return false;
              pickRoofInFrame(view);
              return true;
            }),
        "the published 3D frame for the roof pick");
  }

  private static void pickRoofInFrame(View3dPane view) {
    int width = view.getWidth(), height = view.getHeight();
    var matrix = view.camera().viewProjection((double) width / height);
    double x = RIDGE_CELL.x() + 0.5, y = RIDGE_CELL.y() + 1, z = RIDGE_CELL.z() + 0.5;
    double depth = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    double px = (matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / depth;
    double py = (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / depth;
    int screenX = (int) ((1 + px) * width / 2), screenY = (int) ((1 - py) * height / 2);
    if (!view.editBounds().contains(screenX, screenY))
      throw new AssertionError("The roof is outside the drawing area");
    move(view, screenX, screenY);
    view.restPointerForTest();
    checkRidgeReadout(view);
    click(view, screenX, screenY);
  }

  private static void checkRidgeReadout(View3dPane view) {
    var point = view.pointedCell();
    if (point.filter(RIDGE_CELL::equals).isEmpty()
        || !view.readoutText().contains("Design cell of ridge"))
      throw new AssertionError("The ridge pointer reached " + point + ": " + view.readoutText());
  }

  /// The cross-section picks the authored inlay from the element cells.
  public static void pickInlayInSide(WorkspaceView workspace, View3dPane view) throws Exception {
    onEdt(() -> {
      var slice = side(workspace, view);
      var cell = new Point(10, 1, SECTION_Z);
      var screen = slice.placementPixel(cell.x(), cell.y(), cell.z());
      int x = (int) screen[0], y = (int) screen[1];
      click(slice, x, y);
      if (!"east_inlay".equals(slice.selected()))
        throw new AssertionError("Side selected " + slice.selected());
      return null;
    });
  }

  private static void move(Container view, int x, int y) {
    view.dispatchEvent(
        new MouseEvent(view, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false, MouseEvent.NOBUTTON));
  }

  private static void click(Container view, int x, int y) {
    view.dispatchEvent(
        new MouseEvent(
            view,
            MouseEvent.MOUSE_PRESSED,
            0,
            InputEvent.BUTTON1_DOWN_MASK,
            x,
            y,
            1,
            false,
            MouseEvent.BUTTON1));
    view.dispatchEvent(
        new MouseEvent(view, MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
  }

  private static SchematicView side(WorkspaceView workspace, View3dPane view) {
    var slice = view.sliceView();
    slice.setSectionZ(SECTION_Z);
    workspace.run("scene.mode-elevation");
    layout(workspace);
    slice.fit();
    return slice;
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
