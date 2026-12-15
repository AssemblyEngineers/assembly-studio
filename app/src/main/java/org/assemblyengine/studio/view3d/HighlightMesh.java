package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;

/// Turns orthogonal cell runs into meshes in the layout of [VertexLayout].
///
/// A run is one box. Highlights expand each box to draw over the design tile, and carry the mark
/// the shader uses for their tint. A solid recording uses exact cell faces and ordinary shading.
/// Faces that are covered by adjoining runs are omitted.
///
/// Pure CPU work, which a caller runs off the event thread: an element can own a great many runs.
final class HighlightMesh {
  private HighlightMesh() {}

  /// The mark of a highlight quad. Marks 1 to 5 are the design's own.
  static final int SELECTED = 6;

  /// The mark of a quad of the plan or finding layers. Its tint says which color and how opaque:
  /// red is the index of the color in the mark colors, green the opacity and blue is 255 when the
  /// quad is hatched. See [Look#layer].
  static final int LAYER = 7;

  /// How far a box stands off its cells, in units of 1/64 block.
  private static final int MARGIN = 2;

  /// How a layer's boxes are drawn: the mark and tint every quad carries, and how far a box stands
  /// off its cells.
  record Look(int mark, int red, int green, int blue, int margin) {
    /// A box in a color of the mark colors, `swatch` counted from 1 as the renderer's are.
    static Look layer(int swatch, int opacity, boolean hatched, int margin) {
      return new Look(LAYER, swatch, opacity, hatched ? 255 : 0, margin);
    }
  }

  /// The selected element's own look: the selection color, translucent, close to its cells.
  static final Look SELECTION = new Look(SELECTED, 255, 255, 255, MARGIN);

  private static final int TILE = TilePlan.TILE_BLOCKS;

  /// The most runs one highlight draws, so an element that owns a whole site stays a bounded mesh.
  static final int MAX_RUNS = 200_000;

  private record Row(int y, int z) {}

  /// One mesh for each tile the runs lie in. `key` makes the mesh keys unique to this highlight.
  static List<TileMesh> build(String key, List<Run> runs) {
    return build(key, runs, SELECTION, MAX_RUNS);
  }

  /// Builds the exposed faces at the recorded cell boundaries, without highlight margins or
  /// transparency. Runs are clipped to tiles so long rows use the same origin as Engine tiles.
  static List<TileMesh> buildSolid(String key, List<Run> runs, int rgb) {
    var clipped = new ArrayList<Run>();
    for (var run : runs) {
      int first = Math.floorDiv(run.x(), TILE);
      int last = Math.floorDiv(run.lastX(), TILE);
      if (clipped.size() + (long) last - first + 1 > MAX_RUNS)
        throw new IllegalArgumentException("The recorded design has too many cell runs.");
      for (int tile = first; tile <= last; tile++) {
        int start = tile * TILE;
        clipped.add(run.clipped(start, start + TILE - 1));
      }
    }
    return build(key, clipped, new Look(0, rgb >> 16, (rgb >> 8) & 255, rgb & 255, 0), MAX_RUNS);
  }

  /// The same boxes in another look, for the layers that mark cells other than an element's. Runs
  /// past `maxRuns` are left out.
  static List<TileMesh> build(String key, List<Run> runs, Look look, int maxRuns) {
    var rows = new HashMap<Row, List<Run>>();
    for (Run run : runs)
      rows.computeIfAbsent(new Row(run.y(), run.z()), r -> new ArrayList<>()).add(run);
    for (var row : rows.values()) row.sort((a, b) -> Integer.compare(a.x(), b.x()));

    var byTile = new LinkedHashMap<Long, List<Run>>();
    int taken = 0;
    for (Run run : runs) {
      if (taken++ >= maxRuns) break;
      long tile = tileKey(Math.floorDiv(run.x(), TILE), Math.floorDiv(run.z(), TILE));
      byTile.computeIfAbsent(tile, t -> new ArrayList<>()).add(run);
    }
    var meshes = new ArrayList<TileMesh>();
    for (var tile : byTile.entrySet()) {
      var first = tile.getValue().getFirst();
      int tx = Math.floorDiv(first.x(), TILE);
      int tz = Math.floorDiv(first.z(), TILE);
      var mesh = tileMesh(key + ":" + tx + ":" + tz, tx, tz, tile.getValue(), rows, look);
      if (mesh != null) meshes.add(mesh);
    }
    return List.copyOf(meshes);
  }

  private static long tileKey(long tx, long tz) {
    return (tx << 32) ^ (tz & 0xffffffffL);
  }

  private static TileMesh tileMesh(
      String key, int tx, int tz, List<Run> runs, Map<Row, List<Run>> rows, Look look) {
    int margin = look.margin();
    var box = ByteBuffer.allocateDirect(runs.size() * 6 * VertexLayout.BYTES_PER_QUAD);
    box.order(ByteOrder.LITTLE_ENDIAN);
    int quads = 0;
    int low = Integer.MAX_VALUE;
    int high = Integer.MIN_VALUE;
    int originX = tx * VertexLayout.TILE_UNITS;
    int originZ = tz * VertexLayout.TILE_UNITS;
    for (Run run : runs) {
      int x0 = run.x() * VertexLayout.UNITS - originX - margin;
      int x1 = (run.x() + run.length()) * VertexLayout.UNITS - originX + margin;
      int y0 = run.y() * VertexLayout.UNITS - margin;
      int y1 = (run.y() + 1) * VertexLayout.UNITS + margin;
      int z0 = run.z() * VertexLayout.UNITS - originZ - margin;
      int z1 = (run.z() + 1) * VertexLayout.UNITS - originZ + margin;
      // A vertex that does not fit 16 bits cannot be drawn, as in a tile.
      if (y0 < Short.MIN_VALUE || y1 > Short.MAX_VALUE) continue;
      boolean above = covered(rows, run.y() + 1, run.z(), run.x(), run.lastX());
      boolean below = covered(rows, run.y() - 1, run.z(), run.x(), run.lastX());
      boolean north = covered(rows, run.y(), run.z() - 1, run.x(), run.lastX());
      boolean south = covered(rows, run.y(), run.z() + 1, run.x(), run.lastX());
      boolean west = covered(rows, run.y(), run.z(), run.x() - 1, run.x() - 1);
      boolean east = covered(rows, run.y(), run.z(), run.lastX() + 1, run.lastX() + 1);
      if (!above) quads += quad(box, look, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1);
      if (!below) quads += quad(box, look, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0);
      if (!north) quads += quad(box, look, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
      if (!south) quads += quad(box, look, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1);
      if (!west) quads += quad(box, look, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1);
      if (!east) quads += quad(box, look, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
      low = Math.min(low, y0);
      high = Math.max(high, y1);
    }
    if (quads == 0) return null;
    box.flip();
    var bounds =
        new Bounds(
            tx * TILE,
            tz * TILE,
            Math.floorDiv(low, VertexLayout.UNITS),
            -Math.floorDiv(-high, VertexLayout.UNITS));
    return new TileMesh(key, 0, box, quads, bounds);
  }

  /// Whether every cell of x from `from` through `to` in the row is in one of the element's runs.
  private static boolean covered(Map<Row, List<Run>> rows, int y, int z, int from, int to) {
    var row = rows.get(new Row(y, z));
    if (row == null) return false;
    int next = from;
    for (Run run : row) {
      if (run.lastX() < next) continue;
      if (run.x() > next) return false;
      next = run.lastX() + 1;
      if (next > to) return true;
    }
    return false;
  }

  private static int quad(ByteBuffer out, Look look, int... xyz) {
    boolean solid = look.mark() == 0;
    int kinds = VertexLayout.FLAG_UNTEXTURED | VertexLayout.FLAG_TINTED;
    if (solid) kinds |= VertexLayout.FLAG_SHADED;
    int flags = VertexLayout.flags(kinds, look.mark(), solid ? solidBrightness(xyz) : 255);
    for (int k = 0; k < 4; k++) {
      // Highlight faces are double-sided. Pickable cells need their face normals pointing out.
      int at = 3 * (solid ? 3 - k : k);
      out.putShort((short) xyz[at])
          .putShort((short) xyz[at + 1])
          .putShort((short) xyz[at + 2])
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) flags)
          .put((byte) look.red())
          .put((byte) look.green())
          .put((byte) look.blue())
          .put((byte) 0xff);
    }
    return 1;
  }

  private static int solidBrightness(int[] xyz) {
    long ax = xyz[6] - xyz[0], ay = xyz[7] - xyz[1], az = xyz[8] - xyz[2];
    long bx = xyz[3] - xyz[9], by = xyz[4] - xyz[10], bz = xyz[5] - xyz[11];
    return MeshBuilder.brightnessOfNormal(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx);
  }
}
