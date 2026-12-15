package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class PreviewPointerLifecycleTest {
  private static final int X = 400;
  private static final int Y = 260;
  private static final Camera CAMERA = new Camera(5.5, 1.5, 3.5, 0.6, 0.8, 14);
  private static final Point CELL = new Point(5, 1, 3);

  @Test
  void anAnswerForThePreviousSizeCannotReplaceTheCopyableCell() throws Exception {
    withRenderedPane(pane -> {
      var picks = new AtomicInteger();
      pane.pointerCells(ray ->
          cancelled -> {
            if (picks.getAndIncrement() == 0)
              return Optional.of(new View3dPane.Pointed(CELL, null));
            // Swing queues the resize notification, so the search answers before it is delivered.
            pane.setSize(601, 521);
            layout(pane);
            return Optional.of(new View3dPane.Pointed(new Point(99, 1, 3), null));
          });
      move(pane, X);
      pane.restPointerForTest();
      assertEquals(Optional.of(CELL), pane.pointedCell());
      pane.restPointerForTest();
      assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
      assertEquals(Optional.of(CELL), pane.pointedCell());
      assertEquals(2, picks.get(), "the second search answered after the pane resized");
    });
  }

  @Test
  void leavingKeepsTheCopyableCellAndExpiresTheZoomAnchor() throws Exception {
    withRenderedPane(pane -> {
      pane.pointerCells(ray -> cancelled -> Optional.of(new View3dPane.Pointed(CELL, null)));
      move(pane, X);
      pane.restPointerForTest();
      var ray = pane.rayAt(X, Y);
      double depth = WorldCellPick.distance(ray, CELL.x(), CELL.y(), CELL.z());
      assertTrue(depth > 0 && depth < CAMERA.distance());

      dispatch(pane, MouseEvent.MOUSE_EXITED, 900);
      assertEquals(Optional.of(CELL), pane.pointedCell());
      move(pane, X);
      pane.zoomAt(2, X, Y);
      assertEquals(CAMERA.zoomToward(2, 0, 0, 801.0 / 521, Double.NaN), pane.camera());
      assertEquals(Optional.of(CELL), pane.pointedCell());
    });
  }

  @Test
  void placingTheSameCameraKeepsTheLiveReadingAndItsZoomDepth() throws Exception {
    withRenderedPane(pane -> {
      pane.pointerCells(ray -> cancelled -> Optional.of(new View3dPane.Pointed(CELL, null)));
      move(pane, X);
      pane.restPointerForTest();
      double depth = WorldCellPick.distance(pane.rayAt(X, Y), CELL.x(), CELL.y(), CELL.z());

      pane.moveTo(CAMERA);
      assertTrue(pane.readoutText().startsWith("Pointer X "), pane.readoutText());
      pane.zoomAt(2, X, Y);

      assertEquals(CAMERA.zoomToward(2, 0, 0, 801.0 / 521, depth), pane.camera());
      assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
      assertEquals(Optional.of(CELL), pane.pointedCell());
    });
  }

  @Test
  void movingTheCameraAfterAMissRechecksTheStationaryPointer() throws Exception {
    var pane = openPane(new TestScene());
    var captures = new AtomicInteger();
    var restedAfterPan = new CompletableFuture<Ray>();
    var expected = new AtomicReference<Ray>();
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        pane.pointerCells(ray -> {
          captures.incrementAndGet();
          return cancelled -> {
            if (!SwingUtilities.isEventDispatchThread()) restedAfterPan.complete(ray);
            return Optional.empty();
          };
        });
        move(pane, X);
        pane.restPointerForTest();
        assertEquals(1, captures.get(), "the first search ran and missed");
        assertTrue(pane.pointedCell().isEmpty());
        pane.pan(40, 0);
        expected.set(pane.rayAt(X, Y));
        // The pointer can come to rest before Swing publishes the new camera frame.
        pane.restPointerForTest();
        assertEquals(1, captures.get(), "the old camera frame cannot start the new search");
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      var repick = restedAfterPan.get(5, TimeUnit.SECONDS);
      assertArrayEquals(expected.get().origin(), repick.origin());
      assertArrayEquals(expected.get().direction(), repick.direction());
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void aNewScenePublicationRetiresTheSearchBeforeTheEventThreadRefresh() throws Exception {
    var scene = new SwitchingScene(sceneWithCell("original", CELL));
    var newCell = new Point(6, 2, 2);
    var replacement = sceneWithCell("replacement", newCell);
    var pane = openPane(scene);
    var captures = new AtomicInteger();
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        pane.pointerCells(ray -> {
          boolean original = captures.getAndIncrement() == 0;
          var meshes = scene.meshes();
          return cancelled -> {
            var hit = WorldCellPick.pick(ray, null, meshes, cancelled);
            if (original) {
              assertNotNull(hit, "the original meshes contain a cell under the pointer");
              assertEquals(CELL, hit.cell());
              // The old search answers in this turn, before Swing handles the scene refresh.
              scene.use(replacement);
              assertTrue(cancelled.getAsBoolean());
            }
            return Optional.ofNullable(hit)
                .map(found -> new View3dPane.Pointed(found.cell(), null));
          };
        });
        move(pane, X);
        pane.restPointerForTest();
        assertTrue(pane.pointedCell().isEmpty());
        pane.restPointerForTest();
        assertEquals(1, captures.get(), "the retained frame cannot query the replacement scene");
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        pane.restPointerForTest();
        assertEquals(Optional.of(newCell), pane.pointedCell());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void panningASliceKeepsTheCopyableCellAndChangingItsCutRetiresIt() throws Exception {
    var pane = openPane(new TestScene());
    try {
      SwingUtilities.invokeAndWait(() -> {
        pane.showPlanCells(List.of());
        pane.setMode(ViewMode.PLAN);
        var slice = pane.sliceView();
        slice.setLayerY(4);
        layout(pane);

        moveOnSlice(slice);
        var cell = pane.pointedCell().orElseThrow();
        assertEquals(4, cell.y());
        assertTrue(pane.readoutText().contains("  Y 4  "));

        slice.panBy(20, 0);
        assertFalse(pane.readoutText().contains("  Y 4  "));
        assertEquals(Optional.of(cell), pane.pointedCell());

        moveOnSlice(slice);
        slice.setLayerY(5);
        assertFalse(pane.readoutText().contains("  Y 4  "));
        assertTrue(pane.pointedCell().isEmpty());

        moveOnSlice(slice);
        assertEquals(5, pane.pointedCell().orElseThrow().y());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static SceneSource sceneWithCell(String key, Point cell) {
    var block =
        PickMeshes.Box.block(
            Math.toIntExact(cell.x()),
            Math.toIntExact(cell.y()),
            Math.toIntExact(cell.z()),
            0x22aa77);
    return PickMeshes.scene(List.of(PickMeshes.tile(key, 0, 0, List.of(block))));
  }

  private static void withRenderedPane(Consumer<View3dPane> test) throws Exception {
    var pane = openPane(sceneWithCell("cell", CELL));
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

  private static void moveOnSlice(Component slice) {
    slice.dispatchEvent(
        new MouseEvent(
            slice,
            MouseEvent.MOUSE_MOVED,
            0,
            0,
            slice.getWidth() / 2,
            slice.getHeight() / 2,
            0,
            false));
  }

  private static void move(View3dPane pane, int x) {
    assertTrue(pane.editBounds().contains(x, Y), pane.editBounds().toString());
    dispatch(pane, MouseEvent.MOUSE_MOVED, x);
  }

  private static void dispatch(View3dPane pane, int id, int x) {
    pane.dispatchEvent(new MouseEvent(pane, id, 0, 0, x, Y, 0, false));
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
