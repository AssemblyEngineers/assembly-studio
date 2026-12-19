package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.junit.jupiter.api.Test;

class CutawayPointerTest {
  private static final Point UPPER_STEP = new Point(8, 1, 12);

  @Test
  void loweringCutawayRetiresThePickAndReadsTheStationaryPointerAgain() throws Exception {
    var view = open();
    var pane = view.view3dPane();
    var picks = new HeldPicks();
    var copied = new ArrayList<String>();
    var visibleCellRead = new CountDownLatch(1);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> frameSteps(pane));
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> aimAndHoldPick(view, picks, copied, visibleCellRead));

      var old = picks.next();
      assertEquals(CutRegion.above(1), old.cut());
      SwingUtilities.invokeAndWait(() -> {
        MenuBars.dispatch(view, "camera.cut-lower");
        assertTrue(old.cancelled().getAsBoolean(), "lowering the cut retires the running pick");
        assertFalse(pane.canPickSceneCells(), "the frame still shows the upper cut");
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      picks.release.release();
      // The stale cell either reached the readout, or the serial worker moved on to the fresh pick.
      assertTrue(picks.oldAnswerDecided.await(5, TimeUnit.SECONDS), "the old pick finished");
      SwingUtilities.invokeAndWait(() -> {
        MenuBars.dispatch(view, "view.copy-position");
        assertTrue(copied.isEmpty(), "Copy position must never copy the hidden cell");
        assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
        assertTrue(pane.pointedCell().isEmpty());
        assertNotNull(view.unavailableReason("view.copy-position"));
      });
      assertEquals(CutRegion.above(0), picks.next().cut());

      picks.release.release();
      assertTrue(visibleCellRead.await(5, TimeUnit.SECONDS), "the fresh pick reached the readout");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane.readoutText().startsWith("Pointer X 8 Y 0 Z 13"), pane.readoutText());
        MenuBars.dispatch(view, "view.copy-position");
        assertEquals(List.of("[8, 0, 13]"), copied);
        MenuBars.dispatch(view, "camera.cut-raise");
        assertEquals(CutRegion.above(1), pane.cutRegion());
        assertTrue(pane.pointedCell().isEmpty(), "the cell from the lower cut is retired");
        assertNotNull(view.unavailableReason("view.copy-position"));
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        pane.restPointerForTest();
        assertEquals(Optional.of(UPPER_STEP), pane.pointedCell());
        MenuBars.dispatch(view, "view.copy-position");
        assertEquals(List.of("[8, 0, 13]", "[8, 1, 12]"), copied);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
      picks.release.release(2);
    }
  }

  private static void frameSteps(View3dPane pane) {
    pane.setSize(801, 521);
    // The center ray crosses the upper step's top and then the lower step's top.
    pane.moveTo(new Camera(8.5, 1, 13.25, 0, 0.8, 12));
    pane.cutAbove(1);
    WorkspaceModesTest.layoutAll(pane);
  }

  private static void aimAndHoldPick(
      WorkspaceView view, HeldPicks picks, List<String> copied, CountDownLatch visibleCellRead) {
    view.clipboard(copied::add);
    var pane = view.view3dPane();
    pane.pointerCells(
        ray -> picks.capture(ray, pane.cutRegion(), view.sceneLayers().designMeshes()));
    movePointer(pane, 400);
    pane.restPointerForTest();
    assertEquals(Optional.of(UPPER_STEP), pane.pointedCell());
    var height = heightReadout(pane);
    assertNotNull(height);
    height.addPropertyChangeListener(
        "text",
        event -> {
          if ("1".equals(event.getNewValue())) picks.oldAnswerDecided.countDown();
          if ("0".equals(event.getNewValue())) visibleCellRead.countDown();
        });
    movePointer(pane, 401);
    assertEquals(Optional.of(UPPER_STEP), pane.pointedCell());
  }

  private static void movePointer(View3dPane pane, int x) {
    assertTrue(pane.editBounds().contains(x, 260), pane.editBounds().toString());
    pane.dispatchEvent(new MouseEvent(pane, MouseEvent.MOUSE_MOVED, 0, 0, x, 260, 0, false));
  }

  private static WorkspaceView open() throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    var site =
        DemoSite.openSample(root.resolve("demo/starter/sites/pavilion"), Path.of("pavilion.ae"));
    var task =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(site);
        });
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static JLabel heightReadout(Component component) {
    if (component instanceof JLabel label && "previewPointerY".equals(label.getName()))
      return label;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = heightReadout(child);
        if (found != null) return found;
      }
    return null;
  }

  private record Request(CutRegion cut, BooleanSupplier cancelled) {}

  private static final class HeldPicks {
    private final LinkedBlockingQueue<Request> started = new LinkedBlockingQueue<>();
    private final CountDownLatch oldAnswerDecided = new CountDownLatch(1);
    private final Semaphore release = new Semaphore(0);

    View3dPane.PointerPick capture(Ray ray, CutRegion cut, List<TileMesh> meshes) {
      return cancelled -> {
        var answer =
            Optional.ofNullable(WorldCellPick.pick(ray, cut, meshes))
                .flatMap(WorldCellPick.Hit::named)
                .map(hit -> new View3dPane.Pointed(hit.cell(), null, hit.exact()));
        if (SwingUtilities.isEventDispatchThread()) return answer;
        started.add(new Request(cut, cancelled));
        if (CutRegion.above(0).equals(cut)) oldAnswerDecided.countDown();
        release.acquireUninterruptibly();
        // A worker can finish a tile after cancellation. Return its captured answer anyway.
        return answer;
      };
    }

    Request next() throws InterruptedException {
      var request = started.poll(5, TimeUnit.SECONDS);
      assertNotNull(request, "the pointer pick started");
      return request;
    }
  }
}
