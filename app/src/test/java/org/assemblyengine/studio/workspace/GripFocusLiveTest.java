package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.accessibility.AccessibleState;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class GripFocusLiveTest {
  @TempDir Path temporary;

  private enum Grip {
    EAST_CORNER(
        "grade",
        ViewMode.SCENE,
        "top north east corner",
        "[10, -56, 10]",
        "[11, -56, 10]",
        "[12, -56, 10]"),
    SECOND_POINT_TOP("berm", ViewMode.PLAN, "point 2", "[8, 0, 4]", "[9, 0, 4]", "[10, 0, 4]"),
    SECOND_POINT_3D("berm", ViewMode.SCENE, "point 2", "[8, 0, 4]", "[9, 0, 4]", "[10, 0, 4]");

    final String element;
    final ViewMode mode;
    final String label;
    final String before;
    final String first;
    final String second;

    Grip(String element, ViewMode mode, String label, String before, String first, String second) {
      this.element = element;
      this.mode = mode;
      this.label = label;
      this.before = before;
      this.first = first;
      this.second = second;
    }
  }

  private enum TopGesture {
    CLICK,
    DRAG
  }

  private static final String BERM = "berm";
  private static final String SECOND_POINT = "[8, 0, 4]";
  private static final ShapeId POINT_TWO = new ShapeId("points", 1, null);

  @ParameterizedTest
  @EnumSource(TopGesture.class)
  void topPointerGripSurvivesFocusRestorationBeforeRight(TopGesture gesture) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    var platform = onEdt(HeadlessFocus::new);
    try {
      openGrip(view, fixture, engine, Grip.SECOND_POINT_TOP);
      var source = onEdt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
      var original = onEdt(source::getText);
      var expectedDrag = original.replace(SECOND_POINT, "[9, 0, 4]");
      assertNotEquals(original, expectedDrag);
      var top = onEdt(() -> view.view3dPane().sliceView());
      var inspection = onEdt(() -> view.elementInspector().currentMembers());
      int x = gesture == TopGesture.DRAG ? 9 : 8;
      Runnable pointer =
          () -> {
            platform.focus(top, FocusEvent.Cause.MOUSE_EVENT);
            pointTwo(top, gesture);
            assertTopReadout(view, x);
            assertEquals(POINT_TWO, view.elementInspector().currentAddress());
          };
      if (gesture == TopGesture.DRAG) {
        awaitText(source, expectedDrag::equals, pointer, "drag Point 2 in Top");
        awaitInspection(view, engine, BERM, inspection);
      } else SwingUtilities.invokeAndWait(pointer);

      nudgeTopPoint(
          view,
          engine,
          source,
          original,
          x + 1,
          () -> {
            assertTopReadout(view, x);
            platform.temporarilyDeactivate();
            assertFalse(top.isFocusOwner());
            platform.focus(top, FocusEvent.Cause.ACTIVATION);
            right(top);
          });
      nudgeTopPoint(
          view,
          engine,
          source,
          original,
          x + 2,
          () -> {
            right(top);
            // The print and inspection arrive on later EDT turns, while Top is unfocused.
            platform.temporarilyDeactivate();
          });
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(top.isFocusOwner());
        platform.focus(top, FocusEvent.Cause.ACTIVATION);
        assertTopReadout(view, x + 2);
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        platform.close();
        view.dispose();
      });
    }
  }

  @Test
  void permanentFocusTransferDisarmsTopAndTheNoticeNamesThePointActuallyMoved() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    var platform = onEdt(HeadlessFocus::new);
    try {
      openGrip(view, fixture, engine, Grip.SECOND_POINT_TOP);
      var source = onEdt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
      var original = onEdt(source::getText);
      var top = onEdt(() -> view.view3dPane().sliceView());
      SwingUtilities.invokeAndWait(() -> {
        platform.focus(top, FocusEvent.Cause.MOUSE_EVENT);
        pointTwo(top, TopGesture.CLICK);
        assertTopReadout(view, 8);
        var coordinate =
            assertInstanceOf(
                JTextField.class,
                ExtensionUiFixture.named(view.elementInspector(), "Landform points Point 2 X"));
        var received = new AtomicBoolean();
        coordinate.addKeyListener(
            new KeyAdapter() {
              @Override
              public void keyPressed(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.VK_RIGHT) received.set(true);
              }
            });
        platform.focus(coordinate, FocusEvent.Cause.TRAVERSAL_FORWARD);
        right(coordinate);
        assertTrue(received.get(), "Right reaches the focused coordinate field");
        assertEquals("8", coordinate.getText());
        platform.focus(top, FocusEvent.Cause.TRAVERSAL_BACKWARD);
        assertEquals("Focus a grip in the preview first.", view.unavailableReason("handles.right"));
        right(top);
        assertEquals(original, source.getText());
        assertEquals(POINT_TWO, view.elementInspector().currentAddress());
      });

      var expected = original.replace("[4, 0, 4]", "[5, 0, 4]");
      awaitText(
          source,
          expected::equals,
          () -> {
            view.run("inspector.editWithKeys");
            assertEquals(POINT_TWO, view.elementInspector().currentAddress());
            right(top);
          },
          "Right on the explicitly focused first grip");
      assertTrue(onEdt(() -> view.statusBar().message().startsWith("Point 1 moved.")));
      assertEquals("Undo Move Point 1", onEdt(() -> view.historyActionName(false, top)));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        platform.close();
        view.dispose();
      });
    }
  }

  private static void nudgeTopPoint(
      WorkspaceView view,
      LanguageServerSession engine,
      JTextComponent source,
      String original,
      int x,
      Runnable key)
      throws Exception {
    var inspection = onEdt(() -> view.elementInspector().currentMembers());
    var expected = original.replace(SECOND_POINT, "[" + x + ", 0, 4]");
    awaitText(source, expected::equals, key, "Right on Point 2 in Top");
    awaitInspection(view, engine, BERM, inspection);
    assertEquals(expected, onEdt(source::getText));
    assertTrue(onEdt(() -> view.statusBar().message().startsWith("Point 2 moved.")));
  }

  private static void pointTwo(SchematicView top, TopGesture gesture) {
    var start = top.placementPixel(8, 0, 4);
    var end = top.placementPixel(gesture == TopGesture.DRAG ? 9 : 8, 0, 4);
    mouse(top, MouseEvent.MOUSE_PRESSED, start);
    if (gesture == TopGesture.DRAG) mouse(top, MouseEvent.MOUSE_DRAGGED, end);
    mouse(top, MouseEvent.MOUSE_RELEASED, end);
    if (gesture == TopGesture.CLICK) mouse(top, MouseEvent.MOUSE_CLICKED, end);
  }

  private static void mouse(SchematicView top, int id, double[] point) {
    boolean down = id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED;
    boolean drag = id == MouseEvent.MOUSE_DRAGGED;
    top.dispatchEvent(
        new MouseEvent(
            top,
            id,
            System.currentTimeMillis(),
            down ? MouseEvent.BUTTON1_DOWN_MASK : 0,
            (int) Math.round(point[0]),
            (int) Math.round(point[1]),
            0,
            0,
            drag ? 0 : 1,
            false,
            drag ? MouseEvent.NOBUTTON : MouseEvent.BUTTON1));
  }

  private static void assertTopReadout(WorkspaceView view, int x) {
    var readout = view.view3dPane().shownReadoutForTest();
    assertTrue(readout.contains("point 2. X " + x + ", Z 4."), readout);
  }

  private static void right(Component target) {
    assertTrue(target.isFocusOwner());
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
      keyboard.dispatchEvent(
          new KeyEvent(
              target,
              id,
              System.currentTimeMillis(),
              0,
              KeyEvent.VK_RIGHT,
              KeyEvent.CHAR_UNDEFINED));
  }

  /// Supplies the focus changes a window peer would make. Key events still enter AWT's dispatcher
  /// and reach the same Swing input maps and ancestor bindings as in a window.
  private static final class HeadlessFocus extends DefaultKeyboardFocusManager {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    HeadlessFocus() {
      setCurrentKeyboardFocusManager(this);
    }

    void focus(Component target, FocusEvent.Cause cause) {
      var old = getFocusOwner();
      if (old != null) lose(old, target, false, cause);
      setGlobalFocusOwner(target);
      setGlobalPermanentFocusOwner(target);
      redispatchEvent(target, new FocusEvent(target, FocusEvent.FOCUS_GAINED, false, old, cause));
    }

    void temporarilyDeactivate() {
      lose(getFocusOwner(), null, true, FocusEvent.Cause.ACTIVATION);
    }

    private void lose(
        Component owner, Component opposite, boolean temporary, FocusEvent.Cause cause) {
      setGlobalFocusOwner(null);
      if (!temporary) setGlobalPermanentFocusOwner(null);
      redispatchEvent(
          owner, new FocusEvent(owner, FocusEvent.FOCUS_LOST, temporary, opposite, cause));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
      var target = event.getComponent();
      // The platform dispatcher normally skips delivery to an off-screen focus owner.
      if (!target.isShowing() && !event.isConsumed() && target.isFocusOwner())
        redispatchEvent(target, event);
      return super.dispatchKeyEvent(event);
    }

    void close() {
      setGlobalFocusOwner(null);
      setGlobalPermanentFocusOwner(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }

  @ParameterizedTest
  @EnumSource(Grip.class)
  void twoRightKeysEditTheSameGripAcrossLiveInspections(Grip grip) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try (var focus = new DesignEditUndoTest.Focus()) {
      openGrip(view, fixture, engine, grip);

      var source = onEdt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
      var original = onEdt(source::getText);
      var first = original.replace(grip.before, grip.first);
      var second = original.replace(grip.before, grip.second);
      assertNotEquals(original, first);
      assertNotEquals(original, second);
      var canvas = onEdt(() -> canvas(view.view3dPane(), grip));
      var inspected = onEdt(() -> view.elementInspector().currentMembers());
      awaitText(
          source,
          first::equals,
          () -> {
            assertNull(view.view3dPane().previewGripUnavailable());
            focus.focus(canvas);
            focusGrip(view.view3dPane(), grip.label);
            focus.press(canvas, "handles.right");
            focus.press(
                canvas, "handles.right"); // The Engine cannot deliver an inspection on this turn.
          },
          "first Right on " + grip.label);
      awaitInspection(view, engine, grip.element, inspected);
      var firstInspection = onEdt(() -> view.elementInspector().currentMembers());
      awaitText(
          source,
          second::equals,
          () -> focus.press(canvas, "handles.right"),
          "second Right on " + grip.label);
      awaitInspection(view, engine, grip.element, firstInspection);
      assertEquals(second, onEdt(source::getText));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void openGrip(
      WorkspaceView view,
      EarthworksWorkspaceFixture fixture,
      LanguageServerSession engine,
      Grip grip)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, SECONDS);
    fixture.selectStoredInputs(engine);
    EarthworksWorkspaceFixture.awaitGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      view.dockHost().showPane("inspector");
      view.reveal(grip.element);
      view.view3dPane().setMode(grip.mode);
      if (grip.mode == ViewMode.PLAN) view.view3dPane().sliceView().setLayerY(-60);
      view.setSize(1440, 900);
      layout(view);
    });
    awaitInspection(view, engine, grip.element, null);
    awaitState(
        () -> view.view3dPane().previewGripUnavailable() == null,
        "grips for " + grip.element + " in " + grip.mode,
        30);
  }

  private static void awaitInspection(
      WorkspaceView view,
      LanguageServerSession engine,
      String element,
      ElementInspector.MemberSelection prior)
      throws Exception {
    awaitState(
        () -> {
          var current = view.elementInspector().currentMembers();
          if (current == null
              || current.readOnly()
              || engine.checkingDesign()
              || !EarthworksWorkspaceFixture.DESIGN.equals(view.editorPanel().currentFile())
              || view.editorPanel().isBusy()) return false;
          var reply = current.members();
          var retained = reply.retained();
          return reply.element().name().equals(element)
              && retained.versions().equals(engine.fileVersions())
              && engine.elementsSnapshot().filter(retained.snapshot()::equals).isPresent()
              && (prior == null
                  || !prior.members().retained().versions().equals(retained.versions()));
        },
        "current inspection of " + element,
        60);
  }

  private static Component canvas(View3dPane pane, Grip grip) {
    return grip.mode == ViewMode.PLAN ? pane.sliceView() : pane;
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static void focusGrip(View3dPane pane, String label) {
    var accessible = pane.getAccessibleContext();
    for (int index = 0; index < accessible.getAccessibleChildrenCount(); index++) {
      var grip = accessible.getAccessibleChild(index).getAccessibleContext();
      var name = grip.getAccessibleName();
      if (name == null || !name.contains(", " + label + ":")) continue;
      assertTrue(grip.getAccessibleAction().doAccessibleAction(0));
      assertTrue(grip.getAccessibleStateSet().contains(AccessibleState.FOCUSED), name);
      return;
    }
    throw new AssertionError("No preview grip for " + label);
  }
}
