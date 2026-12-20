package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.KeyEvent;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Walking through the pane's own entry points: where the eye starts, that a turn leaves it where
/// it is, and that every way out returns the orbit camera from before.
class WalkNavigationTest {
  private static final double EPSILON = 1e-9;

  @Test
  void walkingFromTheTargetPutsTheEyeAboveItsCellAndLeavingRestoresTheOrbitCamera()
      throws Exception {
    inPane(pane -> {
      var orbit = new Camera(10.4, 64.2, -3.7, 1, Math.toRadians(30), 20);
      pane.moveTo(orbit);
      assertFalse(pane.isWalking());
      assertNull(pane.walkingEye());

      pane.walkFromHere();

      assertTrue(pane.isWalking());
      var eye = pane.walkingEye();
      assertEquals(10.5, eye[0], EPSILON);
      assertEquals(64 + 1 + Camera.EYE_HEIGHT, eye[1], EPSILON);
      assertEquals(-3.5, eye[2], EPSILON);
      assertEquals(orbit.yaw(), pane.camera().yaw(), EPSILON, "the heading is kept");
      assertEquals(0, pane.camera().pitch(), EPSILON, "the view starts level");

      pane.leaveWalk();

      assertFalse(pane.isWalking());
      assertEquals(orbit, pane.camera());
    });
  }

  @Test
  void aFullTurnLeavesTheEyeWhereItWasWhetherByDragOrByKey() throws Exception {
    inPane(pane -> {
      pane.moveTo(new Camera(0.5, 70, 0.5, 0, Math.toRadians(20), 30));
      pane.walkFromHere();
      var start = pane.walkingEye();
      for (int step = 0; step < 36; step++) {
        if (step % 2 == 0) pane.orbit(Math.toRadians(10), 0.0);
        else pane.orbitSteps(1, 0);
        assertEye(start, pane.walkingEye());
      }
      pane.pan(-100, 30);
      assertEye(start, pane.walkingEye());
      assertEquals(Camera.MIN_DISTANCE, pane.camera().distance(), EPSILON);
    });
  }

  @Test
  void shiftScrollAndOptionScrollLookAboutTheEyeWhileWalking() throws Exception {
    inPane(pane -> {
      pane.moveTo(new Camera(0.5, 70, 0.5, 0, 0, 30));
      pane.walkFromHere();
      var start = pane.walkingEye();
      var mouse = new CameraMouse(pane, () -> java.awt.event.InputEvent.META_DOWN_MASK);
      var before = pane.camera();
      scroll(mouse, pane, java.awt.event.InputEvent.SHIFT_DOWN_MASK);
      var sideways = pane.camera();
      assertTrue(sideways.yaw() != before.yaw(), "Shift-scroll turns the view sideways");
      assertEquals(before.pitch(), sideways.pitch(), EPSILON);
      scroll(mouse, pane, java.awt.event.InputEvent.ALT_DOWN_MASK);
      var vertical = pane.camera();
      assertTrue(vertical.pitch() != sideways.pitch(), "Option-scroll looks up or down");
      assertEquals(sideways.yaw(), vertical.yaw(), EPSILON);
      assertEye(start, pane.walkingEye());
    });
  }

  private static void scroll(CameraMouse mouse, View3dPane pane, int modifiers) {
    mouse.mouseWheelMoved(
        new java.awt.event.MouseWheelEvent(
            pane,
            java.awt.event.MouseEvent.MOUSE_WHEEL,
            0,
            modifiers,
            50,
            50,
            50,
            50,
            0,
            false,
            java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL,
            1,
            1,
            1.0));
  }

  @Test
  void theDrawIsToldWhetherThePoseWalksAndNotHowCloseTheCameraIs() throws Exception {
    inPane(pane -> {
      pane.moveTo(new Camera(0.5, 70, 0.5, 0, 0, Camera.MIN_DISTANCE));
      assertFalse(pane.params().walking(), "an orbit view zoomed all the way in");
      pane.walkFromHere();
      assertTrue(pane.params().walking());
      pane.leaveWalk();
      assertFalse(pane.params().walking());
    });
  }

  /// Handles, tools, annotations, outlines and picks all project through the pane's own matrix. A
  /// surface 0.3 blocks ahead of a walker must be inside it, as the draw has it, or its marks
  /// vanish and cannot be clicked while the blocks are still drawn.
  @Test
  void everyOverlayProjectsAPointCloseAheadOfAWalkerInsideTheClipVolume() throws Exception {
    inPane(pane -> {
      pane.moveTo(new Camera(0.5, 70, 0.5, 0.3, -0.2, 30));
      pane.walkFromHere();
      assertTrue(pane.isWalking());
      for (double ahead : new double[] {0.2, 0.3, 0.45}) {
        assertTrue(clips(pane.viewProjection(), pane.camera(), ahead), "pane matrix at " + ahead);
        assertTrue(
            clips(
                pane.params().camera().viewProjection(800.0 / 600, pane.params().walking()),
                pane.camera(),
                ahead),
            "draw matrix at " + ahead);
      }
      pane.leaveWalk();
      assertFalse(clips(pane.viewProjection(), pane.camera(), 0.3), "an orbit view keeps 0.5");
    });
  }

  // Whether the point `ahead` blocks in front of the camera's eye is inside the clip volume.
  private static boolean clips(float[] m, Camera camera, double ahead) {
    double[] eye = camera.eye();
    double[] f = camera.forwardVector();
    double[] clip = new double[4];
    for (int row = 0; row < 4; row++)
      clip[row] =
          m[row] * (eye[0] + ahead * f[0])
              + m[4 + row] * (eye[1] + ahead * f[1])
              + m[8 + row] * (eye[2] + ahead * f[2])
              + m[12 + row];
    return clip[3] > 0 && clip[2] / clip[3] > -1;
  }

  @Test
  void flyingAndScrollingMoveTheEyeAlongTheView() throws Exception {
    inPane(pane -> {
      pane.moveTo(new Camera(0.5, 70, 0.5, 0, 0, 30));
      pane.walkFromHere();
      var start = pane.walkingEye();
      pane.flySteps(1, 0, 0);
      var flown = pane.walkingEye();
      assertEquals(1, distance(start, flown), 1e-6, "one fly step is a block");
      assertEquals(start[2] + 1, flown[2], 1e-6, "yaw zero flies along positive z");
      pane.zoomAt(1.1, 10, 10);
      assertEquals(2, distance(start, pane.walkingEye()), 1e-6, "a notch of scroll is a block");
      pane.zoomAt(1 / 1.1, 10, 10);
      assertEye(flown, pane.walkingEye());
    });
  }

  @Test
  void walkingInsideASelectionStartsInsideItsBounds() throws Exception {
    inPane(pane -> {
      var orbit = new Camera(0, 70, 0, 0, Math.toRadians(30), 40);
      pane.moveTo(orbit);
      var room = new SliceSource.Extent(10, 64, 20, 17, 69, 29);
      pane.walkInside(room);
      var eye = pane.walkingEye();
      assertEquals(14, eye[0], EPSILON);
      assertEquals(25, eye[2], EPSILON);
      assertEquals(64 + 1 + Camera.EYE_HEIGHT, eye[1], EPSILON);
      assertTrue(eye[1] < 70 && eye[0] > 10 && eye[0] < 18 && eye[2] > 20 && eye[2] < 30);

      // A box lower than a standing eye puts the eye in the middle of its height.
      var crawl = new SliceSource.Extent(0, 10, 0, 3, 11, 3);
      pane.walkInside(crawl);
      assertEquals(11.0, pane.walkingEye()[1], EPSILON);

      pane.leaveWalk();
      assertEquals(orbit, pane.camera(), "walking twice still returns to the first orbit view");
    });
  }

  @Test
  void framingFromWalkingGivesTheCameraAnOrbitViewWouldHaveGiven() throws Exception {
    var orbit = new Camera(0.5, 70, 0.5, 0.7, Math.toRadians(30), 40);
    var box = new SliceSource.Extent(100, 60, 100, 110, 70, 110);
    var low = new double[] {100, 60, 100};
    var high = new double[] {110, 70, 110};
    var expected = new Camera[4];
    inPane(pane -> {
      pane.moveTo(orbit);
      pane.frameFinding(box);
      expected[0] = pane.camera();
      pane.moveTo(orbit);
      pane.frameReview(low, high);
      expected[1] = pane.camera();
      pane.moveTo(orbit);
      pane.resetCamera();
      expected[2] = pane.camera();
      pane.moveTo(orbit);
      pane.goTo(Coordinates.parse("5, 5"));
      expected[3] = pane.camera();
    });
    inPane(pane -> {
      pane.moveTo(orbit);
      pane.walkFromHere();
      pane.frameFinding(box);
      assertFalse(pane.isWalking());
      assertEquals(expected[0], pane.camera(), "a finding");

      pane.moveTo(orbit);
      pane.walkFromHere();
      pane.frameReview(low, high);
      assertFalse(pane.isWalking());
      assertEquals(expected[1], pane.camera(), "a review frame");
      assertTrue(pane.camera().distance() > Camera.MIN_DISTANCE);

      pane.moveTo(orbit);
      pane.walkFromHere();
      pane.resetCamera();
      assertEquals(expected[2], pane.camera(), "Fit to site");

      pane.moveTo(orbit);
      pane.walkFromHere();
      pane.goTo(Coordinates.parse("5, 5"));
      assertEquals(expected[3], pane.camera(), "go to");
    });
  }

  @Test
  void whileWalkingTheFramingCameraIsTheOrbitCameraWalkingWouldRestore() throws Exception {
    inPane(pane -> {
      var orbit = new Camera(10.4, 64.2, -3.7, 1, Math.toRadians(30), 20);
      pane.moveTo(orbit);
      assertEquals(orbit, pane.framingCamera());
      pane.walkFromHere();
      assertEquals(orbit, pane.framingCamera(), "what a saved view or a restore point records");
      assertFalse(orbit.equals(pane.camera()));
      pane.orbit(0.5, 0.1);
      assertEquals(orbit, pane.framingCamera(), "a look does not change it");
      pane.leaveWalk();
      assertEquals(orbit, pane.framingCamera());
    });
  }

  @Test
  void theHintAndModeBarAreTouchedWhenTheStyleChangesAndNotOnEveryLook() throws Exception {
    inPane(pane -> {
      pane.walkFromHere();
      var hint = find(pane, "previewCameraHint");
      var text = ((javax.swing.JTextArea) hint).getText();
      assertEquals(org.assemblyengine.studio.actions.ViewControls.walkHint(), text);
      ((javax.swing.JTextArea) hint).setText("marker");
      for (int i = 0; i < 5; i++) pane.orbit(0.01, 0);
      assertEquals(
          "marker", ((javax.swing.JTextArea) hint).getText(), "a look leaves the hint alone");
      pane.leaveWalk();
      assertEquals(
          org.assemblyengine.studio.actions.ViewControls.sceneHint(),
          ((javax.swing.JTextArea) hint).getText());
    });
  }

  @Test
  void theWalkHintNamesWhatTheMouseDoesWhileWalking() {
    var hint = org.assemblyengine.studio.actions.ViewControls.walkHint();
    assertTrue(hint.contains("Drag to look"), hint);
    assertTrue(hint.contains("Scroll to move"), hint);
    assertTrue(hint.contains("Escape to stop"), hint);
    var rows =
        org.assemblyengine.studio.actions.ViewControls.all().stream()
            .filter(
                row -> row.views().equals(org.assemblyengine.studio.actions.ViewControls.WALKING))
            .toList();
    assertTrue(
        rows.stream()
            .anyMatch(row -> row.control().equals("Drag") && row.result().startsWith("Looks")));
    assertTrue(
        rows.stream()
            .anyMatch(row -> row.control().equals("Scroll") && row.result().startsWith("Moves")));
  }

  @Test
  void escapeLeavesWalkingOnlyWhileWalking() throws Exception {
    inPane(pane -> {
      var escape = pane.getActionMap().get("studio.leaveWalk");
      assertNotNull(
          pane.getInputMap(javax.swing.JComponent.WHEN_FOCUSED)
              .get(javax.swing.KeyStroke.getKeyStroke("ESCAPE")));
      assertFalse(escape.isEnabled(), "Escape stays with its other meanings while orbiting");
      var orbit = pane.camera();
      pane.walkFromHere();
      assertTrue(escape.isEnabled());
      escape.actionPerformed(null);
      assertFalse(pane.isWalking());
      assertEquals(orbit, pane.camera());
    });
  }

  @Test
  void theModeBarShowsTheStyleAndStaysInTheSameMode() throws Exception {
    inPane(pane -> {
      pane.walkFromHere();
      assertEquals(ViewMode.SCENE, pane.mode());
      var label = find(pane, "previewWalking");
      assertNotNull(label);
      assertTrue(label.isVisible());
      pane.leaveWalk();
      assertFalse(label.isVisible());
    });
  }

  @Test
  void walkingAvailabilityNamesAReasonOutsideThe3dMode() throws Exception {
    inPane(pane -> {
      assertNull(pane.walkUnavailable());
      assertNotNull(pane.walkInsideUnavailable(), "nothing is selected");
      pane.setMode(ViewMode.PLAN);
      assertNotNull(pane.walkUnavailable());
    });
  }

  @Test
  void aWalkingCameraHandsTopAndSideItsEyeCell() {
    var camera = Camera.walking(12.5, 66.62, -7.5, 0.3, Math.toRadians(40));
    assertEquals(new PlaceHandoff.Place(12, 66, -8), PlaceHandoff.Place.atEye(camera));
    assertEquals(
        new PlaceHandoff.Place(12, 66, -8),
        PlaceHandoff.Place.atEye(camera.look(1, -0.2)),
        "a look does not change the cell handed over");
  }

  private interface Body {
    void run(View3dPane pane) throws Exception;
  }

  /// Escape reaches the pane as a key event, where the grip cancel binding sits over the walk
  /// binding while an element is selected.
  @Test
  void escapeLeavesWalkingWhileAnElementIsSelected() throws Exception {
    inPane(pane -> {
      selectShape(pane);
      pane.walkFromHere();
      assertTrue(pane.isWalking());

      pressEscape(pane);

      assertFalse(pane.isWalking(), "Escape left walking");
    });
  }

  private static ElementShapes selectShape(View3dPane pane) {
    var shapes = TypedHandlesTest.shapes(DesignOutlineScreenshotTest.earthwork());
    new HandleLayer(
        pane,
        shapes,
        path -> "recorded text",
        (address, value, unchanged, done) -> fail("Escape cannot write an edit"));
    shapes.select(shapes.shapes().get(0).id(), pane);
    assertTrue(shapes.current().isPresent(), "a shape is selected");
    return shapes;
  }

  /// Outside walking Escape keeps its earlier meaning, which is to drop the selected element.
  @Test
  void escapeStillClearsTheSelectionWhenNotWalking() throws Exception {
    inPane(pane -> {
      var shapes = selectShape(pane);
      assertFalse(pane.isWalking());

      pressEscape(pane);

      assertTrue(shapes.current().isEmpty(), "Escape cleared the selection");
    });
  }

  /// Delivers Escape the way Swing does to a focused component: the key listeners first, then the
  /// input map. The focus manager drops key events for a pane that is not on screen, so the test
  /// takes the two steps after it.
  private static void pressEscape(View3dPane pane) {
    var event =
        new KeyEvent(
            pane,
            KeyEvent.KEY_PRESSED,
            System.currentTimeMillis(),
            0,
            KeyEvent.VK_ESCAPE,
            KeyEvent.CHAR_UNDEFINED);
    for (var listener : pane.getKeyListeners()) listener.keyPressed(event);
    if (!event.isConsumed()) SwingUtilities.processKeyBindings(event);
  }

  private static void inPane(Body body) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        pane.setSize(800, 600);
        layoutAll(pane);
        body.run(pane);
      } catch (Exception e) {
        throw new IllegalStateException(e);
      } finally {
        pane.close();
      }
    });
  }

  private static void assertEye(double[] expected, double[] actual) {
    for (int i = 0; i < 3; i++) assertEquals(expected[i], actual[i], 1e-9);
  }

  private static double distance(double[] a, double[] b) {
    double sum = 0;
    for (int i = 0; i < 3; i++) sum += (a[i] - b[i]) * (a[i] - b[i]);
    return Math.sqrt(sum);
  }

  private static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static final class EmptyScene implements SceneSource {
    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public void onChange(Runnable listener) {}
  }
}
