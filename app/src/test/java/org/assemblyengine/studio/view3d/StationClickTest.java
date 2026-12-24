package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.tools.LineWorker.pump;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.LineWorker;
import org.assemblyengine.studio.tools.StationGesture;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.view3d.PickMeshes.Box;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Three clicks complete a tool that asks for a road and two stations along it, in each view.
class StationClickTest {
  private static final List<Point> WALK = LineWorker.curve();
  private final LineWorker worker = new LineWorker(Map.of("road_a", WALK));
  private View3dPane pane;
  private ToolSession session;
  private StationGesture stations;
  private ToolLayer layer;

  /// Ground at level 0 and the road's deck at level 4.
  private static List<TileMesh> world() {
    var boxes = new ArrayList<Box>();
    for (int x = 0; x < 12; x++)
      for (int z = 0; z < 12; z++) boxes.add(Box.block(x, 0, z, 0x4f9a3a));
    for (var cell : WALK)
      boxes.add(Box.block((int) cell.x(), (int) cell.y(), (int) cell.z(), 0x8a8a8a));
    return List.of(PickMeshes.tile("road", 0, 0, boxes));
  }

  /// The road's deck as Top reads it at level 4 and Side at the section through its first cells.
  private static SliceSource road() {
    var runs =
        WALK.stream()
            .map(cell ->
                new CellRun(
                    (int) cell.x(),
                    (int) cell.y(),
                    (int) cell.z(),
                    1,
                    CellRun.Kind.WRITE,
                    List.of("road_a"),
                    "stone"))
            .toList();
    return new SliceSource() {
      @Override
      public Slice slice(Plane plane, int at, int limit) {
        var drawn =
            runs.stream().filter(run -> plane == Plane.LAYER ? at == 4 : run.z() == at).toList();
        return new Slice(drawn, false);
      }

      @Override
      public Optional<Extent> extent() {
        return Optional.of(new Extent(0, 0, 0, 11, 8, 11));
      }

      @Override
      public int nearest(Plane plane, int at) {
        return plane == Plane.LAYER ? 4 : 2;
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }

  private void open(List<TileMesh> meshes) throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      pane =
          new View3dPane(PickMeshes.scene(meshes), text -> {}, new Camera(6, 4, 6, 0.3, 1.2, 24));
      pane.setSize(800, 560);
      pane.useSlices(road());
      session = worker.session();
      layer = new ToolLayer(pane, session);
      stations = layer.stations();
      layout(pane);
      pane.startForTest();
      pane.pointerCells(ray -> {
        var cut = pane.cutRegion();
        return (BooleanSupplier cancelled) ->
            Optional.ofNullable(WorldCellPick.pick(ray, cut, meshes, cancelled))
                .map(hit ->
                    new View3dPane.Pointed(hit.cell(), hit.cell().y() == 4 ? "road_a" : null));
      });
      session.begin(LineWorker.TOOL, LineWorker.target());
      return null;
    });
    pump();
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private interface Work {
    Object run() throws Exception;
  }

  private static void edt(Work work) throws Exception {
    var task = new FutureTask<>(work::run);
    SwingUtilities.invokeAndWait(task);
    task.get();
  }

  private static <T> T ask(Callable<T> work) throws Exception {
    var task = new FutureTask<>(work);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static void await(Callable<Boolean> ready, String what) throws Exception {
    long deadline = System.currentTimeMillis() + 20_000;
    while (!ask(ready)) {
      if (System.currentTimeMillis() > deadline) fail("Timed out waiting for " + what);
      Thread.sleep(20);
    }
  }

  private static void send(Component on, int id, int[] at) {
    int button = id == MouseEvent.MOUSE_MOVED ? MouseEvent.NOBUTTON : MouseEvent.BUTTON1;
    int held = id == MouseEvent.MOUSE_PRESSED ? InputEvent.BUTTON1_DOWN_MASK : 0;
    on.dispatchEvent(
        new MouseEvent(on, id, System.currentTimeMillis(), held, at[0], at[1], 1, false, button));
  }

  private void click(Component on, int[] at) throws Exception {
    edt(() -> {
      send(on, MouseEvent.MOUSE_PRESSED, at);
      send(on, MouseEvent.MOUSE_RELEASED, at);
      return null;
    });
    pump();
  }

  private void threeClicks(Component on, Callable<int[]> road, List<int[]> cells) throws Exception {
    assertEquals(StationGesture.Phase.ELEMENT, ask(stations::phase));
    click(on, ask(road));
    await(() -> stations.phase() == StationGesture.Phase.FROM, "the road to be picked");
    edt(() -> {
      send(on, MouseEvent.MOUSE_MOVED, cells.get(3));
      return null;
    });
    assertEquals(OptionalLong.of(103), ask(stations::at), "the pointer snaps to the line");
    click(on, cells.get(3));
    assertEquals(OptionalLong.of(103), ask(stations::from));
    edt(() -> {
      send(on, MouseEvent.MOUSE_MOVED, cells.get(8));
      return null;
    });
    assertEquals(OptionalLong.of(108), ask(stations::at));
    assertEquals(List.of(), worker.spans);
    edt(() -> {
      layout(pane);
      layout(pane);
      var image =
          new java.awt.image.BufferedImage(800, 560, java.awt.image.BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      pane.paint(g);
      g.dispose();
      View3dPaneTest.write(
          image, "view3d-station-span-" + pane.mode().name().toLowerCase(java.util.Locale.ROOT));
      return null;
    });
    click(on, cells.get(8));
    assertEquals(List.of(List.of("103", "108")), worker.spans);
    assertEquals(1, worker.count("ae/tool/commit"));
    assertEquals(1, ask(worker.applied::size));
  }

  private int[] scenePixel(Point cell) {
    float[] m = pane.viewProjection();
    double x = cell.x() + 0.5, y = cell.y() + 0.5, z = cell.z() + 0.5;
    double w = m[3] * x + m[7] * y + m[11] * z + m[15];
    int px =
        (int) Math.round(((m[0] * x + m[4] * y + m[8] * z + m[12]) / w + 1) * pane.getWidth() / 2);
    int py =
        (int) Math.round((1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / w) * pane.getHeight() / 2);
    assertTrue(pane.editBounds().contains(px, py), cell + " is in view");
    return new int[] {px, py};
  }

  @Test
  void inThreeDimensions() throws Exception {
    var meshes = world();
    open(meshes);
    try {
      View3dPaneTest.awaitFrame(pane);
      View3dPaneTest.paint(pane);
      await(pane::canPickSceneCells, "a frame that answers picks");
      var cells = ask(() -> WALK.stream().map(this::scenePixel).toList());
      threeClicks(pane, () -> cells.get(1), cells);
    } finally {
      edt(() -> {
        session.close();
        pane.close();
        return null;
      });
    }
  }

  /// What happens while the 3D view is still reading which element a click was on.
  enum Meanwhile {
    NOTHING,
    ANOTHER_SESSION,
    THE_PICK_EDITOR,
    THE_PICK_EDITOR_AND_BACK,
    ANOTHER_STEP,
    ANOTHER_VIEW
  }

  @ParameterizedTest
  @EnumSource(Meanwhile.class)
  void aSlowClickAnswersOnlyTheStepItWasMadeFor(Meanwhile meanwhile) throws Exception {
    var release = new CountDownLatch(1);
    var read = new CountDownLatch(1);
    open(world());
    try {
      View3dPaneTest.awaitFrame(pane);
      View3dPaneTest.paint(pane);
      await(pane::canPickSceneCells, "a frame that answers picks");
      var road = ask(() -> scenePixel(WALK.get(1)));
      edt(() -> {
        pane.pointerCells(ray ->
            cancelled -> {
              try {
                release.await();
              } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
              }
              read.countDown();
              return Optional.of(new View3dPane.Pointed(WALK.get(1), "road_a", true));
            });
        return null;
      });
      click(pane, road);
      edt(() -> {
        switch (meanwhile) {
          case NOTHING -> {}
          case ANOTHER_SESSION -> {
            session.cancel();
            session.begin(LineWorker.TOOL, LineWorker.target());
          }
          case THE_PICK_EDITOR -> layer.pickEditor(new JPanel());
          case THE_PICK_EDITOR_AND_BACK -> {
            layer.pickEditor(new JPanel());
            layer.pickEditor(null);
          }
          case ANOTHER_STEP -> stations.choose("road_a");
          case ANOTHER_VIEW -> pane.setMode(ViewMode.PLAN);
        }
        return null;
      });
      pump();
      // Back at the element step, which looks as it did when the click was made.
      if (meanwhile == Meanwhile.ANOTHER_STEP)
        edt(() -> {
          stations.back();
          return null;
        });
      var picks = worker.count("ae/tool/pick");
      release.countDown();
      assertTrue(read.await(10, TimeUnit.SECONDS));
      // The answer is posted to the event thread just after the read returns.
      Thread.sleep(200);
      pump();
      assertEquals(
          meanwhile == Meanwhile.NOTHING ? picks + 1 : picks, worker.count("ae/tool/pick"));
    } finally {
      release.countDown();
      edt(() -> {
        session.close();
        pane.close();
        return null;
      });
    }
  }

  @Test
  void inTop() throws Exception {
    inSlice(ViewMode.PLAN);
  }

  /// Side flattens the walk's last leg onto one column, where the lower station is taken.
  @Test
  void inSide() throws Exception {
    inSlice(ViewMode.ELEVATION);
  }

  private void inSlice(ViewMode mode) throws Exception {
    open(world());
    try {
      edt(() -> {
        pane.setMode(mode);
        layout(pane);
        layout(pane);
        return null;
      });
      var top = ask(pane::sliceView);
      Callable<int[]> first =
          () -> {
            var pixel = top.placementPixel(2, 4, 2);
            return new int[] {(int) pixel[0], (int) pixel[1]};
          };
      await(
          () -> {
            var at = first.call();
            return "road_a".equals(top.elementAt(at[0], at[1]));
          },
          "the road to be drawn");
      var cells =
          ask(() ->
              WALK.stream()
                  .map(cell -> {
                    var pixel = top.placementPixel(cell.x(), cell.y(), cell.z());
                    return new int[] {(int) pixel[0], (int) pixel[1]};
                  })
                  .toList());
      threeClicks(top, first, cells);
    } finally {
      edt(() -> {
        session.close();
        pane.close();
        return null;
      });
    }
  }
}
