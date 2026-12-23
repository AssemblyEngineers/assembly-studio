package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Bounds;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.DesignLayer;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// What the pointer reads with see-through on: a cell of the design that shows through dimmed
/// ground, and the ground wherever none does.
///
/// The ground's surface is at y 40, with a second floor under it at y 20 over part of the tile, and
/// every ray looks straight down.
class SeeThroughPointerTest {
  private static final int SURFACE = 40;
  private static final int FLOOR = 20;

  private View3dPane pane;

  @BeforeEach
  void open() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane = new View3dPane(new TestScene(), text -> {});
      pane.setSize(900, 600);
      pane.useElements(server());
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(pane::close);
  }

  @Test
  void nearbySeeThroughReadsTheCellThatShowsThroughTheDimmedGround() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      // The sphere is 24 blocks about (8, 30, 8), so it holds the surface as far as x 29.
      pane.moveTo(new Camera(8, 30, 8, 0, 1, 60));
      pane.setSeeThrough(true);
    });
    var buried = new Point(8, 30, 8);
    assertEquals(through(buried), read(8, 8, buried), "behind dimmed ground");
    assertEquals(ground(9, 8), read(9, 8, buried), "beside the cell");

    var under = new Point(8, FLOOR - 5, 8);
    // The floor is 10 blocks under the sphere's middle, so it is dimmed and hides nothing either.
    assertEquals(through(under), read(8, 8, under, floor()), "behind two dimmed faces");

    var far = new Point(40, 30, 8);
    assertEquals(ground(40, 8), read(40, 8, far), "behind ground outside the sphere");

    var deep = new Point(8, 0, 8);
    assertEquals(through(deep), read(8, 8, deep), "out of the sphere, behind dimmed ground only");
    var walled = read(8, 8, deep, List.of(face("low", 0, 64, 2, 0, 64)));
    assertEquals(ground(8, 8), walled, "a face outside the sphere hides what is under it");
  }

  @Test
  void seeThroughToAnElementReadsTheCellThatShowsThroughTheDimmedGround() throws Exception {
    SwingUtilities.invokeAndWait(() -> pane.restoreSeeThrough(false, "tunnel"));
    // The element's cells are x 0 to 7 at y 30 and z 8, grown by a little over 3 blocks.
    var own = new Point(4, 30, 8);
    assertEquals(through(own), read(4, 8, own), "behind dimmed ground");
    assertEquals(ground(5, 8), read(5, 8, own), "beside the cell, still in the dimmed ground");

    var besideIt = new Point(20, 30, 8);
    assertEquals(ground(20, 8), read(20, 8, besideIt), "behind ground that is not dimmed");

    var other = new Point(4, 10, 8);
    assertEquals(through(other), read(4, 8, other), "another's cell, behind dimmed ground only");
    // The floor is beyond the element's far side, so it is not dimmed.
    assertEquals(ground(4, 8), read(4, 8, other, floor()), "under a floor that is whole");
  }

  @Test
  void withSeeThroughOffTheGroundHidesWhatIsUnderIt() throws Exception {
    var buried = new Point(4, 30, 8);
    assertEquals(ground(4, 8), read(4, 8, buried), "never turned on");
    SwingUtilities.invokeAndWait(() -> {
      pane.moveTo(new Camera(4, 30, 8, 0, 1, 60));
      pane.setSeeThrough(true);
      pane.setSeeThrough(false);
    });
    assertEquals(ground(4, 8), read(4, 8, buried), "turned off again");
  }

  @Test
  void theSearchKeepsTheDimmingThatWasShownWhenItWasMade() throws Exception {
    SwingUtilities.invokeAndWait(() -> pane.restoreSeeThrough(false, "tunnel"));
    var buried = new Point(4, 30, 8);
    var search = new View3dPane.PointerPick[1];
    SwingUtilities.invokeAndWait(() -> {
      search[0] = search(4, 8, buried, List.of());
      pane.setSeeThrough(false);
    });
    assertEquals(through(buried), search[0].find(() -> false));
  }

  private Optional<View3dPane.Pointed> read(int x, int z, Point cell) throws Exception {
    return read(x, z, cell, List.of());
  }

  // The pointer over column (x, z), with the design's one cell and any faces under the surface.
  private Optional<View3dPane.Pointed> read(int x, int z, Point cell, List<TileMesh> under)
      throws Exception {
    var search = new View3dPane.PointerPick[1];
    SwingUtilities.invokeAndWait(() -> search[0] = search(x, z, cell, under));
    return search[0].find(() -> false);
  }

  private View3dPane.PointerPick search(int x, int z, Point cell, List<TileMesh> under) {
    var ray = new Ray(new double[] {x + 0.5, 100, z + 0.5}, new double[] {0, -1, 0});
    var meshes = new ArrayList<TileMesh>();
    meshes.add(face("surface", 0, 64, SURFACE, 0, 64));
    meshes.addAll(under);
    var found =
        Double.isFinite(WorldCellPick.distance(ray, cell.x(), cell.y(), cell.z()))
            ? Optional.of(
                new DesignLayer.Picked(
                    (int) cell.x(),
                    (int) cell.y(),
                    (int) cell.z(),
                    List.of("tunnel"),
                    null,
                    false,
                    false))
            : Optional.<DesignLayer.Picked>empty();
    return LocalScene.pointerPick(ray, null, meshes, pane.dimmedAlong(ray), found);
  }

  private static List<TileMesh> floor() {
    return List.of(face("floor", 0, 64, FLOOR, 0, 64));
  }

  // A cell of the design read through the surface, which the camera still goes by.
  private static Optional<View3dPane.Pointed> through(Point cell) {
    var seen = new View3dPane.Pointed(cell, "tunnel");
    return Optional.of(seen.shownThrough(ground((int) cell.x(), (int) cell.z())));
  }

  // The cell of the ground's surface in column (x, z).
  private static Optional<View3dPane.Pointed> ground(int x, int z) {
    return Optional.of(new View3dPane.Pointed(new Point(x, SURFACE - 1, z), null));
  }

  private static TileMesh face(String key, int x0, int x1, int y, int z0, int z1) {
    var vertices =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int[][] corners = {{x0, z0}, {x0, z1}, {x1, z1}, {x1, z0}};
    for (var corner : corners) {
      vertices
          .putShort((short) (corner[0] * 64))
          .putShort((short) (y * 64))
          .putShort((short) (corner[1] * 64));
      vertices.putInt(0).putShort((short) 0).putInt(-1);
    }
    vertices.flip();
    return new TileMesh(key, 0, vertices, 1, new Bounds(0, 0, y, y));
  }

  // A design of one element, `tunnel`, a run of eight cells.
  private static LanguageServer server() {
    var element =
        new LanguageServer.Element(
            "tunnel", "box", "test", "site.ae", 0, 0, new LanguageServer.Box(0, 30, 8, 7, 30, 8));
    var cells =
        new LanguageServer.ElementCells(
            "tunnel", Map.of(), List.of(new LanguageServer.Run(30, 8, 0, 8, "set", "stone", null)));
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, arguments) ->
                switch (method.getName()) {
                  case "elements" -> List.of(element);
                  case "elementCells" -> Optional.of(cells);
                  case "designCurrent" -> true;
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }
}
