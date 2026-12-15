package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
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
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CutawayPointerTest {
  @Test
  void loweringCutawayRetiresThePickAndReadsTheStationaryPointerAgain(@TempDir Path site)
      throws Exception {
    var view = open(site);
    var picks = new HeldPicks();
    var copied = new ArrayList<String>();
    var visibleCellRead = new CountDownLatch(1);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> aimAndHoldPick(view, picks, copied, visibleCellRead));

      var old = picks.next();
      assertEquals(1, old.cut());
      SwingUtilities.invokeAndWait(() -> MenuBars.dispatch(view, "camera.cut-lower"));
      picks.release.release();
      // The stale cell either reached the readout, or the serial worker moved on to the fresh pick.
      assertTrue(picks.oldAnswerDecided.await(5, TimeUnit.SECONDS), "the old pick finished");
      SwingUtilities.invokeAndWait(() -> {
        var pane = view.view3dPane();
        MenuBars.dispatch(view, "view.copy-position");
        assertTrue(copied.isEmpty(), "Copy position must never copy the hidden cell");
        assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
        assertTrue(pane.pointedCell().isEmpty());
        assertNotNull(view.unavailableReason("view.copy-position"));
      });
      assertTrue(old.cancelled().getAsBoolean(), "lowering the cut retires the running pick");
      assertEquals(0, picks.next().cut());

      picks.release.release();
      assertTrue(visibleCellRead.await(5, TimeUnit.SECONDS), "the fresh pick reached the readout");
      SwingUtilities.invokeAndWait(() -> {
        var pane = view.view3dPane();
        assertTrue(pane.readoutText().startsWith("Pointer X 5 Y 0 Z 3"), pane.readoutText());
        MenuBars.dispatch(view, "view.copy-position");
        assertEquals(List.of("[5, 0, 3]"), copied);
        MenuBars.dispatch(view, "camera.cut-raise");
        assertEquals(1, pane.cutLevel());
        assertTrue(pane.pointedCell().isEmpty(), "the cell from the lower cut is retired");
        assertNotNull(view.unavailableReason("view.copy-position"));
        pane.restPointerForTest();
        assertEquals(Optional.of(new Point(5, 1, 3)), pane.pointedCell());
        MenuBars.dispatch(view, "view.copy-position");
        assertEquals(List.of("[5, 0, 3]", "[5, 1, 3]"), copied);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
      picks.release.release(2);
    }
  }

  private static void aimAndHoldPick(
      WorkspaceView view, HeldPicks picks, List<String> copied, CountDownLatch visibleCellRead) {
    view.clipboard(copied::add);
    var pane = view.view3dPane();
    pane.setSize(800, 520);
    pane.cutAbove(1);
    pane.pointerCells(ray -> picks.capture(pane.cutLevel()));
    WorkspaceModesTest.layoutAll(pane);
    movePointer(pane, 400);
    pane.restPointerForTest();
    assertEquals(Optional.of(new Point(5, 1, 3)), pane.pointedCell());
    var height = heightReadout(pane);
    assertNotNull(height);
    height.addPropertyChangeListener(
        "text",
        event -> {
          if ("1".equals(event.getNewValue())) picks.oldAnswerDecided.countDown();
          if ("0".equals(event.getNewValue())) visibleCellRead.countDown();
        });
    movePointer(pane, 401);
    assertEquals(Optional.of(new Point(5, 1, 3)), pane.pointedCell());
  }

  private static void movePointer(View3dPane pane, int x) {
    assertTrue(pane.editBounds().contains(x, 260), pane.editBounds().toString());
    pane.dispatchEvent(new MouseEvent(pane, MouseEvent.MOUSE_MOVED, 0, 0, x, 260, 0, false));
  }

  private static WorkspaceView open(Path site) throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var local = DemoSite.openLocal(site);
    Callable<WorkspaceView> create =
        () -> {
          StudioTheme.install(Theme.DARK);
          var runs = new MutationRuns();
          return new WorkspaceView(
              local,
              path -> {},
              theme -> {},
              null,
              null,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              WorkspaceEngine.none());
        };
    var task = new FutureTask<>(create);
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

  private record Request(int cut, BooleanSupplier cancelled) {}

  private static final class HeldPicks {
    private final LinkedBlockingQueue<Request> started = new LinkedBlockingQueue<>();
    private final CountDownLatch oldAnswerDecided = new CountDownLatch(1);
    private final Semaphore release = new Semaphore(0);

    View3dPane.PointerPick capture(int cut) {
      return cancelled -> {
        var answer = Optional.of(new View3dPane.Pointed(new Point(5, cut, 3), null));
        if (SwingUtilities.isEventDispatchThread()) return answer;
        started.add(new Request(cut, cancelled));
        if (cut == 0) oldAnswerDecided.countDown();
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
