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

  /// Where the cell under test sits and how big a block is on screen, in clip units. Large
  /// coordinates are where a float world position stops resolving a pixel: at 20000 a float step is
  /// 1/512 of a block, so a walking pixel (1/1024 block, scale 32) is finer than it, and at 600000
  /// the step is 1/16 of a block, finer than an orbit pixel (scale 0.25 is 1/8 block).
  private record Placement(int x, int z, double scale) {}

  private static final List<Placement> PLACEMENTS =
      List.of(
          new Placement(0, 0, 1.5),
          new Placement(20000, 20000, 1.5),
          new Placement(20000, 20000, 32),
          new Placement(-20000, -20000, 32),
          new Placement(600000, 600000, 0.25),
          new Placement(600000, 600000, 1.5));

  private static List<CutRegion> regions(int x, int z) {
    return List.of(
        CutRegion.above(-1),
        CutRegion.above(0),
        CutRegion.over(x, x, 0, z, z),
        CutRegion.over(x + 1, x + 3, 0, z + 1, z + 3),
        CutRegion.section(CutRegion.Face.MIN_Z, z),
        CutRegion.section(CutRegion.Face.MAX_X, x),
        CutRegion.section(CutRegion.Face.MIN_X, x + 1),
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
        for (var at : PLACEMENTS)
          for (var region : regions(at.x(), at.z()))
            for (var face : FACES)
              for (int side : new int[] {-1, 1}) {
                var mesh = face(face, at.x(), at.z());
                double[] normal = {face[0], face[1], face[2]};
                // Looking along the inward normal sees the face from outside, the other way from
                // behind.
                double[] look = {-side * normal[0], -side * normal[1], -side * normal[2]};
                double[] middle = {at.x() + 0.5, 0.5, at.z() + 0.5};
                int pixels =
                    drawn(
                        scene,
                        surface,
                        List.of(mesh),
                        NONE,
                        region,
                        view(look, middle, at.scale()));
                var ray =
                    new Ray(
                        new double[] {
                          middle[0] - 5 * look[0], middle[1] - 5 * look[1], middle[2] - 5 * look[2]
                        },
                        look);
                boolean picked = WorldCellPick.pick(ray, region, List.of(mesh)) != null;
                double[] on = centre(face, at.x(), at.z());
                boolean hidden =
                    region.hidesSurface(on[0], on[1], on[2], normal[0], normal[1], normal[2]);
                String where =
                    at
                        + " "
                        + region.describe()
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

  private static double[] centre(double[] face, int x, int z) {
    // The face of the cell at (x, 0, z) is on its far plane for a positive normal and its near one
    // for a negative one.
    double[] cell = {x, 0, z};
    double[] c = {x + 0.5, 0.5, z + 0.5};
    for (int axis = 0; axis < 3; axis++)
      if (face[axis] != 0) c[axis] = cell[axis] + (face[axis] > 0 ? 1 : 0);
    return c;
  }

  /// An orthographic view along `d`, through `middle`, wound as a real projection is: the right, up
  /// and view directions give a right-handed frame toward the eye. `scale` is clip units per block.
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

  /// The face of the cell at world (x, 0, z), in a tile whose origin is that cell's corner, as the
  /// mesher builds one: vertices are local to the tile.
  private static TileMesh face(double[] face, int x, int z) {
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
    // The frustum test reads maxY as the top of the geometry, so a face that reaches y 1 says so.
    return new TileMesh(
        "world", 0, vertices.flip(), 1, new Bounds(x, z, 0, 1, x, x + 1L, z, z + 1L));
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
    // The clear color itself: a corner pixel would be the face when a face fills the picture.
    int background = 0xFF0000FF;
    int count = 0;
    for (int y = 0; y < SIZE; y++)
      for (int x = 0; x < SIZE; x++) if (image.getRGB(x, y) != background) count++;
    return count;
  }
}
