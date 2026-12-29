package org.assemblyengine.studio.view3d;

import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.view3d.GroundPaths.Column;
import org.jspecify.annotations.Nullable;

/// Samples the center of each requested column. Only the worker reads vertices, and it visits each
/// matching mesh once even if many paths use it.
final class GroundColumns {
  private static final int UNIT = VertexLayout.UNITS;
  private static final int HALF = UNIT / 2;
  private static final int NO_FACE = Integer.MIN_VALUE;
  private static final int MAX_TEXTURE_SIDE = 64;

  record Heights(OptionalLong path, OptionalLong terrain) {
    static final Heights NONE = new Heights(OptionalLong.empty(), OptionalLong.empty());
  }

  private GroundColumns() {}

  static Map<Column, Heights> sample(
      Map<Column, Set<TileMesh>> requested,
      @Nullable TextureAtlas atlas,
      BooleanSupplier cancelled) {
    var tiles = new IdentityHashMap<TileMesh, TileColumns>();
    var tops = new HashMap<Column, Top>();
    requested.forEach((column, meshes) -> {
      var top = new Top();
      tops.put(column, top);
      for (var mesh : meshes) tiles.computeIfAbsent(mesh, TileColumns::new).include(column, top);
    });
    for (var tile : tiles.values()) if (!tile.read(atlas, cancelled)) return Map.of();
    var heights = new HashMap<Column, Heights>();
    tops.forEach((column, top) -> heights.put(column, top.heights()));
    return heights;
  }

  private static final class Top {
    int path = NO_FACE;
    int terrain = NO_FACE;

    Heights heights() {
      // The plane is in whole blocks. Rounding a slab would put the path off its face.
      return new Heights(height(path), height(terrain));
    }

    private static OptionalLong height(int units) {
      return units == NO_FACE || units % UNIT != 0
          ? OptionalLong.empty()
          : OptionalLong.of(units / UNIT);
    }
  }

  private static final class TileColumns {
    private final TileMesh mesh;
    // Ordered tile-local centers let a face visit just the samples it could cover.
    private final NavigableMap<Integer, NavigableMap<Integer, Top>> rows = new TreeMap<>();

    TileColumns(TileMesh mesh) {
      this.mesh = mesh;
    }

    void include(Column column, Top top) {
      var bounds = mesh.bounds();
      int x = Math.toIntExact(column.x() - bounds.ox()) * UNIT + HALF;
      int z = Math.toIntExact(column.z() - bounds.oz()) * UNIT + HALF;
      rows.computeIfAbsent(z, key -> new TreeMap<>()).put(x, top);
    }

    boolean read(@Nullable TextureAtlas atlas, BooleanSupplier cancelled) {
      var vertices = mesh.vertices();
      int stride = TileMesh.VERTEX_BYTES;
      int opaqueCount = mesh.quadCount() - mesh.translucentQuads();
      for (int quad = 0; quad < mesh.quadCount(); quad++) {
        if ((quad & 255) == 0 && cancelled.getAsBoolean()) return false;
        int at = vertices.position() + quad * VertexLayout.BYTES_PER_QUAD;
        if (GroundFaces.couldBeGround(vertices, at, stride))
          sampleFace(vertices, at, quad < opaqueCount, atlas);
      }
      return true;
    }

    private void sampleFace(
        ByteBuffer vertices, int at, boolean opaquePass, @Nullable TextureAtlas atlas) {
      var face = FaceBounds.read(vertices, at);
      int y = vertices.getShort(at + 2);
      boolean terrain = opaquePass && y % UNIT == 0 && face.blockAligned();
      for (var row : rows.subMap(face.minZ(), true, face.maxZ(), true).entrySet()) {
        var samples = row.getValue().subMap(face.minX(), true, face.maxX(), true);
        samples.forEach((x, top) -> sample(top, vertices, at, x, y, row.getKey(), terrain, atlas));
      }
    }
  }

  private static void sample(
      Top top,
      ByteBuffer vertices,
      int at,
      int x,
      int y,
      int z,
      boolean terrain,
      @Nullable TextureAtlas atlas) {
    boolean higherTerrain = terrain && y > top.terrain;
    if (y <= top.path && !higherTerrain) return;
    if (!GroundFaces.insideUpwardFace(vertices, at, TileMesh.VERTEX_BYTES, x, z)) return;
    top.path = Math.max(top.path, y);
    if (higherTerrain && coversBlock(vertices, at, x, z) && opaque(vertices, at, atlas))
      top.terrain = y;
  }

  private static boolean coversBlock(ByteBuffer vertices, int at, int x, int z) {
    int stride = TileMesh.VERTEX_BYTES;
    return GroundFaces.insideUpwardFace(vertices, at, stride, x - HALF, z - HALF)
        && GroundFaces.insideUpwardFace(vertices, at, stride, x - HALF, z + HALF)
        && GroundFaces.insideUpwardFace(vertices, at, stride, x + HALF, z - HALF)
        && GroundFaces.insideUpwardFace(vertices, at, stride, x + HALF, z + HALF);
  }

  private static boolean opaque(ByteBuffer vertices, int at, @Nullable TextureAtlas atlas) {
    if ((vertices.getShort(at + VertexLayout.OFFSET_FLAGS) & TileMesh.UNTEXTURED) != 0) return true;
    if (atlas == null) return false;
    var texels = textureBounds(vertices, at, atlas);
    int right = texels.x + texels.width, bottom = texels.y + texels.height;
    // Interpolation stays within these texels. A missing texel at the opaque pass's cutoff
    // leaves a hole, so a cutout texture is insufficient evidence of a solid top.
    if (texels.width >= MAX_TEXTURE_SIDE
        || texels.height >= MAX_TEXTURE_SIDE
        || bottom >= atlas.filled()) return false;
    var pixels = atlas.rgba();
    for (int y = texels.y; y <= bottom; y++)
      for (int x = texels.x; x <= right; x++)
        if (Byte.toUnsignedInt(pixels.get(pixels.position() + 4 * (y * atlas.width() + x) + 3))
            < 128) return false;
    return true;
  }

  private static Rectangle textureBounds(ByteBuffer vertices, int at, TextureAtlas atlas) {
    var texels = new Rectangle(0, 0, -1, -1);
    for (int corner = 0; corner < VertexLayout.VERTICES_PER_QUAD; corner++) {
      int uv = at + corner * TileMesh.VERTEX_BYTES + VertexLayout.OFFSET_UV;
      texels.add(
          texel(vertices.getShort(uv), atlas.width()),
          texel(vertices.getShort(uv + 2), atlas.height()));
    }
    return texels;
  }

  private static int texel(short coordinate, int size) {
    long uv = Short.toUnsignedInt(coordinate);
    return Math.min(size - 1, (int) (uv * size / 65535));
  }

  private record FaceBounds(int minX, int maxX, int minZ, int maxZ) {
    static FaceBounds read(ByteBuffer vertices, int at) {
      int minX = vertices.getShort(at), maxX = minX;
      int minZ = vertices.getShort(at + 4), maxZ = minZ;
      int stride = TileMesh.VERTEX_BYTES;
      for (int corner = 1; corner < VertexLayout.VERTICES_PER_QUAD; corner++) {
        int x = vertices.getShort(at + corner * stride);
        int z = vertices.getShort(at + corner * stride + 4);
        minX = Math.min(minX, x);
        maxX = Math.max(maxX, x);
        minZ = Math.min(minZ, z);
        maxZ = Math.max(maxZ, z);
      }
      return new FaceBounds(minX, maxX, minZ, maxZ);
    }

    boolean blockAligned() {
      return maxX - minX == UNIT && maxZ - minZ == UNIT && minX % UNIT == 0 && minZ % UNIT == 0;
    }
  }
}
