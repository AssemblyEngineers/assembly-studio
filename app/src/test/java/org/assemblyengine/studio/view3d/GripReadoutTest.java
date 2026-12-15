package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GripReadoutTest {
  private static final WorkspaceEdit.Position START = new WorkspaceEdit.Position(0, 0);

  @ParameterizedTest
  @EnumSource(Theme.class)
  void workerReadoutFitsACompactSceneWithoutCoveringTheHeader(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      pane[0] = compactPreview(theme);
      pane[0].moveTo(new Camera(2, 4, 4, Math.toRadians(145), Math.toRadians(30), 16));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var hovered = new BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> hovered[0] = hoverWorkerGrip(pane[0]));
      View3dPaneTest.write(hovered[0], "grip-readout-compact-scene-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static BufferedImage hoverWorkerGrip(View3dPane pane) {
    var recordings =
        new RecordedServe(
            Path.of(System.getProperty("studio.root", ".."))
                .resolve("fixtures/test-extension/recordings/tool-lifecycle"));
    var tool = new ToolClient(recordings).list().join().getFirst();
    try (var session = new ToolSession(recordings, new ReadOnlyHost())) {
      var layer = new ToolLayer(pane, session);
      session.begin(tool, Target.of("piece.ae", START));
      assertNotNull(session.session());
      View3dPaneTest.layoutAfresh(pane);
      var clip = pane.editBounds();
      var anchor = HandleLayerTest.pixel(pane, 2, 4, 4);
      assertTrue(clip.contains(anchor[0], anchor[1]));
      var before = paint(pane);
      hover(pane, anchor[0], anchor[1]);
      var after = paint(pane);
      assertClippedReadout(
          pane, clip, layer.accessibleHandleName(0), layer.accessibleHandleValue(0), before, after);
      return after;
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void topReadoutFitsTheSliceWithoutCoveringItsRulers(Theme theme) throws Exception {
    var hovered = new BufferedImage[1];
    SwingUtilities.invokeAndWait(() -> {
      var pane = compactPreview(theme);
      try {
        hovered[0] = hoverSliceGrip(pane);
      } finally {
        pane.close();
      }
    });
    View3dPaneTest.write(hovered[0], "grip-readout-compact-top-" + theme.id());
  }

  private static BufferedImage hoverSliceGrip(View3dPane pane) {
    var shapes = new ElementShapes();
    var layer =
        new HandleLayer(
            pane,
            shapes,
            path -> "recorded text",
            (address, value, unchanged, done) -> fail("Hover cannot write an edit"));
    layer.show(
        new WorkspaceClient.ElementTarget("piece.ae", START), TypedHandlesTest.extension(), false);
    shapes.select(new ElementShapes.ShapeId("points", -1, null), layer);
    pane.setMode(ViewMode.PLAN);
    View3dPaneTest.layoutAfresh(pane);
    var slice = pane.sliceView();
    slice.setLayerY(4);
    var clip = slice.drawingBounds();
    var point = slice.placementPixel(2, 4, 4);
    int x = (int) clip.getCenterX(), y = clip.y + StudioTheme.px("space-16");
    slice.panBy(x - point[0], y - point[1]);
    int index = layer.accessibleHandleIndex(0);
    assertTrue(index >= 0, "The grip must be on the displayed layer");
    var before = paint(slice);
    hover(slice, x, y);
    var after = paint(slice);
    assertClippedReadout(
        slice,
        clip,
        layer.accessibleHandleName(index),
        layer.accessibleHandleValue(index),
        before,
        after);
    slice.setLayerY(0);
    assertEquals(0, layer.accessibleHandleCount(), "An off-layer point has no visible grip");
    return after;
  }

  private static View3dPane compactPreview(Theme theme) {
    StudioTheme.install(theme);
    var pane = View3dPaneTest.sized(new TestScene());
    pane.setSize(96, 260);
    View3dPaneTest.layoutAfresh(pane);
    return pane;
  }

  private static void assertClippedReadout(
      Component canvas,
      Rectangle clip,
      String name,
      String value,
      BufferedImage before,
      BufferedImage after) {
    int pad = StudioTheme.px("space-4");
    var metrics = canvas.getFontMetrics(StudioTheme.font("ui-caption"));
    assertTrue(metrics.stringWidth(name + "  " + value) + 2 * pad > clip.width);
    var changed = new Rectangle(0, 0, -1, -1);
    for (int y = 0; y < before.getHeight(); y++) {
      for (int x = 0; x < before.getWidth(); x++) {
        if (before.getRGB(x, y) != after.getRGB(x, y)) changed.add(x, y);
      }
    }
    // A clipped readout reaches both drawable edges while the surrounding controls stay intact.
    assertEquals(clip.x, changed.x);
    assertEquals(clip.width, changed.width + 1);
    changed.setSize(changed.width + 1, changed.height + 1);
    assertTrue(clip.contains(changed), () -> changed + " is outside " + clip);
  }

  private static BufferedImage paint(Component component) {
    var image =
        new BufferedImage(component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      component.paint(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void hover(Component component, int x, int y) {
    component.dispatchEvent(
        new MouseEvent(component, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false));
  }

  private static final class ReadOnlyHost implements ToolSession.Host {
    @Override
    public String text(String path) {
      return "recorded text";
    }

    @Override
    public void apply(WorkspaceEdit edit, Consumer<String> done) {
      fail("Hover cannot write an edit");
    }
  }
}
