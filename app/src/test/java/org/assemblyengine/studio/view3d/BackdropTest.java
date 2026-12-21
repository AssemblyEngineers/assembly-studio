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
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// The canvas behind the scene: lifted toward the glow color a little below the middle, the canvas
/// color at the corners, flat when the two are equal, and absent when there is no scene to sit
/// behind, so an empty frame stays one color.
@EnabledOnOs(OS.MAC)
class BackdropTest {
  private static final int WIDTH = 96;
  private static final int HEIGHT = 64;
  private static final List<TileMesh> NONE = List.of();
  // Synthetic colors, in whole levels so the canvas is exact in an 8-bit frame.
  private static final int CANVAS = 20;
  private static final int GLOW = 40;
  private static final float[] IDENTITY = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

  @Test
  void theCanvasLiftsBelowTheMiddleAndMeetsTheCanvasColorAtTheCorners() {
    var frame = render(List.of(farCell()), GLOW);
    int canvas = gray(CANVAS);
    assertEquals(canvas, rgb(frame, 0, 0), "top left corner");
    assertEquals(canvas, rgb(frame, WIDTH - 1, 0), "top right corner");
    assertEquals(canvas, rgb(frame, 0, HEIGHT - 1), "bottom left corner");
    assertEquals(canvas, rgb(frame, WIDTH - 1, HEIGHT - 1), "bottom right corner");
    // The pool's center, Backdrop.BELOW_MIDDLE clip units under the middle of the view.
    int centerRow = Math.round(HEIGHT / 2f * (1 + Backdrop.BELOW_MIDDLE));
    int center = (rgb(frame, WIDTH / 2, centerRow) >> 8) & 0xff;
    assertTrue(Math.abs(center - GLOW) <= 1, "the pool's center is the glow color: " + center);
    int top = (rgb(frame, WIDTH / 2, 0) >> 8) & 0xff;
    assertTrue(top > CANVAS && top < center, "the lift falls off toward the edge: " + top);
  }

  @Test
  void aGlowEqualToTheCanvasLeavesItFlat() {
    // High contrast gives the glow the canvas color, so the canvas must stay exactly flat.
    var frame = render(List.of(farCell()), CANVAS);
    assertEquals(1, colors(frame), "one color");
    assertEquals(gray(CANVAS), rgb(frame, WIDTH / 2, HEIGHT / 2));
  }

  @Test
  void anEmptySceneKeepsTheFlatCanvas() {
    // A frame with nothing drawn must stay one color, so a capture can tell it from a drawn one.
    var frame = render(NONE, GLOW);
    assertEquals(1, colors(frame), "one color");
    assertEquals(gray(CANVAS), rgb(frame, WIDTH / 2, HEIGHT / 2));
  }

  /// Draws one frame as the render thread does: cleared to the canvas color, with the glow in the
  /// marks and the canvas on the stage. The grid is off so only the backdrop is under test.
  private static BufferedImage render(List<TileMesh> world, int glow) {
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(WIDTH, HEIGHT);
        surface.bind();
        for (int i = 0; i < 4; i++) scene.sync(null, world, NONE, NONE, NONE, NONE, NONE, false);
        float canvas = CANVAS / 255f;
        glClearColor(canvas, canvas, canvas, 1);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        float[] marks = new float[3 * GlScene.MARKS];
        for (int i = 0; i < 3; i++) marks[3 * MarkStyle.GLOW + i] = glow / 255f;
        var stage =
            new GlScene.Stage(new float[] {canvas, canvas, canvas}, new double[3], 10, false);
        scene.draw(
            IDENTITY,
            new double[3],
            null,
            marks,
            GlScene.SeeThrough.OFF,
            2f / WIDTH,
            2f / HEIGHT,
            stage);
        surface.issue(false, System.nanoTime());
        glFinish();
        var ready = surface.newest();
        assertNotNull(ready);
        var image = ready.newImage();
        surface.copy(ready, image);
        return image;
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  private static int gray(int level) {
    return (level << 16) | (level << 8) | level;
  }

  private static int rgb(BufferedImage image, int x, int y) {
    return image.getRGB(x, y) & 0xffffff;
  }

  private static int colors(BufferedImage image) {
    return (int)
        IntStream.range(0, WIDTH * HEIGHT)
            .map(i -> rgb(image, i % WIDTH, i / WIDTH))
            .distinct()
            .count();
  }

  /// One face of a cell far outside the view, so the scene is not empty but draws nothing over the
  /// backdrop.
  private static TileMesh farCell() {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    int flags = VertexLayout.flags(VertexLayout.FLAG_UNTEXTURED, 0, 255);
    int[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
    for (var c : corners) {
      vertices
          .putShort((short) (c[0] * VertexLayout.UNITS))
          .putShort((short) VertexLayout.UNITS)
          .putShort((short) (c[1] * VertexLayout.UNITS))
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) flags)
          .put((byte) 255)
          .put((byte) 0)
          .put((byte) 0)
          .put((byte) 255);
    }
    int x = 1000;
    return new TileMesh(
        "world", 0, vertices.flip(), 1, new Bounds(x, x, 0, 1, x, x + 1L, x, x + 1L));
  }
}
