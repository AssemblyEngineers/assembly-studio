package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.DoublePredicate;
import org.assemblyengine.studio.serve.Point;
import org.jspecify.annotations.Nullable;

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
  public record Hit(@Nullable Point cell, double distance, boolean exact) {
    /// The cell as a hit to show, or nothing where the ray ended on no cell.
    public Optional<Hit> named() {
      return cell == null ? Optional.empty() : Optional.of(this);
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

  /// Whether what lies `distance` along the ray shows through ground that see-through dims: the
  /// ray's nearest face is dimmed, and every face short of `distance` is too. A dimmed face hides
  /// nothing behind it, and any other face does.
  ///
  /// @param nearest what [#pick] found on this ray, or null for no face, which hides nothing and is
  ///   not ground to see through
  /// @param dimmed the distances along the ray at which see-through dims a face
  public static boolean showsThrough(
      Ray ray,
      @Nullable CutRegion cut,
      List<TileMesh> meshes,
      @Nullable Hit nearest,
      double distance,
      DoublePredicate dimmed,
      BooleanSupplier cancelled) {
    if (nearest == null || !dimmed.test(nearest.distance())) return false;
    var whole = scan(new RayPick(ray, cut, dimmed), meshes, cancelled);
    return whole == null || distance <= whole.distance();
  }

  /// The nearest cell whose face the ray crosses, or null when it crosses none.
  ///
  /// @param cut the cells the view leaves out, or null for no cutaway
  public static @Nullable Hit pick(Ray ray, @Nullable CutRegion cut, List<TileMesh> meshes) {
    return pick(ray, cut, meshes, () -> false);
  }

  /// As [#pick(Ray, CutRegion, List)], for a worker: `cancelled` is asked before each tile, and a
  /// cancelled pick answers null. A ray that grazes the ground reads every face of every tile it
  /// passes over, which is too long for the thread that paints.
  public static @Nullable Hit pick(
      Ray ray, @Nullable CutRegion cut, List<TileMesh> meshes, BooleanSupplier cancelled) {
    return scan(new RayPick(ray, cut, distance -> false), meshes, cancelled);
  }

  private static @Nullable Hit scan(
      RayPick pick, List<TileMesh> meshes, BooleanSupplier cancelled) {
    for (var mesh : meshes) {
      if (cancelled.getAsBoolean()) return null;
      pick.scan(mesh);
    }
    return pick.hit();
  }

  /// One ray's closest crossing and the corner storage reused while testing faces.
  private static final class RayPick {
    private static final double UNIT = 1.0 / VertexLayout.UNITS;
    private final Ray ray;
    private final double[] origin, direction;
    private final double ceiling;
    private final @Nullable CutRegion cut;
    // The distances at which the search looks past a face.
    private final DoublePredicate passed;
    private final double[][] corners = new double[4][3];
    private double best = Double.POSITIVE_INFINITY;
    private double normalX, normalY, normalZ;
    private boolean exact, floor;

    RayPick(Ray ray, @Nullable CutRegion cut, DoublePredicate passed) {
      this.ray = ray;
      this.cut = cut;
      this.passed = passed;
      origin = ray.origin();
      direction = ray.direction();
      // GlScene discards the points inside the region and keeps those on its edge, so the underside
      // of the block above an old cutaway stays visible if reached. A region open above and on x
      // and z has a floor, and nothing of a tile above it can be reached.
      ceiling =
          cut != null && cut.aboveLevel().isPresent()
              ? (double) cut.aboveLevel().getAsInt() + 1
              : Double.POSITIVE_INFINITY;
    }

    void scan(TileMesh mesh) {
      var bounds = mesh.bounds();
      if (!canReach(bounds)) return;
      var vertices = mesh.vertices();
      int base = vertices.position();
      for (int quad = 0; quad < mesh.quadCount(); quad++) {
        int at = base + quad * 4 * TileMesh.VERTEX_BYTES;
        readCorners(vertices, at, bounds);
        intersect(vertices, at, mesh.detail() != TilePlan.SKIN);
      }
    }

    private boolean canReach(Bounds bounds) {
      // The backstop is below the tile's stated bounds, at a height the vertex format can hold.
      var crossing =
          ray.crossing(
              new double[] {bounds.ox(), Short.MIN_VALUE * UNIT, bounds.oz()},
              new double[] {
                (double) bounds.ox() + TilePlan.TILE_BLOCKS,
                Math.min(bounds.maxY() + 1.0, ceiling),
                (double) bounds.oz() + TilePlan.TILE_BLOCKS
              });
      return crossing != null && !(crossing[0] >= best);
    }

    private void readCorners(ByteBuffer vertices, int at, Bounds bounds) {
      for (int k = 0; k < 4; k++) {
        int v = at + k * TileMesh.VERTEX_BYTES;
        corners[k][0] = bounds.ox() + vertices.getShort(v) * UNIT;
        corners[k][1] = vertices.getShort(v + 2) * UNIT;
        corners[k][2] = bounds.oz() + vertices.getShort(v + 4) * UNIT;
      }
    }

    private void intersect(ByteBuffer vertices, int at, boolean exactFace) {
      var first = corners[0];
      // The first three corners define the plane. Counterclockwise corners face out.
      double ax = corners[1][0] - first[0], bx = corners[2][0] - first[0];
      double ay = corners[1][1] - first[1], by = corners[2][1] - first[1];
      double az = corners[1][2] - first[2], bz = corners[2][2] - first[2];
      double nx = ay * bz - az * by;
      double ny = az * bx - ax * bz;
      double nz = ax * by - ay * bx;
      double facing = nx * direction[0] + ny * direction[1] + nz * direction[2];
      if (facing == 0) return;
      double t =
          (nx * (first[0] - origin[0]) + ny * (first[1] - origin[1]) + nz * (first[2] - origin[2]))
              / facing;
      // Equal crossings keep the first face in scene order.
      if (t < 0 || t >= best || passed.test(t)) return;
      double px = origin[0] + t * direction[0];
      double py = origin[1] + t * direction[1];
      double pz = origin[2] + t * direction[2];
      // The renderer owns a face by the cell behind its wound side, whichever side the eye is on,
      // so
      // the wound normal decides here too. A face seen from behind still belongs to its own cell.
      if (py > ceiling
          || (cut != null && cut.hidesSurface(px, py, pz, nx, ny, nz))
          || !contains(px, py, pz, nx, ny, nz)) return;

      best = t;
      exact = exactFace;
      floor = VertexLayout.isBackstop(vertices, at);
      double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
      // Skin walls have no fixed winding. Orient them toward the eye, so the column behind
      // the wall is picked. Under a cutaway this can name the column beyond the wall's own.
      if (!exact && facing > 0) length = -length;
      normalX = nx / length;
      normalY = ny / length;
      normalZ = nz / length;
    }

    private boolean contains(double px, double py, double pz, double nx, double ny, double nz) {
      for (int k = 0; k < 4; k++) {
        var from = corners[k];
        var to = corners[(k + 1) % 4];
        double ex = to[0] - from[0], qx = px - from[0];
        double ey = to[1] - from[1], qy = py - from[1];
        double ez = to[2] - from[2], qz = pz - from[2];
        double side =
            nx * (ey * qz - ez * qy) + ny * (ez * qx - ex * qz) + nz * (ex * qy - ey * qx);
        if (!(side >= 0)) return false;
      }
      return true;
    }

    @Nullable Hit hit() {
      if (best == Double.POSITIVE_INFINITY) return null;
      if (floor) return new Hit(null, best, false);
      // Step behind the wound face before flooring, so viewing a block's face from inside a
      // cave still names that block. If the model itself reverses winding, the face can name
      // its neighbor. The mesh gives no way to distinguish that from a view of the back face.
      return new Hit(
          new Point(
              (long) Math.floor(origin[0] + best * direction[0] - INSIDE * normalX),
              (long) Math.floor(origin[1] + best * direction[1] - INSIDE * normalY),
              (long) Math.floor(origin[2] + best * direction[2] - INSIDE * normalZ)),
          best,
          exact);
    }
  }
}
