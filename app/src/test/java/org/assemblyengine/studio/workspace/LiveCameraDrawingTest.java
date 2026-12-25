package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.event.KeyEvent;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;

/// Drawing keeps every view where the builder left it.
class LiveCameraDrawingTest extends LiveCameraSupport {
  @Test
  void everyDrawingPromptKeepsTheFrameInTopAndSide() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
        show(view, mode);
        pickMember(live, new ShapeId("areas", 0, "box"));
        var before = frame(view);
        for (var action : List.of("inspector.redraw", "inspector.changeHeight")) {
          SwingUtilities.invokeAndWait(() -> {
            assertNull(view.unavailableReason(action), action + " in " + mode);
            view.run(action);
          });
          await(
              () -> edt(() -> view.unavailableReason("tools.cancel") == null),
              () -> action + " did not start in " + mode + ": " + edt(() -> inspectorState(live)));
          holds(view, before, action + " in " + mode);
          SwingUtilities.invokeAndWait(() -> {
            assertNull(view.unavailableReason("tools.cancel"), "Cancel " + action + " in " + mode);
            view.run("tools.cancel");
          });
          holds(view, before, "Cancel " + action + " in " + mode);
        }
        SwingUtilities.invokeAndWait(
            () -> click(view, named(view.elementInspector(), "add-areas")));
        await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
        holds(view, before, "Add area started in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-add-area-" + mode.name().toLowerCase(), view, WINDOW);
        SwingUtilities.invokeAndWait(() -> view.run("tools.cancel"));
        holds(view, before, "Add area cancelled in " + mode);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void escapeCancelsFromTheSliderAndPreviewButRevertsTypedCoordinatesFirst() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      String before = edt(view.editorPanel()::currentText);
      SwingUtilities.invokeAndWait(() -> {
        var preview = view.view3dPane();
        var canvas = preview.sliceView();
        var slider = find(preview, JSlider.class, "Layer Y");
        assertNotNull(slider);
        view.run("inspector.redraw");
        assertNotNull(LiveSelectionTest.drawingPrompt(preview));
        live.window().pressEscape(slider);
        assertNotNull(view.unavailableReason("tools.cancel"));

        view.run("inspector.redraw");
        live.window().grant(canvas);
        live.window()
            .redispatchEvent(
                canvas, new KeyEvent(canvas, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, '1'));
        var field = find(preview, JTextField.class, "Drawing point X, Y, Z in blocks");
        assertNotNull(field);
        assertEquals("1", field.getText());
        live.window().pressEscape(field);
        assertTrue(field.getText().isEmpty());
        assertNull(view.unavailableReason("tools.cancel"), "The draft is still active.");
        live.window().pressEscape(canvas);
        assertNotNull(view.unavailableReason("tools.cancel"));
        assertEquals(before, view.editorPanel().currentText(), "Escape does not write.");
      });
    } finally {
      live.close();
    }
  }

  @Test
  void returnFinishesAreaOnlyAtHeightFromCanvasAndPrompt() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      var preview = view.view3dPane();
      var slice = preview.sliceView();
      int index = 0;
      for (String origin : List.of("canvas", "clicked", "prompt", "pane")) {
        final int expectedIndex = ++index;
        SwingUtilities.invokeAndWait(
            () -> click(view, named(view.elementInspector(), "add-areas")));
        await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
        SwingUtilities.invokeAndWait(() -> {
          var prompt = LiveSelectionTest.drawingPrompt(preview);
          var button = find(prompt, AbstractButton.class, "tools.cancel");
          assertNotNull(button);
          Component target =
              origin.equals("prompt") ? button : origin.equals("pane") ? preview : slice;
          var session = view.toolsForTest().session();
          assertEquals(0, session.drawing().size());
          live.window().pressReturn(target, origin.equals("canvas"));
          assertEquals(0, session.drawing().size(), "Return cannot finish before the first corner");
          assertNotNull(session.hostDraft());
          clickCell(view, 9, slice.layerY(), 13);
          assertEquals(1, session.drawing().size());
          live.window().pressReturn(target, origin.equals("canvas"));
          assertEquals(
              1, session.drawing().size(), "Return cannot finish before the second corner");
          assertNotNull(session.hostDraft());
          clickCell(view, 11, slice.layerY(), 11);
          assertTrue(session.heightStep(), "The second corner opens the height step");
          if (origin.equals("clicked")) clickCell(view, 11, slice.layerY(), 11);
          assertNull(view.unavailableReason("tools.commit"), origin);
          live.window().pressReturn(target, origin.equals("canvas"));
        });
        await(
            () ->
                new ShapeId("areas", expectedIndex, "box")
                    .equals(edt(() -> view.elementInspector().currentAddress())),
            () -> "Return did not finish Area from " + origin);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void returnInDrawingTextFieldPlacesPointInsteadOfFinishing() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      SwingUtilities.invokeAndWait(() -> click(view, named(view.elementInspector(), "add-areas")));
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
      SwingUtilities.invokeAndWait(() -> {
        var session = view.toolsForTest().session();
        view.run("tools.draw");
        var field =
            find(
                view.view3dPane(),
                JTextField.class,
                session.drawingFootprint()
                    ? "Drawing point X, Z in blocks"
                    : "Drawing point X, Y, Z in blocks");
        assertNotNull(field);
        field.setText(
            session.drawingFootprint()
                ? "11, 13"
                : "11, " + view.view3dPane().sliceView().layerY() + ", 13");
        assertFalse(live.window().routesReturn(field), "The field owns Return");
        assertTrue(
            SwingUtilities.processKeyBindings(
                new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n')));
        assertEquals(1, session.drawing().size(), "Return placed the typed point");
        assertNotNull(session.hostDraft(), "Return did not finish the drawing");
      });
    } finally {
      live.close();
    }
  }

  @Test
  void addingAnAreaInTopKeepsTheFrameThroughEveryStep() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      var before = frame(view);
      SwingUtilities.invokeAndWait(() -> click(view, named(view.elementInspector(), "add-areas")));
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
      holds(view, before, "Add area started");
      var preview = view.view3dPane();
      var slice = preview.sliceView();
      var prompt = edt(() -> LiveSelectionTest.drawingPrompt(preview));
      SwingUtilities.invokeAndWait(() -> {
        var target = drawingCanvasPoint(view);
        var cell = slice.placementPixel(9, slice.layerY(), 13);
        slice.panBy(target.x - cell[0], target.y - cell[1]);
        layout(view);
      });
      var positioned = frame(view);
      var target = edt(() -> drawingCanvasPoint(view));
      assertDrawingStripStaysReserved(view, prompt, target);
      holds(view, positioned, "The reserved drawing strip stays put");
      ReviewScreenshotTest.shootEveryTheme("camera-drawing-strip-reserved", view, WINDOW);
      var placed =
          edt(() -> {
            var at = target;
            var cell = slice.placementCell(at.x, at.y);
            assertNotNull(cell);
            clickAt(slice, at.x, at.y);
            assertFalse(
                SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), slice)
                    .contains(at),
                "The placed point remains in the drawable view above the strip.");
            return cell;
          });
      holds(view, positioned, "The first corner was placed in the drawable view");
      ReviewScreenshotTest.shootEveryTheme("camera-drawing-strip-placed", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> clickCell(view, 11, slice.layerY(), 11));
      holds(view, positioned, "Second corner placed");
      ReviewScreenshotTest.shootEveryTheme("camera-add-area-height", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> view.run("tools.commit"));
      await(
          () ->
              new ShapeId("areas", 1, "box")
                  .equals(edt(() -> view.elementInspector().currentAddress())),
          () ->
              "The new area never became current: "
                  + edt(() -> view.elementInspector().currentAddress()));
      holds(view, positioned, "Add area finished");
      var written =
          edt(() ->
              view.elementInspector().currentMembers().members().members().stream()
                  .filter(member -> member.name().equals("areas"))
                  .findFirst()
                  .orElseThrow()
                  .written()
                  .orElseThrow()
                  .value());
      var row = assertInstanceOf(MemberValue.RecordsValue.class, written).rows().getLast();
      var box = assertInstanceOf(MemberValue.BoxValue.class, row.get("box")).span();
      assertEquals(placed.x(), box.min().x(), "The saved corner uses the selected drawable cell.");
      assertEquals(placed.z(), box.max().z());
      ReviewScreenshotTest.shootEveryTheme("camera-add-area-finished", view, WINDOW);
    } finally {
      live.close();
    }
  }
}
