package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/// A small built-in scene, so the camera and the renderer can be checked before real tiles reach
/// the view: two tiles of ground with a stone base, a brick tower, a tinted column and one flat
/// colored block.
///
/// It goes through the same [SceneSource] a real scene does, so the view has no special case for it
/// and a real source replaces it. It never changes after it is built.
public final class TestScene implements SceneSource {
  // The atlas is a grid of square cells, each one texture.
  private static final int CELL = 16;
  private static final int GRID = 2;
  private static final int GRASS = 0;
  private static final int BRICK = 1;
  private static final int STONE = 2;
  private static final int LEAF = 3;

  // Light per face direction, as the shade value a vertex carries.
  private static final int SHADE_TOP = 255;
  private static final int SHADE_Z = 204;
  private static final int SHADE_X = 153;
  private static final int SHADE_BOTTOM = 102;

  private static final int QUAD_INTS = 24;

  // A voxel's position is its lowest corner in blocks, relative to the tile origin.
  private record Voxel(int x, int y, int z) {}

  private record Material(int cell, int flags, int tint) {}

  private final TextureAtlas atlas = buildAtlas();
  private final List<TileMesh> meshes;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

  public TestScene() {
    var west = new Tile(0, 0);
    west.fill(0, 0, 0, 12, 1, 12, new Material(GRASS, 0, 0));
    west.fill(2, 1, 2, 6, 3, 6, new Material(STONE, 0, 0));
    west.fill(8, 1, 8, 10, 7, 10, new Material(BRICK, 0, 0));
    west.fill(10, 1, 1, 11, 4, 2, new Material(LEAF, TileMesh.TINTED, 0xff4fa83a));
    west.fill(6, 1, 9, 7, 2, 10, new Material(0, TileMesh.UNTEXTURED, 0xffc03a3a));
    var east = new Tile(16, 0);
    east.fill(0, 0, 0, 12, 1, 12, new Material(GRASS, 0, 0));
    east.fill(4, 1, 4, 6, 5, 6, new Material(BRICK, 0, 0));
    meshes = List.of(west.mesh("test:0:0"), east.mesh("test:1:0"));
  }

  @Override
  public TextureAtlas atlas() {
    return atlas;
  }

  @Override
  public List<TileMesh> meshes() {
    return meshes;
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }

  @Override
  public void removeChangeListener(Runnable listener) {
    listeners.remove(listener);
  }

  /// The voxels of one tile, turned into the quads of their exposed faces.
  private static final class Tile {
    private final int originX;
    private final int originZ;
    private final java.util.Map<Voxel, Material> voxels = new java.util.HashMap<>();

    Tile(int originX, int originZ) {
      this.originX = originX;
      this.originZ = originZ;
    }

    void fill(int x0, int y0, int z0, int x1, int y1, int z1, Material material) {
      for (int x = x0; x < x1; x++)
        for (int y = y0; y < y1; y++)
          for (int z = z0; z < z1; z++) voxels.put(new Voxel(x, y, z), material);
    }

    TileMesh mesh(String key) {
      List<int[]> quads = new ArrayList<>();
      Set<Voxel> solid = new HashSet<>(voxels.keySet());
      int top = 0;
      for (var entry : voxels.entrySet()) {
        Voxel v = entry.getKey();
        top = Math.max(top, v.y() + 1);
        // Each face is drawn only when the block beside it is empty. A face is its four corners
        // as offsets from the voxel, and the shade of the direction it faces.
        face(quads, solid, v, 0, 1, 0, new int[] {0, 1, 0, 1, 1, 0, 1, 1, 1, 0, 1, 1}, SHADE_TOP);
        face(
            quads,
            solid,
            v,
            0,
            -1,
            0,
            new int[] {0, 0, 0, 0, 0, 1, 1, 0, 1, 1, 0, 0},
            SHADE_BOTTOM);
        face(quads, solid, v, 1, 0, 0, new int[] {1, 0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1}, SHADE_X);
        face(quads, solid, v, -1, 0, 0, new int[] {0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0}, SHADE_X);
        face(quads, solid, v, 0, 0, 1, new int[] {0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1}, SHADE_Z);
        face(quads, solid, v, 0, 0, -1, new int[] {0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, 0}, SHADE_Z);
      }
      return new TileMesh(
          key, 0, pack(quads), quads.size(), new Bounds(originX, originZ, 0, Math.max(top, 1)));
    }

    // A quad is stored as ints: the voxel, four corners as offsets from it, the texture edge each
    // corner takes (u then v, zero or one) and the shade. The texture runs along the face with
    // the image's top at the face's top, whichever way the face looks.
    private void face(
        List<int[]> quads,
        Set<Voxel> solid,
        Voxel v,
        int dx,
        int dy,
        int dz,
        int[] corners,
        int shade) {
      if (solid.contains(new Voxel(v.x() + dx, v.y() + dy, v.z() + dz))) return;
      int[] quad = new int[QUAD_INTS];
      quad[0] = v.x();
      quad[1] = v.y();
      quad[2] = v.z();
      System.arraycopy(corners, 0, quad, 3, 12);
      for (int corner = 0; corner < 4; corner++) {
        int cx = corners[corner * 3];
        int cy = corners[corner * 3 + 1];
        int cz = corners[corner * 3 + 2];
        quad[15 + corner * 2] = dy != 0 ? cx : dx != 0 ? cz : cx;
        quad[16 + corner * 2] = dy != 0 ? cz : 1 - cy;
      }
      quad[23] = shade;
      quads.add(quad);
    }

    private ByteBuffer pack(List<int[]> quads) {
      ByteBuffer buffer =
          ByteBuffer.allocateDirect(quads.size() * 4 * TileMesh.VERTEX_BYTES)
              .order(ByteOrder.LITTLE_ENDIAN);
      for (int[] quad : quads) {
        // Every quad is a face of one of these voxels.
        Material material =
            Objects.requireNonNull(voxels.get(new Voxel(quad[0], quad[1], quad[2])));
        int cellX = material.cell() % GRID;
        int cellY = material.cell() / GRID;
        int flags = material.flags() | TileMesh.SHADED | (quad[23] << 8);
        for (int corner = 0; corner < 4; corner++) {
          buffer.putShort((short) ((quad[3 + corner * 3] + quad[0]) * 64));
          buffer.putShort((short) ((quad[4 + corner * 3] + quad[1]) * 64));
          buffer.putShort((short) ((quad[5 + corner * 3] + quad[2]) * 64));
          buffer.putShort(unit(cellX, quad[15 + corner * 2]));
          buffer.putShort(unit(cellY, quad[16 + corner * 2]));
          buffer.putShort((short) flags);
          int tint = material.tint();
          buffer
              .put((byte) (tint >> 16))
              .put((byte) (tint >> 8))
              .put((byte) tint)
              .put((byte) (tint >>> 24));
        }
      }
      buffer.flip();
      return buffer;
    }

    // One edge of a cell in the atlas as an unsigned normalized 16-bit value, pulled in by a
    // quarter texel so nearest sampling never reads the neighboring cell.
    private static short unit(int cell, int edge) {
      double texel = 1.0 / (CELL * GRID);
      double value = (cell + edge) / (double) GRID;
      value += edge == 0 ? texel / 4 : -texel / 4;
      return (short) Math.round(value * 65535);
    }
  }

  private static TextureAtlas buildAtlas() {
    int size = CELL * GRID;
    ByteBuffer pixels = ByteBuffer.allocateDirect(size * size * 4);
    int[][] base = {
      {0x5c, 0x9e, 0x3f}, // grass
      {0xa8, 0x4b, 0x3a}, // brick
      {0x8a, 0x8d, 0x92}, // stone
      {0xe6, 0xe6, 0xe6} // leaf, white so a tint colors it
    };
    for (int y = 0; y < size; y++) {
      for (int x = 0; x < size; x++) {
        int cell = (y / CELL) * GRID + x / CELL;
        int px = x % CELL;
        int py = y % CELL;
        // A repeatable per-pixel variation, so a block reads as a textured face and not a flat one.
        int noise = ((px * 7 + py * 13 + cell * 5) % 5 - 2) * 6;
        if (cell == BRICK && (py % 4 == 0 || (px + (py / 4 % 2) * 4) % 8 == 0)) noise -= 40;
        for (int channel = 0; channel < 3; channel++) {
          pixels.put((byte) Math.max(0, Math.min(255, base[cell][channel] + noise)));
        }
        pixels.put((byte) 255);
      }
    }
    pixels.flip();
    return new TextureAtlas("test-scene", size, size, pixels);
  }
}
