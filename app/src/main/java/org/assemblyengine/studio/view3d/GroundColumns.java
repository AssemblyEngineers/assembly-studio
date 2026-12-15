package org.assemblyengine.studio.view3d;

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

/// Samples the center of each requested column. Only the worker reads vertices, and it visits each
/// matching mesh once even if many paths use it.
final class GroundColumns {
  private static final int UNIT = VertexLayout.UNITS;
  private static final int HALF = UNIT / 2;

  private GroundColumns() {}

  static Map<Column, OptionalLong> sample(
      Map<Column, Set<TileMesh>> requested, BooleanSupplier cancelled) {
    var tiles = new IdentityHashMap<TileMesh, TileColumns>();
    var tops = new HashMap<Column, Top>();
    requested.forEach((column, meshes) -> {
      var top = new Top();
      tops.put(column, top);
      for (var mesh : meshes) tiles.computeIfAbsent(mesh, TileColumns::new).include(column, top);
    });
    for (var tile : tiles.values()) if (!tile.read(cancelled)) return Map.of();
    var heights = new HashMap<Column, OptionalLong>();
    tops.forEach((column, top) -> heights.put(column, top.height()));
    return heights;
  }

  private static final class Top {
    private static final int NO_FACE = Integer.MIN_VALUE;
    int units = NO_FACE;

    OptionalLong height() {
      // The plane is in whole blocks. Rounding a slab would put the path off its face.
      if (units == NO_FACE || units % UNIT != 0) return OptionalLong.empty();
      return OptionalLong.of(units / UNIT);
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

    boolean read(BooleanSupplier cancelled) {
      var vertices = mesh.vertices();
      int stride = TileMesh.VERTEX_BYTES;
      for (int quad = 0; quad < mesh.quadCount(); quad++) {
        if ((quad & 255) == 0 && cancelled.getAsBoolean()) return false;
        int at = vertices.position() + quad * VertexLayout.BYTES_PER_QUAD;
        if (GroundFaces.couldBeGround(vertices, at, stride)) sampleFace(vertices, at);
      }
      return true;
    }

    private void sampleFace(ByteBuffer vertices, int at) {
      var face = FaceBounds.read(vertices, at);
      int y = vertices.getShort(at + 2);
      for (var row : rows.subMap(face.minZ(), true, face.maxZ(), true).entrySet()) {
        var samples = row.getValue().subMap(face.minX(), true, face.maxX(), true);
        samples.forEach((x, top) -> {
          if (y > top.units
              && GroundFaces.insideUpwardFace(vertices, at, TileMesh.VERTEX_BYTES, x, row.getKey()))
            top.units = y;
        });
      }
    }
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
  }
}
