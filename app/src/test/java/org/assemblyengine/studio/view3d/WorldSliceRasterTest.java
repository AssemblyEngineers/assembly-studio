package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.WorldPatch;
import org.junit.jupiter.api.Test;

class WorldSliceRasterTest {
  @Test
  void aLaterOpaqueQuadAtTheSameDepthSuppliesThePixel() {
    var patch = project(0, new Face(2, Color.RED), new Face(2, Color.BLACK));
    assertEquals(Color.BLACK.getRGB(), patch.image().getRGB(2, 5));
    assertEquals(2, patch.heights()[5 * patch.image().getWidth() + 2]);
  }

  @Test
  void onlyTheLastNearestTranslucentQuadBlendsOverOpaqueGround() {
    var patch =
        project(
            4,
            new Face(2, Color.BLACK),
            new Face(1, Color.RED),
            new Face(2, Color.BLUE),
            new Face(2, Color.GREEN),
            new Face(1, Color.RED));
    assertEquals(new Color(0, 160, 0).getRGB(), patch.image().getRGB(2, 5));
    assertEquals(2, patch.heights()[5 * patch.image().getWidth() + 2]);

    var opaqueAhead = project(1, new Face(2, Color.BLACK), new Face(1, Color.GREEN));
    assertEquals(Color.BLACK.getRGB(), opaqueAhead.image().getRGB(2, 5));
  }

  private record Face(int height, Color tint) {}

  private static WorldPatch project(int translucent, Face... faces) {
    var vertices =
        ByteBuffer.allocateDirect(faces.length * 4 * TileMesh.VERTEX_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < faces.length; i++) {
      int flags = TileMesh.UNTEXTURED;
      if (i >= faces.length - translucent) flags |= VertexLayout.FLAG_TRANSLUCENT;
      var face = faces[i];
      vertex(vertices, 2, 5, face, flags);
      vertex(vertices, 2, 6, face, flags);
      vertex(vertices, 3, 6, face, flags);
      vertex(vertices, 3, 5, face, flags);
    }
    vertices.flip();
    var mesh =
        new TileMesh("ground", 0, vertices, faces.length, translucent, new Bounds(0, 0, 1, 2));
    return WorldSlices.project(
        mesh, null, new WorldSlices.Cut(Mode.PLAN, 1, Color.GRAY.getRGB()), () -> false);
  }

  private static void vertex(ByteBuffer vertices, int x, int z, Face face, int flags) {
    vertices.putShort((short) (x * VertexLayout.UNITS));
    vertices.putShort((short) (face.height() * VertexLayout.UNITS));
    vertices.putShort((short) (z * VertexLayout.UNITS));
    vertices.putInt(0).putShort((short) flags);
    vertices.put((byte) face.tint().getRed());
    vertices.put((byte) face.tint().getGreen());
    vertices.put((byte) face.tint().getBlue());
    vertices.put((byte) 255);
  }
}
