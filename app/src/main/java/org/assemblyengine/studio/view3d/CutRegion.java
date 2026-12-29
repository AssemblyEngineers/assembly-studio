package org.assemblyengine.studio.view3d;

import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;

/// An axis-aligned box of block cells that the 3D view does not draw, which may be open on any
/// side.
///
/// Each bound is a block coordinate and the box includes it, so `minY = 70` hides the cells whose
/// level is 70 and up. A side with no bound holds [#OPEN_LOW] or [#OPEN_HIGH]. The drawn boundary
/// of a closed side is the cell edge: the box spans `min` to `max + 1` in each axis.
///
/// One face is the active one, which Raise and Lower move a block at a time. It is a face with a
/// bound, so the pane never has a region it cannot step.
///
/// The old single cutaway height is the region open on x, z and above, with its low edge on y one
/// above the highest level drawn ([#above]). The value is plain so an extension can be given it
/// later.
///
/// @param active the face Raise and Lower move
public record CutRegion(int minX, int maxX, int minY, int maxY, int minZ, int maxZ, Face active) {
  /// The bound of a side that has none, below every cell.
  public static final int OPEN_LOW = Integer.MIN_VALUE;

  /// The bound of a side that has none, above every cell.
  public static final int OPEN_HIGH = Integer.MAX_VALUE;

  // How far behind a face, in blocks, the cell that owns it is looked for.
  private static final double SURFACE_STEP = 0.01;

  // Past any coordinate the scene holds, and still a float that compares exactly with one.
  private static final float FAR = 1.0e9f;

  /// One of the six faces of a region.
  public enum Face {
    MIN_X,
    MAX_X,
    MIN_Y,
    MAX_Y,
    MIN_Z,
    MAX_Z;

    /// The face by its name, or null for a name no face has.
    public static @Nullable Face named(String name) {
      for (var face : values()) if (face.name().equals(name)) return face;
      return null;
    }
  }

  public CutRegion {
    if (minX > maxX || minY > maxY || minZ > maxZ)
      throw new IllegalArgumentException(
          "a cut region has no cells: " + describeBounds(minX, maxX, minY, maxY, minZ, maxZ));
    if (active == null || !bounded(active, minX, maxX, minY, maxY, minZ, maxZ))
      throw new IllegalArgumentException("the active face of a cut region is a closed side");
  }

  /// The region the single cutaway height made: everything above `level`, the highest level drawn,
  /// whatever x and z. Null for no room above the level, which is no region.
  public static @Nullable CutRegion above(int level) {
    if (level >= OPEN_HIGH - 1) return null;
    return new CutRegion(
        OPEN_LOW, OPEN_HIGH, level + 1, OPEN_HIGH, OPEN_LOW, OPEN_HIGH, Face.MIN_Y);
  }

  /// The cells over a footprint from `fromY` up, which opens one structure without its neighbours.
  public static CutRegion over(int minX, int maxX, int fromY, int minZ, int maxZ) {
    return new CutRegion(minX, maxX, fromY, OPEN_HIGH, minZ, maxZ, Face.MIN_Y);
  }

  /// Everything on one side of a vertical plane, which gives a section seen from the other side.
  /// `side` is the face that has the bound, and `at` is the coordinate that face holds.
  public static CutRegion section(Face side, int at) {
    return switch (side) {
      case MIN_X -> new CutRegion(at, OPEN_HIGH, OPEN_LOW, OPEN_HIGH, OPEN_LOW, OPEN_HIGH, side);
      case MAX_X -> new CutRegion(OPEN_LOW, at, OPEN_LOW, OPEN_HIGH, OPEN_LOW, OPEN_HIGH, side);
      case MIN_Z -> new CutRegion(OPEN_LOW, OPEN_HIGH, OPEN_LOW, OPEN_HIGH, at, OPEN_HIGH, side);
      case MAX_Z -> new CutRegion(OPEN_LOW, OPEN_HIGH, OPEN_LOW, OPEN_HIGH, OPEN_LOW, at, side);
      default -> throw new IllegalArgumentException("a section has a horizontal side: " + side);
    };
  }

  private static boolean bounded(
      Face face, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
    return switch (face) {
      case MIN_X -> minX != OPEN_LOW;
      case MAX_X -> maxX != OPEN_HIGH;
      case MIN_Y -> minY != OPEN_LOW;
      case MAX_Y -> maxY != OPEN_HIGH;
      case MIN_Z -> minZ != OPEN_LOW;
      case MAX_Z -> maxZ != OPEN_HIGH;
    };
  }

  /// The highest level the old cutaway drew, or empty when this region is not the one that cutaway
  /// made. Saved state and the single height prompt read this.
  public OptionalInt aboveLevel() {
    boolean legacy =
        minX == OPEN_LOW
            && maxX == OPEN_HIGH
            && maxY == OPEN_HIGH
            && minZ == OPEN_LOW
            && maxZ == OPEN_HIGH
            && minY != OPEN_LOW;
    return legacy ? OptionalInt.of(minY - 1) : OptionalInt.empty();
  }

  /// The coordinate the active face holds.
  public int activeAt() {
    return switch (active) {
      case MIN_X -> minX;
      case MAX_X -> maxX;
      case MIN_Y -> minY;
      case MAX_Y -> maxY;
      case MIN_Z -> minZ;
      case MAX_Z -> maxZ;
    };
  }

  /// This region with the active face moved to `at`, or null when that leaves no cells.
  public @Nullable CutRegion withActiveAt(int at) {
    var next =
        switch (active) {
          case MIN_X -> new int[] {at, maxX, minY, maxY, minZ, maxZ};
          case MAX_X -> new int[] {minX, at, minY, maxY, minZ, maxZ};
          case MIN_Y -> new int[] {minX, maxX, at, maxY, minZ, maxZ};
          case MAX_Y -> new int[] {minX, maxX, minY, at, minZ, maxZ};
          case MIN_Z -> new int[] {minX, maxX, minY, maxY, at, maxZ};
          case MAX_Z -> new int[] {minX, maxX, minY, maxY, minZ, at};
        };
    if (next[0] > next[1] || next[2] > next[3] || next[4] > next[5]) return null;
    return new CutRegion(next[0], next[1], next[2], next[3], next[4], next[5], active);
  }

  /// This region with the active face moved by `blocks`, or null when that leaves no cells. A
  /// positive step moves the face toward higher coordinates.
  public @Nullable CutRegion stepped(int blocks) {
    return withActiveAt(
        (int) Math.clamp((long) activeAt() + blocks, OPEN_LOW + 1L, OPEN_HIGH - 1L));
  }

  /// Whether the cell at (`x`, `y`, `z`) is inside the region.
  public boolean hidesCell(long x, long y, long z) {
    return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
  }

  /// Whether a point is inside the region, as the renderer decides it: a point on the edge of a
  /// closed side is not inside, so the face of the cell just outside stays in view.
  public boolean hidesPoint(double x, double y, double z) {
    return x > low(minX)
        && x < high(maxX)
        && y > low(minY)
        && y < high(maxY)
        && z > low(minZ)
        && z < high(maxZ);
  }

  /// Whether the face through (`x`, `y`, `z`) with the outward normal (`nx`, `ny`, `nz`) is left
  /// out, as the renderer decides it. A face belongs to the cell behind it, so a wall on the edge
  /// of the region goes with the cells inside and the neighbour's face on the same edge stays. The
  /// underside of the region's lowest layer stays too, as it did under the old cutaway, which kept
  /// a ceiling in sight from below.
  public boolean hidesSurface(double x, double y, double z, double nx, double ny, double nz) {
    double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
    if (length == 0) return hidesPoint(x, y, z);
    double step = SURFACE_STEP / length;
    double ox = x - nx * step;
    double oy = y - ny * step;
    double oz = z - nz * step;
    if (ny / length < -0.5 && minY != OPEN_LOW && Math.abs(y - minY) < 1e-3) return false;
    return ox >= low(minX)
        && ox < high(maxX)
        && oy >= low(minY)
        && oy < high(maxY)
        && oz >= low(minZ)
        && oz < high(maxZ);
  }

  /// Whether every cell of a box, given by its inclusive corner cells, is inside the region.
  public boolean hidesBox(long x0, long y0, long z0, long x1, long y1, long z1) {
    return x0 >= minX && x1 <= maxX && y0 >= minY && y1 <= maxY && z0 >= minZ && z1 <= maxZ;
  }

  /// Whether any cell of a column of the world, given by its inclusive corner cells in x and z,
  /// lies over the region or against its edge, whatever the height. The cells against the edge are
  /// outside the region and stay drawn, and the cut leaves their walls facing it exposed.
  public boolean reachesColumns(long x0, long z0, long x1, long z1) {
    return x1 >= (long) minX - 1
        && x0 <= (long) maxX + 1
        && z1 >= (long) minZ - 1
        && z0 <= (long) maxZ + 1;
  }

  /// The rectangles of cells in the layer at `y` that are outside the region, from the inclusive
  /// rectangle `x0` to `x1` by `z0` to `z1`, each as `{x0, x1, z0, z1}`. A layer the region does
  /// not reach is the whole rectangle, and one it covers is none.
  public java.util.List<long[]> outsideCells(long x0, long x1, long y, long z0, long z1) {
    var whole = new long[] {x0, x1, z0, z1};
    if (y < minY || y > maxY || x1 < minX || x0 > maxX || z1 < minZ || z0 > maxZ)
      return java.util.List.of(whole);
    var pieces = new java.util.ArrayList<long[]>(4);
    if (z0 < minZ) pieces.add(new long[] {x0, x1, z0, (long) minZ - 1});
    if (z1 > maxZ) pieces.add(new long[] {x0, x1, (long) maxZ + 1, z1});
    long zLow = Math.max(z0, minZ);
    long zHigh = Math.min(z1, maxZ);
    if (x0 < minX) pieces.add(new long[] {x0, (long) minX - 1, zLow, zHigh});
    if (x1 > maxX) pieces.add(new long[] {(long) maxX + 1, x1, zLow, zHigh});
    return pieces;
  }

  /// Whether a flat shape in the horizontal plane at height `level` is hidden: the plane is inside
  /// the region's height range, strictly as a point is, and so is the shape's footprint, given by
  /// its inclusive corner cells, when it has one.
  public boolean hidesFace(long level, long x0, long z0, long x1, long z1, boolean hasFootprint) {
    if (!(level > low(minY) && level < high(maxY))) return false;
    return !hasFootprint || (x0 >= minX && x1 <= maxX && z0 >= minZ && z1 <= maxZ);
  }

  /// The edge of the region on the low side of an axis in world coordinates, as the renderer takes
  /// it: far below the scene for an open side.
  public float[] lowCorner() {
    return new float[] {lowEdge(minX), lowEdge(minY), lowEdge(minZ)};
  }

  /// The edge of the region on the high side of each axis, far above the scene for an open side.
  public float[] highCorner() {
    return new float[] {highEdge(maxX), highEdge(maxY), highEdge(maxZ)};
  }

  /// The corners a renderer draws when there is no region: an empty box, so no point is inside.
  public static float[] noLowCorner() {
    return new float[] {FAR, FAR, FAR};
  }

  /// See [#noLowCorner()].
  public static float[] noHighCorner() {
    return new float[] {-FAR, -FAR, -FAR};
  }

  private static float lowEdge(int bound) {
    return bound == OPEN_LOW ? -FAR : bound;
  }

  private static float highEdge(int bound) {
    return bound == OPEN_HIGH ? FAR : bound + 1f;
  }

  private static double low(int bound) {
    return bound == OPEN_LOW ? Double.NEGATIVE_INFINITY : bound;
  }

  private static double high(int bound) {
    return bound == OPEN_HIGH ? Double.POSITIVE_INFINITY : bound + 1.0;
  }

  /// The region in the words the interface uses, such as "above Y 70" for the old cutaway.
  public String describe() {
    var level = aboveLevel();
    if (level.isPresent()) return "above Y " + level.getAsInt();
    return describeBounds(minX, maxX, minY, maxY, minZ, maxZ);
  }

  private static String describeBounds(int x0, int x1, int y0, int y1, int z0, int z1) {
    return "X " + range(x0, x1) + ", Y " + range(y0, y1) + ", Z " + range(z0, z1);
  }

  private static String range(int low, int high) {
    if (low == OPEN_LOW && high == OPEN_HIGH) return "any";
    if (low == OPEN_LOW) return "up to " + high;
    if (high == OPEN_HIGH) return "from " + low;
    return low + " to " + high;
  }
}
