package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;

/// Only the builder moves the camera and the current address.
class LiveCameraOwnershipTest extends LiveCameraSupport {
  @Test
  void onlyTheBuilderMovesTheViewAndCurrentAddress() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    var inspector = view.elementInspector();
    var preview = view.view3dPane();
    var pad = new ShapeId("pads", 0, "level");
    var area = new ShapeId("areas", 0, "box");
    try {
      show(view, ViewMode.PLAN);
      SwingUtilities.invokeAndWait(() -> setCut(preview, "Layer Y", -56));
      var top = frame(view);
      await(
          () ->
              edt(() -> {
                layout(view);
                var nearest = find(preview, AbstractButton.class, "view.nearest-design-layer");
                return nearest != null && clickIfReady(view, nearest);
              }),
          () -> "The empty layer did not offer Show nearest design layer.");
      assertNotEquals(-56, edt(preview.sliceView()::layerY), "Nearest layer must move the cut");
      holds(view, top, "Nearest layer changes the cut but not the frame");
      SwingUtilities.invokeAndWait(() -> setCut(preview, "Layer Y", -56));

      show(view, ViewMode.ELEVATION);
      SwingUtilities.invokeAndWait(() -> setCut(preview, "Section Z", 8));
      var side = frame(view);
      show(view, ViewMode.SCENE);
      var camera = edt(preview::camera);
      var scene = frame(view);
      show(view, ViewMode.PLAN);
      assertView(view, top, camera, -56, 8, area, "3D back to Top");
      show(view, ViewMode.SCENE);
      assertView(view, scene, camera, -56, 8, area, "Top to 3D");
      show(view, ViewMode.PLAN);
      assertView(view, top, camera, -56, 8, area, "Top to 3D and straight back");

      SwingUtilities.invokeAndWait(() -> view.reveal("bay.berm"));
      await(() ->
          edt(() -> {
            var id = inspector.currentAddress();
            return id != null && "points".equals(id.member());
          }));
      var berm = edt(inspector::currentAddress);
      assertView(view, top, camera, -56, 8, berm, "Select berm");
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      await(() -> area.equals(edt(inspector::currentAddress)));
      assertView(view, top, camera, -56, 8, area, "Select grade again");

      var frames = new NavigationFrames(top, side, scene, camera);
      editPadWithoutReframing(live, frames, pad);

      SwingUtilities.invokeAndWait(() -> click(view, named(inspector, "add-areas")));
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
      SwingUtilities.invokeAndWait(() -> {
        clickCell(view, 9, -56, 11);
        clickCell(view, 11, -56, 13);
        view.run("tools.commit");
      });
      var added = new ShapeId("areas", 1, "box");
      await(() -> added.equals(edt(inspector::currentAddress)));
      assertView(view, top, camera, -56, 8, added, "Finish Add area");
      ReviewScreenshotTest.shootEveryTheme("view-invariant-after-drawing", view, WINDOW);

      showSolveStopInView(live, frames, area, pad);
    } finally {
      live.close();
    }
  }
}
