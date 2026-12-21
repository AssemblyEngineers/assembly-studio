package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.WorldPatch;
import org.junit.jupiter.api.Test;

class WorldSlicesTest {
  private static final int EARTH = 0xff886644;
  private static final int GRASS = 0xff448855;
  private static final int NEUTRAL = 0xff777777;

  static TileMesh terrain() {
    var vertices =
        ByteBuffer.allocateDirect(3 * 4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    // Deliberately out of depth order. These faces, not the volume between them, are known.
    top(vertices, 3, GRASS);
    top(vertices, 1, EARTH);
    vertex(vertices, 2, 1, 6, EARTH);
    vertex(vertices, 3, 1, 6, EARTH);
    vertex(vertices, 3, 2, 6, EARTH);
    vertex(vertices, 2, 2, 6, EARTH);
    vertices.flip();
    return new TileMesh("terrain", 0, vertices, 3, new Bounds(-64, 128, 1, 3));
  }

  private static void top(ByteBuffer v, int y, int color) {
    vertex(v, 2, y, 5, color);
    vertex(v, 2, y, 6, color);
    vertex(v, 3, y, 6, color);
    vertex(v, 3, y, 5, color);
  }

  private static void vertex(ByteBuffer v, int x, int y, int z, int rgb) {
    v.putShort((short) (x * 64)).putShort((short) (y * 64)).putShort((short) (z * 64));
    v.putInt(0).putShort((short) TileMesh.UNTEXTURED);
    v.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 255);
  }

  @Test
  void topKeepsTheHighestLoadedFaceBelowTheCutAndLeavesUnknownCellsTransparent() {
    var mesh = terrain();
    var high =
        WorldSlices.project(mesh, null, new WorldSlices.Cut(Mode.PLAN, 2, NEUTRAL), () -> false);
    assertEquals(-64, high.x());
    assertEquals(128, high.top());
    assertEquals(GRASS, high.image().getRGB(2, 5));
    assertEquals(3, high.heights()[5 * high.image().getWidth() + 2]);
    assertEquals(Integer.MIN_VALUE, high.heights()[6 * high.image().getWidth() + 2]);
    assertEquals(0, high.image().getRGB(2, 6));
    var low =
        WorldSlices.project(mesh, null, new WorldSlices.Cut(Mode.PLAN, 0, NEUTRAL), () -> false);
    assertEquals(EARTH, low.image().getRGB(2, 5));
    assertNull(
        WorldSlices.project(mesh, null, new WorldSlices.Cut(Mode.PLAN, -1, NEUTRAL), () -> false));
  }

  @Test
  void theDarkFloorUnderATileIsNoFaceOfTheWorldInASlice() {
    // A face up, as the ground of the other tests is, marked as the floor a mesh adds.
    var vertices =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    top(vertices, 1, EARTH);
    vertices.flip();
    var ground = new TileMesh("ground", 0, vertices, 1, new Bounds(-64, 128, 1, 3));
    assertEquals(
        EARTH,
        WorldSlices.project(ground, null, new WorldSlices.Cut(Mode.PLAN, 2, NEUTRAL), () -> false)
            .image()
            .getRGB(2, 5));

    for (int corner = 0; corner < 4; corner++) {
      int flags = corner * TileMesh.VERTEX_BYTES + 10;
      vertices.putShort(flags, (short) (vertices.getShort(flags) | VertexLayout.FLAG_BACKSTOP));
    }
    var floor = new TileMesh("floor", 0, vertices, 1, new Bounds(-64, 128, 1, 3));

    assertNull(
        WorldSlices.project(floor, null, new WorldSlices.Cut(Mode.PLAN, 2, NEUTRAL), () -> false));
  }

  @Test
  void translucentTopShowsTheGroundAndKeepsUnknownGroundTransparent() {
    var vertices =
        ByteBuffer.allocateDirect(3 * 4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    top(vertices, 1, EARTH);
    int start = vertices.position();
    top(vertices, 3, 0xff204080);
    for (int k = 0; k < 4; k++)
      vertices.putShort(
          start + k * TileMesh.VERTEX_BYTES + 10,
          (short) (TileMesh.UNTEXTURED | VertexLayout.FLAG_TRANSLUCENT));
    vertices.flip();
    var mesh = new TileMesh("water", 0, vertices, 2, new Bounds(-64, 128, 1, 3));
    var patch =
        WorldSlices.project(mesh, null, new WorldSlices.Cut(Mode.PLAN, 2, NEUTRAL), () -> false);
    assertEquals(0xff474e6a, patch.image().getRGB(2, 5));
    assertEquals(3, patch.heights()[5 * patch.image().getWidth() + 2]);
    assertEquals(0, patch.image().getRGB(2, 6));
    var waterOnly =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    top(waterOnly, 3, 0xff204080);
    for (int k = 0; k < 4; k++)
      waterOnly.putShort(
          k * TileMesh.VERTEX_BYTES + 10,
          (short) (TileMesh.UNTEXTURED | VertexLayout.FLAG_TRANSLUCENT));
    waterOnly.flip();
    var noGround = new TileMesh("water-only", 0, waterOnly, 1, new Bounds(-64, 128, 1, 3));
    var waterPatch =
        WorldSlices.project(
            noGround, null, new WorldSlices.Cut(Mode.PLAN, 2, NEUTRAL), () -> false);
    assertEquals(0xa0204080, waterPatch.image().getRGB(2, 5));
  }

  @Test
  void sideProjectsOnlyAnExposedSouthFaceInsideTheCut() {
    var mesh = terrain();
    var side =
        WorldSlices.project(
            mesh, null, new WorldSlices.Cut(Mode.ELEVATION, 133, NEUTRAL), () -> false);
    assertEquals(-64, side.x());
    assertEquals(2, side.top());
    assertEquals(EARTH, side.image().getRGB(2, 1));
    assertEquals(0, side.image().getRGB(2, 0), "no implied solid interior");
    assertNull(
        WorldSlices.project(
            mesh, null, new WorldSlices.Cut(Mode.ELEVATION, 132, NEUTRAL), () -> false));
  }

  /// The world scene outlives a slice view, so closing the view takes back the listener it gave the
  /// scene, and the scene no longer reaches the view's painter.
  @Test
  void closingTakesBackTheSceneListener() {
    var listeners = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
    var source =
        new SceneSource() {
          public List<TileMesh> meshes() {
            return List.of();
          }

          public TextureAtlas atlas() {
            return null;
          }

          public void onChange(Runnable listener) {
            listeners.add(listener);
          }

          @Override
          public void removeChangeListener(Runnable listener) {
            listeners.remove(listener);
          }
        };
    var slices = new WorldSlices(source, patches -> {});
    assertEquals(1, listeners.size(), "the slices listen to the scene");
    slices.close();
    assertTrue(listeners.isEmpty(), "close takes back the listener");
  }

  @Test
  void aSupersededProjectionNeverReachesTheCanvasAndHiddenSlicesReadNothing() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var done = new CountDownLatch(1);
    var onEdt = new AtomicBoolean();
    var published = new java.util.concurrent.CopyOnWriteArrayList<WorldPatch>();
    var changed = new AtomicReference<Runnable>();
    var source =
        new SceneSource() {
          public List<TileMesh> meshes() {
            if (SwingUtilities.isEventDispatchThread()) onEdt.set(true);
            entered.countDown();
            try {
              if (!release.await(5, TimeUnit.SECONDS))
                throw new AssertionError("Timed out awaiting replacement cut");
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              return List.of();
            }
            return List.of(terrain());
          }

          public TextureAtlas atlas() {
            return null;
          }

          public void onChange(Runnable r) {
            changed.set(r);
          }
        };
    var worker =
        new WorldSlices(
            source,
            tiles -> {
              assertTrue(SwingUtilities.isEventDispatchThread());
              if (!tiles.isEmpty()) {
                published.addAll(tiles);
                done.countDown();
              }
            });
    try {
      changed.get().run();
      assertEquals(1, entered.getCount());
      SwingUtilities.invokeAndWait(() -> worker.show(new WorldSlices.Cut(Mode.PLAN, 2, NEUTRAL)));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(
          () -> worker.show(new WorldSlices.Cut(Mode.ELEVATION, 133, NEUTRAL)));
      release.countDown();
      assertTrue(done.await(5, TimeUnit.SECONDS));
      assertFalse(onEdt.get());
      assertEquals(List.of(2), published.stream().map(WorldPatch::top).toList());
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(worker::close);
    }
  }

  @Test
  void aCutIsSettledOnlyOnceItsImagesHaveBeenDelivered() throws Exception {
    var release = new CountDownLatch(1);
    var done = new CountDownLatch(1);
    var source =
        new SceneSource() {
          public List<TileMesh> meshes() {
            try {
              if (!release.await(5, TimeUnit.SECONDS))
                throw new AssertionError("Timed out awaiting the release");
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              return List.of();
            }
            return List.of(terrain());
          }

          public TextureAtlas atlas() {
            return null;
          }

          public void onChange(Runnable listener) {}
        };
    var worker =
        new WorldSlices(
            source,
            tiles -> {
              if (!tiles.isEmpty()) done.countDown();
            });
    try {
      assertTrue(worker.settled(), "Nothing is asked for yet.");
      SwingUtilities.invokeAndWait(() -> worker.show(new WorldSlices.Cut(Mode.PLAN, 2, NEUTRAL)));
      assertFalse(worker.settled(), "The projection is still held back.");
      release.countDown();
      assertTrue(done.await(5, TimeUnit.SECONDS));
      // The worker clears its queue flag just after it posts the images.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!worker.settled() && System.nanoTime() < deadline) Thread.sleep(5);
      assertTrue(worker.settled());
      SwingUtilities.invokeAndWait(() -> worker.show(null));
      assertTrue(worker.settled(), "A hidden slice waits for nothing.");
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(worker::close);
    }
  }
}
