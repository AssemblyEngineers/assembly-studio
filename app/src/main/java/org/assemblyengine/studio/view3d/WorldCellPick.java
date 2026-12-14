package org.assemblyengine.studio.view3d;

import java.util.List;
import org.assemblyengine.studio.serve.Point;

/// Finds the cell of the world a ray reaches first, from the faces the scene already holds.
///
/// It reads only meshes in memory, so pointing costs no request. The faces say where a cell is, not
/// what it holds. The engine supplies the block at that position.
public final class WorldCellPick {
  private WorldCellPick() {}

  /// A cell and how far along the ray its face is, in lengths of the ray's direction.
  ///
  /// @param cell the cell, or null when the ray ends on the floor under a tile
  ///   ([VertexLayout#FLAG_BACKSTOP]). The floor is the dark seen down the mouth of a cave, which
  ///   is no face of the world and lies under every cell the tile has. It still ends the ray: what
  ///   is past it is not drawn, so a hit with no cell is told from no hit at all.
  /// @param exact whether the face is a block's own. A far tile is drawn as a skin, which gives
  ///   each two by two blocks the height of the highest and stands walls between them, so its faces
  ///   say where the ground is across and not how high: `x` and `z` are the column under the
  ///   pointer and `y` is no cell's level.
  public record Hit(Point cell, double distance, boolean exact) {
    /// The cell as a hit to show, or nothing where the ray ended on no cell.
    public java.util.Optional<Hit> named() {
      return cell == null ? java.util.Optional.empty() : java.util.Optional.of(this);
    }
  }

  // Half a sixty-fourth of a block, the finest step a vertex has. A point this far behind a face is
  // inside the cell the face belongs to, however thin the block's model.
  private static final double INSIDE = 0.5 / VertexLayout.UNITS;

  /// How far along the ray a whole cell is, in lengths of the ray's direction, or infinity when the
  /// ray misses it. A cell of the design is measured this way against a face of the world.
  public static double distance(Ray ray, long x, long y, long z) {
    var crossing = ray.crossing(new double[] {x, y, z}, new double[] {x + 1.0, y + 1.0, z + 1.0});
    return crossing == null ? Double.POSITIVE_INFINITY : crossing[0];
  }

  /// The nearest cell whose face the ray crosses, or null when it crosses none.
  ///
  /// @param cut the cutaway level, above which the view draws nothing, or null for no cutaway
  public static Hit pick(Ray ray, Integer cut, List<TileMesh> meshes) {
    return pick(ray, cut, meshes, () -> false);
  }

  /// As [#pick(Ray, Integer, List)], for a worker: `cancelled` is asked before each tile, and a
  /// cancelled pick answers null. A ray that grazes the ground reads every face of every tile it
  /// passes over, which is too long for the thread that paints.
  public static Hit pick(
      Ray ray, Integer cut, List<TileMesh> meshes, java.util.function.BooleanSupplier cancelled) {
    double[] o = ray.origin();
    double[] d = ray.direction();
    // The view draws a point of a face unless it is above the top of the cut level (`GlScene`
    // discards `y > cut + 1`). The pick keeps the same rule, point for point, so it passes
    // through what the cut took away and stops at the first thing still drawn. That includes
    // the underside of a block above the cut that has nothing under it: the eye sees it, and it
    // is that block's face.
    double ceiling = cut == null ? Double.POSITIVE_INFINITY : (double) cut + 1;
    double best = Double.POSITIVE_INFINITY;
    double[] bestNormal = null;
    boolean bestExact = true;
    boolean bestFloor = false;
    int stride = TileMesh.VERTEX_BYTES;
    double unit = 1.0 / VertexLayout.UNITS;
    var corner = new double[4][3];
    for (var mesh : meshes) {
      if (cancelled.getAsBoolean()) return null;
      var bounds = mesh.bounds();
      // A tile the ray never enters is passed over before any of its vertices is read. The floor
      // under a tile is not in its bounds, and lies as far under them as the faces a shell leaves
      // out go, so the box reaches down to the lowest height a vertex can have.
      var crossing =
          ray.crossing(
              new double[] {bounds.ox(), Short.MIN_VALUE * unit, bounds.oz()},
              new double[] {
                (double) bounds.ox() + TilePlan.TILE_BLOCKS,
                Math.min(bounds.maxY() + 1.0, ceiling),
                (double) bounds.oz() + TilePlan.TILE_BLOCKS
              });
      if (crossing == null || crossing[0] >= best) continue;
      var vertices = mesh.vertices();
      int base = vertices.position();
      for (int quad = 0; quad < mesh.quadCount(); quad++) {
        int at = base + quad * 4 * stride;
        for (int k = 0; k < 4; k++) {
          int v = at + k * stride;
          corner[k][0] = bounds.ox() + vertices.getShort(v) * unit;
          corner[k][1] = vertices.getShort(v + 2) * unit;
          corner[k][2] = bounds.oz() + vertices.getShort(v + 4) * unit;
        }
        // The plane of the face, from its first three corners. Counterclockwise corners face out.
        double ax = corner[1][0] - corner[0][0];
        double ay = corner[1][1] - corner[0][1];
        double az = corner[1][2] - corner[0][2];
        double bx = corner[2][0] - corner[0][0];
        double by = corner[2][1] - corner[0][1];
        double bz = corner[2][2] - corner[0][2];
        double nx = ay * bz - az * by;
        double ny = az * bx - ax * bz;
        double nz = ax * by - ay * bx;
        double facing = nx * d[0] + ny * d[1] + nz * d[2];
        if (facing == 0) continue;
        double t =
            (nx * (corner[0][0] - o[0]) + ny * (corner[0][1] - o[1]) + nz * (corner[0][2] - o[2]))
                / facing;
        if (t < 0 || t >= best) continue;
        double px = o[0] + t * d[0];
        double py = o[1] + t * d[1];
        double pz = o[2] + t * d[2];
        if (py > ceiling) continue;
        // Inside the face when the point is on the same side of all four edges.
        boolean inside = true;
        for (int k = 0; k < 4 && inside; k++) {
          double[] from = corner[k];
          double[] to = corner[(k + 1) % 4];
          double ex = to[0] - from[0];
          double ey = to[1] - from[1];
          double ez = to[2] - from[2];
          double qx = px - from[0];
          double qy = py - from[1];
          double qz = pz - from[2];
          double side =
              nx * (ey * qz - ez * qy) + ny * (ez * qx - ex * qz) + nz * (ex * qy - ey * qx);
          inside = side >= 0;
        }
        if (!inside) continue;
        best = t;
        bestExact = mesh.detail() != TilePlan.SKIN;
        bestFloor = VertexLayout.isBackstop(vertices, at);
        double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
        // The walls a skin stands between its tops are the view's own and keep no order of
        // corners: the wall on one side of a column looks out and the one on the other looks in.
        // A skin is seen from outside the ground, so its face looks toward the eye, and the
        // column behind it is the one it is the side of.
        //
        // Not so under a cutaway that opens the ground the wall is the side of: the wall is then
        // seen from inside, and the column named is the one past it, one block across from the
        // wall's own. It is left so. Nothing in a wall says which of its sides is the higher
        // ground, a skin is drawn only from so far that a block is under a pixel, and the row
        // already says of a skin that it names a place across and no cell (`exact` is false).
        // `WorldCellPickTest` holds this case as it is.
        if (!bestExact && facing > 0) length = -length;
        bestNormal = new double[] {nx / length, ny / length, nz / length};
      }
    }
    if (bestNormal == null) return null;
    if (bestFloor) return new Hit(null, best, false);
    // A face lies on the edge of its cell, where rounding could name either neighbor. A step
    // against the way the face looks is inside the block that owns it, from either side: the view
    // draws both sides of a face, and the roof of a cave seen from inside the ground it was cut
    // out of is still the roof's block.
    //
    // The way a face looks is read from the order of its corners, which the contract gives
    // counterclockwise from outside. It also lets a model whose `from` is past its `to` reverse
    // that order, and such a face on the edge of its cell names the cell beside
    // it. Nothing in the face tells the two apart: stepping along the ray instead would be right
    // for it and wrong for every face seen from behind, which a cutaway shows far more often.
    return new Hit(
        new Point(
            (long) Math.floor(o[0] + best * d[0] - INSIDE * bestNormal[0]),
            (long) Math.floor(o[1] + best * d[1] - INSIDE * bestNormal[1]),
            (long) Math.floor(o[2] + best * d[2] - INSIDE * bestNormal[2])),
        best,
        bestExact);
  }
}
