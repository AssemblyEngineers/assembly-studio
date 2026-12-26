package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.view3d.HandleLayerTest.pixel;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.accessibility.AccessibleRole;
import javax.accessibility.AccessibleState;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class HorizontalPathGripsTest {
  private static final ElementTarget TARGET = new ElementTarget("trail.ae", new Position(0, 0));
  private static final MemberValue.PositionsValue AUTHORED =
      new MemberValue.PositionsValue(
          List.of(new Point(4, 120, 4), new Point(10, -93, 4), new Point(8, 31, 10)));
  private static final Camera CAMERA =
      new Camera(7, -60, 7, Math.toRadians(145), Math.toRadians(35), 16);
  private static final String MISSING_GROUND =
      "Saved ground height unavailable. Edit points in Top.";
  private static final String SIDE_WITH_GROUND = "Edit path points in Top or 3D.";

  @Test
  void threeDimensionalShiftDragMovesTheGripAndClosingEdgeOnTheSavedWorldPlane() throws Exception {
    try (var fixture = mount(Theme.DARK, ground(-61))) {
      fixture.awaitHeight(-60);
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        var from = pixel(pane, 4, -60, 4);
        var to = pixel(pane, 6, -60, 5);
        var midpoint = pixel(pane, 7, -60, 7.5);
        assertFalse(inkNear(fixture.overlay(), midpoint));
        mouse(pane, MouseEvent.MOUSE_PRESSED, from, 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, to, MouseEvent.SHIFT_DOWN_MASK);
        assertEquals("X 6, Z 5", fixture.layer.accessibleHandleValue(0));
        assertEquals("X 10, Z 4", fixture.layer.accessibleHandleValue(1));
        assertTrue(inkNear(fixture.overlay(), midpoint), "the closing edge follows the grip");
        assertTrue(fixture.prints.isEmpty(), "the editor is untouched during the drag");
        assertEquals(AUTHORED, fixture.shapes.currentShape().orElseThrow().value());

        pane.toggleOutlines();
        assertFalse(
            inkNear(fixture.overlay(), midpoint), "the moving edge follows Design outlines");
        assertTrue(inkNear(fixture.overlay(), to), "the editing grip remains visible");
        mouse(pane, MouseEvent.MOUSE_RELEASED, to, 0);
        assertEquals(List.of(new TypedHandles.Change("route", moved(0, 6, 5))), fixture.prints);
        assertEquals(
            new ElementShapes.ShapeId("route", 0, null), fixture.shapes.current().orElseThrow());
        assertEquals(CAMERA, pane.camera());
      });
    }
  }

  @Test
  void topAtAnUnrelatedLayerSupportsDragAndKeyboardTraversalWithoutGround() throws Exception {
    try (var fixture = mount(Theme.DARK, null)) {
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        pane.setMode(ViewMode.PLAN);
        var slice = pane.sliceView();
        slice.setLayerY(-40);
        View3dPaneTest.layoutAfresh(pane);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, pane, new JTextField());
        assertEquals(pane, split.getLeftComponent());
        assertEquals(3, fixture.layer.accessibleHandleCount());
        assertNull(pane.selectedGripUnavailable());
        try (var focus = new Focus()) {
          pane.focusCanvasWithoutGrip();
          focus.give(slice);
          focus.press(slice, KeyEvent.VK_TAB, 0);
          assertTrue(fixture.layer.accessibleHandleFocused(0));
          focus.press(slice, KeyEvent.VK_TAB, 0);
          assertTrue(fixture.layer.accessibleHandleFocused(1));
          assertEquals(
              new ElementShapes.ShapeId("route", 1, null), fixture.shapes.current().orElseThrow());
          assertTrue(pane.readoutText().contains("X 10, Z 4. Arrows move X and Z."));
          focus.press(slice, KeyEvent.VK_UP, KeyEvent.SHIFT_DOWN_MASK);
          assertTrue(fixture.prints.isEmpty());
          focus.press(slice, KeyEvent.VK_UP, 0);
          assertEquals(List.of(new TypedHandles.Change("route", moved(1, 10, 3))), fixture.prints);

          focus.press(slice, KeyEvent.VK_TAB, KeyEvent.SHIFT_DOWN_MASK);
          assertTrue(fixture.layer.accessibleHandleFocused(0));
          var from = rounded(slice.placementPixel(8, -40, 10));
          var to = rounded(slice.placementPixel(8, -40, 8));
          mouse(slice, MouseEvent.MOUSE_PRESSED, from, 0);
          mouse(slice, MouseEvent.MOUSE_DRAGGED, to, MouseEvent.SHIFT_DOWN_MASK);
          mouse(slice, MouseEvent.MOUSE_RELEASED, to, 0);
          var afterBoth =
              new MemberValue.PositionsValue(
                  List.of(
                      AUTHORED.points().getFirst(), new Point(10, -93, 3), new Point(8, 31, 8)));
          assertEquals(new TypedHandles.Change("route", afterBoth), fixture.prints.getLast());
        }
        assertEquals(-40, slice.layerY());
        assertEquals(CAMERA, pane.camera());
      });
    }
  }

  @Test
  void topReleaseUsesItsEndpointAndRespectsFocusCancellation() throws Exception {
    try (var fixture = mount(Theme.DARK, null)) {
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        pane.setMode(ViewMode.PLAN);
        var canvas = pane.sliceView();
        View3dPaneTest.layoutAfresh(pane);
        var from = rounded(canvas.placementPixel(4, canvas.layerY(), 4));
        var to = rounded(canvas.placementPixel(6, canvas.layerY(), 5));
        try (var focus = new Focus()) {
          focus.give(canvas);
          mouse(canvas, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK);
          mouse(canvas, MouseEvent.MOUSE_RELEASED, from, 0);
          assertTrue(fixture.prints.isEmpty(), "a stationary click only focuses the grip");

          mouse(canvas, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK);
          focus.redispatchEvent(canvas, new FocusEvent(canvas, FocusEvent.FOCUS_LOST));
          mouse(canvas, MouseEvent.MOUSE_RELEASED, to, 0);
          assertTrue(fixture.prints.isEmpty(), "focus loss retires the press");

          mouse(canvas, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK);
          mouse(canvas, MouseEvent.MOUSE_EXITED, new int[] {-1, -1}, MouseEvent.BUTTON1_DOWN_MASK);
          mouse(canvas, MouseEvent.MOUSE_RELEASED, to, 0);
          assertEquals(List.of(new TypedHandles.Change("route", moved(0, 6, 5))), fixture.prints);
        }
      });
    }
  }

  @Test
  void sideAndMissingGroundRemoveGripsAndExplainTheAvailableViews() throws Exception {
    try (var fixture = mount(Theme.DARK, null)) {
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        assertUnavailable(fixture, MISSING_GROUND);
        pane.setSize(320, pane.getHeight());
        View3dPaneTest.layoutAfresh(pane);
        assertTrue(pane.shownReadoutForTest().contains(MISSING_GROUND), pane.shownReadoutForTest());
        pane.setMode(ViewMode.ELEVATION);
        assertUnavailable(fixture, MISSING_GROUND);
        pane.setMode(ViewMode.PLAN);
        assertNull(pane.previewGripUnavailable());
        var context = pane.getAccessibleContext();
        var last = context.getAccessibleChild(context.getAccessibleChildrenCount() - 1);
        var grip = last.getAccessibleContext();
        assertEquals(AccessibleRole.PUSH_BUTTON, grip.getAccessibleRole());
        assertEquals("Route, point 3: X 8, Z 10", grip.getAccessibleName());
        assertEquals(
            "Arrows move X and Z. Tab moves between handles.", grip.getAccessibleDescription());
        assertTrue(grip.getAccessibleStateSet().contains(AccessibleState.ENABLED));
        pane.setMode(ViewMode.ELEVATION);
        assertEquals(0, grip.getAccessibleAction().getAccessibleActionCount());
        assertFalse(grip.getAccessibleAction().doAccessibleAction(0));
      });
    }
  }

  @Test
  void replacingTheResidentSceneOrTargetCancelsTheClaimedDrag() throws Exception {
    try (var fixture = mount(Theme.DARK, ground(-61))) {
      fixture.awaitHeight(-60);
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        var from = pixel(pane, 4, -60, 4);
        var to = pixel(pane, 6, -60, 5);
        mouse(pane, MouseEvent.MOUSE_PRESSED, from, 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, to, 0);
        fixture.world.use(ground(-58));
        assertUnavailable(fixture, MISSING_GROUND);
        mouse(pane, MouseEvent.MOUSE_RELEASED, to, 0);
        assertFalse(
            fixture.layer.mouse(event(pane, MouseEvent.MOUSE_PRESSED, from, 0)),
            "the retired plane no longer has a hit");
        assertTrue(fixture.prints.isEmpty());
      });
      fixture.awaitHeight(-57);
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        var from = pixel(pane, 4, -57, 4);
        var to = pixel(pane, 6, -57, 5);
        mouse(pane, MouseEvent.MOUSE_PRESSED, from, 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, to, 0);
        assertEquals("X 6, Z 5", fixture.layer.accessibleHandleValue(0));
        fixture.layer.show(new ElementTarget(TARGET.path(), new Position(8, 0)), members(), false);
        mouse(pane, MouseEvent.MOUSE_RELEASED, to, 0);
        assertTrue(fixture.prints.isEmpty());
        assertEquals("X 4, Z 4", fixture.layer.accessibleHandleValue(0));
        mouse(pane, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK);
        mouse(pane, MouseEvent.MOUSE_RELEASED, to, 0);
        assertEquals(List.of(new TypedHandles.Change("route", moved(0, 6, 5))), fixture.prints);
        assertEquals(CAMERA, pane.camera());
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void horizontalGripInteractionAndGuidanceInEveryTheme(Theme theme) throws Exception {
    try (var fixture = mount(theme, ground(-61))) {
      fixture.awaitHeight(-60);
      View3dPaneTest.awaitFrame(fixture.pane);
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        pane.previewTools(new JPanel());
        pane.designFacts(
            new DesignState.Facts(
                DesignState.Engine.READY,
                1,
                0,
                0,
                0,
                0,
                false,
                false,
                Optional.empty(),
                DesignState.Cells.HERE,
                false,
                null,
                true));
        pane.solvingElements(true, List.of("prepare"));
        pane.setMode(ViewMode.ELEVATION);
        assertUnavailable(fixture, SIDE_WITH_GROUND);
      });
      fixture.capture("side", theme);
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        pane.setMode(ViewMode.SCENE);
        View3dPaneTest.layoutAfresh(pane);
        mouse(pane, MouseEvent.MOUSE_PRESSED, pixel(pane, 4, -60, 4), 0);
        mouse(pane, MouseEvent.MOUSE_DRAGGED, pixel(pane, 6, -60, 5), 0);
      });
      fixture.capture("3d-drag", theme);
      SwingUtilities.invokeAndWait(() -> {
        fixture.world.use(null);
        assertUnavailable(fixture, MISSING_GROUND);
      });
      fixture.capture("3d-unavailable", theme);
      SwingUtilities.invokeAndWait(() -> {
        var pane = fixture.pane;
        pane.setMode(ViewMode.PLAN);
        pane.sliceView().setLayerY(-40);
        View3dPaneTest.layoutAfresh(pane);
        mouse(
            pane.sliceView(),
            MouseEvent.MOUSE_MOVED,
            rounded(pane.sliceView().placementPixel(4, -40, 4)),
            0);
      });
      fixture.capture("top", theme);
    }
  }

  private static void assertUnavailable(Fixture fixture, String reason) {
    var pane = fixture.pane;
    assertEquals(0, fixture.layer.accessibleHandleCount());
    assertEquals(reason, fixture.layer.unavailableReason("handles.up"));
    assertEquals(reason, pane.selectedGripUnavailable());
    assertEquals(reason, pane.previewGripUnavailable());
    assertTrue(pane.readoutText().contains(reason), pane.readoutText());
    assertTrue(
        pane.mode() == ViewMode.SCENE
            ? pane.getFocusTraversalKeysEnabled()
            : pane.sliceView().getFocusTraversalKeysEnabled());
  }

  private static MemberValue.PositionsValue moved(int index, long x, long z) {
    var points = new ArrayList<>(AUTHORED.points());
    points.set(index, new Point(x, points.get(index).y(), z));
    return new MemberValue.PositionsValue(points);
  }

  private static WorkspaceClient.Members members() {
    var route =
        new Member(
            "route",
            MemberType.POSITIONS,
            true,
            List.of(),
            List.of(),
            Optional.of(
                new Member.Written(AUTHORED, new Range(new Position(1, 10), new Position(1, 43)))));
    var style =
        new Member(
            "style",
            MemberType.CHOICE,
            true,
            List.of("open", "loop"),
            List.of(),
            Optional.of(
                new Member.Written(
                    new MemberValue.TextValue("loop"),
                    new Range(new Position(2, 10), new Position(2, 14)))));
    var absent = Optional.<String>empty();
    var facts =
        new WorkspaceClient.MemberFacts(
            absent,
            absent,
            absent,
            absent,
            Optional.empty(),
            absent,
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of(),
            absent,
            absent,
            Optional.empty(),
            Optional.empty(),
            Optional.of(new WorkspaceClient.ChoiceCondition("style", List.of("loop"))),
            true);
    return new WorkspaceClient.Members(
        new Retained(1, "a0".repeat(32), Map.of(TARGET.path(), 1), false),
        new WorkspaceClient.ElementRef("ridge", "trail", "example"),
        List.of(route, style),
        Map.of(),
        Map.of("route", facts),
        List.of());
  }

  private static SceneSource ground(int topBlock) {
    var slab =
        new PickMeshes.Box(0, topBlock * 64, 0, 14 * 64, (topBlock + 1) * 64, 14 * 64, 0x75836d);
    return PickMeshes.scene(List.of(PickMeshes.tile("ground", 0, 0, List.of(slab))));
  }

  private static int[] rounded(double[] point) {
    return new int[] {(int) Math.round(point[0]), (int) Math.round(point[1])};
  }

  private static boolean inkNear(BufferedImage overlay, int[] at) {
    for (int dy = -1; dy <= 1; dy++)
      for (int dx = -1; dx <= 1; dx++)
        if (overlay.getRGB(at[0] + dx, at[1] + dy) >>> 24 != 0) return true;
    return false;
  }

  private static void mouse(Component component, int type, int[] at, int modifiers) {
    component.dispatchEvent(event(component, type, at, modifiers));
  }

  private static MouseEvent event(Component component, int type, int[] at, int modifiers) {
    int button =
        switch (type) {
          case MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED -> MouseEvent.BUTTON1;
          default -> MouseEvent.NOBUTTON;
        };
    return new MouseEvent(component, type, 0, modifiers, at[0], at[1], 1, false, button);
  }

  private static Fixture mount(Theme theme, SceneSource terrain) throws Exception {
    return onEdt(() -> new Fixture(theme, terrain));
  }

  private static <T> T onEdt(Supplier<T> action) throws Exception {
    var task = new FutureTask<>(action::get);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static final class Fixture implements AutoCloseable {
    final SwitchingScene world;
    final View3dPane pane;
    final ElementShapes shapes = new ElementShapes();
    final HandleLayer layer;
    final List<TypedHandles.Change> prints = new ArrayList<>();

    Fixture(Theme theme, SceneSource terrain) {
      StudioTheme.install(theme);
      world = new SwitchingScene(terrain);
      pane = View3dPaneTest.sized(world);
      pane.moveTo(CAMERA);
      layer =
          new HandleLayer(
              pane,
              shapes,
              path -> "original",
              (address, value, guard, done) -> {
                assertTrue(guard.getAsBoolean());
                prints.add(new TypedHandles.Change(address.member(), value));
                done.accept(null);
              });
      layer.show(TARGET, members(), false);
    }

    void awaitHeight(long expected) throws Exception {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (System.nanoTime() < deadline) {
        if (height().equals(OptionalLong.of(expected))) return;
        Thread.sleep(10);
      }
      assertEquals(OptionalLong.of(expected), height());
    }

    private OptionalLong height() throws Exception {
      return onEdt(() -> pane.footprintHeight(shapes.currentShape().orElseThrow()));
    }

    BufferedImage overlay() {
      var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      try {
        layer.paint(graphics);
        return image;
      } finally {
        graphics.dispose();
      }
    }

    void capture(String view, Theme theme) throws Exception {
      SwingUtilities.invokeAndWait(() -> View3dPaneTest.layoutAfresh(pane));
      View3dPaneTest.write(
          View3dPaneTest.paint(pane), "horizontal-grips-" + view + "-" + theme.id());
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(pane::close);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new AssertionError(failure);
      } catch (InvocationTargetException failure) {
        throw new AssertionError(failure.getCause());
      }
    }
  }

  private static final class Focus extends DefaultKeyboardFocusManager implements AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    Focus() {
      setCurrentKeyboardFocusManager(this);
    }

    void give(Component component) {
      setGlobalFocusOwner(component);
    }

    void press(Component component, int code, int modifiers) {
      redispatchEvent(
          component,
          new KeyEvent(
              component, KeyEvent.KEY_PRESSED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
      redispatchEvent(
          component,
          new KeyEvent(
              component, KeyEvent.KEY_RELEASED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
    }

    @Override
    public void close() {
      give(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
