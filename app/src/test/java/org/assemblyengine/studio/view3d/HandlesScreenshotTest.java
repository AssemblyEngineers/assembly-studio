package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Both recordings use the real members schema: a kernel cells block and the test extension's BOX
/// and POSITIONS. No authoring or Studio extension class is loaded to paint their handles.
class HandlesScreenshotTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void recordedKernelAndExtensionHandlesInEveryTheme(Theme theme) throws Exception {
    screenshot(
        theme,
        "kernel",
        TypedHandlesTest.kernel(),
        new Camera(0.5, 0.5, 0.5, Math.toRadians(145), Math.toRadians(30), 5));
    screenshot(
        theme,
        "extension",
        TypedHandlesTest.extension(),
        new Camera(4.5, 3.5, 6.5, Math.toRadians(145), Math.toRadians(30), 16));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void handleHoverFocusDragRefusalAndUnavailableStatesInEveryTheme(Theme theme) throws Exception {
    var previous = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new TestFocus();
    var pane = new View3dPane[1];
    var layer = new HandleLayer[1];
    var shapes = new ElementShapes();
    var target = new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));
    var members = TypedHandlesTest.extension();
    try {
      SwingUtilities.invokeAndWait(() -> {
        java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
        StudioTheme.install(theme);
        pane[0] = View3dPaneTest.sized(new TestScene());
        pane[0].moveTo(new Camera(4.5, 3.5, 6.5, Math.toRadians(145), Math.toRadians(30), 16));
        layer[0] =
            new HandleLayer(
                pane[0],
                shapes,
                ElementShapes::fallbackName,
                path -> "recorded text",
                (member, value, unchanged, done) ->
                    done.accept("Recorded screenshot is read-only."));
        layer[0].show(target, members, false);
      });
      View3dPaneTest.awaitFrame(pane[0]);
      var corner = HandleLayerTest.pixel(pane[0], 2, 3, 4);
      SwingUtilities.invokeAndWait(
          () -> mouse(pane[0], java.awt.event.MouseEvent.MOUSE_MOVED, corner[0], corner[1], 0));
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "handles-hover-" + theme.id());

      SwingUtilities.invokeAndWait(() -> {
        pane[0].focusFirstGrip();
        focus.give(pane[0]);
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "handles-focus-" + theme.id());
      SwingUtilities.invokeAndWait(() -> {
        focus.give(null);
        mouse(pane[0], java.awt.event.MouseEvent.MOUSE_PRESSED, corner[0], corner[1], 0);
        mouse(
            pane[0],
            java.awt.event.MouseEvent.MOUSE_DRAGGED,
            corner[0] + StudioTheme.px("space-32"),
            corner[1] - StudioTheme.px("space-32"),
            java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "handles-dragging-" + theme.id());
      SwingUtilities.invokeAndWait(() ->
          mouse(
              pane[0],
              java.awt.event.MouseEvent.MOUSE_RELEASED,
              corner[0] + StudioTheme.px("space-32"),
              corner[1] - StudioTheme.px("space-32"),
              0));
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "handles-refused-" + theme.id());
      SwingUtilities.invokeAndWait(() -> layer[0].show(target, members, true));
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "handles-unavailable-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (pane[0] != null) pane[0].close();
        java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      });
    }
  }

  private static void mouse(View3dPane pane, int id, int x, int y, int modifiers) {
    pane.dispatchEvent(
        new java.awt.event.MouseEvent(
            pane, id, 0, modifiers, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
  }

  private static final class TestFocus extends java.awt.DefaultKeyboardFocusManager {
    void give(java.awt.Component component) {
      setGlobalFocusOwner(component);
    }
  }

  private static void screenshot(
      Theme theme, String name, WorkspaceClient.Members members, Camera camera) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = View3dPaneTest.sized(new TestScene());
      pane[0].moveTo(camera);
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      var plain = View3dPaneTest.paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        var shapes = new ElementShapes();
        var layer =
            new HandleLayer(
                pane[0],
                shapes,
                ElementShapes::fallbackName,
                path -> "recorded text",
                (member, value, unchanged, done) ->
                    done.accept("Recorded screenshot is read-only."));
        layer.show(
            new WorkspaceClient.ElementTarget("recorded.ae", new WorkspaceEdit.Position(0, 0)),
            members,
            false);
        if (name.equals("extension")) shapes.cycle(1, layer);
      });
      var handles = View3dPaneTest.paint(pane[0]);
      assertTrue(differing(plain, handles) > 100, "member handles reach the 3D view");
      View3dPaneTest.write(handles, "view3d-handles-" + name + "-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static int differing(BufferedImage a, BufferedImage b) {
    int count = 0;
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) count++;
    return count;
  }
}
