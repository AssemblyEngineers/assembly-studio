package org.assemblyengine.studio.view3d;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/// Reads the vertices of layer meshes back, so a test can say which cells they box and how they are
/// colored without a GL context.
final class LayerMeshes {
  private LayerMeshes() {}

  /// One vertex, with x and z in blocks of the world and the tint as the shader reads it.
  record Vertex(double x, double y, double z, int mark, int red, int green, int blue) {}

  static List<Vertex> vertices(List<TileMesh> meshes) {
    var out = new ArrayList<Vertex>();
    for (var mesh : meshes) {
      var buffer = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
      int base = buffer.position();
      for (int v = 0; v < mesh.quadCount() * 4; v++) {
        int at = base + v * TileMesh.VERTEX_BYTES;
        int flags = buffer.getShort(at + 10) & 0xffff;
        out.add(
            new Vertex(
                mesh.bounds().ox() + buffer.getShort(at) / 64.0,
                buffer.getShort(at + 2) / 64.0,
                mesh.bounds().oz() + buffer.getShort(at + 4) / 64.0,
                VertexLayout.mark(flags),
                buffer.get(at + 12) & 0xff,
                buffer.get(at + 13) & 0xff,
                buffer.get(at + 14) & 0xff));
      }
    }
    return out;
  }

  static int quads(List<TileMesh> meshes) {
    return meshes.stream().mapToInt(TileMesh::quadCount).sum();
  }

  /// The smallest box around every vertex, as minX, minY, minZ, maxX, maxY, maxZ.
  static double[] extent(List<TileMesh> meshes) {
    var box =
        new double[] {
          Double.MAX_VALUE,
          Double.MAX_VALUE,
          Double.MAX_VALUE,
          -Double.MAX_VALUE,
          -Double.MAX_VALUE,
          -Double.MAX_VALUE
        };
    for (var v : vertices(meshes)) {
      box[0] = Math.min(box[0], v.x());
      box[1] = Math.min(box[1], v.y());
      box[2] = Math.min(box[2], v.z());
      box[3] = Math.max(box[3], v.x());
      box[4] = Math.max(box[4], v.y());
      box[5] = Math.max(box[5], v.z());
    }
    return box;
  }
}
