package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

/// The boxes that mark the cells of the selected element, as meshes in the layout of [VertexLayout]
/// so the renderer draws them with the same shader as a tile.
///
/// A run is one box, a little larger than its cells so its faces lie over the faces of the design
/// tile and not in them. The faces between two runs that touch are left out, so a solid block of
/// cells is one shell and not a lattice. Every quad carries [#SELECTED], the mark the shader draws
/// as a translucent tint in the selection color.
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

  private static @Nullable TileMesh tileMesh(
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

  /// The tint alpha of a quad drawn from both sides, which every quad but a see-through box's is.
  private static final int BOTH_SIDES = 255;

  /// The tint alpha that names which way a face of a see-through box looks out, for the shader,
  /// which draws such a face only from outside. See the face normals in [GlScene].
  static final int FACE_UP = 1;

  static final int FACE_DOWN = 2;
  static final int FACE_NORTH = 3;
  static final int FACE_SOUTH = 4;
  static final int FACE_WEST = 5;
  static final int FACE_EAST = 6;

  // A see-through box keeps to the rows whose vertices fit 16 bits with its margin: (510 + 1) * 64
  // plus the margin is the highest that does, and -511 * 64 less it the lowest.
  private static final long FILL_LOW_Y = -511;
  private static final long FILL_HIGH_Y = 510;

  /// The most tiles one see-through box spans. A box wider than this covers most of a site, and a
  /// tint over all of the view says nothing about the selection.
  static final int MAX_FILL_TILES = 256;

  /// One box drawn as a see-through solid in the selection color, `top` the opacity of its top face
  /// and `side` that of the others, each from 0 to 255. A face is drawn only from outside, so the
  /// near faces show once and the far ones are not seen through them. The box is cut at tile edges
  /// with no face there, so it is one shell. Empty when the box spans more than [#MAX_FILL_TILES]
  /// tiles or no row a vertex can reach.
  static List<TileMesh> fill(String key, Span box, int swatch, int top, int side) {
    var whole =
        new Span(
            new Point(
                Math.min(box.min().x(), box.max().x()),
                Math.max(FILL_LOW_Y, Math.min(box.min().y(), box.max().y())),
                Math.min(box.min().z(), box.max().z())),
            new Point(
                Math.max(box.min().x(), box.max().x()),
                Math.min(FILL_HIGH_Y, Math.max(box.min().y(), box.max().y())),
                Math.max(box.min().z(), box.max().z())));
    var min = whole.min();
    var max = whole.max();
    if (min.y() > max.y()) return List.of();
    long tx0 = Math.floorDiv(min.x(), TILE);
    long tx1 = Math.floorDiv(max.x(), TILE);
    long tz0 = Math.floorDiv(min.z(), TILE);
    long tz1 = Math.floorDiv(max.z(), TILE);
    if ((tx1 - tx0 + 1) * (tz1 - tz0 + 1) > MAX_FILL_TILES) return List.of();
    var faces =
        new FillFaces(
            Look.layer(swatch, top, false, MARGIN), Look.layer(swatch, side, false, MARGIN));
    var meshes = new ArrayList<TileMesh>();
    for (long tx = tx0; tx <= tx1; tx++)
      for (long tz = tz0; tz <= tz1; tz++) {
        var part =
            new Span(
                new Point(Math.max(min.x(), tx * TILE), min.y(), Math.max(min.z(), tz * TILE)),
                new Point(
                    Math.min(max.x(), tx * TILE + TILE - 1),
                    max.y(),
                    Math.min(max.z(), tz * TILE + TILE - 1)));
        meshes.add(fillTile(key + ":" + tx + ":" + tz, (int) tx, (int) tz, part, whole, faces));
      }
    return List.copyOf(meshes);
  }

  /// Writes the six faces of a box, each drawn from both sides, and returns how many quads that is.
  static int box(ByteBuffer out, Look look, int x0, int y0, int z0, int x1, int y1, int z1) {
    return quad(out, look, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1)
        + quad(out, look, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0)
        + quad(out, look, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0)
        + quad(out, look, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1)
        + quad(out, look, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1)
        + quad(out, look, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
  }

  private record FillFaces(Look top, Look side) {}

  // The part of the box in one tile, with the faces that lie on the box's own sides. A side on a
  // tile edge inside the box is left out, so the parts join into one shell. `whole` has its
  // corners in order.
  private static TileMesh fillTile(
      String key, int tx, int tz, Span part, Span whole, FillFaces faces) {
    var out = ByteBuffer.allocateDirect(6 * VertexLayout.BYTES_PER_QUAD);
    out.order(ByteOrder.LITTLE_ENDIAN);
    long originX = (long) tx * VertexLayout.TILE_UNITS;
    long originZ = (long) tz * VertexLayout.TILE_UNITS;
    int x0 = (int) (part.min().x() * VertexLayout.UNITS - originX) - MARGIN;
    int x1 = (int) ((part.max().x() + 1) * VertexLayout.UNITS - originX) + MARGIN;
    int y0 = (int) (part.min().y() * VertexLayout.UNITS) - MARGIN;
    int y1 = (int) ((part.max().y() + 1) * VertexLayout.UNITS) + MARGIN;
    int z0 = (int) (part.min().z() * VertexLayout.UNITS - originZ) - MARGIN;
    int z1 = (int) ((part.max().z() + 1) * VertexLayout.UNITS - originZ) + MARGIN;
    var top = faces.top();
    var side = faces.side();
    int quads = 0;
    quads += faceQuad(out, top, FACE_UP, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1);
    quads += faceQuad(out, side, FACE_DOWN, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0);
    if (part.min().z() == whole.min().z())
      quads += faceQuad(out, side, FACE_NORTH, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
    if (part.max().z() == whole.max().z())
      quads += faceQuad(out, side, FACE_SOUTH, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1);
    if (part.min().x() == whole.min().x())
      quads += faceQuad(out, side, FACE_WEST, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1);
    if (part.max().x() == whole.max().x())
      quads += faceQuad(out, side, FACE_EAST, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
    out.flip();
    var bounds =
        new Bounds(
            tx * TILE,
            tz * TILE,
            Math.floorDiv(y0, VertexLayout.UNITS),
            -Math.floorDiv(-y1, VertexLayout.UNITS));
    return new TileMesh(key, 0, out, quads, bounds);
  }

  private static int quad(ByteBuffer out, Look look, int... xyz) {
    return faceQuad(out, look, BOTH_SIDES, xyz);
  }

  private static int faceQuad(ByteBuffer out, Look look, int facing, int... xyz) {
    int flags =
        VertexLayout.flags(
            VertexLayout.FLAG_UNTEXTURED | VertexLayout.FLAG_TINTED, look.mark(), 255);
    for (int k = 0; k < 4; k++) {
      out.putShort((short) xyz[3 * k])
          .putShort((short) xyz[3 * k + 1])
          .putShort((short) xyz[3 * k + 2])
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) flags)
          .put((byte) look.red())
          .put((byte) look.green())
          .put((byte) look.blue())
          .put((byte) facing);
    }
    return 1;
  }
}
