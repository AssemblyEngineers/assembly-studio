package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import org.assemblyengine.studio.serve.SceneTile;
import org.jspecify.annotations.Nullable;

/// Packs [SceneTile] geometry into the [VertexLayout] used by [TileMesh].
///
/// Runs on a worker and uses the shared atlas to resolve texture slots. Source quads keep their
/// relative order within each opacity group. Opaque quads, including generated geometry, precede
/// translucent quads so each group can be drawn as a contiguous range.
final class MeshBuilder {
  private MeshBuilder() {}

  /// A mesh and the count of quads that could not be put in it.
  ///
  /// @param dropped selected quads skipped because a checked vertex coordinate exceeds the signed
  ///   16-bit range. For y, this covers rows outside -512 through 511 at 64 units per block.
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

    /// Near-surface geometry, with caps on enclosed openings at cut edges and a floor below.
    SHELL,

    /// The tops of the ground and the walls between them, for a far camera.
    SKIN,

    /// Every quad of a world tile, with the same caps and floor as [#SHELL]. It keeps the interiors
    /// a shell drops below the highest top of a column, for an eye inside a building or a cut that
    /// opens one.
    FULL
  }

  static Built build(String key, SceneTile tile, AtlasBuilder atlas) {
    return build(key, tile, atlas, Form.ALL);
  }

  /// Builds the requested representation of a tile.
  ///
  /// A [Form#SKIN] stretches the highest qualifying opaque and translucent tops in each two by two
  /// block cell across that cell. It adds walls where opaque tops drop in height so cliffs still
  /// look solid from a distance. The result uses detail [TilePlan#SKIN].
  ///
  /// A [Form#SHELL] uses the highest upward-facing opaque quad in a column as ground level. It
  /// keeps a face whose highest vertex is less than [#BURIED_DEPTH] block rows below that level.
  /// For a wall it uses the lower of the adjacent ground levels to preserve cliff faces. Faces with
  /// insufficient ground information are retained if representable.
  ///
  /// The shell caps enclosed openings at a cut edge. Both forms add a floor behind cave mouths that
  /// remain visible. A [Form#FULL] keeps every quad and adds the same caps and floor, so a full
  /// tile looks the same as its shell neighbours at a tile edge.
  static Built build(String key, SceneTile tile, AtlasBuilder atlas, Form form) {
    var quads = tile.quads();
    int[] slots = atlas.slots(tile.textures());
    boolean skin = form == Form.SKIN;
    boolean @Nullable [] keep = null;
    Added added = Added.NONE;
    if (skin) {
      var skinned = skinQuads(quads, tile.tx(), tile.tz(), slots, atlas);
      keep = skinned.keep();
      // The floor covers gaps where wall bands meet at different heights.
      added = skinned.walls().and(floorQuads(quads, tile.tx(), tile.tz()));
    } else if (form == Form.SHELL || form == Form.FULL) {
      if (form == Form.SHELL) keep = shellQuads(quads, tile.tx(), tile.tz());
      added =
          capQuads(quads, tile.tx(), tile.tz(), slots, atlas)
              .and(floorQuads(quads, tile.tx(), tile.tz()));
    }
    var writer = new MeshWriter(tile, atlas, slots, skin, selectedCount(quads, keep, added));
    // The opaque prefix includes the generated walls, caps, and floor.
    writer.writeTileQuads(keep, false);
    writer.writeAddedQuads(added);
    int opaque = writer.kept;
    writer.writeTileQuads(keep, true);
    return writer.finish(key, tile, opaque);
  }

  private static int selectedCount(SceneTile.Quads quads, boolean @Nullable [] keep, Added added) {
    if (keep == null) return quads.count() + added.count();
    int capacity = added.count();
    for (boolean one : keep) if (one) capacity++;
    return capacity;
  }

  /// Owns one tile's buffer and reuses the same corner arrays for every quad.
  private static final class MeshWriter {
    private final SceneTile.Quads quads;
    private final AtlasBuilder atlas;
    private final int[] slots;
    private final boolean skin;
    private final long originX, originZ;
    private final ByteBuffer out;
    private int kept, dropped;
    private long lowest = Long.MAX_VALUE, highest = Long.MIN_VALUE;
    private long minX = 0, maxX = VertexLayout.TILE_UNITS;
    private long minZ = 0, maxZ = VertexLayout.TILE_UNITS;
    private final long[] x = new long[4], y = new long[4], z = new long[4];

    MeshWriter(SceneTile tile, AtlasBuilder atlas, int[] slots, boolean skin, int capacity) {
      quads = tile.quads();
      this.atlas = atlas;
      this.slots = slots;
      this.skin = skin;
      originX = tile.tx() * VertexLayout.TILE_UNITS;
      originZ = tile.tz() * VertexLayout.TILE_UNITS;
      out =
          ByteBuffer.allocateDirect(capacity * VertexLayout.BYTES_PER_QUAD)
              .order(ByteOrder.LITTLE_ENDIAN);
    }

    void writeTileQuads(boolean @Nullable [] keep, boolean translucent) {
      for (int q = 0; q < quads.count(); q++) {
        if ((quads.translucent(q) != 0) != translucent || (keep != null && !keep[q])) continue;
        if (!corners(quads, q, originX, originZ, x, y, z)) {
          dropped++;
          continue;
        }
        if (skin) widen(x, z);
        writeQuad(q, Added.AS_SOURCE, translucent);
      }
    }

    void writeAddedQuads(Added added) {
      for (int at = 0; at < added.count(); at++) {
        if (addedCorners(added, at)) writeQuad(added.sources()[at], added.colors()[at], false);
        else dropped++;
      }
    }

    private boolean addedCorners(Added added, int at) {
      boolean fits = true;
      for (int k = 0; k < 4; k++) {
        x[k] = added.corners()[12 * at + 3 * k];
        y[k] = added.corners()[12 * at + 3 * k + 1];
        z[k] = added.corners()[12 * at + 3 * k + 2];
        fits &= fits(x[k]) && fits(y[k]) && fits(z[k]);
      }
      return fits;
    }

    private void writeQuad(int q, int color, boolean translucent) {
      // A block model can extend across a tile edge, and a distant skin can widen it.
      minX = Math.min(minX, min(x));
      maxX = Math.max(maxX, max(x));
      minZ = Math.min(minZ, min(z));
      maxZ = Math.max(maxZ, max(z));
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
              | (translucent ? VertexLayout.FLAG_TRANSLUCENT : 0);
      int flags =
          VertexLayout.flags(kinds, q >= 0 ? quads.mark(q) : 0, shaded ? brightness(x, y, z) : 255);
      writeVertices(q, texture, cell, flags, tinted ? tint : AtlasBuilder.RGB, floor);
      kept++;
    }

    private void writeVertices(
        int q, int texture, AtlasBuilder.Cell cell, int flags, int rgb, boolean floor) {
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
        out.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 0xff);
        // Ignore the artificial floor when reporting the scene's height bounds.
        if (!floor) {
          lowest = Math.min(lowest, y[k]);
          highest = Math.max(highest, y[k]);
        }
      }
    }

    Built finish(String key, SceneTile tile, int opaque) {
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
  }

  /// Generated walls, caps and floor quads.
  ///
  /// @param sources for each quad, the quad of the tile it takes its shade and mark from, or -1 for
  ///   one that is not shaded and has no mark
  /// @param corners four triples per quad in 1/64-block units, with tile-relative x and z and
  ///   world-relative y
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
  private record Skin(boolean @Nullable [] keep, Added walls) {}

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

  /// Selects the highest upward-facing quad per skin cell for each opacity group. A top must span
  /// at least one block along both x and z so a torch or fence post cannot stretch across four
  /// blocks.
  ///
  /// A wall drops to the neighboring opaque top when there is one. Otherwise it uses the lowest
  /// side face found in the cell. At a tile boundary it also considers the lowest qualifying opaque
  /// tops along the edge, since the neighboring tile's heights are unavailable.
  private static Skin skinQuads(
      SceneTile.Quads quads, long tx, long tz, int[] slots, AtlasBuilder atlas) {
    long originX = tx * VertexLayout.TILE_UNITS;
    long originZ = tz * VertexLayout.TILE_UNITS;
    int cells = (int) (VertexLayout.TILE_UNITS / SKIN_CELL);
    int columns = VertexLayout.TILE_UNITS / VertexLayout.UNITS;
    var tops = findSkinTops(quads, originX, originZ, cells, columns);
    int[] best = tops.quads();
    long[] top = tops.heights();
    var keep = new boolean[quads.count()];
    for (int q : best) if (q >= 0) keep[q] = true;

    // The lowest face standing on each side of each cell.
    int sides = 4 * cells * cells;
    long[] low = new long[sides];
    Arrays.fill(low, Long.MAX_VALUE);
    standingFaces(
        quads, originX, originZ, best, (at, foot, head, q) -> low[at] = Math.min(low[at], foot));
    var foot = wallFeet(cells, columns, best, top, tops.floor(), low);
    var materials = new SkinWallMaterials(sides);
    standingFaces(
        quads,
        originX,
        originZ,
        best,
        (side, lowFace, highFace, q) ->
            materials.addFace(quads, side, foot[side], top[side / 4], lowFace, highFace, q));

    var walls = new SkinWalls(sides);
    for (int side = 0; side < sides; side++) {
      if (foot[side] == Long.MAX_VALUE) continue;
      int source = best[side / 4];
      long height = top[side / 4];
      int[] bands = materials.bands[side];
      if (bands == null) walls.add(side, materials.dominantQuad(side, source), foot[side], height);
      else walls.addBands(quads, side, bands, source, foot[side], height);
    }
    return new Skin(keep, walls.toQuads(quads, cells, slots, atlas));
  }

  private record SkinTops(int[] quads, long[] heights, long[] floor) {}

  private static SkinTops findSkinTops(
      SceneTile.Quads quads, long originX, long originZ, int cells, int columns) {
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
    return new SkinTops(best, top, floor);
  }

  private static long[] wallFeet(
      int cells, int columns, int[] best, long[] top, long[] floor, long[] low) {
    long[] foot = new long[low.length];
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
          if (edge) bottom = edgeFoot(cx, cz, side, columns, floor, bottom);
          else if (best[nz * cells + nx] >= 0) bottom = top[nz * cells + nx];
          if (bottom >= top[cell]) continue;
          foot[4 * cell + side] = bottom;
        }
      }
    }
    return foot;
  }

  private static long edgeFoot(int cx, int cz, int side, int columns, long[] floor, long bottom) {
    for (int block = 0; block < 2; block++) {
      int bx = SIDE_X[side] == 0 ? 2 * cx + block : 2 * cx + (SIDE_X[side] > 0 ? 1 : 0);
      int bz = SIDE_Z[side] == 0 ? 2 * cz + block : 2 * cz + (SIDE_Z[side] > 0 ? 1 : 0);
      bottom = Math.min(bottom, floor[bz * columns + bx]);
    }
    return bottom;
  }

  /// Short walls use the most represented material. Tall walls track the first face per band.
  private static final class SkinWallMaterials {
    private final int[] lookKey, lookTint, lookQuad;
    private final long[] lookCover;
    private final int[][] bands;

    SkinWallMaterials(int sides) {
      lookKey = new int[LOOKS * sides];
      lookTint = new int[LOOKS * sides];
      lookQuad = new int[LOOKS * sides];
      lookCover = new long[LOOKS * sides];
      bands = new int[sides][];
    }

    void addFace(SceneTile.Quads quads, int at, long foot, long top, long low, long high, int q) {
      if (foot == Long.MAX_VALUE) return;
      long from = Math.max(low, foot);
      long to = Math.min(high, top);
      if (to <= from) return;
      int units = VertexLayout.UNITS;
      int blocks = (int) -Math.floorDiv(-(top - foot), (long) units);
      if (blocks > TALL_WALL) {
        if (bands[at] == null) bands[at] = new int[blocks];
        int first = (int) Math.floorDiv(from - foot, (long) units);
        int last = (int) -Math.floorDiv(-(to - foot), (long) units) - 1;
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
    }

    int dominantQuad(int at, int source) {
      long most = 0;
      for (int slot = LOOKS * at; slot < LOOKS * at + LOOKS; slot++) {
        if (lookCover[slot] > most) {
          most = lookCover[slot];
          source = lookQuad[slot];
        }
      }
      return source;
    }
  }

  /// Accumulates wall spans in paint order without allocating an object per wall.
  private static final class SkinWalls {
    private int walls;
    private int[] sources, wallSides;
    private long[] spans;

    SkinWalls(int sides) {
      sources = new int[sides];
      spans = new long[2 * sides];
      wallSides = new int[sides];
    }

    void add(int side, int source, long bottom, long top) {
      if (walls == sources.length) {
        sources = Arrays.copyOf(sources, 2 * walls);
        spans = Arrays.copyOf(spans, 4 * walls);
        wallSides = Arrays.copyOf(wallSides, 2 * walls);
      }
      sources[walls] = source;
      spans[2 * walls] = bottom;
      spans[2 * walls + 1] = top;
      wallSides[walls++] = side;
    }

    void addBands(SceneTile.Quads quads, int at, int[] band, int fallback, long foot, long top) {
      int units = VertexLayout.UNITS;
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
        if (joinsBand(quads, at, source, end - start)) {
          spans[2 * walls - 1] = foot + (long) end * units;
        } else {
          add(
              at,
              source == 0 ? fallback : source - 1,
              foot + (long) start * units,
              foot + (long) end * units);
        }
        start = end;
      }
      // The last band ends at the top of the face, which may be inside a block.
      spans[2 * walls - 1] = top;
    }

    private boolean joinsBand(SceneTile.Quads quads, int at, int source, int blocks) {
      return walls > 0
          && wallSides[walls - 1] == at
          && (blocks < 2 || (source != 0 && sameLook(quads, source, sources[walls - 1] + 1)));
    }

    Added toQuads(SceneTile.Quads quads, int cells, int[] slots, AtlasBuilder atlas) {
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
      return new Added(Arrays.copyOf(sources, walls), corners, colors);
    }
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

  /// Uses opaque vertical faces on block boundaries as evidence for skin walls. A face between skin
  /// cells contributes to both cells when they have opaque tops. A face inside a cell contributes
  /// to both parallel sides because the top stretches to the cell edges.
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
      emitStandingFace(q, alongZ, cells, best, found, x, y, z);
    }
  }

  private static void emitStandingFace(
      int q,
      boolean alongZ,
      int cells,
      int[] best,
      StandingFace found,
      long[] x,
      long[] y,
      long[] z) {
    long plane = alongZ ? x[0] : z[0];
    long along = alongZ ? min(z) : min(x);
    if (Math.floorMod(plane, (long) VertexLayout.UNITS) != 0) return;
    long row = Math.floorDiv(along, SKIN_CELL);
    if (row < 0 || row >= cells) return;
    long before = Math.floorDiv(plane - 1, SKIN_CELL);
    long after = Math.floorDiv(plane, SKIN_CELL);
    for (int half = 0; half < (before == after ? 1 : 2); half++) {
      long across = half == 0 ? before : after;
      if (across < 0 || across >= cells) continue;
      int cell = (int) (alongZ ? row * cells + across : across * cells + row);
      if (best[cell] < 0) continue;
      emitStandingSides(found, q, cell, alongZ, before == after, half == 0, min(y), max(y));
    }
  }

  private static void emitStandingSides(
      StandingFace found,
      int quad,
      int cell,
      boolean alongZ,
      boolean insideCell,
      boolean beforeBoundary,
      long low,
      long high) {
    int first = 4 * cell + (alongZ ? 0 : 2);
    if (insideCell || !beforeBoundary) found.on(first, low, high, quad);
    if (insideCell || beforeBoundary) found.on(first + 1, low, high, quad);
  }

  /// Converts world coordinates in 1/64-block units to tile-relative x and z, preserving world y.
  /// Fills all four corners and returns whether every coordinate fits a signed short.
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

  /// Depth in block rows at which a shell drops buried geometry with known ground on each relevant
  /// side.
  static final int BURIED_DEPTH = 16;

  /// The quads a shell keeps, as [#build] says.
  private static boolean[] shellQuads(SceneTile.Quads quads, long tx, long tz) {
    long originX = tx * VertexLayout.TILE_UNITS;
    long originZ = tz * VertexLayout.TILE_UNITS;
    int columns = VertexLayout.TILE_UNITS / VertexLayout.UNITS;
    var faces = classifyShellFaces(quads, originX, originZ, columns);
    var ground = faces.ground();
    var column = faces.column();
    var height = faces.height();
    var facing = faces.facing();
    var known = faces.known();
    int n = quads.count();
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

  private record ShellFaces(
      int[] ground, int[] column, int[] height, byte[] facing, boolean[] known) {}

  private static ShellFaces classifyShellFaces(
      SceneTile.Quads quads, long originX, long originZ, int columns) {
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
    for (int q = 0; q < quads.count(); q++) {
      if (!corners(quads, q, originX, originZ, x, y, z)) continue;
      long bx = Math.floorDiv(min(x), (long) VertexLayout.UNITS);
      long bz = Math.floorDiv(min(z), (long) VertexLayout.UNITS);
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
      height[q] = (int) Math.floorDiv(max(y), (long) VertexLayout.UNITS);
      if (Math.abs(ny) >= nx && Math.abs(ny) >= nz) {
        facing[q] = (byte) (ny > 0 ? 0 : 1);
        if (ny > 0 && quads.translucent(q) == 0)
          ground[column[q]] = Math.max(ground[column[q]], height[q]);
      } else {
        facing[q] = (byte) (nz >= nx ? 3 : 2);
      }
    }
    return new ShellFaces(ground, column, height, facing, known);
  }

  /// Caps fill enclosed openings on a cut edge. The tile identifies an edge by the exposed lowest
  /// face of a grounded column with no known terrain beside it.
  ///
  /// Flood outward air from the sky row across each cut. An untextured or opaque face blocks that
  /// path. An enclosed opening takes its cap's appearance from the nearest face below it. The flood
  /// stays within this tile, so an opening that reaches the sky only in another tile is capped
  /// here.
  private static Added capQuads(
      SceneTile.Quads quads, long tx, long tz, int[] slots, AtlasBuilder atlas) {
    long originX = tx * VertexLayout.TILE_UNITS;
    long originZ = tz * VertexLayout.TILE_UNITS;
    int units = VertexLayout.UNITS;
    int columns = VertexLayout.TILE_UNITS / units;
    var cut = new TerrainCut(quads, originX, originZ, columns, slots, atlas);
    if (cut.faces.length == 0) return Added.NONE;
    cut.collectSides();
    int[] foot = cut.findFeet();
    return cut.caps(foot, cut.openToSky(foot));
  }

  /// Reads and seals the exposed cut of one tile. Zero face entries are empty cells.
  private static final class TerrainCut {
    private final SceneTile.Quads quads;
    private final long originX, originZ;
    private final int units = VertexLayout.UNITS;
    private final int columns, base, rows;
    private final boolean[] ground, hides;
    private final long[] bottom;
    private final int[][] faces;
    private final int[] solid;
    private final long[] x = new long[4], y = new long[4], z = new long[4];

    TerrainCut(
        SceneTile.Quads quads,
        long originX,
        long originZ,
        int columns,
        int[] slots,
        AtlasBuilder atlas) {
      this.quads = quads;
      this.originX = originX;
      this.originZ = originZ;
      this.columns = columns;
      ground = new boolean[columns * columns];
      bottom = new long[columns * columns];
      Arrays.fill(bottom, Long.MAX_VALUE);
      long lowest = Long.MAX_VALUE;
      long highest = Long.MIN_VALUE;
      for (int q = 0; q < quads.count(); q++) {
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
      boolean empty = lowest == Long.MAX_VALUE;
      base = empty ? 0 : (int) Math.floorDiv(lowest, (long) units);
      // Reserve a sky row above the highest face as the flood-fill seed.
      rows = empty ? 0 : (int) -Math.floorDiv(-highest, (long) units) - base + 1;
      faces = new int[empty ? 0 : 4 * columns * columns][];
      solid = new int[faces.length];
      Arrays.fill(solid, Integer.MIN_VALUE);
      hides = new boolean[empty ? 0 : slots.length];
      for (int texture = 0; texture < hides.length; texture++)
        hides[texture] = atlas.hides(slots[texture]);
    }

    void collectSides() {
      for (int q = 0; q < quads.count(); q++) {
        if (quads.translucent(q) != 0 || !corners(quads, q, originX, originZ, x, y, z)) continue;
        int side = sideForFace();
        if (side >= 0) recordFace(side, q);
      }
    }

    private int sideForFace() {
      boolean alongZ = min(x) == max(x);
      boolean alongX = min(z) == max(z);
      if (alongZ == alongX || min(y) == max(y)) return -1;
      long plane = alongZ ? x[0] : z[0];
      long along = alongZ ? min(z) : min(x);
      long width = (alongZ ? max(z) : max(x)) - along;
      // Only a face that covers the side of its block says the block is solid.
      if (Math.floorMod(plane, (long) units) != 0
          || Math.floorMod(along, (long) units) != 0
          || width != units) return -1;
      long p = Math.floorDiv(plane, (long) units);
      long r = Math.floorDiv(along, (long) units);
      if (r < 0 || r >= columns || p < 0 || p > columns) return -1;
      return boundarySide(alongZ, p, r);
    }

    private int boundarySide(boolean alongZ, long p, long r) {
      int before = p > 0 ? (int) (alongZ ? r * columns + p - 1 : (p - 1) * columns + r) : -1;
      int after = p < columns ? (int) (alongZ ? r * columns + p : p * columns + r) : -1;
      boolean beforeKnown = before >= 0 && ground[before];
      boolean afterKnown = after >= 0 && ground[after];
      if (beforeKnown == afterKnown) return -1;
      return beforeKnown ? 4 * before + (alongZ ? 1 : 3) : 4 * after + (alongZ ? 0 : 2);
    }

    private void recordFace(int side, int q) {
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

    int[] findFeet() {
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
      return foot;
    }

    boolean[][] openToSky(int[] foot) {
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
      while (!reached.isEmpty()) visitNeighbors(reached, open, reached.poll());
      return open;
    }

    private void visitNeighbors(ArrayDeque<int[]> reached, boolean[][] open, int[] from) {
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
        if (blocksAir(face)) continue;
        open[to][cell - base] = true;
        reached.add(new int[] {to, cell});
      }
    }

    // The grid stores source indices plus one so zero can represent an empty cell.
    private boolean blocksAir(int face) {
      if (face == 0) return false;
      int texture = quads.texture(face - 1);
      return texture < 0 || hides[texture];
    }

    Added caps(int[] foot, boolean[][] open) {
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
              writeCap(cornersOf, at, cell, source);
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

    private void writeCap(long[] cornersOf, int at, int cell, int source) {
      corners(quads, source, originX, originZ, x, y, z);
      long low = min(y);
      for (int k = 0; k < 4; k++) {
        cornersOf[12 * at + 3 * k] = x[k];
        cornersOf[12 * at + 3 * k + 1] = (long) (y[k] == low ? cell : cell + 1) * units;
        cornersOf[12 * at + 3 * k + 2] = z[k];
      }
    }
  }

  /// Adds a dark floor to hide the canvas through caves where the mesh omits underground faces.
  ///
  /// Cover only columns with an opaque, horizontal, upward-facing quad, so the floor stays within
  /// the terrain. Place it one unit (1/64 block) below the tile's lowest representable face to
  /// avoid depth fighting. [VertexLayout#FLAG_BACKSTOP] gives it a uniform dark color and keeps it
  /// out of terrain picking.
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
    var rectangles = new int[4 * columns * columns];
    int count = mergeFloorRuns(ground, columns, rectangles);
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

  private static int mergeFloorRuns(boolean[] ground, int columns, int[] rectangles) {
    // Rectangles that cover the columns with ground: the runs of each row, each joined to the same
    // run of the rows before it. A tile that is all ground has one.
    int count = 0;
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
    return count;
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

  /// Maps source UV units (0 through 1024) to a normalized unsigned 16-bit atlas coordinate in cell
  /// `index`. Clamp to the cell, with the far edge one representable step below the next cell's
  /// first coordinate, so rounding cannot sample the neighboring texture.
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
