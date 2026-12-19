package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import javax.swing.SwingUtilities;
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
  void framingLeavesWalkingFirstAndFramesFromTheOrbitView() throws Exception {
    inPane(pane -> {
      var orbit = new Camera(0.5, 70, 0.5, 0, Math.toRadians(30), 40);
      pane.moveTo(orbit);
      var box = new SliceSource.Extent(100, 60, 100, 110, 70, 110);

      pane.walkFromHere();
      pane.frameFinding(box);
      assertFalse(pane.isWalking());
      assertTrue(pane.camera().distance() > Camera.MIN_DISTANCE);

      pane.moveTo(orbit);
      pane.walkFromHere();
      pane.resetCamera();
      assertFalse(pane.isWalking());

      pane.moveTo(orbit);
      pane.walkFromHere();
      pane.goTo(Coordinates.parse("5, 5"));
      assertFalse(pane.isWalking());
      assertEquals(5, pane.camera().x(), EPSILON);
    });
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
