package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.jspecify.annotations.Nullable;

/// Draws the outline of a group of cells: a thin bar on every edge where the group's surface turns,
/// and none on the flat between two cells. The outline shows where the cells are without covering
/// the blocks in them.
final class CellEdges {
  private CellEdges() {}

  /// A group of more cells than this gets no outline, so the work and the mesh stay bounded.
  static final int MAX_CELLS = 100_000;

  /// Half the width of a bar, in units of 1/64 block.
  private static final int HALF = 1;

  private static final int X = 0;
  private static final int Y = 1;
  private static final int Z = 2;

  private record Cell(int x, int y, int z) {
    Cell moved(int axis, int by) {
      return new Cell(x + (axis == X ? by : 0), y + (axis == Y ? by : 0), z + (axis == Z ? by : 0));
    }

    int on(int axis) {
      return axis == X ? x : axis == Y ? y : z;
    }
  }

  /// The line along `axis` through the lattice point `at`, whose place on that axis is 0.
  private record Line(int axis, Cell at) {}

  private record Tile(int x, int z) {}

  private record Bar(int axis, Cell from, int length) {}

  /// The outline of the runs' cells, one mesh for each tile it lies in.
  static List<TileMesh> build(String key, List<Run> runs, HighlightMesh.Look look) {
    long count = 0;
    for (var run : runs) count += run.length();
    if (count > MAX_CELLS) return List.of();
    var cells = new HashSet<Cell>();
    for (var run : runs)
      for (int x = run.x(); x <= run.lastX(); x++) cells.add(new Cell(x, run.y(), run.z()));

    var byTile = new LinkedHashMap<Tile, List<Bar>>();
    for (var line : lines(cells).entrySet())
      for (var bar : bars(line.getKey(), line.getValue()))
        byTile
            .computeIfAbsent(
                new Tile(
                    Math.floorDiv(bar.from().x(), TilePlan.TILE_BLOCKS),
                    Math.floorDiv(bar.from().z(), TilePlan.TILE_BLOCKS)),
                tile -> new ArrayList<>())
            .add(bar);
    var meshes = new ArrayList<TileMesh>();
    for (var tile : byTile.entrySet()) {
      var mesh = mesh(key, tile.getKey(), tile.getValue(), look);
      if (mesh != null) meshes.add(mesh);
    }
    return List.copyOf(meshes);
  }

  /// The unit edges to draw, by the line they lie on, as their places along it.
  private static HashMap<Line, TreeSet<Integer>> lines(Set<Cell> cells) {
    var lines = new HashMap<Line, TreeSet<Integer>>();
    for (var cell : cells)
      for (int axis = X; axis <= Z; axis++) {
        int u = (axis + 1) % 3;
        int v = (axis + 2) % 3;
        for (int du = 0; du <= 1; du++)
          for (int dv = 0; dv <= 1; dv++) {
            var edge = cell.moved(u, du).moved(v, dv);
            if (!turns(cells, edge, u, v)) continue;
            lines
                .computeIfAbsent(
                    new Line(axis, edge.moved(axis, -edge.on(axis))), line -> new TreeSet<>())
                .add(edge.on(axis));
          }
      }
    return lines;
  }

  /// Whether the surface turns at an edge, from which of the four cells around it are in the group.
  /// One or three make a corner, and two across from each other touch only here. Two side by side
  /// are flat.
  private static boolean turns(Set<Cell> cells, Cell edge, int u, int v) {
    boolean here = cells.contains(edge);
    boolean besideU = cells.contains(edge.moved(u, -1));
    boolean besideV = cells.contains(edge.moved(v, -1));
    boolean across = cells.contains(edge.moved(u, -1).moved(v, -1));
    int count = (here ? 1 : 0) + (besideU ? 1 : 0) + (besideV ? 1 : 0) + (across ? 1 : 0);
    return count % 2 == 1 || count == 2 && here == across;
  }

  /// Joins unit edges that follow each other into bars, cut at tile edges since a vertex is
  /// measured from its tile.
  private static List<Bar> bars(Line line, TreeSet<Integer> places) {
    var bars = new ArrayList<Bar>();
    int from = places.first();
    int last = from;
    for (int place : places.tailSet(from, false)) {
      boolean cut = line.axis() != Y && Math.floorMod(place, TilePlan.TILE_BLOCKS) == 0;
      if (place != last + 1 || cut) {
        bars.add(new Bar(line.axis(), line.at().moved(line.axis(), from), last + 1 - from));
        from = place;
      }
      last = place;
    }
    bars.add(new Bar(line.axis(), line.at().moved(line.axis(), from), last + 1 - from));
    return bars;
  }

  private static @Nullable TileMesh mesh(
      String key, Tile tile, List<Bar> bars, HighlightMesh.Look look) {
    var out = ByteBuffer.allocateDirect(bars.size() * 6 * VertexLayout.BYTES_PER_QUAD);
    out.order(ByteOrder.LITTLE_ENDIAN);
    int quads = 0;
    int low = Integer.MAX_VALUE;
    int high = Integer.MIN_VALUE;
    for (var bar : bars) {
      int x0 = (bar.from().x() - tile.x() * TilePlan.TILE_BLOCKS) * VertexLayout.UNITS - HALF;
      int y0 = bar.from().y() * VertexLayout.UNITS - HALF;
      int z0 = (bar.from().z() - tile.z() * TilePlan.TILE_BLOCKS) * VertexLayout.UNITS - HALF;
      int along = bar.length() * VertexLayout.UNITS + 2 * HALF;
      int x1 = x0 + (bar.axis() == X ? along : 2 * HALF);
      int y1 = y0 + (bar.axis() == Y ? along : 2 * HALF);
      int z1 = z0 + (bar.axis() == Z ? along : 2 * HALF);
      // A vertex that does not fit 16 bits cannot be drawn, as in a tile.
      if (y0 < Short.MIN_VALUE || y1 > Short.MAX_VALUE) continue;
      quads += HighlightMesh.box(out, look, x0, y0, z0, x1, y1, z1);
      low = Math.min(low, y0);
      high = Math.max(high, y1);
    }
    if (quads == 0) return null;
    out.flip();
    return new TileMesh(
        key + ":" + tile.x() + ":" + tile.z(),
        0,
        out,
        quads,
        new Bounds(
            tile.x() * TilePlan.TILE_BLOCKS,
            tile.z() * TilePlan.TILE_BLOCKS,
            Math.floorDiv(low, VertexLayout.UNITS),
            -Math.floorDiv(-high, VertexLayout.UNITS)));
  }
}
