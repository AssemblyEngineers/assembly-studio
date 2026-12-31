package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;

/// Editing a selected element keeps every view where the builder left it.
class LiveCameraEditingTest extends LiveCameraSupport {
  @Test
  void pickingAPadLevelKeepsTheFrameInEveryView() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.ELEVATION, ViewMode.PLAN, ViewMode.SCENE)) {
        show(view, mode);
        var pad = new ShapeId("pads", 0, "level");
        pickMember(live, pad);
        var before = frame(view);
        SwingUtilities.invokeAndWait(() -> view.run("inspector.pickLevel"));
        await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
        holds(view, before, "Pick pad level in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-pick-level-" + mode.name().toLowerCase(), view, WINDOW);
        SwingUtilities.invokeAndWait(() -> view.run("tools.cancel"));
        holds(view, before, "Cancel pick in " + mode);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void editWithKeysKeepsTheFrameInEveryView() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.SCENE, ViewMode.PLAN, ViewMode.ELEVATION)) {
        show(view, mode);
        pickMember(live, new ShapeId("areas", 0, "box"));
        var before = frame(view);
        SwingUtilities.invokeAndWait(() -> {
          assertNull(view.unavailableReason("inspector.editWithKeys"));
          view.run("inspector.editWithKeys");
        });
        holds(view, before, "Edit with keys in " + mode);
        // Arrow keys move the focused grip and write the design.
        var written = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
        SwingUtilities.invokeAndWait(() -> {
          // The focus the real window hands the canvas when the grip takes it.
          live.window()
              .grant(mode == ViewMode.SCENE ? view.view3dPane() : view.view3dPane().sliceView());
        });
        // Enough nudges to carry a corner well past where it stood: a view that reframes to keep
        // the shape in sight would move now.
        // The grip's span is spent in one direction, so each view takes its own.
        var push = mode == ViewMode.PLAN ? "handles.left" : "handles.right";
        awaitNudge(live, push, mode);
        for (int nudge = 0; nudge < 6; nudge++) {
          SwingUtilities.invokeAndWait(() -> view.run(push));
          awaitNudge(live, push, mode);
        }
        await(
            () ->
                !written.equals(
                    edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText())),
            () -> "The arrow key wrote nothing in " + mode);
        holds(view, before, "Arrow keys in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-edit-keys-" + mode.name().toLowerCase(), view, WINDOW);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void topKeepsTheSiteGridInViewWhenBermIsSelected() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.berm"));
      await(() ->
          edt(() -> {
            var address = view.elementInspector().currentAddress();
            return address != null && "points".equals(address.member());
          }));
      await(() -> edt(() -> named(view.view3dPane(), "previewSolvingElements") != null));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
        var slice = view.view3dPane().sliceView();
        var bounds = slice.drawingBounds();
        var frame = slice.rememberSlice(SchematicView.Mode.PLAN, true).frame();
        assertNotNull(frame);
        for (double x : new double[] {frame.minX(), frame.maxX() + 1.0}) {
          for (double z : new double[] {frame.minZ(), frame.maxZ() + 1.0}) {
            var pixel = slice.shapePixel(x, -60, z);
            assertTrue(
                bounds.contains(pixel[0], pixel[1]),
                "Grid corner " + x + ", " + z + " is outside " + bounds);
          }
        }
      });
      ReviewScreenshotTest.shootEveryTheme("berm-top-grid", view, WINDOW);
    } finally {
      live.close();
    }
  }
}
