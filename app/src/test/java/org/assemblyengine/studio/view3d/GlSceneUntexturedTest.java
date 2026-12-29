package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;
import static org.lwjgl.opengl.GL11C.glFinish;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// A block with no model is tinted magenta, which the renderer shows as gray. Seen in perspective,
/// where the renderer divides by depth and may round a tint that all four corners share, every
/// pixel of such a face is still gray.
@EnabledOnOs(OS.MAC)
class GlSceneUntexturedTest {
  private static final int SIZE = 256;
  private static final int CELL = 64;
  private static final int ACROSS = 12;
  private static final List<TileMesh> NONE = List.of();

  @Test
  void aBlockWithNoModelIsNeverMagentaOnScreen() {
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        scene.warmUp();
        var image = render(scene, surface, floorAndWall());
        int shown = 0;
        int magenta = 0;
        for (int y = 0; y < SIZE; y++) {
          for (int x = 0; x < SIZE; x++) {
            int rgb = image.getRGB(x, y);
            int r = (rgb >> 16) & 0xff;
            int g = (rgb >> 8) & 0xff;
            int b = rgb & 0xff;
            if (g > 0) shown++;
            if (r > g || b > g) magenta++;
          }
        }
        assertTrue(shown > SIZE * SIZE / 4, context.description() + ": shown " + shown);
        assertEquals(0, magenta, context.description() + ": magenta pixels of " + shown);
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  private static BufferedImage render(GlScene scene, FrameBuffer surface, TileMesh mesh) {
    for (int i = 0; i < 4; i++)
      scene.sync(null, List.of(mesh), NONE, NONE, NONE, NONE, NONE, false);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    float[] marks = new float[3 * GlScene.MARKS];
    // The gray of a block with no model is the color of mark 10, here green.
    marks[3 * 10 + 1] = 1;
    scene.draw(
        perspective(), new double[3], null, marks, GlScene.SeeThrough.OFF, 2f / SIZE, 2f / SIZE);
    surface.issue(false, System.nanoTime());
    glFinish();
    var ready = surface.newest();
    assertNotNull(ready);
    var image = ready.newImage();
    surface.copy(ready, image);
    return image;
  }

  /// An eye at the origin looking along -z, with a 60 degree field of view.
  private static float[] perspective() {
    float near = 0.5f;
    float far = 200;
    var m = new float[16];
    m[0] = 1.732f;
    m[5] = 1.732f;
    m[10] = (far + near) / (near - far);
    m[11] = -1;
    m[14] = 2 * far * near / (near - far);
    return m;
  }

  /// A floor of blocks below the eye and a wall of them ahead, so faces are seen at many angles.
  private static TileMesh floorAndWall() {
    int quads = 2 * ACROSS * ACROSS;
    var vertices =
        ByteBuffer.allocateDirect(quads * VertexLayout.BYTES_PER_QUAD)
            .order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < ACROSS; i++) {
      for (int j = 0; j < ACROSS; j++) {
        int x = (i - ACROSS / 2) * CELL;
        int floor = -4 * CELL;
        int z = -(j + 3) * CELL;
        face(vertices, new int[] {x, floor, z}, new int[] {CELL, 0, 0}, new int[] {0, 0, -CELL});
        int y = floor + j * CELL;
        int wall = -(ACROSS + 3) * CELL;
        face(vertices, new int[] {x, y, wall}, new int[] {CELL, 0, 0}, new int[] {0, CELL, 0});
      }
    }
    return new TileMesh(
        "no-model", 0, vertices.flip(), quads, new Bounds(0, 0, -16, 16, -8, 8, -16, 0));
  }

  private static void face(ByteBuffer vertices, int[] corner, int[] along, int[] up) {
    int flags = VertexLayout.flags(VertexLayout.FLAG_UNTEXTURED | VertexLayout.FLAG_TINTED, 0, 255);
    for (int k = 0; k < 4; k++) {
      for (int axis = 0; axis < 3; axis++) {
        int at = corner[axis];
        if (k == 1 || k == 2) at += along[axis];
        if (k >= 2) at += up[axis];
        vertices.putShort((short) at);
      }
      vertices.putShort((short) 0).putShort((short) 0).putShort((short) flags);
      vertices.put((byte) (BlockModels.NO_MODEL >> 16)).put((byte) (BlockModels.NO_MODEL >> 8));
      vertices.put((byte) BlockModels.NO_MODEL).put((byte) 255);
    }
  }
}
