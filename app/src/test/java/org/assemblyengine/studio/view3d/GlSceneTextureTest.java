package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_CULL_FACE;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_WIDTH;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glEnable;
import static org.lwjgl.opengl.GL11C.glFinish;
import static org.lwjgl.opengl.GL11C.glGetInteger;
import static org.lwjgl.opengl.GL11C.glGetTexLevelParameteri;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.MAC)
class GlSceneTextureTest {
  private static final int SIZE = 32;
  private static final int UNIT = VertexLayout.UNITS;
  private static final float[] IDENTITY = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
  private static final List<TileMesh> NO_MESHES = List.of();
  private static final String RED = "minecraft:block/red";
  private static final String GREEN = "minecraft:block/green";
  private static final String BLUE = "minecraft:block/blue";

  @TempDir Path temporary;

  @Test
  void warmupAndDrawingKeepTheAtlasSampleableAndPreserveFaceCoverage() {
    try (var context = GlContext.create()) {
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        scene.warmUp();
        int warmupTexture = glGetInteger(GL_TEXTURE_BINDING_2D);

        var mesh = overlappingFaces();
        var before = render(scene, surface, mesh, null);
        assertEquals(0xFF800000, before.getRGB(8, 16), "the flat face keeps its shade");
        assertEquals(0xFF000000, before.getRGB(20, 16), "an unsupplied texture samples black");
        assertNotEquals(0, warmupTexture, "warmup has an active sampler even without an atlas");
        assertEquals(
            1, glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH), context::description);

        var rgba = ByteBuffer.allocateDirect(8).putInt(0xFFFF0080).putInt(0xFFFFFF7F).flip();
        var after = render(scene, surface, mesh, new TextureAtlas("two-texels", 2, 1, rgba));
        assertEquals(0xFF800000, after.getRGB(8, 16), "uploading an atlas keeps the flat face");
        assertEquals(0xFF008000, after.getRGB(20, 16), "the opaque texel takes tint and shade");
        assertEquals(0xFF800000, after.getRGB(28, 16), "the cutout reveals the face behind it");
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  // A world loaded again reads the same archive anew, and places each texture in the order it is
  // first asked for.
  @Test
  void theAtlasOfAnotherReaderWithAsManyTexturesReplacesTheOneHeld() throws IOException {
    var archive = colors();
    var held = reader(archive, RED, BLUE);
    var next = reader(archive, BLUE, RED);
    drawsRedAfter(held, next, RED);
  }

  @Test
  void theAtlasOfAnotherReaderWithMoreTexturesIsNotTakenForTheOneHeldGrown() throws IOException {
    var archive = colors();
    // The one held settles its first row, where the next has another texture.
    var held = reader(archive, BLUE);
    var next = reader(archive, RED, GREEN, BLUE);
    drawsRedAfter(held, next, BLUE);
  }

  /// Draws `first` of the held atlas, and then the red texture of the next one.
  private void drawsRedAfter(AtlasBuilder held, AtlasBuilder next, String first) {
    try (var context = GlContext.create()) {
      var scene = new GlScene();
      var surface = new FrameBuffer();
      try {
        surface.resize(SIZE, SIZE);
        surface.bind();
        render(scene, surface, showing(held, first), held.atlas());
        var drawn = render(scene, surface, showing(next, RED), next.atlas()).getRGB(16, 16);
        assertEquals(0xFF800000, drawn, context::description);
      } finally {
        surface.release();
        scene.release();
      }
    }
  }

  private Path colors() throws IOException {
    var archive = temporary.resolve("colors.zip");
    TestTiles.archive(
        archive,
        Map.of(
            "assets/minecraft/textures/block/red.png", TestTiles.image(1, 1, 0xFFFF0000),
            "assets/minecraft/textures/block/green.png", TestTiles.image(1, 1, 0xFF00FF00),
            "assets/minecraft/textures/block/blue.png", TestTiles.image(1, 1, 0xFF0000FF)));
    return archive;
  }

  private static AtlasBuilder reader(Path archive, String... asked) throws IOException {
    var reader = new AtlasBuilder("sha256:colors", Optional.of(archive));
    reader.slots(List.of(asked));
    return reader;
  }

  /// A face across the picture that samples the middle of the texture's cell.
  private static TileMesh showing(AtlasBuilder reader, String texture) {
    var cell = reader.cellOf(reader.slots(List.of(texture))[0]);
    int grid = reader.side() / reader.cell();
    var vertices =
        ByteBuffer.allocateDirect(VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    face(vertices, -UNIT, 0, VertexLayout.FLAG_TINTED, 255, 255, 255);
    for (int corner = 0; corner < 4; corner++) {
      int at = corner * TileMesh.VERTEX_BYTES + 6;
      vertices.putShort(at, (short) ((2 * cell.column() + 1) * 0xffff / (2 * grid)));
      vertices.putShort(at + 2, (short) ((2 * cell.row() + 1) * 0xffff / (2 * grid)));
    }
    return new TileMesh("face", 0, vertices.flip(), 1, new Bounds(0, 0, -1, 1, -1, 1, -1, 1));
  }

  private static TileMesh overlappingFaces() {
    var vertices =
        ByteBuffer.allocateDirect(2 * VertexLayout.BYTES_PER_QUAD).order(ByteOrder.LITTLE_ENDIAN);
    face(vertices, -UNIT, UNIT / 2, VertexLayout.FLAG_UNTEXTURED, 255, 0, 0);
    face(vertices, 0, -UNIT / 2, VertexLayout.FLAG_TINTED, 0, 255, 255);
    return new TileMesh(
        "overlapping-faces", 0, vertices.flip(), 2, new Bounds(0, 0, -1, 1, -1, 1, -1, 1));
  }

  private static void face(ByteBuffer vertices, int left, int z, int kind, int r, int g, int b) {
    int flags = VertexLayout.flags(kind | VertexLayout.FLAG_SHADED, 0, 128);
    // Clockwise faces must still draw. Some tile faces are meant to be visible from both sides.
    for (int corner = 0; corner < 4; corner++) {
      boolean right = corner == 1 || corner == 2;
      vertices
          .putShort((short) (right ? UNIT : left))
          .putShort((short) (corner < 2 ? UNIT : -UNIT))
          .putShort((short) z)
          .putShort((short) (right ? 0xffff : 0))
          .putShort((short) 0)
          .putShort((short) flags)
          .put((byte) r)
          .put((byte) g)
          .put((byte) b)
          .put((byte) 255);
    }
  }

  private static BufferedImage render(
      GlScene scene, FrameBuffer surface, TileMesh mesh, TextureAtlas atlas) {
    scene.sync(atlas, List.of(mesh), NO_MESHES, NO_MESHES, NO_MESHES, NO_MESHES, NO_MESHES, true);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    glEnable(GL_CULL_FACE);
    // The old call passed the height 1 itself, which is the low edge of the region above level 0.
    scene.draw(
        IDENTITY,
        new double[3],
        CutRegion.above(0),
        new float[3 * GlScene.MARKS],
        GlScene.SeeThrough.OFF,
        0,
        0);
    surface.issue(false, System.nanoTime());
    glFinish();
    var ready = surface.newest();
    assertNotNull(ready);
    var image = ready.newImage();
    surface.copy(ready, image);
    return image;
  }
}
