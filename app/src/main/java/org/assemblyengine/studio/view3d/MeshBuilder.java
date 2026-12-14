package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import org.assemblyengine.studio.serve.SceneTile;

/// Turns a [SceneTile] into the vertices of a [TileMesh], laid out as [VertexLayout] says.
///
/// Pure CPU work, which a caller runs on a worker thread. The only shared state it touches is the
/// atlas, which places the tile's textures as it goes. The tile's opaque quads are written first
/// and its translucent ones after them, each in the tile's order, so that [TileMesh] can say where
/// the translucent ones begin.
final class MeshBuilder {
  private MeshBuilder() {}

  /// A mesh and the count of quads that could not be put in it.
  ///
  /// @param dropped quads left out because a vertex does not fit 16 bits, which is a block row
  ///   outside -512 to 511 or a tile wider than the 4096 units the contract gives it
  record Built(TileMesh mesh, int dropped) {}

  /// The tile's units across a texture.
  private static final int TEXTURE_UNITS = 1024;

  /// The brightness of each side the game gives a shaded face, as a fraction of 255.
  private static final double DOWN = 0.5;

  private static final double UP = 1.0;
  private static final double ALONG_Z = 0.8;
  private static final double ALONG_X = 0.6;

  /// How much of a tile a mesh holds.
  enum Form {
    /// Every quad of the tile, as it is.
    ALL,

    /// The quads within [#BURIED_DEPTH] of the open ground, with the cut side of the terrain closed
    /// and a floor under it.
    SHELL,

    /// The tops of the ground and the walls between them, for a far camera.
    SKIN
  }

  static Built build(String key, SceneTile tile, AtlasBuilder atlas) {
    return build(key, tile, atlas, Form.ALL);
  }

  /// The mesh of a tile in a form.
  ///
  /// A [Form#SKIN] has only the faces that look up, cover their block and are highest in their
  /// column of two by two blocks, of the opaque quads and of the translucent ones each, and each
  /// stretched to fill its column: what a camera far above sees of the tile, at a few thousand
  /// quads where the tile has tens of thousands. A wall is added wherever an opaque top stands
  /// above the one beside it, or at the edge of what the tile holds, so the ground is closed from
  /// every side and a camera that looks across it sees no gap between a cliff's top and its foot.
  /// The mesh is of detail [TilePlan#SKIN].
  ///
  /// A [Form#SHELL] leaves out the quads buried more than [#BURIED_DEPTH] blocks under the open
  /// ground: a face of a cave or a vein that no one sees from above, which is most of the quads of
  /// real terrain. The ground is the highest opaque face that looks up in each column. A face is
  /// kept when it reaches within that depth of the ground of its own column, and for a wall of the
  /// ground of the lower of the two columns it stands between, so a cliff keeps its whole wall.
  ///
  /// What a shell leaves out is seen through two kinds of opening, and both showed the canvas
  /// behind the world. Where the terrain ends, at the edge of a snapshot or beside a chunk it does
  /// not hold, its side is the cut through the ground, and a cave the cut goes through is an
  /// opening in it, which a shell closes with caps ([#capQuads]). The mouth of a cave in the open
  /// ground is the other, and a shell lays a dark floor under the tile for it ([#floorQuads]), as a
  /// skin does.
  static Built build(String key, SceneTile tile, AtlasBuilder atlas, Form form) {
    var quads = tile.quads();
    int[] slots = atlas.slots(tile.textures());
    boolean skin = form == Form.SKIN;
    boolean[] keep = null;
    Added added = Added.NONE;
    if (skin) {
      var skinned = skinQuads(quads, tile.tx(), tile.tz(), slots, atlas);
      keep = skinned.keep();
      // A skin has the floor too. Its walls stand in bands whose ends do not all meet those of
      // the walls beside them, and a pixel between two of them showed the canvas.
      added = skinned.walls().and(floorQuads(quads, tile.tx(), tile.tz()));
    } else if (form == Form.SHELL) {
      keep = shellQuads(quads, tile.tx(), tile.tz());
      added =
          capQuads(quads, tile.tx(), tile.tz(), slots, atlas)
              .and(floorQuads(quads, tile.tx(), tile.tz()));
    }
    int walls = added.count();
    int capacity = quads.count();
    if (keep != null) {
      capacity = walls;
      for (boolean one : keep) if (one) capacity++;
    }
    long originX = tile.tx() * VertexLayout.TILE_UNITS;
    long originZ = tile.tz() * VertexLayout.TILE_UNITS;
    ByteBuffer out =
        ByteBuffer.allocateDirect(capacity * VertexLayout.BYTES_PER_QUAD)
            .order(ByteOrder.LITTLE_ENDIAN);
    int kept = 0;
    int opaque = 0;
    int dropped = 0;
    long lowest = Long.MAX_VALUE;
    long highest = Long.MIN_VALUE;
    long minX = 0, maxX = VertexLayout.TILE_UNITS;
    long minZ = 0, maxZ = VertexLayout.TILE_UNITS;
    long[] x = new long[4];
    long[] y = new long[4];
    long[] z = new long[4];
    // The opaque quads, the quads added to them, which are opaque, and then the translucent
    // quads.
    for (int phase = 0; phase < 3; phase++) {
      if (phase == 2) opaque = kept;
      boolean wall = phase == 1;
      for (int at = 0; at < (wall ? walls : quads.count()); at++) {
        // An added quad is drawn at the corners worked out for it, shaded and marked as the quad
        // of the tile it is given, when it is given one.
        int q = wall ? added.sources()[at] : at;
        if (!wall) {
          if ((quads.translucent(q) != 0) != (phase == 2)) continue;
          if (keep != null && !keep[q]) continue;
        }
        boolean fits = true;
        for (int k = 0; k < 4; k++) {
          if (wall) {
            x[k] = added.corners()[12 * at + 3 * k];
            y[k] = added.corners()[12 * at + 3 * k + 1];
            z[k] = added.corners()[12 * at + 3 * k + 2];
          } else {
            x[k] = quads.vertex(q, 5 * k) - originX;
            y[k] = quads.vertex(q, 5 * k + 1);
            z[k] = quads.vertex(q, 5 * k + 2) - originZ;
          }
          fits &= fits(x[k]) && fits(y[k]) && fits(z[k]);
        }
        if (!fits) {
          dropped++;
          continue;
        }
        if (skin && !wall) widen(x, z);
        // A block model can extend across a tile edge, and a distant skin can widen it.
        minX = Math.min(minX, min(x));
        maxX = Math.max(maxX, max(x));
        minZ = Math.min(minZ, min(z));
        maxZ = Math.max(maxZ, max(z));
        // An added quad may have a flat color of its own. Anything else has its quad's texture and
        // tint.
        int color = wall ? added.colors()[at] : Added.AS_SOURCE;
        boolean floor = color == Added.FLOOR;
        boolean flat = color != Added.AS_SOURCE;
        int texture = flat ? -1 : quads.texture(q);
        int slot = texture < 0 ? AtlasBuilder.WHITE : slots[texture];
        var cell = atlas.cellOf(slot);
        int tint = floor ? FLOOR_RGB : flat ? color : quads.tint(q);
        boolean tinted = tint >= 0;
        boolean shaded = q >= 0 && quads.shade(q) != 0;
        int kinds =
            (shaded ? VertexLayout.FLAG_SHADED : 0)
                | (tinted ? VertexLayout.FLAG_TINTED : 0)
                | (texture < 0 ? VertexLayout.FLAG_UNTEXTURED : 0)
                | (floor ? VertexLayout.FLAG_BACKSTOP : 0)
                | (phase == 2 ? VertexLayout.FLAG_TRANSLUCENT : 0);
        int flags =
            VertexLayout.flags(
                kinds, q >= 0 ? quads.mark(q) : 0, shaded ? brightness(x, y, z) : 255);
        for (int k = 0; k < 4; k++) {
          out.putShort((short) x[k]).putShort((short) y[k]).putShort((short) z[k]);
          if (texture < 0) {
            // The white block is flat, so its middle serves whatever the tile wrote for u and v.
            out.putShort((short) atlasCoordinate(atlas, cell.column(), TEXTURE_UNITS / 2));
            out.putShort((short) atlasCoordinate(atlas, cell.row(), TEXTURE_UNITS / 2));
          } else {
            out.putShort((short) atlasCoordinate(atlas, cell.column(), quads.vertex(q, 5 * k + 3)));
            out.putShort((short) atlasCoordinate(atlas, cell.row(), quads.vertex(q, 5 * k + 4)));
          }
          out.putShort((short) flags);
          int rgb = tinted ? tint : 0xFFFFFF;
          out.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 0xff);
          // The bounds are of the tile's own faces: the floor is a sixty-fourth under them.
          if (!floor) {
            lowest = Math.min(lowest, y[k]);
            highest = Math.max(highest, y[k]);
          }
        }
        kept++;
      }
    }
    out.flip();
    var bounds =
        new Bounds(
            Math.toIntExact(tile.tx() * 64),
            Math.toIntExact(tile.tz() * 64),
            kept == 0 ? 0 : (int) Math.floorDiv(lowest, (long) VertexLayout.UNITS),
            kept == 0 ? 0 : (int) Math.ceilDiv(highest, VertexLayout.UNITS),
            Math.floorDiv(originX + minX, VertexLayout.UNITS),
            Math.ceilDiv(originX + maxX, VertexLayout.UNITS),
            Math.floorDiv(originZ + minZ, VertexLayout.UNITS),
            Math.ceilDiv(originZ + maxZ, VertexLayout.UNITS));
    int detail = skin ? TilePlan.SKIN : tile.detail();
    return new Built(new TileMesh(key, detail, out, kept, kept - opaque, bounds), dropped);
  }

  /// Quads a mesh has that its tile does not: the walls of a skin, and the caps and the floor of a
  /// shell.
  ///
  /// @param sources for each quad, the quad of the tile it takes its shade and mark from, or -1 for
  ///   one that is not shaded and has no mark
  /// @param corners for each quad, the x, y and z of its four corners, in units from the tile's
  ///   corner
  /// @param colors for each quad its flat color as RGB, [#AS_SOURCE] for one drawn with the texture
  ///   and tint of its source, or [#FLOOR]
  private record Added(int[] sources, long[] corners, int[] colors) {
    static final int AS_SOURCE = -1;
    static final int FLOOR = -2;
    static final Added NONE = new Added(new int[0], new long[0], new int[0]);

    int count() {
      return sources.length;
    }

    Added and(Added more) {
      if (more.count() == 0) return this;
      if (count() == 0) return more;
      int[] allSources = Arrays.copyOf(sources, count() + more.count());
      long[] allCorners = Arrays.copyOf(corners, corners.length + more.corners.length);
      int[] allColors = Arrays.copyOf(colors, count() + more.count());
      System.arraycopy(more.sources, 0, allSources, count(), more.count());
      System.arraycopy(more.corners, 0, allCorners, corners.length, more.corners.length);
      System.arraycopy(more.colors, 0, allColors, count(), more.count());
      return new Added(allSources, allCorners, allColors);
    }
  }

  /// What a skin draws of a tile.
  ///
  /// @param keep the tile's quads that are tops
  /// @param walls the walls that close the steps between them
  private record Skin(boolean[] keep, Added walls) {}

  /// The tint of a floor, which nothing reads: the renderer draws a quad marked with
  /// [VertexLayout#FLAG_BACKSTOP] in the theme's own dark color.
  private static final int FLOOR_RGB = 0;

  // The looks a side of a cell of a skin tells apart when it says which covers most of its wall.
  private static final int LOOKS = 4;

  // A wall of a skin taller than this many blocks is drawn in bands.
  private static final int TALL_WALL = 8;

  // The sides of a cell of a skin, as the step to the cell beside it.
  private static final int[] SIDE_X = {-1, 1, 0, 0};
  private static final int[] SIDE_Z = {0, 0, -1, 1};

  /// The quads a skin keeps and the walls it adds. A top is, of the quads that face up and cover
  /// their block, the one with the highest vertex in each cell of the tile, in each of the opaque
  /// and translucent quads. A face that does not cover its block, such as the top of a torch or a
  /// fence post, would be stretched over four blocks.
  ///
  /// A wall closes the side of an opaque top. Beside a lower top in the tile it goes down to that
  /// top. Beside a cell with no top, and at the tile's edge, where the next tile's tops are not
  /// known, it goes down to the lowest face the tile has on that side of the cell, and at the edge
  /// at least to the lowest floor of the cell's own blocks along it, which is under a tree's leaves
  /// and under any cave. The next tile's top there is no lower: under its lowest floor a block is
  /// solid, and a solid block beside lower ground has its side in the tile.
  private static Skin skinQuads(
      SceneTile.Quads quads, long tx, long tz, int[] slots, AtlasBuilder atlas) {
    long originX = tx * VertexLayout.TILE_UNITS;
    long originZ = tz * VertexLayout.TILE_UNITS;
    // The cells of the tile's columns, for the opaque quads and then the translucent ones, so that
    // a tile of tens of thousands of quads makes no garbage for the collector to stop for.
    int cells = (int) (VertexLayout.TILE_UNITS / SKIN_CELL);
    int columns = VertexLayout.TILE_UNITS / VertexLayout.UNITS;
    int n = quads.count();
    int[] best = new int[2 * cells * cells];
    long[] top = new long[best.length];
    Arrays.fill(best, -1);
    // The lowest opaque face up of each block, for the walls at the tile's edge.
    long[] floor = new long[columns * columns];
    Arrays.fill(floor, Long.MAX_VALUE);
    long[] x = new long[4];
    long[] y = new long[4];
    long[] z = new long[4];
    for (int q = 0; q < n; q++) {
      if (!corners(quads, q, originX, originZ, x, y, z) || !facesUp(x, y, z)) continue;
      long left = min(x);
      long front = min(z);
      if (max(x) - left < VertexLayout.UNITS || max(z) - front < VertexLayout.UNITS) continue;
      long height = max(y);
      long cellX = Math.floorDiv(left, SKIN_CELL);
      long cellZ = Math.floorDiv(front, SKIN_CELL);
      if (cellX < 0 || cellX >= cells || cellZ < 0 || cellZ >= cells) continue;
      boolean water = quads.translucent(q) != 0;
      // The phase is in the index, so water above terrain does not take its place.
      int at = (int) ((water ? cells : 0) + cellZ) * cells + (int) cellX;
      if (best[at] < 0 || height > top[at]) {
        top[at] = height;
        best[at] = q;
      }
      if (!water) {
        int column =
            (int) Math.floorDiv(front, (long) VertexLayout.UNITS) * columns
                + (int) Math.floorDiv(left, (long) VertexLayout.UNITS);
        floor[column] = Math.min(floor[column], height);
      }
    }
    var keep = new boolean[n];
    for (int q : best) if (q >= 0) keep[q] = true;

    // The lowest face standing on each side of each cell.
    int sides = 4 * cells * cells;
    long[] low = new long[sides];
    Arrays.fill(low, Long.MAX_VALUE);
    standingFaces(
        quads, originX, originZ, best, (at, foot, head, q) -> low[at] = Math.min(low[at], foot));

    // Where the wall of each side ends, for the sides that have one.
    long[] foot = new long[sides];
    Arrays.fill(foot, Long.MAX_VALUE);
    for (int cz = 0; cz < cells; cz++) {
      for (int cx = 0; cx < cells; cx++) {
        int cell = cz * cells + cx;
        if (best[cell] < 0) continue;
        for (int side = 0; side < 4; side++) {
          int nx = cx + SIDE_X[side];
          int nz = cz + SIDE_Z[side];
          boolean edge = nx < 0 || nx >= cells || nz < 0 || nz >= cells;
          long bottom = low[4 * cell + side];
          if (!edge && best[nz * cells + nx] >= 0) {
            bottom = top[nz * cells + nx];
          } else if (edge) {
            for (int block = 0; block < 2; block++) {
              int bx = SIDE_X[side] == 0 ? 2 * cx + block : 2 * cx + (SIDE_X[side] > 0 ? 1 : 0);
              int bz = SIDE_Z[side] == 0 ? 2 * cz + block : 2 * cz + (SIDE_Z[side] > 0 ? 1 : 0);
              bottom = Math.min(bottom, floor[bz * columns + bx]);
            }
          }
          if (bottom >= top[cell]) continue;
          foot[4 * cell + side] = bottom;
        }
      }
    }

    // What stands on the side of each wall. A wall of a few blocks is one quad, colored as most of
    // what stands there: the leaves of a tree and not its trunk, the rock of a step and not the
    // strip of grass or snow at its top. Each side remembers the first few looks it meets, which
    // are a texture and a tint, and how much of the wall each covers. A taller wall, such as a
    // cliff or the cut side of the terrain, remembers the face on each of its blocks instead, so
    // that it can be drawn in bands: stone over deepslate, as the whole tile beside it shows.
    int[] lookKey = new int[LOOKS * sides];
    int[] lookTint = new int[LOOKS * sides];
    long[] lookCover = new long[LOOKS * sides];
    int[] lookQuad = new int[LOOKS * sides];
    int[][] bands = new int[sides][];
    int units = VertexLayout.UNITS;
    standingFaces(
        quads,
        originX,
        originZ,
        best,
        (at, low0, high0, q) -> {
          if (foot[at] == Long.MAX_VALUE) return;
          long from = Math.max(low0, foot[at]);
          long to = Math.min(high0, top[at / 4]);
          if (to <= from) return;
          int blocks = (int) -Math.floorDiv(-(top[at / 4] - foot[at]), (long) units);
          if (blocks > TALL_WALL) {
            if (bands[at] == null) bands[at] = new int[blocks];
            int first = (int) Math.floorDiv(from - foot[at], (long) units);
            int last = (int) -Math.floorDiv(-(to - foot[at]), (long) units) - 1;
            for (int block = first; block <= last; block++)
              if (bands[at][block] == 0) bands[at][block] = q + 1;
            return;
          }
          int key = quads.texture(q) + 2;
          int tint = quads.tint(q);
          for (int slot = LOOKS * at; slot < LOOKS * at + LOOKS; slot++) {
            if (lookKey[slot] == 0) {
              lookKey[slot] = key;
              lookTint[slot] = tint;
              lookQuad[slot] = q;
            }
            if (lookKey[slot] == key && lookTint[slot] == tint) {
              lookCover[slot] += to - from;
              return;
            }
          }
        });

    // The walls: for each its quad, its lowest and highest y, and its side.
    int walls = 0;
    int[] sources = new int[sides];
    long[] spans = new long[2 * sides];
    int[] wallSides = new int[sides];
    for (int at = 0; at < sides; at++) {
      if (foot[at] == Long.MAX_VALUE) continue;
      int[] band = bands[at];
      if (band == null) {
        int source = best[at / 4];
        long most = 0;
        for (int slot = LOOKS * at; slot < LOOKS * at + LOOKS; slot++) {
          if (lookCover[slot] > most) {
            most = lookCover[slot];
            source = lookQuad[slot];
          }
        }
        if (walls == sources.length) {
          sources = Arrays.copyOf(sources, 2 * walls);
          spans = Arrays.copyOf(spans, 4 * walls);
          wallSides = Arrays.copyOf(wallSides, 2 * walls);
        }
        sources[walls] = source;
        spans[2 * walls] = foot[at];
        spans[2 * walls + 1] = top[at / 4];
        wallSides[walls++] = at;
        continue;
      }
      // A block with no face is a cave the wall passes, drawn as the band it is in. A band of one
      // block, a vein of ore, joins the band under it, since a skin is for a camera too far to
      // see it.
      int start = 0;
      while (start < band.length) {
        int source = band[start];
        int end = start + 1;
        for (; end < band.length; end++) {
          if (band[end] == 0) continue;
          if (source == 0) source = band[end];
          else if (!sameLook(quads, band[end], source)) break;
        }
        // It joins the band under it, too, when the vein between them did and they look alike.
        boolean under = walls > 0 && wallSides[walls - 1] == at;
        boolean joins =
            under
                && (end - start < 2
                    || (source != 0 && sameLook(quads, source, sources[walls - 1] + 1)));
        if (joins) {
          spans[2 * walls - 1] = foot[at] + (long) end * units;
        } else {
          if (walls == sources.length) {
            sources = Arrays.copyOf(sources, 2 * walls);
            spans = Arrays.copyOf(spans, 4 * walls);
            wallSides = Arrays.copyOf(wallSides, 2 * walls);
          }
          sources[walls] = source == 0 ? best[at / 4] : source - 1;
          spans[2 * walls] = foot[at] + (long) start * units;
          spans[2 * walls + 1] = foot[at] + (long) end * units;
          wallSides[walls++] = at;
        }
        start = end;
      }
      // The last band ends where the top is, which need not be at the top of a block.
      spans[2 * walls - 1] = top[at / 4];
    }

    long[] corners = new long[12 * walls];
    int[] colors = new int[walls];
    for (int wall = 0; wall < walls; wall++) {
      int at = wallSides[wall];
      int cell = at / 4;
      int side = at % 4;
      long x0 = (cell % cells) * SKIN_CELL;
      long z0 = (cell / cells) * SKIN_CELL;
      long x1 = x0 + SKIN_CELL;
      long z1 = z0 + SKIN_CELL;
      // The two ends of the side, along the cell's edge.
      long ax = side == 1 ? x1 : x0;
      long az = side == 3 ? z1 : z0;
      long bx = side == 0 ? x0 : x1;
      long bz = side == 2 ? z0 : z1;
      long[] ys = {spans[2 * wall + 1], spans[2 * wall], spans[2 * wall], spans[2 * wall + 1]};
      for (int k = 0; k < 4; k++) {
        corners[12 * wall + 3 * k] = k < 2 ? ax : bx;
        corners[12 * wall + 3 * k + 1] = ys[k];
        corners[12 * wall + 3 * k + 2] = k < 2 ? az : bz;
      }
      colors[wall] = color(quads, sources[wall], slots, atlas);
    }
    return new Skin(keep, new Added(Arrays.copyOf(sources, walls), corners, colors));
  }

  /// Whether two faces, given as a quad's index and one, have one texture and one tint.
  private static boolean sameLook(SceneTile.Quads quads, int a, int b) {
    return quads.texture(a - 1) == quads.texture(b - 1) && quads.tint(a - 1) == quads.tint(b - 1);
  }

  /// The color of a quad from too far to see its texture: the texture's mean color, tinted as the
  /// quad is, or the tint alone for a quad with no texture.
  private static int color(SceneTile.Quads quads, int q, int[] slots, AtlasBuilder atlas) {
    int texture = quads.texture(q);
    int tint = quads.tint(q);
    if (texture < 0) return tint < 0 ? AtlasBuilder.RGB : tint;
    int mean = atlas.color(slots[texture]);
    return tint < 0 ? mean : AtlasBuilder.tinted(mean, tint);
  }

  /// A face standing on a side of a cell of a skin.
  @FunctionalInterface
  private interface StandingFace {
    /// @param side four times the cell and the side: 0 toward lower x, 1 higher x, 2 lower z, 3
    ///   higher z
    void on(int side, long low, long high, int quad);
  }

  /// Calls `found` for each opaque face that stands on a side of a cell with an opaque top. A face
  /// on the line between two cells is on a side of each. One through the middle of a cell is the
  /// side of a block whose neighbor in the cell is empty, and it stands for both of the cell's
  /// sides across it, since the cell's top is drawn out to them.
  private static void standingFaces(
      SceneTile.Quads quads, long originX, long originZ, int[] best, StandingFace found) {
    int cells = (int) (VertexLayout.TILE_UNITS / SKIN_CELL);
    long[] x = new long[4];
    long[] y = new long[4];
    long[] z = new long[4];
    for (int q = 0; q < quads.count(); q++) {
      if (quads.translucent(q) != 0 || !corners(quads, q, originX, originZ, x, y, z)) continue;
      boolean alongZ = min(x) == max(x);
      boolean alongX = min(z) == max(z);
      if (alongZ == alongX || min(y) == max(y)) continue;
      // The plane the face stands in, across it, and where it is along it.
      long plane = alongZ ? x[0] : z[0];
      long along = alongZ ? min(z) : min(x);
      if (Math.floorMod(plane, (long) VertexLayout.UNITS) != 0) continue;
      long row = Math.floorDiv(along, SKIN_CELL);
      if (row < 0 || row >= cells) continue;
      long before = Math.floorDiv(plane - 1, SKIN_CELL);
      long after = Math.floorDiv(plane, SKIN_CELL);
      for (int half = 0; half < (before == after ? 1 : 2); half++) {
        long across = half == 0 ? before : after;
        if (across < 0 || across >= cells) continue;
        int cell = (int) (alongZ ? row * cells + across : across * cells + row);
        if (best[cell] < 0) continue;
        for (int side = alongZ ? 0 : 2; side < (alongZ ? 2 : 4); side++) {
          boolean far = (side & 1) == 1;
          if (before != after && far != (half == 0)) continue;
          found.on(4 * cell + side, min(y), max(y), q);
        }
      }
    }
  }

  /// Reads the corners of a quad, in units from the tile's corner, and says whether they all fit a
  /// vertex.
  private static boolean corners(
      SceneTile.Quads quads, int q, long originX, long originZ, long[] x, long[] y, long[] z) {
    boolean fits = true;
    for (int k = 0; k < 4; k++) {
      x[k] = quads.vertex(q, 5 * k) - originX;
      y[k] = quads.vertex(q, 5 * k + 1);
      z[k] = quads.vertex(q, 5 * k + 2) - originZ;
      fits &= fits(x[k]) && fits(y[k]) && fits(z[k]);
    }
    return fits;
  }

  private static long min(long[] v) {
    return Math.min(Math.min(v[0], v[1]), Math.min(v[2], v[3]));
  }

  private static long max(long[] v) {
    return Math.max(Math.max(v[0], v[1]), Math.max(v[2], v[3]));
  }

  /// How far under the open ground a face is, in blocks, before [#build] with a shell leaves it
  /// out. A tree is under ten, and a ravine's wall is kept by the ground beside it.
  static final int BURIED_DEPTH = 16;

  /// The quads a shell keeps, as [#build] says.
  private static boolean[] shellQuads(SceneTile.Quads quads, long tx, long tz) {
    long originX = tx * VertexLayout.TILE_UNITS;
    long originZ = tz * VertexLayout.TILE_UNITS;
    int columns = VertexLayout.TILE_UNITS / VertexLayout.UNITS;
    int n = quads.count();
    int[] ground = new int[columns * columns];
    Arrays.fill(ground, Integer.MIN_VALUE);
    // Where each quad is: its column, its highest block, and which way it faces: 0 up, 1 down, 2
    // along x, 3 along z.
    int[] column = new int[n];
    int[] height = new int[n];
    byte[] facing = new byte[n];
    boolean[] known = new boolean[n];
    long[] x = new long[4];
    long[] y = new long[4];
    long[] z = new long[4];
    for (int q = 0; q < n; q++) {
      long left = Long.MAX_VALUE;
      long front = Long.MAX_VALUE;
      long top = Long.MIN_VALUE;
      boolean fits = true;
      for (int k = 0; k < 4; k++) {
        x[k] = quads.vertex(q, 5 * k) - originX;
        y[k] = quads.vertex(q, 5 * k + 1);
        z[k] = quads.vertex(q, 5 * k + 2) - originZ;
        fits &= fits(x[k]) && fits(y[k]) && fits(z[k]);
        left = Math.min(left, x[k]);
        front = Math.min(front, z[k]);
        top = Math.max(top, y[k]);
      }
      if (!fits) continue;
      long bx = Math.floorDiv(left, (long) VertexLayout.UNITS);
      long bz = Math.floorDiv(front, (long) VertexLayout.UNITS);
      // A quad outside the tile's own columns is kept, as its neighbors are not known.
      if (bx < 0 || bx >= columns || bz < 0 || bz >= columns) continue;
      long ax = x[2] - x[0];
      long ay = y[2] - y[0];
      long az = z[2] - z[0];
      long cx = x[3] - x[1];
      long cy = y[3] - y[1];
      long cz = z[3] - z[1];
      long nx = Math.abs(ay * cz - az * cy);
      long ny = az * cx - ax * cz;
      long nz = Math.abs(ax * cy - ay * cx);
      known[q] = true;
      column[q] = (int) (bz * columns + bx);
      height[q] = (int) Math.floorDiv(top, (long) VertexLayout.UNITS);
      if (Math.abs(ny) >= nx && Math.abs(ny) >= nz) {
        facing[q] = (byte) (ny > 0 ? 0 : 1);
        if (ny > 0 && quads.translucent(q) == 0)
          ground[column[q]] = Math.max(ground[column[q]], height[q]);
      } else {
        facing[q] = (byte) (nz >= nx ? 3 : 2);
      }
    }
    var keep = new boolean[n];
    for (int q = 0; q < n; q++) {
      keep[q] = true;
      if (!known[q]) continue;
      int own = ground[column[q]];
      if (own == Integer.MIN_VALUE) continue;
      int lowest = own;
      if (facing[q] >= 2) {
        // The wall stands between this column and the one before it along its axis.
        int bx = column[q] % columns;
        int bz = column[q] / columns;
        int other =
            facing[q] == 2 ? (bx > 0 ? column[q] - 1 : -1) : (bz > 0 ? column[q] - columns : -1);
        if (other < 0) continue;
        if (ground[other] == Integer.MIN_VALUE) continue;
        lowest = Math.min(own, ground[other]);
      }
      keep[q] = height[q] > lowest - BURIED_DEPTH;
    }
    return keep;
  }

  /// The caps a shell adds: a face over each cell of the cut side of the terrain that has none and
  /// is shut in by solid ones.
  ///
  /// The cut side is found from the tile itself, which does not say where its snapshot ends. A
  /// column stands at the cut when nothing is known of the column beside it, which is one with no
  /// ground in the tile or one over the tile's edge, and the lowest cell of the column has its face
  /// on that side. Between two columns of terrain the lowest cell of neither shows a side, since
  /// the bottom of the world is solid. On such a side every solid cell has its face, so a cell with
  /// none is not solid: a cave, or a pool in one, or the open air.
  ///
  /// Which it is, is read off the cut itself. The air over the highest face that hides what is
  /// behind it ([AtlasBuilder#hides]) is open, and so is every cell without such a face that is
  /// joined to it through cells of the same kind, above, below and to either side along the cut:
  /// the air under a bridge or an overhang, which reaches the sky sideways, and the air under the
  /// leaves of a tree, since leaves do not hide. A cell that is not joined to it is the inside of a
  /// cave, and is capped however near the ground it is: a cave near the ground runs on under higher
  /// ground, where its faces are left out, and a camera level with it saw through its opening to
  /// the canvas. A cap is drawn as the nearest face below it on the same side.
  ///
  /// The cut is followed only inside the tile. The air under an overhang that reaches the sky only
  /// in the tile beside this one is capped, as if it were a cave.
  private static Added capQuads(
      SceneTile.Quads quads, long tx, long tz, int[] slots, AtlasBuilder atlas) {
    long originX = tx * VertexLayout.TILE_UNITS;
    long originZ = tz * VertexLayout.TILE_UNITS;
    int units = VertexLayout.UNITS;
    int columns = VertexLayout.TILE_UNITS / units;
    int n = quads.count();
    // Whether each column has ground, as a shell finds it, and the lowest face up or down in it.
    boolean[] ground = new boolean[columns * columns];
    long[] bottom = new long[columns * columns];
    Arrays.fill(bottom, Long.MAX_VALUE);
    long lowest = Long.MAX_VALUE;
    long highest = Long.MIN_VALUE;
    long[] x = new long[4];
    long[] y = new long[4];
    long[] z = new long[4];
    for (int q = 0; q < n; q++) {
      if (!corners(quads, q, originX, originZ, x, y, z)) continue;
      lowest = Math.min(lowest, min(y));
      highest = Math.max(highest, max(y));
      if (min(y) != max(y)) continue;
      long bx = Math.floorDiv(min(x), (long) units);
      long bz = Math.floorDiv(min(z), (long) units);
      if (bx < 0 || bx >= columns || bz < 0 || bz >= columns) continue;
      int column = (int) (bz * columns + bx);
      bottom[column] = Math.min(bottom[column], y[0]);
      if (quads.translucent(q) == 0 && facesUp(x, y, z)) ground[column] = true;
    }
    if (lowest == Long.MAX_VALUE) return Added.NONE;
    int base = (int) Math.floorDiv(lowest, (long) units);
    // A row more than the faces reach, which is the sky over the highest of them.
    int rows = (int) -Math.floorDiv(-highest, (long) units) - base + 1;
    // For each side of each column that may be at the cut, the face on each of its cells, as the
    // quad's index and one, and the highest cell with a face that hides. The sides are as a
    // skin's: 0 toward lower x, 1 higher x, 2 lower z, 3 higher z.
    int[][] faces = new int[4 * columns * columns][];
    int[] solid = new int[faces.length];
    Arrays.fill(solid, Integer.MIN_VALUE);
    boolean[] hides = new boolean[slots.length];
    for (int texture = 0; texture < slots.length; texture++)
      hides[texture] = atlas.hides(slots[texture]);
    for (int q = 0; q < n; q++) {
      if (quads.translucent(q) != 0 || !corners(quads, q, originX, originZ, x, y, z)) continue;
      boolean alongZ = min(x) == max(x);
      boolean alongX = min(z) == max(z);
      if (alongZ == alongX || min(y) == max(y)) continue;
      long plane = alongZ ? x[0] : z[0];
      long along = alongZ ? min(z) : min(x);
      long width = (alongZ ? max(z) : max(x)) - along;
      // Only a face that covers the side of its block says the block is solid.
      if (Math.floorMod(plane, (long) units) != 0
          || Math.floorMod(along, (long) units) != 0
          || width != units) continue;
      long p = Math.floorDiv(plane, (long) units);
      long r = Math.floorDiv(along, (long) units);
      if (r < 0 || r >= columns || p < 0 || p > columns) continue;
      int before = p > 0 ? (int) (alongZ ? r * columns + p - 1 : (p - 1) * columns + r) : -1;
      int after = p < columns ? (int) (alongZ ? r * columns + p : p * columns + r) : -1;
      boolean beforeKnown = before >= 0 && ground[before];
      boolean afterKnown = after >= 0 && ground[after];
      if (beforeKnown == afterKnown) continue;
      int side = beforeKnown ? 4 * before + (alongZ ? 1 : 3) : 4 * after + (alongZ ? 0 : 2);
      int first = (int) Math.floorDiv(min(y), (long) units);
      int last = (int) -Math.floorDiv(-max(y), (long) units) - 1;
      if (faces[side] == null) faces[side] = new int[rows];
      int texture = quads.texture(q);
      boolean hiding = texture < 0 || hides[texture];
      // A block of grass has two faces on a side, its earth and the grass that hangs over it. The
      // one that hides is the one kept, so the air does not go through the block.
      for (int cell = first; cell <= last; cell++)
        if (hiding || faces[side][cell - base] == 0) faces[side][cell - base] = q + 1;
      if (hiding) solid[side] = Math.max(solid[side], last);
    }
    // The sides at the cut: the lowest cell of the column shows its side only where nothing is
    // beside it.
    int[] foot = new int[faces.length];
    Arrays.fill(foot, Integer.MIN_VALUE);
    for (int side = 0; side < faces.length; side++) {
      int[] on = faces[side];
      if (on == null || bottom[side / 4] == Long.MAX_VALUE) continue;
      int lowestCell = (int) Math.floorDiv(bottom[side / 4], (long) units);
      if (lowestCell < base || lowestCell >= base + rows || on[lowestCell - base] == 0) continue;
      foot[side] = lowestCell;
    }
    // The cells of the cut that the sky reaches. A cell lets the air through when it has no face
    // or one that does not hide.
    boolean[][] open = new boolean[faces.length][];
    var reached = new ArrayDeque<int[]>();
    for (int side = 0; side < faces.length; side++) {
      if (foot[side] == Integer.MIN_VALUE) continue;
      open[side] = new boolean[rows];
      for (int cell = Math.max(solid[side] + 1, base); cell < base + rows; cell++) {
        open[side][cell - base] = true;
        reached.add(new int[] {side, cell});
      }
    }
    while (!reached.isEmpty()) {
      int[] from = reached.poll();
      int side = from[0];
      int column = side / 4;
      // Along the cut the next column is the next along z for a side that looks along x, and the
      // next along x for one that looks along z.
      boolean alongZ = side % 4 < 2;
      int place = alongZ ? column / columns : column % columns;
      int step = alongZ ? columns : 1;
      int[] besideSides = {
        side, side, place > 0 ? side - 4 * step : -1, place < columns - 1 ? side + 4 * step : -1
      };
      int[] besideCells = {from[1] - 1, from[1] + 1, from[1], from[1]};
      for (int k = 0; k < 4; k++) {
        int to = besideSides[k];
        int cell = besideCells[k];
        if (to < 0 || open[to] == null || cell < base || cell >= base + rows) continue;
        if (open[to][cell - base]) continue;
        int face = faces[to][cell - base];
        if (face != 0 && (quads.texture(face - 1) < 0 || hides[quads.texture(face - 1)])) continue;
        open[to][cell - base] = true;
        reached.add(new int[] {to, cell});
      }
    }
    int caps = 0;
    for (int pass = 0; pass < 2; pass++) {
      int[] sources = new int[caps];
      long[] cornersOf = new long[12 * caps];
      int[] colors = new int[caps];
      Arrays.fill(colors, Added.AS_SOURCE);
      int at = 0;
      for (int side = 0; side < faces.length; side++) {
        if (foot[side] == Integer.MIN_VALUE) continue;
        int[] on = faces[side];
        int source = 0;
        for (int cell = foot[side]; cell < solid[side]; cell++) {
          int face = on[cell - base];
          if (face != 0) {
            source = face - 1;
            continue;
          }
          if (open[side][cell - base]) continue;
          if (pass == 1) {
            corners(quads, source, originX, originZ, x, y, z);
            long low = min(y);
            for (int k = 0; k < 4; k++) {
              cornersOf[12 * at + 3 * k] = x[k];
              cornersOf[12 * at + 3 * k + 1] = (long) (y[k] == low ? cell : cell + 1) * units;
              cornersOf[12 * at + 3 * k + 2] = z[k];
            }
            sources[at] = source;
          }
          at++;
        }
      }
      if (pass == 0) caps = at;
      else return new Added(sources, cornersOf, colors);
    }
    throw new AssertionError();
  }

  /// The floor a shell and a skin add: dark quads under every column of the tile that has ground, a
  /// sixty-fourth of a block under the tile's lowest face.
  ///
  /// The mouth of a cave in the open ground shows what is behind the faces a shell leaves out,
  /// which was the canvas: light blots in dark rock, in the light theme. Whatever a camera sees
  /// through a mouth now ends on the floor, on the side of the terrain or on a face that was kept.
  /// The floor lies at the bottom of the world, where the tile's lowest faces are, so the floors of
  /// the tiles of a view meet, and no look between two of them goes under one. It is drawn in one
  /// dark color with no shading ([VertexLayout#FLAG_BACKSTOP]), so it reads as the dark of a cave
  /// and its depth does not show. Columns with no ground have none, so the floor does not stand out
  /// past the side of the terrain. It is that little under the lowest face and not level with it,
  /// since the lowest face of thin ground is one that is drawn, and two faces in one plane flicker.
  private static Added floorQuads(SceneTile.Quads quads, long tx, long tz) {
    long originX = tx * VertexLayout.TILE_UNITS;
    long originZ = tz * VertexLayout.TILE_UNITS;
    int units = VertexLayout.UNITS;
    int columns = VertexLayout.TILE_UNITS / units;
    boolean[] ground = new boolean[columns * columns];
    long lowest = Long.MAX_VALUE;
    long[] x = new long[4];
    long[] y = new long[4];
    long[] z = new long[4];
    for (int q = 0; q < quads.count(); q++) {
      if (!corners(quads, q, originX, originZ, x, y, z)) continue;
      lowest = Math.min(lowest, min(y));
      if (min(y) != max(y) || quads.translucent(q) != 0 || !facesUp(x, y, z)) continue;
      long bx = Math.floorDiv(min(x), (long) units);
      long bz = Math.floorDiv(min(z), (long) units);
      if (bx < 0 || bx >= columns || bz < 0 || bz >= columns) continue;
      ground[(int) (bz * columns + bx)] = true;
    }
    // Rectangles that cover the columns with ground: the runs of each row, each joined to the same
    // run of the rows before it. A tile that is all ground has one.
    int count = 0;
    int[] rectangles = new int[4 * columns * columns];
    int[] openAt = new int[columns];
    Arrays.fill(openAt, -1);
    for (int row = 0; row < columns; row++) {
      for (int start = 0; start < columns; ) {
        if (!ground[row * columns + start]) {
          start++;
          continue;
        }
        int end = start;
        while (end < columns && ground[row * columns + end]) end++;
        int above = openAt[start];
        boolean joins =
            above >= 0 && rectangles[4 * above + 1] == end && rectangles[4 * above + 3] == row;
        if (joins) {
          rectangles[4 * above + 3] = row + 1;
        } else {
          rectangles[4 * count] = start;
          rectangles[4 * count + 1] = end;
          rectangles[4 * count + 2] = row;
          rectangles[4 * count + 3] = row + 1;
          openAt[start] = count++;
        }
        start = end;
      }
    }
    int[] sources = new int[count];
    Arrays.fill(sources, -1);
    int[] colors = new int[count];
    Arrays.fill(colors, Added.FLOOR);
    long[] cornersOf = new long[12 * count];
    for (int at = 0; at < count; at++) {
      long x0 = (long) rectangles[4 * at] * units;
      long x1 = (long) rectangles[4 * at + 1] * units;
      long z0 = (long) rectangles[4 * at + 2] * units;
      long z1 = (long) rectangles[4 * at + 3] * units;
      long[] xs = {x0, x0, x1, x1};
      long[] zs = {z0, z1, z1, z0};
      for (int k = 0; k < 4; k++) {
        cornersOf[12 * at + 3 * k] = xs[k];
        cornersOf[12 * at + 3 * k + 1] = lowest - 1;
        cornersOf[12 * at + 3 * k + 2] = zs[k];
      }
    }
    return new Added(sources, cornersOf, colors);
  }

  /// A skin's column is this many units across, two blocks, and its quad is stretched to fill it.
  private static final long SKIN_CELL = 2L * VertexLayout.UNITS;

  /// Stretches a block's quad of a skin to the whole of the two by two blocks it stands in, from
  /// the block's own edges to the edges of that cell, so a quarter of the quads cover the ground.
  private static void widen(long[] x, long[] z) {
    long left = Math.min(Math.min(x[0], x[1]), Math.min(x[2], x[3]));
    long front = Math.min(Math.min(z[0], z[1]), Math.min(z[2], z[3]));
    long cellX = Math.floorDiv(left, SKIN_CELL) * SKIN_CELL;
    long cellZ = Math.floorDiv(front, SKIN_CELL) * SKIN_CELL;
    for (int k = 0; k < 4; k++) {
      x[k] = x[k] == left ? cellX : cellX + SKIN_CELL;
      z[k] = z[k] == front ? cellZ : cellZ + SKIN_CELL;
    }
  }

  /// Whether the quad's diagonals say it looks up, as [#brightness] does for shading.
  private static boolean facesUp(long[] x, long[] y, long[] z) {
    long ax = x[2] - x[0];
    long ay = y[2] - y[0];
    long az = z[2] - z[0];
    long bx = x[3] - x[1];
    long by = y[3] - y[1];
    long bz = z[3] - z[1];
    long nx = Math.abs(ay * bz - az * by);
    long ny = az * bx - ax * bz;
    long nz = Math.abs(ax * by - ay * bx);
    return ny > 0 && ny >= nx && ny >= nz;
  }

  private static boolean fits(long position) {
    return position >= Short.MIN_VALUE && position <= Short.MAX_VALUE;
  }

  /// The normalized 16-bit atlas coordinate of `t`, a tile coordinate in the texture of the cell at
  /// `index` along the axis, where 0 to 1024 runs across the texture. A coordinate outside the
  /// texture is held to its edge, because the atlas puts another texture beside it: a face that
  /// repeats its texture shows its edge instead, which models from a resource pack do not do. The
  /// far edge is one step inside, so a sampler that rounds up still reads this texture.
  private static int atlasCoordinate(AtlasBuilder atlas, int index, int t) {
    long side = atlas.side();
    long size = atlas.cell();
    long start = index * size;
    long low = ceilDiv(start * 65535, side);
    long high = ceilDiv((start + size) * 65535, side) - 1;
    long across = Math.max(0, Math.min(t, TEXTURE_UNITS));
    long raw = ceilDiv((start * TEXTURE_UNITS + across * size) * 65535, side * TEXTURE_UNITS);
    return (int) Math.max(low, Math.min(high, raw));
  }

  private static long ceilDiv(long a, long b) {
    return -Math.floorDiv(-a, b);
  }

  /// The side the quad faces by its diagonals, as the game shades it, from 0 to 255. A quad with no
  /// area is not shaded.
  private static int brightness(long[] x, long[] y, long[] z) {
    long ax = x[2] - x[0];
    long ay = y[2] - y[0];
    long az = z[2] - z[0];
    long bx = x[3] - x[1];
    long by = y[3] - y[1];
    long bz = z[3] - z[1];
    long nx = Math.abs(ay * bz - az * by);
    long ny = az * bx - ax * bz;
    long nz = Math.abs(ax * by - ay * bx);
    if (nx == 0 && ny == 0 && nz == 0) return 255;
    double level;
    if (Math.abs(ny) >= nx && Math.abs(ny) >= nz) level = ny > 0 ? UP : DOWN;
    else if (nz >= nx) level = ALONG_Z;
    else level = ALONG_X;
    return (int) Math.round(level * 255);
  }
}
