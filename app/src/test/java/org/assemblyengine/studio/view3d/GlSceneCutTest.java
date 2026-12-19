package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;
import static org.lwjgl.opengl.GL11C.glFinish;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/// What the renderer leaves out under a cut region, and that picking leaves out the same faces.
@EnabledOnOs(OS.MAC)
class GlSceneCutTest {
  private static final int SIZE = 64;
  private static final int UNIT = VertexLayout.UNITS;
  private static final List<TileMesh> NONE = List.of();

  /// The outward normals of the six faces of cell (0, 0, 0), each with the two edges whose cross
  /// product is the normal, so a quad wound along them faces out.
  private static final double[][] FACES = {
    {1, 0, 0, 0, 1, 0, 0, 0, 1},
    {-1, 0, 0, 0, 0, 1, 0, 1, 0},
    {0, 1, 0, 0, 0, 1, 1, 0, 0},
    {0, -1, 0, 1, 0, 0, 0, 0, 1},
    {0, 0, 1, 1, 0, 0, 0, 1, 0},
    {0, 0, -1, 0, 1, 0, 1, 0, 0}
  };

  private static List<CutRegion> regions() {
    return List.of(
        CutRegion.above(-1),
        CutRegion.above(0),
        CutRegion.over(0, 0, 0, 0, 0),
        CutRegion.over(1, 3, 0, 1, 3),
        CutRegion.section(CutRegion.Face.MIN_Z, 0),
        CutRegion.section(CutRegion.Face.MAX_X, 0),
        CutRegion.section(CutRegion.Face.MIN_X, 1),
        new CutRegion(
            CutRegion.OPEN_LOW,
            CutRegion.OPEN_HIGH,
            0,
            0,
            CutRegion.OPEN_LOW,
            CutRegion.OPEN_HIGH,
            CutRegion.Face.MAX_Y));
  }

  @Test
  void anAnnotationPinIsCutByWhereItIsAsTheCutawayAlwaysCutIt() {
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        scene.warmUp();
        var identity = new float[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        // The pin's four corners are one anchor at height one half, spread by pixel offsets.
        assertTrue(drawn(scene, surface, NONE, List.of(pin()), null, identity) > 0, "no cut");
        assertEquals(
            0,
            drawn(scene, surface, NONE, List.of(pin()), CutRegion.above(-1), identity),
            "the pin is above the cut level");
        assertTrue(
            drawn(scene, surface, NONE, List.of(pin()), CutRegion.above(5), identity) > 0,
            "the pin is below the cut level");
        assertTrue(
            drawn(scene, surface, NONE, List.of(pin()), CutRegion.over(5, 6, 0, 5, 6), identity)
                > 0,
            "a region beside the pin leaves it");
        assertEquals(
            0,
            drawn(scene, surface, NONE, List.of(pin()), CutRegion.over(-1, 1, 0, -1, 1), identity),
            "a region over the pin cuts it");
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  @Test
  void theRendererAndThePickLeaveOutTheSameFacesFromBothSides() {
    try (var context = GlContext.create()) {
      assertNotNull(context.description());
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        scene.warmUp();
        var disagreements = new ArrayList<String>();
        for (var region : regions())
          for (var face : FACES)
            for (int side : new int[] {-1, 1}) {
              var mesh = face(face);
              double[] normal = {face[0], face[1], face[2]};
              // Looking along the inward normal sees the face from outside, the other way from
              // behind.
              double[] look = {-side * normal[0], -side * normal[1], -side * normal[2]};
              int pixels = drawn(scene, surface, List.of(mesh), NONE, region, view(look));
              var ray =
                  new Ray(
                      new double[] {0.5 - 5 * look[0], 0.5 - 5 * look[1], 0.5 - 5 * look[2]}, look);
              boolean picked = WorldCellPick.pick(ray, region, List.of(mesh)) != null;
              boolean hidden =
                  region.hidesSurface(
                      centre(face)[0],
                      centre(face)[1],
                      centre(face)[2],
                      normal[0],
                      normal[1],
                      normal[2]);
              String where =
                  region.describe()
                      + " face "
                      + java.util.Arrays.toString(normal)
                      + " side "
                      + side;
              if ((pixels > 0) == hidden)
                disagreements.add("drawn " + pixels + " but hidden=" + hidden + ": " + where);
              if (picked == hidden)
                disagreements.add("picked=" + picked + " but hidden=" + hidden + ": " + where);
            }
        assertEquals(List.of(), disagreements);
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  private static double[] centre(double[] face) {
    // The face of cell (0, 0, 0) is on the plane 1 for a positive normal and 0 for a negative one.
    double[] c = {0.5, 0.5, 0.5};
    for (int axis = 0; axis < 3; axis++) if (face[axis] != 0) c[axis] = face[axis] > 0 ? 1 : 0;
    return c;
  }

  /// An orthographic view along `d`, through the middle of the cell, wound as a real projection is:
  /// the right, up and view directions give a right-handed frame toward the eye.
  private static float[] view(double[] d) {
    double[] up = Math.abs(d[1]) > 0.5 ? new double[] {0, 0, 1} : new double[] {0, 1, 0};
    double[] right = {
      d[1] * up[2] - d[2] * up[1], d[2] * up[0] - d[0] * up[2], d[0] * up[1] - d[1] * up[0]
    };
    double scale = 1.5;
    var m = new float[16];
    for (int axis = 0; axis < 3; axis++) {
      m[axis * 4] = (float) (right[axis] * scale);
      m[axis * 4 + 1] = (float) (up[axis] * scale);
      m[axis * 4 + 2] = (float) (d[axis] * 0.25);
    }
    m[15] = 1;
    for (int row = 0; row < 3; row++) {
      double dot = 0;
      for (int axis = 0; axis < 3; axis++) dot += m[axis * 4 + row] * 0.5;
      m[12 + row] = (float) -dot;
    }
    return m;
  }

  private static TileMesh face(double[] face) {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    int flags = VertexLayout.flags(VertexLayout.FLAG_UNTEXTURED, 0, 255);
    double[] origin = {0, 0, 0};
    for (int axis = 0; axis < 3; axis++) if (face[axis] > 0) origin[axis] = 1;
    double[] e1 = {face[3], face[4], face[5]};
    double[] e2 = {face[6], face[7], face[8]};
    double[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
    for (var c : corners) {
      vertices
          .putShort((short) Math.round((origin[0] + c[0] * e1[0] + c[1] * e2[0]) * UNIT))
          .putShort((short) Math.round((origin[1] + c[0] * e1[1] + c[1] * e2[1]) * UNIT))
          .putShort((short) Math.round((origin[2] + c[0] * e1[2] + c[1] * e2[2]) * UNIT))
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) flags)
          .put((byte) 255)
          .put((byte) 0)
          .put((byte) 0)
          .put((byte) 255);
    }
    return new TileMesh("world", 0, vertices.flip(), 1, new Bounds(0, 0, 0, 0, 0, 1, 0, 1));
  }

  /// An annotation pin as the annotation layer builds it: four corners on one anchor, offset in
  /// pixels.
  private static TileMesh pin() {
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    int[][] offsets = {{0, -12}, {-12, 0}, {0, 12}, {12, 0}};
    int flags =
        VertexLayout.flags(
            VertexLayout.FLAG_UNTEXTURED | VertexLayout.FLAG_TINTED, HighlightMesh.LAYER, 255);
    for (var offset : offsets) {
      vertices
          .putShort((short) 0)
          .putShort((short) (UNIT / 2))
          .putShort((short) 0)
          .putShort((short) (offset[0] + 32768))
          .putShort((short) (offset[1] + 32768))
          .putShort((short) flags)
          .put((byte) MarkStyle.ANNOTATION)
          .put((byte) 255)
          .put((byte) 0)
          .put((byte) 255);
    }
    return new TileMesh(
        "annotation:0:0:0", 0, vertices.flip(), 1, new Bounds(0, 0, 0, 1, -1, 1, -1, 1));
  }

  /// How many pixels differ from the clear color after drawing.
  private static int drawn(
      GlScene scene,
      FrameBuffer surface,
      List<TileMesh> world,
      List<TileMesh> notes,
      CutRegion cut,
      float[] matrix) {
    for (int i = 0; i < 4; i++) scene.sync(null, world, NONE, NONE, NONE, NONE, notes, false);
    glClearColor(0, 0, 1, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    float[] marks = new float[3 * GlScene.MARKS];
    for (int i = 0; i < marks.length; i += 3) marks[i] = 1;
    scene.draw(matrix, new double[3], cut, marks, GlScene.SeeThrough.OFF, 2f / SIZE, 2f / SIZE);
    surface.issue(false, System.nanoTime());
    glFinish();
    var ready = surface.newest();
    assertNotNull(ready);
    var image = ready.newImage();
    surface.copy(ready, image);
    int background = image.getRGB(0, 0);
    int count = 0;
    for (int y = 0; y < SIZE; y++)
      for (int x = 0; x < SIZE; x++) if (image.getRGB(x, y) != background) count++;
    return count;
  }
}
