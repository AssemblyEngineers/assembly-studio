package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;
import static org.lwjgl.opengl.GL11C.glFinish;

import java.util.List;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// A selection's see-through box shows each pixel through one face, the one nearest the eye, so the
/// top reads at its own opacity and not doubled by the bottom face behind it.
@EnabledOnOs(OS.MAC)
class GlSceneSelectionFillTest {
  private static final int SIZE = 32;
  private static final List<TileMesh> NONE = List.of();
  // Channels can differ from the exact blend by a level or two in the driver's rounding.
  private static final int ROUNDING = 3;

  @Test
  void theNearFaceAloneTintsThePixel() {
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        scene.warmUp();
        var box = new Span(new Point(0, 0, 0), new Point(3, 0, 3));
        var fill =
            HighlightMesh.fill(
                "fill",
                box,
                MarkStyle.SELECTION,
                SelectionFill.TOP_OPACITY,
                SelectionFill.SIDE_OPACITY);
        for (int i = 0; i < 4; i++) scene.sync(null, NONE, NONE, NONE, fill, NONE, NONE, false);
        double[] middle = {2, 0.5, 2};

        int above = centre(scene, surface, new double[] {0, -1, 0}, middle, 50);
        assertEquals(SelectionFill.TOP_OPACITY, above, ROUNDING, "seen from above: the top");
        int below = centre(scene, surface, new double[] {0, 1, 0}, middle, -50);
        assertEquals(SelectionFill.SIDE_OPACITY, below, ROUNDING, "seen from below: the bottom");
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  /// The red level of the middle pixel over a black canvas, with the selection color white, after a
  /// view along `d` from an eye `height` blocks up.
  private static int centre(
      GlScene scene, FrameBuffer surface, double[] d, double[] middle, double height) {
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    float[] marks = new float[3 * GlScene.MARKS];
    // The colors are by mark, from mark 0, which is not used.
    int selection = 3 * MarkStyle.SELECTION;
    marks[selection] = marks[selection + 1] = marks[selection + 2] = 1;
    double[] eye = {middle[0], height, middle[2]};
    scene.draw(
        view(d, middle, 0.25), eye, null, marks, GlScene.SeeThrough.OFF, 2f / SIZE, 2f / SIZE);
    surface.issue(false, System.nanoTime());
    glFinish();
    var ready = surface.newest();
    assertNotNull(ready);
    var image = ready.newImage();
    surface.copy(ready, image);
    return (image.getRGB(SIZE / 2, SIZE / 2) >> 16) & 0xff;
  }

  /// An orthographic view along `d` through `middle`, as GlSceneCutTest builds one. `scale` is clip
  /// units per block.
  private static float[] view(double[] d, double[] middle, double scale) {
    double[] up = Math.abs(d[1]) > 0.5 ? new double[] {0, 0, 1} : new double[] {0, 1, 0};
    double[] right = {
      d[1] * up[2] - d[2] * up[1], d[2] * up[0] - d[0] * up[2], d[0] * up[1] - d[1] * up[0]
    };
    var m = new float[16];
    for (int axis = 0; axis < 3; axis++) {
      m[axis * 4] = (float) (right[axis] * scale);
      m[axis * 4 + 1] = (float) (up[axis] * scale);
      m[axis * 4 + 2] = (float) (d[axis] * 0.25);
    }
    m[15] = 1;
    for (int row = 0; row < 3; row++) {
      double dot = 0;
      for (int axis = 0; axis < 3; axis++) dot += m[axis * 4 + row] * middle[axis];
      m[12 + row] = (float) -dot;
    }
    return m;
  }
}
