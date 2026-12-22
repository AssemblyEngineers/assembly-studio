package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glFinish;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// Water whose first sort finds no room in a frame is left out of that frame. The scene has to say
/// so, or nothing asks for the frame that draws it and the tile stays bare until the camera moves.
@EnabledOnOs(OS.MAC)
class GlSceneWaterWaitTest {
  private static final int SIZE = 32;
  private static final int UNIT = VertexLayout.UNITS;
  private static final List<TileMesh> NONE = List.of();
  // More water tiles than one frame may sort for the first time.
  private static final int TILES = GlScene.SORTS_PER_FRAME + 4;

  @Test
  void waterLeftOutOfAFrameIsReportedUntilADrawAddsIt() {
    try (var context = GlContext.create()) {
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        scene.warmUp();
        var water = new ArrayList<TileMesh>();
        for (int i = 0; i < TILES; i++) water.add(water(i * TilePlan.TILE_BLOCKS));
        // Uploads are budgeted per sync, so sync until none is left waiting.
        int syncs = 0;
        while (scene.sync(null, water, NONE, NONE, NONE, NONE, NONE, false))
          assertTrue(++syncs < 1000, "uploads never finished");

        assertTrue(draw(scene, surface) <= GlScene.SORTS_PER_FRAME, context::description);
        assertTrue(scene.waterWaiting(), "the first draw had more water than it could sort");

        // Each draw sorts at least one waiting tile, so this many draws always add the rest.
        int draws = 1;
        while (scene.waterWaiting()) {
          assertTrue(++draws <= TILES, "water was still waiting after " + TILES + " draws");
          draw(scene, surface);
        }
        assertEquals(TILES, draw(scene, surface), "every tile's water is drawn");
        assertFalse(scene.waterWaiting());
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  /// Draws the scene from above with every tile in view, and returns the water quads drawn.
  private static long draw(GlScene scene, FrameBuffer surface) {
    scene.stats.reset();
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    scene.draw(
        overhead(),
        new double[3],
        null,
        new float[3 * GlScene.MARKS],
        GlScene.SeeThrough.OFF,
        2f / SIZE,
        2f / SIZE);
    surface.issue(false, System.nanoTime());
    glFinish();
    return scene.stats.translucentQuads;
  }

  /// An orthographic view down onto the ground plane, wide enough to hold every tile. World x is
  /// clip x, world z is clip y and height is depth, so the frustum culls none of the tiles.
  private static float[] overhead() {
    float scale = 1f / (2 * TILES * TilePlan.TILE_BLOCKS);
    var m = new float[16];
    m[0] = scale;
    m[9] = scale;
    m[6] = scale;
    m[15] = 1;
    return m;
  }

  /// A tile at `ox` holding one translucent quad, flat across its first cell at height one half.
  private static TileMesh water(int ox) {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    int flags =
        VertexLayout.flags(VertexLayout.FLAG_UNTEXTURED | VertexLayout.FLAG_TRANSLUCENT, 0, 255);
    int[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
    for (var c : corners) {
      vertices
          .putShort((short) (c[0] * UNIT))
          .putShort((short) (UNIT / 2))
          .putShort((short) (c[1] * UNIT))
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) flags)
          .put((byte) 0)
          .put((byte) 0)
          .put((byte) 255)
          .put((byte) 128);
    }
    return new TileMesh("water:" + ox, 0, vertices.flip(), 1, 1, new Bounds(ox, 0, 0, 1));
  }
}
