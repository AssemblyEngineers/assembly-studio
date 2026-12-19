package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Characterizes who holds the pointer, the camera and the cut, and which frame a click resolves
/// against, as seen through the pane.
class View3dPaneOwnershipTest {
  private static final Camera CAMERA = new Camera(5.5, 1.5, 3.5, 0.6, 0.8, 14);
  private static final int X = 400;
  private static final int Y = 260;
  private static final int ALT_LEFT = InputEvent.ALT_DOWN_MASK | InputEvent.BUTTON1_DOWN_MASK;

  @Test
  void aDragMovesTheCameraOnlyBetweenPressAndRelease() throws Exception {
    withRenderedPane(pane -> {
      var start = pane.camera();
      mouse(pane, MouseEvent.MOUSE_PRESSED, X, ALT_LEFT);
      mouse(pane, MouseEvent.MOUSE_DRAGGED, X + 40, ALT_LEFT);
      var dragged = pane.camera();
      assertNotEquals(start, dragged);
      mouse(pane, MouseEvent.MOUSE_RELEASED, X + 40, InputEvent.ALT_DOWN_MASK);
      mouse(pane, MouseEvent.MOUSE_DRAGGED, X + 90, ALT_LEFT);
      assertEquals(dragged, pane.camera(), "a drag with no press is not a gesture");
    });
  }

  @Test
  void aCutChangeDuringADragKeepsTheGestureAndRetiresTheFrame() throws Exception {
    withRenderedPane(pane -> {
      assertTrue(pane.canPickSceneCells());
      mouse(pane, MouseEvent.MOUSE_PRESSED, X, ALT_LEFT);
      mouse(pane, MouseEvent.MOUSE_DRAGGED, X + 20, ALT_LEFT);
      var before = pane.camera();
      pane.cutAbove(7);
      assertEquals(CutRegion.above(7), pane.cutRegion());
      assertFalse(pane.canPickSceneCells(), "the frame was drawn with another cut");
      mouse(pane, MouseEvent.MOUSE_DRAGGED, X + 60, ALT_LEFT);
      assertNotEquals(before, pane.camera(), "the drag goes on");
      assertEquals(CutRegion.above(7), pane.cutRegion(), "the drag leaves the cut alone");
      mouse(pane, MouseEvent.MOUSE_RELEASED, X + 60, InputEvent.ALT_DOWN_MASK);
    });
  }

  @Test
  void aResizeRetiresTheFrameUntilOneDrawnAtTheNewSizeIsShown() throws Exception {
    var pane = openPane(sceneWithCell());
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane.canPickSceneCells());
        pane.setSize(601, 521);
        layout(pane);
        assertFalse(pane.canPickSceneCells(), "the shown frame has the old size");
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> assertTrue(pane.canPickSceneCells()));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void aClickWhileANewerSceneIsPendingResolvesAgainstNothing() throws Exception {
    var pane = openPane(sceneWithCell());
    var claims = new AtomicInteger();
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        pane.onPickClaim(ray -> {
          claims.incrementAndGet();
          return true;
        });
        pane.click(X, Y);
        assertEquals(1, claims.get());
        pane.pointerSceneChanged();
        pane.click(X, Y);
        assertEquals(1, claims.get(), "the shown frame is of the previous scene");
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        pane.click(X, Y);
        assertEquals(2, claims.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void aPickEndedBetweenPressAndClickStillOwnsThatGesture() throws Exception {
    withRenderedPane(pane -> {
      pane.elementPickSource(List::of, ray -> Optional.empty());
      var registration = pane.pickElement("Pick.", name -> true, name -> {}, () -> {});
      assertTrue(pane.elementPickOwnsPointer(left(pane, MouseEvent.MOUSE_PRESSED)));
      registration.close();
      assertTrue(pane.elementPickOwnsPointer(left(pane, MouseEvent.MOUSE_RELEASED)));
      assertTrue(pane.elementPickOwnsPointer(left(pane, MouseEvent.MOUSE_CLICKED)));
      assertFalse(pane.elementPickOwnsPointer(left(pane, MouseEvent.MOUSE_PRESSED)));
      assertFalse(pane.elementPickOwnsPointer(left(pane, MouseEvent.MOUSE_RELEASED)));
    });
  }

  @Test
  void aGestureBegunBeforeAPickIsNotSwallowedUntilItsRelease() throws Exception {
    withRenderedPane(pane -> {
      pane.elementPickSource(List::of, ray -> Optional.empty());
      assertFalse(pane.elementPickOwnsPointer(left(pane, MouseEvent.MOUSE_PRESSED)));
      pane.pickElement("Pick.", name -> true, name -> {}, () -> {});
      assertTrue(pane.elementPickOwnsPointer(left(pane, MouseEvent.MOUSE_RELEASED)));
    });
  }

  @Test
  void aToolJobThatStartsDuringAGripDragEndsThatDragAtItsRelease() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = HandleLayerTest.pane();
      var changes = new ArrayList<MemberValue>();
      try (var session = ToolLayerTest.overlaySession(List.of())) {
        HandleLayerTest.recordingBoxGrips(pane, changes);
        var job = new AtomicBoolean();
        new ToolLayer(pane, session).externalJobs(job::get);
        var from = HandleLayerTest.pixel(pane, 7, 4, 9);
        var end = HandleLayerTest.pixel(pane, 9, 4, 10);
        HandleLayerTest.pointer(
            pane, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK);
        // An extension's job makes a tool session active while the button is still down.
        job.set(true);
        HandleLayerTest.pointer(
            pane, MouseEvent.MOUSE_DRAGGED, end, MouseEvent.NOBUTTON, InputEvent.BUTTON1_DOWN_MASK);
        HandleLayerTest.pointer(pane, MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1, 0);
        assertTrue(changes.isEmpty(), "a tool session hides the grips, which cancels their drag");
        job.set(false);
        // A later click on open ground is a gesture of its own and leaves the box alone.
        var ground = HandleLayerTest.pixel(pane, -6, 4, -6);
        HandleLayerTest.pointer(
            pane,
            MouseEvent.MOUSE_PRESSED,
            ground,
            MouseEvent.BUTTON1,
            InputEvent.BUTTON1_DOWN_MASK);
        HandleLayerTest.pointer(pane, MouseEvent.MOUSE_RELEASED, ground, MouseEvent.BUTTON1, 0);
        assertEquals(List.of(), changes, "the grip that took the first press ended its drag");
      } finally {
        pane.close();
      }
    });
  }

  private static MouseEvent left(View3dPane pane, int id) {
    return new MouseEvent(
        pane, id, 0, InputEvent.BUTTON1_DOWN_MASK, X, Y, 1, false, MouseEvent.BUTTON1);
  }

  private static void mouse(View3dPane pane, int id, int x, int modifiers) {
    pane.dispatchEvent(new MouseEvent(pane, id, 0, modifiers, x, Y, 1, false, MouseEvent.BUTTON1));
  }

  private static SceneSource sceneWithCell() {
    var block = PickMeshes.Box.block(5, 1, 3, 0x22aa77);
    return PickMeshes.scene(List.of(PickMeshes.tile("cell", 0, 0, List.of(block))));
  }

  private static void withRenderedPane(Consumer<View3dPane> test) throws Exception {
    var pane = openPane(sceneWithCell());
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> test.accept(pane));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static View3dPane openPane(SceneSource scene) throws Exception {
    var task =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.DARK);
          var pane = new View3dPane(scene, text -> {}, CAMERA);
          pane.setSize(801, 521);
          layout(pane);
          return pane;
        });
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
