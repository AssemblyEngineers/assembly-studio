package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class HandleLayerTest {
  private static final WorkspaceClient.ElementTarget TARGET =
      new WorkspaceClient.ElementTarget("piece.ae", new WorkspaceEdit.Position(0, 0));

  @Test
  void arrowAndShiftArrowUseSliceAxesBeforeAncestorBindings() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      StudioTheme.install(Theme.DARK);
      try {
        for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
          var pane = pane();
          try {
            var shapes = new ElementShapes();
            var values = new ArrayList<MemberValue>();
            var layer =
                new HandleLayer(
                    pane,
                    shapes,
                    ElementShapes::fallbackName,
                    p -> "",
                    (m, v, guard, done) -> {
                      values.add(v);
                      done.accept(null);
                    });
            layer.show(TARGET, TypedHandlesTest.extension(), false);
            shapes.cycle(1, this);
            pane.setMode(mode);
            var view = pane.sliceView();
            focus.give(view);
            if (mode == ViewMode.PLAN) view.setLayerY(4);
            else view.setSectionZ(4);
            layer.show(TARGET, TypedHandlesTest.extension(), false);
            sendKey(focus, view, KeyEvent.VK_UP, 0);
            sendKey(focus, view, KeyEvent.VK_UP, KeyEvent.SHIFT_DOWN_MASK);
            assertEquals(2, values.size());
            var firstMove = ((MemberValue.PositionsValue) values.getFirst()).points().getFirst();
            assertEquals(
                mode == ViewMode.PLAN ? new Point(2, 4, 3) : new Point(2, 5, 4), firstMove);
            assertEquals(
                new Point(2, 5, 3),
                ((MemberValue.PositionsValue) values.getLast()).points().getFirst());
          } finally {
            pane.close();
          }
        }
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void selectingAShapeNeverMovesTheBuildersCamera() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var shapes = new ElementShapes();
        var layer =
            new HandleLayer(
                pane, shapes, ElementShapes::fallbackName, p -> "", (m, v, g, d) -> fail());
        // The builder looks somewhere else entirely; the shape is out of sight.
        var camera = new Camera(800, 0, 800, 0, 0.5, 10);
        pane.moveTo(camera);
        layer.show(TARGET, DesignOutlineScreenshotTest.earthwork(), false);
        assertEquals(camera, pane.camera());
        shapes.cycle(1, this);
        assertEquals(camera, pane.camera());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void projectedPadGripsEditOnlyTheirRowAndTheTwoAxesOfTheSlice() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var declaration = twoPadDeclaration();
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
        assertProjectedPadGrip(declaration, mode);
      }
    });
  }

  private static WorkspaceClient.Members twoPadDeclaration() {
    var members = DesignOutlineScreenshotTest.earthwork();
    var pad = members.members().getLast();
    var written = pad.written().orElseThrow();
    var row = ((MemberValue.RecordsValue) written.value()).rows().getFirst();
    var twoPads = new MemberValue.RecordsValue(List.of(row, row));
    var pads =
        new Member(
            pad.name(),
            pad.type(),
            pad.required(),
            pad.words(),
            pad.fields(),
            Optional.of(new Member.Written(twoPads, written.range())));
    return new WorkspaceClient.Members(
        members.retained(),
        members.element(),
        List.of(members.members().getFirst(), pads),
        members.solved(),
        members.presentation(),
        members.groups());
  }

  private void assertProjectedPadGrip(WorkspaceClient.Members declaration, ViewMode mode) {
    var pane = pane();
    try {
      var shapes = new ElementShapes();
      var printed = new ArrayList<MemberValue>();
      var layer =
          new HandleLayer(
              pane,
              shapes,
              ElementShapes::fallbackName,
              path -> "before",
              (address, value, guard, done) -> {
                assertEquals(new ElementShapes.ShapeId("pads", 1, "box"), address);
                assertTrue(guard.getAsBoolean());
                printed.add(value);
                done.accept(null);
              });
      layer.show(TARGET, declaration, false);
      pane.setMode(mode);
      var view = pane.sliceView();
      view.setSize(600, 300);
      if (mode == ViewMode.PLAN) view.setLayerY(0);
      else view.setSectionZ(2);
      shapes.select(new ElementShapes.ShapeId("pads", 1, "box"), this);
      if (mode == ViewMode.PLAN) assertEquals(0, view.layerY());
      else assertEquals(2, view.sectionZ());
      pane.showSelectionInView();
      assertTrue(
          mode == ViewMode.PLAN
              ? view.layerY() >= 2 && view.layerY() <= 4
              : view.sectionZ() >= 5 && view.sectionZ() <= 9);
      dragPadGrip(view, printed);
      assertSecondPadMoved(declaration, mode, printed);
    } finally {
      pane.close();
    }
  }

  private static void dragPadGrip(SchematicView view, List<MemberValue> printed) {
    var grip = view.shapePixel(6, 2, 5);
    int x = (int) Math.round(grip[0]),
        y = (int) Math.round(grip[1]),
        c = (int) Math.round(view.cellSize());
    view.dispatchEvent(
        new MouseEvent(view, MouseEvent.MOUSE_PRESSED, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
    view.dispatchEvent(
        new MouseEvent(
            view,
            MouseEvent.MOUSE_DRAGGED,
            0,
            MouseEvent.BUTTON1_DOWN_MASK,
            x - c,
            y - c,
            1,
            false,
            MouseEvent.NOBUTTON));
    assertTrue(printed.isEmpty(), "dragging a grip must wait for release before printing");
    view.dispatchEvent(
        new MouseEvent(
            view, MouseEvent.MOUSE_RELEASED, 0, 0, x - c, y - c, 1, false, MouseEvent.BUTTON1));
  }

  private static void assertSecondPadMoved(
      WorkspaceClient.Members declaration, ViewMode mode, List<MemberValue> printed) {
    var original =
        (MemberValue.RecordsValue) declaration.members().getLast().written().orElseThrow().value();
    var row = original.rows().getFirst();
    assertEquals(1, printed.size());
    var edited = (MemberValue.RecordsValue) printed.getFirst();
    assertEquals(row, edited.rows().getFirst());
    assertEquals(row.get("level"), edited.rows().getLast().get("level"));
    assertEquals(
        new MemberValue.BoxValue(
            new Span(
                mode == ViewMode.PLAN ? new Point(5, 2, 4) : new Point(5, 3, 5),
                new Point(11, 4, 9))),
        edited.rows().getLast().get("box"));
  }

  @Test
  void hoveringTheFormChangesTheInkAndPickingAnOutlineNotifiesTheForm() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var shapes = new ElementShapes();
        var layer =
            new HandleLayer(
                pane, shapes, ElementShapes::fallbackName, path -> "", (m, v, g, d) -> fail());
        layer.show(TARGET, DesignOutlineScreenshotTest.earthwork(), false);
        pane.setMode(ViewMode.PLAN);
        var view = pane.sliceView();
        view.setSize(560, 300);
        view.setLayerY(3);
        var first = shapes.shapes().getFirst().id();
        var last = shapes.shapes().getLast().id();
        var source = new AtomicReference<>();
        shapes.listen((s, sender) -> source.set(sender));
        shapes.hover(first, this);
        var image = new BufferedImage(560, 300, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        view.paint(g);
        g.dispose();
        assertEquals(this, source.get());
        int hoverInk = StudioTheme.color("cad-role-1").brighter().getRGB();
        assertTrue(
            Arrays.stream(image.getRGB(0, 0, 560, 300, null, 0, 560)).anyMatch(c -> c == hoverInk));
        var edge = view.shapePixel(7, 3, 5);
        int x = (int) Math.round(edge[0]), y = (int) Math.round(edge[1]);
        view.dispatchEvent(
            new MouseEvent(
                view, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false, MouseEvent.NOBUTTON));
        assertEquals(last, shapes.hovered().orElseThrow());
        assertNotSame(this, source.get());
        view.dispatchEvent(
            new MouseEvent(
                view, MouseEvent.MOUSE_PRESSED, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
        assertEquals(last, shapes.current().orElseThrow());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void anArmedAnnotationTakesMemberWireClicksBeforeTheySelectAnotherMember() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var shapes = new ElementShapes();
        var layer =
            new HandleLayer(
                pane, shapes, ElementShapes::fallbackName, p -> "", (m, v, g, d) -> fail());
        layer.show(TARGET, DesignOutlineScreenshotTest.earthwork(), false);
        var area = shapes.shapes().getFirst();
        var pad = shapes.shapes().getLast();
        shapes.select(area.id(), this);
        View3dPaneTest.layoutAfresh(pane);
        var image =
            new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        pane.paint(graphics);
        graphics.dispose();

        var armed = new AtomicBoolean(true);
        var clicks = new ArrayList<Optional<Ray>>();
        pane.onAnnotationLocationClick(armed::get, clicks::add);
        var edge = pixel(pane, 9, pad.footprint() ? pad.footprintY() : 5, 5);
        mouse(pane, MouseEvent.MOUSE_PRESSED, edge[0], edge[1], 0);
        mouse(pane, MouseEvent.MOUSE_RELEASED, edge[0], edge[1], 0);
        assertEquals(List.of(Optional.empty()), clicks, "the outline offers no cell");
        assertEquals(area.id(), shapes.current().orElseThrow());

        armed.set(false);
        mouse(pane, MouseEvent.MOUSE_PRESSED, edge[0], edge[1], 0);
        mouse(pane, MouseEvent.MOUSE_RELEASED, edge[0], edge[1], 0);
        assertEquals(pad.id(), shapes.current().orElseThrow(), "the painted wire is selectable");
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void realKeyEventsReachFocusedHandlesBeforeTheSplitPaneAncestorBindings() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var textField = new JTextField("another input");
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, pane, textField);
        var root = new JPanel();
        root.add(split);
        var arrow = KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0);
        assertNotNull(
            split.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(arrow),
            "the real split pane binds Right before workspace ancestor shortcuts");
        var changes = new ArrayList<MemberValue>();
        var layer =
            new HandleLayer(
                pane,
                path -> "original",
                (member, value, unchanged, done) -> {
                  changes.add(value);
                  done.accept(null);
                });
        focus.give(pane);
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        assertTrue(pane.isFocusOwner());
        sendKey(focus, pane, KeyEvent.VK_TAB, 0);
        assertTrue(pane.readoutText().contains("Box, bottom north east corner"));
        sendKey(focus, pane, KeyEvent.VK_RIGHT, 0);
        assertEquals(
            List.of(new MemberValue.BoxValue(new Span(new Point(2, 3, 4), new Point(7, 3, 8)))),
            changes,
            "Right reaches the handle rather than the split pane resize action");
        // The same focused route carries the vertical modifier, not just the plain arrows.
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        for (int index = 0; index < 6; index++) sendKey(focus, pane, KeyEvent.VK_TAB, 0);
        sendKey(focus, pane, KeyEvent.VK_UP, KeyEvent.SHIFT_DOWN_MASK);
        assertEquals(
            new MemberValue.BoxValue(new Span(new Point(2, 3, 4), new Point(6, 4, 8))),
            changes.getLast());
        focus.give(textField);
        sendKey(focus, textField, KeyEvent.VK_RIGHT, 0);
        assertEquals(2, changes.size(), "arrows in another focused component never nudge");
      } finally {
        pane.close();
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  private static void sendKey(Focus focus, Component target, int code, int modifiers) {
    focus.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
    focus.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_RELEASED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
  }

  @Test
  void keyboardNudgeNeedsHandleFocusAndTabSelectsTheNextHandle() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var changes = new ArrayList<MemberValue>();
        var shapes = new ElementShapes();
        var layer =
            new HandleLayer(
                pane,
                shapes,
                ElementShapes::fallbackName,
                path -> "original",
                (member, value, unchanged, done) -> {
                  assertTrue(unchanged.getAsBoolean());
                  changes.add(value);
                  done.accept(null);
                });
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        layer.run("handles.right");
        assertTrue(changes.isEmpty(), "no focused handle means no edit");
        focus.give(pane);
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        layer.run("handles.next");
        layer.run("handles.right");
        assertEquals(
            List.of(new MemberValue.BoxValue(new Span(new Point(2, 3, 4), new Point(7, 3, 8)))),
            changes);
        focus.give(new JPanel());
        layer.run("handles.right");
        assertEquals(1, changes.size());
        assertNotNull(layer.unavailableReason("handles.right"));
        focus.give(pane);
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        shapes.cycle(1, this);
        var coincident = pixel(pane, 2, 4, 4);
        mouse(pane, MouseEvent.MOUSE_PRESSED, coincident[0], coincident[1], 0);
        mouse(
            pane,
            MouseEvent.MOUSE_DRAGGED,
            coincident[0],
            coincident[1] - 40,
            MouseEvent.SHIFT_DOWN_MASK);
        mouse(pane, MouseEvent.MOUSE_RELEASED, coincident[0], coincident[1] - 40, 0);
        assertEquals(2, changes.size());
        assertInstanceOf(
            MemberValue.PositionsValue.class,
            changes.getLast(),
            "a focused point remains draggable when it shares a box corner");
      } finally {
        pane.close();
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void dragPaintsLocallyWithoutCommittingUntilReleaseAndEscapeCancels() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      StudioTheme.install(Theme.LIGHT);
      var pane = pane();
      try {
        focus.give(pane);
        pane.onAnnotationLocationClick(() -> true, ray -> fail("The grip owns the gesture"));
        var changes = new ArrayList<MemberValue>();
        var layer =
            new HandleLayer(
                pane,
                path -> "original",
                (member, value, unchanged, done) -> {
                  changes.add(value);
                  done.accept(null);
                });
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        var before = paint(layer, pane);
        var point = pixel(pane, 7, 4, 9);
        mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, point[0], point[1] - 90, MouseEvent.SHIFT_DOWN_MASK);
        assertTrue(changes.isEmpty(), "no Engine work during a drag");
        assertTrue(
            differences(before, paint(layer, pane)) > 50,
            "the preview follows the pointer synchronously");
        layer.run("handles.cancel");
        mouse(pane, MouseEvent.MOUSE_RELEASED, point[0], point[1] - 90, 0);
        assertTrue(changes.isEmpty());
        // A fresh gesture commits one whole-cell change, regardless of frame count.
        mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
        for (int dy = 10; dy <= 90; dy += 10)
          mouse(
              pane, MouseEvent.MOUSE_DRAGGED, point[0], point[1] - dy, MouseEvent.SHIFT_DOWN_MASK);
        mouse(pane, MouseEvent.MOUSE_RELEASED, point[0], point[1] - 90, 0);
        assertEquals(1, changes.size());
      } finally {
        pane.close();
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void sceneBoxUsesTheFinalPointerAndIgnoresAnUnrelatedButtonRelease() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var changes = new ArrayList<MemberValue>();
        recordingBoxGrips(pane, changes);
        var from = pixel(pane, 7, 4, 9);
        var end = pixel(pane, 9, 4, 10);
        pointer(
            pane, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK);
        pointer(
            pane, MouseEvent.MOUSE_RELEASED, from, MouseEvent.BUTTON1, MouseEvent.SHIFT_DOWN_MASK);
        assertTrue(changes.isEmpty(), "changing Shift during a click does not move the box");

        pointer(
            pane, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK);
        pointer(
            pane, MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON3, MouseEvent.BUTTON1_DOWN_MASK);
        assertTrue(changes.isEmpty(), "only the left release can finish this press");
        pointer(
            pane, MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1, MouseEvent.SHIFT_DOWN_MASK);
        pointer(pane, MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1, 0);
        assertEquals(List.of(boxWithMax(8, 3, 9)), changes);

        var resized = pixel(pane, 9, 4, 10);
        var pastOppositeFace = pixel(pane, -3, 4, 10);
        pointer(
            pane,
            MouseEvent.MOUSE_PRESSED,
            resized,
            MouseEvent.BUTTON1,
            MouseEvent.BUTTON1_DOWN_MASK);
        pointer(pane, MouseEvent.MOUSE_RELEASED, pastOppositeFace, MouseEvent.BUTTON1, 0);
        assertEquals(List.of(boxWithMax(8, 3, 9), boxWithMax(2, 3, 9)), changes);
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void theLastMotionChoosesTheAxisForTheFinalScenePosition() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var changes = new ArrayList<MemberValue>();
        var layer = recordingBoxGrips(pane, changes);
        var from = pixel(pane, 7, 4, 9);
        var middle = pixel(pane, 8, 4, 9);
        var end = pixel(pane, 9, 4, 10);
        pointer(
            pane, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK);
        pointer(
            pane,
            MouseEvent.MOUSE_DRAGGED,
            middle,
            MouseEvent.NOBUTTON,
            MouseEvent.BUTTON1_DOWN_MASK);
        pointer(
            pane, MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1, MouseEvent.SHIFT_DOWN_MASK);
        assertEquals(List.of(boxWithMax(8, 3, 9)), changes);

        layer.show(TARGET, TypedHandlesTest.extension(), false);
        pointer(
            pane, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK);
        pointer(
            pane,
            MouseEvent.MOUSE_DRAGGED,
            pixel(pane, 7, 5, 9),
            MouseEvent.NOBUTTON,
            MouseEvent.BUTTON1_DOWN_MASK | MouseEvent.SHIFT_DOWN_MASK);
        pointer(pane, MouseEvent.MOUSE_RELEASED, pixel(pane, 7, 6, 9), MouseEvent.BUTTON1, 0);
        assertEquals(List.of(boxWithMax(8, 3, 9), boxWithMax(6, 5, 8)), changes);
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void changingTheSectionRetiresThePressEvenIfTheOriginalSectionReturns() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var changes = new ArrayList<MemberValue>();
        recordingBoxGrips(pane, changes);
        pane.setMode(ViewMode.ELEVATION);
        var view = pane.sliceView();
        view.setSize(600, 300);
        view.setSectionZ(4);
        var grip = view.shapePixel(2, 3, 4);
        int x = (int) Math.round(grip[0]);
        int y = (int) Math.round(grip[1]);
        int cell = (int) Math.round(view.cellSize());
        var from = new int[] {x, y};
        var to = new int[] {x - cell, y + cell};
        pointer(
            view, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK);
        view.setSectionZ(5);
        view.setSectionZ(4);
        pointer(view, MouseEvent.MOUSE_RELEASED, to, MouseEvent.BUTTON1, 0);
        assertTrue(changes.isEmpty());

        pointer(
            view, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK);
        pointer(view, MouseEvent.MOUSE_RELEASED, to, MouseEvent.BUTTON1, 0);
        assertEquals(
            List.of(new MemberValue.BoxValue(new Span(new Point(1, 2, 4), new Point(6, 3, 8)))),
            changes);
        assertEquals(4, view.sectionZ());
      } finally {
        pane.close();
      }
    });
  }

  static HandleLayer recordingBoxGrips(View3dPane pane, List<MemberValue> changes) {
    var layer =
        new HandleLayer(
            pane,
            path -> "original",
            (address, value, guard, done) -> {
              assertEquals(new ElementShapes.ShapeId("box", -1, null), address);
              assertTrue(guard.getAsBoolean());
              changes.add(value);
              done.accept(null);
            });
    layer.show(TARGET, TypedHandlesTest.extension(), false);
    return layer;
  }

  static MemberValue.BoxValue boxWithMax(long x, long y, long z) {
    return new MemberValue.BoxValue(new Span(new Point(2, 3, 4), new Point(x, y, z)));
  }

  @Test
  void textChangedDuringDragIsRefusedAndInFlightGuardFollowsTheCapturedText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var text = new AtomicReference<>("original");
        var guards = new ArrayList<BooleanSupplier>();
        var layer =
            new HandleLayer(
                pane,
                path -> text.get(),
                (member, value, unchanged, done) -> guards.add(unchanged));
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        var point = pixel(pane, 2, 3, 4);
        mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, point[0] - 90, point[1], 0);
        text.set("external edit");
        mouse(pane, MouseEvent.MOUSE_RELEASED, point[0] - 90, point[1], 0);
        assertTrue(guards.isEmpty(), "stale text never reaches print");
        text.set("original");
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, point[0] - 90, point[1], 0);
        mouse(pane, MouseEvent.MOUSE_RELEASED, point[0] - 90, point[1], 0);
        assertEquals(1, guards.size());
        assertTrue(guards.getFirst().getAsBoolean());
        text.set("edit while print is pending");
        assertFalse(guards.getFirst().getAsBoolean());
        text.set("original");
        pane.close();
        assertFalse(guards.getFirst().getAsBoolean(), "closing invalidates late printed edits");
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aDragCancelledByAChangedDesignFileSaysWhy() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var text = new AtomicReference<>("original");
        var layer =
            new HandleLayer(
                pane,
                path -> text.get(),
                (member, value, unchanged, done) -> fail("A cancelled drag never prints"));
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        var point = pixel(pane, 2, 3, 4);
        mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, point[0] - 90, point[1], 0);
        layer.cancel();
        assertTrue(pane.readoutText().contains("Drag cancelled."), pane.readoutText());
        mouse(pane, MouseEvent.MOUSE_RELEASED, point[0] - 90, point[1], 0);
        mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, point[0] - 90, point[1], 0);
        // Typing makes the Inspector set the members aside until the engine answers.
        text.set("typed");
        layer.show(TARGET, null, false);
        assertTrue(
            pane.readoutText()
                .contains("Drag cancelled: piece.ae changed while you were dragging."),
            pane.readoutText());
        mouse(pane, MouseEvent.MOUSE_RELEASED, point[0] - 90, point[1], 0);
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aReloadThatClearsMembersBeforeReplacingTextStillNamesTheChange() throws Exception {
    var text = new AtomicReference<>("original");
    var paneRef = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      paneRef.set(pane);
      var layer =
          new HandleLayer(
              pane,
              path -> text.get(),
              (member, value, unchanged, done) -> fail("A cancelled drag never prints"));
      layer.show(TARGET, TypedHandlesTest.extension(), false);
      var point = pixel(pane, 2, 3, 4);
      mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
      mouse(pane, MouseEvent.MOUSE_DRAGGED, point[0] - 90, point[1], 0);
      layer.show(TARGET, null, false);
      text.set("changed on disk");
      layer.externalReload(Path.of("piece.ae"), text.get());
    });
    SwingUtilities.invokeAndWait(() -> {
      try {
        assertTrue(
            paneRef
                .get()
                .shownReadoutForTest()
                .startsWith("Drag cancelled: piece.ae changed while you were dragging."));
      } finally {
        paneRef.get().close();
      }
    });
  }

  /// The release wrote while the file changed on disk, and the file's new members took the preview
  /// before the refusal came back: the drag still says why, ahead of everything else on the row.
  @Test
  void aWriteRefusedAfterTheFileChangedSaysWhyEvenWhenNewMembersArrivedFirst() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var text = new AtomicReference<>("original");
        var done = new AtomicReference<Consumer<String>>();
        var layer =
            new HandleLayer(pane, path -> text.get(), (member, value, unchanged, d) -> done.set(d));
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        var point = pixel(pane, 2, 3, 4);
        mouse(pane, MouseEvent.MOUSE_PRESSED, point[0], point[1], 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, point[0] - 90, point[1], 0);
        mouse(pane, MouseEvent.MOUSE_RELEASED, point[0] - 90, point[1], 0);
        assertNotNull(done.get(), "the release asked to write");
        pane.designNote("A note about the layer.");
        text.set("changed on disk");
        layer.show(TARGET, TypedHandlesTest.extension(), false);
        done.get().accept("piece.ae changed on disk, so Studio reloaded it. Try again.");
        // Leading puts the notice before the notes that otherwise come first.
        assertTrue(
            pane.readoutText()
                .contains(
                    "Drag cancelled: piece.ae changed while you were dragging."
                        + "   A note about the layer."),
            pane.readoutText());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void inspectionBeforeSaveCompletionKeepsTheOriginalGripAndBlocksOtherInput() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new PointGripFixture()) {
        fixture.start();
        fixture.layer.show(null, null, true);
        fixture.text = "points after the move";
        fixture.show(2, PointGripFixture.MOVED);
        fixture.layer.focusAccessibleHandle(2);
        var third = PointGripFixture.MOVED.getLast();
        var at = pixel(fixture.pane, third.x(), third.y(), third.z());
        mouse(fixture.pane, MouseEvent.MOUSE_PRESSED, at[0], at[1], 0);
        mouse(fixture.pane, MouseEvent.MOUSE_RELEASED, at[0], at[1], 0);
        fixture.layer.run("handles.next");
        fixture.layer.run("handles.right");
        assertEquals(1, fixture.prints.size());
        assertEquals(PointGripFixture.SECOND, fixture.shapes.current().orElseThrow());
        fixture.complete();
        assertTrue(fixture.layer.accessibleHandleFocused(1));
        fixture.layer.run("handles.right");
        assertEquals(
            new MemberValue.PositionsValue(List.of(new Point(2, 3, 4), new Point(7, 3, 6), third)),
            fixture.prints.getLast());
      }
    });
  }

  @Test
  void completedWriteLeavesNoBusyGripWhileDiagnosticsReplaceTheInspection() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new PointGripFixture()) {
        fixture.start();
        fixture.layer.run("handles.right");
        fixture.text = "points after the move";
        fixture.complete();
        assertEquals(
            "Select an editable box or point list.", fixture.pane.previewGripUnavailable());
        fixture.layer.run("handles.right");

        fixture.layer.show(TARGET, fixture.reply(1, "route", PointGripFixture.ORIGINAL), true);
        assertEquals(
            "Fix the findings before editing these out-of-date shapes.",
            fixture.pane.previewGripUnavailable());
        fixture.layer.run("handles.right");
        fixture.layer.show(null, null, true);
        fixture.layer.run("handles.right");
        assertEquals(1, fixture.prints.size());

        fixture.show(2, PointGripFixture.MOVED);
        assertTrue(fixture.layer.accessibleHandleFocused(1));
      }
    });
  }

  @Test
  void aLateInspectionCannotRearmAGripAfterFocusHasLeftTheCanvas() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new PointGripFixture()) {
        fixture.start();
        fixture.text = "points after the move";
        fixture.complete();
        var field = new JTextField();
        fixture.focus.give(field);
        var lost = new FocusEvent(fixture.pane, FocusEvent.FOCUS_LOST, false, field);
        for (var listener : fixture.pane.getFocusListeners()) listener.focusLost(lost);
        fixture.show(2, PointGripFixture.MOVED);
        assertTrue(field.isFocusOwner());

        fixture.focus.give(fixture.pane);
        var gained = new FocusEvent(fixture.pane, FocusEvent.FOCUS_GAINED, false, field);
        for (var listener : fixture.pane.getFocusListeners()) listener.focusGained(gained);
        fixture.layer.run("handles.right");
        assertEquals(1, fixture.prints.size(), "returning to the canvas does not resume the edit");
        fixture.layer.focusAccessibleHandle(2);
        fixture.layer.run("handles.right");
        assertEquals(
            new MemberValue.PositionsValue(
                List.of(
                    PointGripFixture.MOVED.getFirst(),
                    PointGripFixture.MOVED.get(1),
                    new Point(9, 3, 8))),
            fixture.prints.getLast());
      }
    });
  }

  @Test
  void choosingAnotherPointRetiresThePreviousPointsRetry() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new PointGripFixture()) {
        fixture.start();
        fixture.done.accept("The design edit could not be saved.");
        assertNull(fixture.pane.editRetryUnavailable());
        fixture.layer.focusAccessibleHandle(2);
        assertNotNull(fixture.pane.editRetryUnavailable());
        fixture.pane.retryEdit();
        assertEquals(1, fixture.prints.size());
        assertTrue(fixture.layer.accessibleHandleFocused(2));
      }
    });
  }

  @Test
  void retryWritesTheOriginalGripAddress() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new PointGripFixture()) {
        fixture.start();
        fixture.done.accept("The design edit could not be saved.");
        fixture.pane.retryEdit();
        assertEquals(List.of(PointGripFixture.SECOND, PointGripFixture.SECOND), fixture.addresses);
        assertEquals(List.of(fixture.prints.getFirst(), fixture.prints.getFirst()), fixture.prints);
      }
    });
  }

  private enum Interruption {
    DECLARATION,
    ELEMENT,
    MEMBER_DECLARATION,
    REMOVED,
    REORDERED,
    SELECTION,
    SITE_SELECTION_CLEARED,
    SOURCE_CHANGED_AGAIN
  }

  @ParameterizedTest
  @EnumSource(Interruption.class)
  void unrelatedChangesLeaveNoGripArmed(Interruption interruption) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new PointGripFixture()) {
        fixture.start();
        fixture.layer.show(null, null, true);
        fixture.text = "points after the move";
        fixture.complete();
        var moved = PointGripFixture.MOVED;
        switch (interruption) {
          case DECLARATION ->
              fixture.layer.show(
                  new WorkspaceClient.ElementTarget(
                      TARGET.path(), new WorkspaceEdit.Position(1, 0)),
                  fixture.reply(2, "route", moved),
                  false);
          case ELEMENT -> fixture.layer.show(TARGET, fixture.reply(2, "other", moved), false);
          case MEMBER_DECLARATION ->
              fixture.layer.show(TARGET, fixture.reply(2, "route", moved, false), false);
          case REMOVED -> fixture.show(2, List.of(moved.getFirst(), moved.getLast()));
          case REORDERED ->
              fixture.show(2, List.of(moved.getLast(), moved.get(1), moved.getFirst()));
          case SELECTION -> {
            var last = new ElementShapes.ShapeId("points", 2, null);
            fixture.shapes.select(last, this);
            fixture.show(2, moved);
            assertEquals(last, fixture.shapes.current().orElseThrow());
          }
          case SITE_SELECTION_CLEARED -> {
            fixture.shapes.clear();
            fixture.show(2, moved);
          }
          case SOURCE_CHANGED_AGAIN -> {
            fixture.text = "another change after acknowledgement";
            fixture.show(3, moved);
          }
        }
        assertEquals(
            "Focus a grip in the preview first.", fixture.layer.unavailableReason("handles.right"));
        fixture.layer.run("handles.right");
        assertEquals(1, fixture.prints.size());
      }
    });
  }

  private static final class PointGripFixture implements AutoCloseable {
    private static final ElementShapes.ShapeId SECOND =
        new ElementShapes.ShapeId("points", 1, null);
    private static final List<Point> ORIGINAL =
        List.of(new Point(2, 3, 4), new Point(5, 3, 6), new Point(8, 3, 8));
    private static final List<Point> MOVED =
        List.of(ORIGINAL.getFirst(), new Point(6, 3, 6), ORIGINAL.getLast());

    final KeyboardFocusManager previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    final Focus focus = new Focus();
    final View3dPane pane;
    final ElementShapes shapes = new ElementShapes();
    final HandleLayer layer;
    final List<MemberValue> prints = new ArrayList<>();
    final List<ElementShapes.ShapeId> addresses = new ArrayList<>();
    String text = "points before the move";
    Consumer<String> done;

    PointGripFixture() {
      StudioTheme.install(Theme.DARK);
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      pane = pane();
      layer =
          new HandleLayer(
              pane,
              shapes,
              path -> text,
              (address, value, unchanged, callback) -> {
                assertTrue(unchanged.getAsBoolean());
                addresses.add(address);
                prints.add(value);
                done = callback;
              });
    }

    void start() {
      show(1, ORIGINAL);
      focus.give(pane);
      layer.focusAccessibleHandle(1);
      assertEquals(SECOND, shapes.current().orElseThrow());
      layer.run("handles.right");
      assertEquals(List.of(SECOND), addresses);
      assertEquals(List.of(new MemberValue.PositionsValue(MOVED)), prints);
    }

    void complete() {
      done.accept(null);
    }

    void show(int version, List<Point> points) {
      layer.show(TARGET, reply(version, "route", points), false);
    }

    WorkspaceClient.Members reply(int version, String element, List<Point> points) {
      return reply(version, element, points, true);
    }

    WorkspaceClient.Members reply(
        int version, String element, List<Point> points, boolean required) {
      var range =
          new WorkspaceEdit.Range(
              new WorkspaceEdit.Position(1, 10), new WorkspaceEdit.Position(1, 42));
      var value = new Member.Written(new MemberValue.PositionsValue(points), range);
      var member =
          new Member(
              "points", MemberType.POSITIONS, required, List.of(), List.of(), Optional.of(value));
      return new WorkspaceClient.Members(
          new Retained(version, "binding-" + version, Map.of(TARGET.path(), version), false),
          new WorkspaceClient.ElementRef(element, "path", "example"),
          List.of(member),
          Map.of(),
          Map.of(),
          List.of());
    }

    @Override
    public void close() {
      pane.close();
      focus.give(null);
      KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {".ae/libraries/hash/piece.ae", ".ae-world/libraries/hash/piece.ae"})
  void lockedLibraryShowsDisabledHandlesWithoutAllowingEdits(String libraryFile) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.HIGH_CONTRAST);
      var pane = pane();
      try {
        var layer =
            new HandleLayer(
                pane,
                path -> "original",
                (member, value, unchanged, done) -> fail("Locked member must not print"));
        var blank = paint(layer, pane);
        layer.show(
            new WorkspaceClient.ElementTarget(libraryFile, TARGET.start()),
            TypedHandlesTest.extension(),
            false);
        assertTrue(
            differences(blank, paint(layer, pane)) > 0,
            "Read-only grips stay visible in their disabled state.");
        assertEquals(
            "Shapes in a locked library cannot be edited.",
            layer.unavailableReason("handles.right"));
        assertTrue(pane.getFocusTraversalKeysEnabled());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void staleGripsStayVisibleButLoseFocusAndDeclineEdits() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Focus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      StudioTheme.install(Theme.HIGH_CONTRAST);
      var pane = pane();
      try {
        var layer =
            new HandleLayer(
                pane,
                path -> "original",
                (member, value, unchanged, done) -> fail("Stale grip printed"));
        var members = TypedHandlesTest.extension();
        var blank = paint(layer, pane);
        focus.give(pane);
        layer.show(TARGET, members, false);
        assertTrue(layer.accessibleHandleFocused(0));

        layer.show(TARGET, members, true);
        assertTrue(differences(blank, paint(layer, pane)) > 0);
        assertFalse(layer.hasVisibleHandles(), "Editing instructions stay hidden");
        assertTrue(pane.getFocusTraversalKeysEnabled());
        var reason = "Fix the findings before editing these out-of-date shapes.";
        assertEquals(reason, layer.unavailableReason("handles.right"));
        assertEquals(reason, layer.unavailableReason("handles.next"));
        assertEquals(14, layer.accessibleHandleCount());
        assertEquals(reason, layer.accessibleHandleDescription(0));
        layer.focusAccessibleHandle(0);
        assertFalse(layer.accessibleHandleFocused(0));
        sendKey(focus, pane, KeyEvent.VK_RIGHT, 0);
        var point = pixel(pane, 2, 3, 4);
        assertFalse(
            layer.mouse(
                new MouseEvent(
                    pane,
                    MouseEvent.MOUSE_PRESSED,
                    0,
                    0,
                    point[0],
                    point[1],
                    1,
                    false,
                    MouseEvent.BUTTON1)));
        assertEquals(reason, layer.accessibleHandleUnavailableReason(0));
      } finally {
        pane.close();
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void onlyTheShapesWithoutRecordedPrintsLoseTheirGrips() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.HIGH_CONTRAST);
      var pane = pane();
      try {
        var shapes = new ElementShapes();
        var layer =
            new HandleLayer(
                pane,
                shapes,
                ElementShapes::fallbackName,
                path -> "original",
                (member, value, unchanged, done) -> fail("No edit was requested"));
        var blank = paint(layer, pane);
        layer.show(TARGET, TypedHandlesTest.extension(), false, Set.of("points"));
        assertEquals(14, layer.accessibleHandleCount());
        assertTrue(differences(blank, paint(layer, pane)) > 0);

        shapes.select(new ElementShapes.ShapeId("points", -1, null), this);
        assertEquals(0, layer.accessibleHandleCount());
        assertEquals(0, differences(blank, paint(layer, pane)));
        assertEquals(
            "This recorded shape is read-only. Open a local site to edit it.",
            layer.unavailableReason("handles.right"));
      } finally {
        pane.close();
      }
    });
  }

  static View3dPane pane() {
    var pane =
        new View3dPane(
            new TestScene(),
            text -> {},
            new Camera(4, 3, 6, Math.toRadians(145), Math.toRadians(30), 22));
    pane.setSize(800, 520);
    pane.doLayout();
    return pane;
  }

  static int[] pixel(View3dPane pane, double x, double y, double z) {
    var m = pane.viewProjection();
    double w = m[3] * x + m[7] * y + m[11] * z + m[15];
    return new int[] {
      (int) Math.round(((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * pane.getWidth() / 2),
      (int) Math.round((1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * pane.getHeight() / 2)
    };
  }

  private static void mouse(View3dPane pane, int id, int x, int y, int modifiers) {
    pane.dispatchEvent(new MouseEvent(pane, id, 0, modifiers, x, y, 1, false, MouseEvent.BUTTON1));
  }

  static void pointer(Component view, int id, int[] at, int button, int modifiers) {
    view.dispatchEvent(
        new MouseEvent(view, id, 0, modifiers, at[0], at[1], button == 0 ? 0 : 1, false, button));
  }

  private static BufferedImage paint(HandleLayer layer, View3dPane pane) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    layer.paint(g);
    g.dispose();
    return image;
  }

  private static int differences(BufferedImage left, BufferedImage right) {
    int different = 0;
    for (int y = 0; y < left.getHeight(); y++)
      for (int x = 0; x < left.getWidth(); x++)
        if (left.getRGB(x, y) != right.getRGB(x, y)) different++;
    return different;
  }

  private static final class Focus extends DefaultKeyboardFocusManager {
    void give(Component component) {
      setGlobalFocusOwner(component);
    }
  }
}
