package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/// Tiles of whole blocks whose faces have the corners and the order the scene tiles contract gives
/// them, so a pick is tested against what the engine sends.
final class PickMeshes {
  private PickMeshes() {}

  // Corners of each face as 0 for the low side and 1 for the high side of x, y and z: down, up,
  // north, south, west, east, each counterclockwise seen from outside.
  private static final int[][] FACES = {
    {0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0, 1},
    {0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0},
    {1, 1, 0, 1, 0, 0, 0, 0, 0, 0, 1, 0},
    {0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1, 1},
    {0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1},
    {1, 1, 1, 1, 0, 1, 1, 0, 0, 1, 1, 0}
  };

  /// A box of a tile in sixty-fourths of a block, from its low corner to its high corner, with x
  /// and z relative to the tile.
  record Box(int x0, int y0, int z0, int x1, int y1, int z1, int rgb) {
    /// A whole block at a cell of the tile.
    static Box block(int x, int y, int z, int rgb) {
      return new Box(x * 64, y * 64, z * 64, x * 64 + 64, y * 64 + 64, z * 64 + 64, rgb);
    }
  }

  /// One tile with all six faces of every box.
  static TileMesh tile(String key, int originX, int originZ, List<Box> boxes) {
    var quads = new ArrayList<int[]>();
    int minY = Integer.MAX_VALUE;
    int maxY = Integer.MIN_VALUE;
    for (var box : boxes) {
      minY = Math.min(minY, Math.floorDiv(box.y0, 64));
      maxY = Math.max(maxY, Math.floorDiv(box.y1 - 1, 64));
      for (var face : FACES) {
        var quad = new int[13];
        for (int corner = 0; corner < 4; corner++) {
          quad[corner * 3] = face[corner * 3] == 0 ? box.x0 : box.x1;
          quad[corner * 3 + 1] = face[corner * 3 + 1] == 0 ? box.y0 : box.y1;
          quad[corner * 3 + 2] = face[corner * 3 + 2] == 0 ? box.z0 : box.z1;
        }
        quad[12] = box.rgb;
        quads.add(quad);
      }
    }
    var vertices =
        ByteBuffer.allocateDirect(quads.size() * 4 * TileMesh.VERTEX_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
    for (var quad : quads)
      for (int corner = 0; corner < 4; corner++) {
        vertices
            .putShort((short) quad[corner * 3])
            .putShort((short) quad[corner * 3 + 1])
            .putShort((short) quad[corner * 3 + 2]);
        vertices.putInt(0).putShort((short) (TileMesh.UNTEXTURED | TileMesh.TINTED));
        int rgb = quad[12];
        vertices.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 255);
      }
    vertices.flip();
    return new TileMesh(key, 0, vertices, quads.size(), new Bounds(originX, originZ, minY, maxY));
  }

  /// The same tile with the corners of every face in the opposite order, as a model whose `from` is
  /// past its `to` has them.
  static TileMesh reversed(TileMesh mesh) {
    int stride = TileMesh.VERTEX_BYTES;
    var from = mesh.vertices();
    var to =
        ByteBuffer.allocateDirect(mesh.quadCount() * 4 * stride).order(ByteOrder.LITTLE_ENDIAN);
    for (int quad = 0; quad < mesh.quadCount(); quad++)
      for (int corner = 3; corner >= 0; corner--)
        for (int at = 0; at < stride; at++)
          to.put(from.get(from.position() + (quad * 4 + corner) * stride + at));
    to.flip();
    return new TileMesh(mesh.key(), mesh.detail(), to, mesh.quadCount(), mesh.bounds());
  }

  /// A scene of the given tiles, with the built-in scene's atlas.
  static SceneSource scene(List<TileMesh> meshes) {
    var atlas = new TestScene().atlas();
    return new SceneSource() {
      @Override
      public TextureAtlas atlas() {
        return atlas;
      }

      @Override
      public List<TileMesh> meshes() {
        return meshes;
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }
}
