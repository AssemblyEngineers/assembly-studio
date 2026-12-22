package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.view3d.BlockMeshes.Face;

/// Finds the faces of the world that a change uncovers and the world's tiles do not hold.
///
/// The engine leaves out a face that a solid block covers. When a plan takes that block away, the
/// neighbour's face would be missing and the view would look through it into the ground. The tiles
/// say where that happens without naming a block: a solid block is drawn with a face on each side
/// that is open, so a side with no face has something solid against it.
///
/// What the neighbour is stays unknown, so the faces are built plain and not in a guessed texture.
final class UncoveredFaces {
  private record Cell(int x, int y, int z) {}

  private record Column(long tx, long tz) {
    static Column of(int x, int z) {
      return new Column(
          Math.floorDiv(x, TilePlan.TILE_BLOCKS), Math.floorDiv(z, TilePlan.TILE_BLOCKS));
    }
  }

  private static final int ALONG_X = 0;
  private static final int ALONG_Y = 1;
  private static final int ALONG_Z = 2;

  // The sides of each changed cell that lose their cover and have shown no face so far, as bits.
  private final Map<Cell, Integer> open = new HashMap<>();

  private UncoveredFaces() {}

  /// @param before the blocks the changed cells held, whose sides a neighbour's face hid behind
  /// @param after the blocks they hold next, which may cover the same sides
  /// @param changed every changed cell. A face between two of them is the blocks' own.
  /// @param world the world's tiles. A cell in a tile that is not loaded gets no face, since the
  ///   tile has not said what is there.
  static List<Face> find(
      List<Run> before,
      List<Run> after,
      HiddenCells changed,
      List<TileMesh> world,
      BlockMeshes blocks) {
    var faces = new UncoveredFaces();
    var loaded = new HashSet<Column>();
    for (var mesh : world) loaded.add(Column.of(mesh.bounds().ox(), mesh.bounds().oz()));
    faces.collect(before, after, changed, loaded, blocks);
    for (var mesh : world) faces.takeDrawn(mesh);
    return faces.inward();
  }

  /// Whether a tile has any changed cell, so a tile that arrives elsewhere asks for no new search.
  static boolean concerns(TileMesh mesh, HiddenCells changed) {
    var bounds = mesh.bounds();
    return bounds.ox() <= changed.high(0)
        && bounds.ox() + (long) TilePlan.TILE_BLOCKS > changed.low(0)
        && bounds.oz() <= changed.high(2)
        && bounds.oz() + (long) TilePlan.TILE_BLOCKS > changed.low(2);
  }

  private void collect(
      List<Run> before,
      List<Run> after,
      HiddenCells changed,
      HashSet<Column> loaded,
      BlockMeshes blocks) {
    var drawings = new HashMap<>(blocks.drawings(before));
    drawings.putAll(blocks.drawings(after));
    var next = new RunIndex(after);
    for (var run : before) {
      var was = drawings.get(BlockMeshes.state(run));
      if (was == null || was.hides() == 0) continue;
      for (int x = run.x(); x <= run.lastX(); x++) {
        if (!loaded.contains(Column.of(x, run.z()))) continue;
        var then = next.at(x, run.y(), run.z());
        var is = then == null ? null : drawings.get(BlockMeshes.state(then));
        int sides = is == null ? was.hides() : was.hides() & ~is.hides();
        for (var side : BlockSide.values())
          if (changed.contains(x + side.dx, run.y() + side.dy, run.z() + side.dz))
            sides &= ~side.bit();
        if (sides != 0) open.put(new Cell(x, run.y(), run.z()), sides);
      }
    }
  }

  /// Takes out the sides a face of the tile lies on: nothing solid was against those.
  private void takeDrawn(TileMesh mesh) {
    if (open.isEmpty()) return;
    var vertices = mesh.vertices();
    var bounds = mesh.bounds();
    boolean skin = mesh.detail() == TilePlan.SKIN;
    var quad = new Quad();
    for (int q = 0; q < mesh.quadCount(); q++) {
      int at = vertices.position() + q * VertexLayout.BYTES_PER_QUAD;
      if (VertexLayout.isBackstop(vertices, at) || !quad.read(vertices, at)) continue;
      take(quad, quad.outward, bounds);
      // A skin's walls are wound either way, so they may face the cell on either side.
      if (skin) take(quad, !quad.outward, bounds);
    }
  }

  private void take(Quad quad, boolean outward, Bounds tile) {
    int layer = quad.plane - (outward ? 1 : 0);
    int bit = ~quad.side(outward).bit();
    for (int u = quad.lowU; u < quad.highU; u++)
      for (int v = quad.lowV; v < quad.highV; v++) {
        var cell =
            switch (quad.axis) {
              case ALONG_X -> new Cell(tile.ox() + layer, u, tile.oz() + v);
              case ALONG_Y -> new Cell(tile.ox() + u, layer, tile.oz() + v);
              default -> new Cell(tile.ox() + u, v, tile.oz() + layer);
            };
        open.computeIfPresent(cell, (at, sides) -> sides & bit);
      }
  }

  /// The neighbours' faces toward the sides that are left.
  private List<Face> inward() {
    var faces = new ArrayList<Face>();
    open.forEach((cell, sides) -> {
      for (var side : BlockSide.values())
        if ((sides & side.bit()) != 0)
          faces.add(
              new Face(
                  cell.x() + side.dx, cell.y() + side.dy, cell.z() + side.dz, side.opposite()));
    });
    return faces;
  }

  /// A quad on the boundary between two layers of cells, in blocks from the tile's corner. Reused
  /// for every quad of a tile.
  private static final class Quad {
    private final int[][] corners = new int[4][3];
    private int axis;
    private int plane;
    private int lowU;
    private int highU;
    private int lowV;
    private int highV;
    private boolean outward;

    /// Whether the quad lies flat on such a boundary. One that does not covers no side of a cell.
    boolean read(ByteBuffer vertices, int at) {
      for (int k = 0; k < corners.length; k++)
        for (int a = 0; a < corners[k].length; a++)
          corners[k][a] = vertices.getShort(at + k * VertexLayout.BYTES_PER_VERTEX + 2 * a);
      axis = flatAxis();
      if (axis < 0 || Math.floorMod(corners[0][axis], VertexLayout.UNITS) != 0) return false;
      plane = Math.floorDiv(corners[0][axis], VertexLayout.UNITS);
      int u = axis == ALONG_X ? ALONG_Y : ALONG_X;
      int v = axis == ALONG_Z ? ALONG_Y : ALONG_Z;
      lowU = Math.floorDiv(least(u), VertexLayout.UNITS);
      highU = Math.ceilDiv(most(u), VertexLayout.UNITS);
      lowV = Math.floorDiv(least(v), VertexLayout.UNITS);
      highV = Math.ceilDiv(most(v), VertexLayout.UNITS);
      long normal = normal(axis);
      outward = normal > 0;
      return normal != 0;
    }

    BlockSide side(boolean out) {
      return switch (axis) {
        case ALONG_X -> out ? BlockSide.EAST : BlockSide.WEST;
        case ALONG_Y -> out ? BlockSide.UP : BlockSide.DOWN;
        default -> out ? BlockSide.SOUTH : BlockSide.NORTH;
      };
    }

    private int flatAxis() {
      for (int a = 0; a < 3; a++) if (least(a) == most(a)) return a;
      return -1;
    }

    private int least(int a) {
      return Math.min(
          Math.min(corners[0][a], corners[1][a]), Math.min(corners[2][a], corners[3][a]));
    }

    private int most(int a) {
      return Math.max(
          Math.max(corners[0][a], corners[1][a]), Math.max(corners[2][a], corners[3][a]));
    }

    /// The wound normal's part along `a`. Corners go counterclockwise seen from outside.
    private long normal(int a) {
      int b = (a + 1) % 3;
      int c = (a + 2) % 3;
      long b1 = corners[1][b] - corners[0][b];
      long c1 = corners[1][c] - corners[0][c];
      long b2 = corners[2][b] - corners[0][b];
      long c2 = corners[2][c] - corners[0][c];
      return b1 * c2 - c1 * b2;
    }
  }
}
