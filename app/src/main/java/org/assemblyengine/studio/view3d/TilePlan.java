package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.Span;

/// Which tiles a camera needs, at what detail, and how to ask for the ones that are missing.
///
/// Pure arithmetic with no state, so the rules of detail and batching are tested without a
/// connection. Distances are in blocks, from the camera to the nearest point of a tile.
final class TilePlan {
  private TilePlan() {}

  /// A tile of the contract: 64 by 64 columns.
  static final int TILE_BLOCKS = 64;

  /// The engine limits the tiles of a layer in one request.
  static final int MAX_TILES_PER_REQUEST = 25;

  /// A tiles request covers a block of this many tiles on a side. The engine builds the tiles of
  /// one request one after another and separate requests at the same time, so a first view asked
  /// for in requests of four tiles loads in under half the time it took in requests of 25.
  static final int TILE_BLOCK_TILES = 2;

  /// A cells request covers a block of this many tiles on a side, the most the limit allows. The
  /// engine answers one in milliseconds, so fewer and larger requests leave the connection free.
  static final int CELLS_BLOCK_TILES = 5;

  /// One tile of one layer at one detail.
  record Id(SceneTile.Layer layer, long tx, long tz, int detail) {
    Id withDetail(int other) {
      return new Id(layer, tx, tz, other);
    }
  }

  /// A tile the camera needs, and how far it is.
  record Wanted(Id id, double distance) {}

  /// One request: the tiles of a layer in a rectangle, at most [#MAX_TILES_PER_REQUEST], of which
  /// `missing` are the ones that are needed. Whole tiles and skins are made from the same file of
  /// the engine, so a request does not say which a tile is to be.
  record Batch(
      SceneTile.Layer layer, long txMin, long txMax, long tzMin, long tzMax, List<Wanted> missing) {
    Batch {
      missing = List.copyOf(missing);
    }

    int tiles() {
      return (int) ((txMax - txMin + 1) * (tzMax - tzMin + 1));
    }

    /// How near the nearest tile the batch needs is.
    double distance() {
      return missing.stream().mapToDouble(Wanted::distance).min().orElse(Double.MAX_VALUE);
    }

    /// The cells the request names. Its `y` bounds change nothing.
    Span region() {
      return new Span(
          new Point(TILE_BLOCKS * txMin, 0, TILE_BLOCKS * tzMin),
          new Point(
              TILE_BLOCKS * txMax + TILE_BLOCKS - 1, 0, TILE_BLOCKS * tzMax + TILE_BLOCKS - 1));
    }
  }

  /// The detail every tile is asked for. The engine's detail 1 keeps only cube-like cells, so it
  /// has no snow layer, slab, stair or fence, and ground under snow comes back as bare grass. A
  /// tile drawn from it looks like other terrain than the one drawn close up, so nothing here is
  /// drawn from it.
  static final int ENGINE_DETAIL = 0;

  /// A whole tile: every quad of the engine's tile that can be seen from above the ground.
  static final int WHOLE = 0;

  /// The detail of a tile drawn as a skin: the top of each two by two blocks and the walls between
  /// tops of different heights, which [MeshBuilder] makes from the engine's tile, at a few thousand
  /// quads. A real 64 by 64 tile averages about 4 MiB of vertices (the faces of caves and cliffs
  /// count), and the 625 tiles of a region of 10,000 chunks are about 2.4 GiB; a skin is a fraction
  /// of a MiB. The number is not the engine's detail 1, which is never asked for.
  static final int SKIN = 2;

  /// A world tile built with every quad, for where the eye is in or near it or a cut opens it up
  /// (see [Reveal]). A [#WHOLE] world tile is a shell that drops faces [MeshBuilder#BURIED_DEPTH]
  /// or more rows below the highest top in a column, which for a building is the roof. The mesh
  /// itself reports detail [#WHOLE]; this number only tells the plan and the cache which form of
  /// the tile is wanted.
  static final int FULL = 3;

  /// The other way a tile is drawn, which stands in for it until its own mesh is ready.
  static int otherDetail(int detail) {
    return detail == SKIN ? WHOLE : detail == FULL ? WHOLE : SKIN;
  }

  /// The details that stand in for `detail`, best first, until its own mesh is ready. A full tile
  /// is replaced by its shell, so there is no gap while the full mesh is made. A full mesh also
  /// stands in for the shell when a cut that needed it is lifted, until the shell is made.
  static int[] standIns(int detail) {
    return switch (detail) {
      case FULL -> new int[] {WHOLE, SKIN};
      case SKIN -> new int[] {WHOLE, FULL};
      default -> new int[] {FULL, SKIN};
    };
  }

  /// What the view asks to see inside: where the walking eye is, if one is walking, and the block
  /// region of the cut, if one is active.
  record Reveal(Optional<WalkingEye> eye, Optional<CutRegion> cut) {
    static final Reveal NONE = new Reveal(Optional.empty(), Optional.empty());
  }

  /// Whether a detail is drawn where a tile is near the camera, as a shell or a full tile, and so
  /// is the kind the cache budget gives up first by pulling the near distance in.
  static boolean isWholeSized(int detail) {
    return detail == WHOLE || detail == FULL;
  }

  /// A world tile is full when the eye is within this many blocks of it, so the eye can walk across
  /// a tile edge into a building without the next tile popping from a shell to full in view.
  static final double EYE_REACH = TILE_BLOCKS / 2.0;

  /// Whether a world tile is built with every quad, for a [Reveal] and the highest block of the
  /// tile's geometry (empty while no mesh of it has been made).
  ///
  /// The eye makes a tile full when it is within [#EYE_REACH] of the tile. A cut region makes a
  /// tile full when the region covers some of its columns and something of the tile stands at or
  /// above the region's low edge, since the shell has dropped the interior below that top. A tile
  /// whose top is not known yet is full, so a tile under a cut loads once in the form it needs. If
  /// its top then proves to be at or below the cut, the shell is wanted instead and the full mesh
  /// stands in until the shell arrives, so that tile is made twice. With neither, a tile is never
  /// full, so a view with no cut and no walking eye costs what it did before.
  static boolean full(long tx, long tz, Reveal reveal, OptionalInt top) {
    var eye = reveal.eye();
    if (eye.isPresent() && distance(eye.get().x(), eye.get().z(), tx, tz) <= EYE_REACH) return true;
    if (reveal.cut().isEmpty()) return false;
    var cut = reveal.cut().get();
    long x0 = TILE_BLOCKS * tx;
    long z0 = TILE_BLOCKS * tz;
    return cut.overlapsColumns(x0, z0, x0 + TILE_BLOCKS - 1, z0 + TILE_BLOCKS - 1)
        && top.orElse(Integer.MAX_VALUE) >= cut.minY();
  }

  /// A block narrower than this many pixels of the picture, at the point the camera looks at, is
  /// too small to show what a whole tile has and a skin has not. From there every tile is a skin,
  /// which is a few thousand quads where a whole tile is tens of thousands that would each cover a
  /// fraction of a pixel. Half a pixel is where a skin's cell of two blocks is one pixel. At a
  /// whole pixel a block the two pictures of real terrain were told apart at a glance: the cells
  /// showed in the ground nearer the camera than the point it looks at, which is larger there.
  static final double SKIN_PIXELS = 0.5;

  /// Once every tile is a skin, a block has to be this many pixels across before the near ones are
  /// whole again, so a camera that stays near the size of [#SKIN_PIXELS] does not swap them back
  /// and forth.
  static final double WHOLE_PIXELS = 0.625;

  /// A tile that is whole stays whole until it is this many blocks beyond the distance that made it
  /// so, so a camera that moves a little round the line does not swap it back and forth.
  static final double KEEP_MARGIN = TILE_BLOCKS / 4.0;

  /// Whether every tile is a skin for a block of `blockPixels` pixels, given whether they `were`.
  static boolean allSkins(double blockPixels, boolean were) {
    return blockPixels < (were ? WHOLE_PIXELS : SKIN_PIXELS);
  }

  /// A set of tiles, by their coordinates.
  @FunctionalInterface
  interface Tiles {
    boolean has(long tx, long tz);
  }

  /// As [#wanted(double, double, double, double, double, Tiles, int, List)] with no tile whole
  /// before.
  static List<Wanted> wanted(
      double x, double z, double view, double near, int limit, List<SceneTile.Layer> layers) {
    return wanted(x, z, view, near, near, (tx, tz) -> false, limit, layers);
  }

  /// The tiles within `view` blocks of the camera, nearest first, as many as `limit` of each layer.
  /// A tile within `near` blocks of the point the camera looks at is whole, one of `whole` stays
  /// whole within `keep` blocks, and any other is a skin ([#SKIN]). How far the camera is from that
  /// point changes which tiles are wanted and not how one is drawn, so zooming out adds tiles round
  /// the edge and replaces none. The caller gives a `near` and a `keep` below zero for a picture in
  /// which every tile is a skin ([#allSkins]).
  static List<Wanted> wanted(
      double x,
      double z,
      double view,
      double near,
      double keep,
      Tiles whole,
      int limit,
      List<SceneTile.Layer> layers) {
    return wanted(x, z, view, near, keep, whole, (tx, tz) -> true, limit, layers);
  }

  /// As above, with world tiles only where `world` has them.
  static List<Wanted> wanted(
      double x,
      double z,
      double view,
      double near,
      double keep,
      Tiles whole,
      Tiles world,
      int limit,
      List<SceneTile.Layer> layers) {
    return wanted(x, z, view, near, keep, whole, world, (tx, tz) -> false, limit, layers);
  }

  /// As above, with world tiles only where `world` has them: the tiles of the snapshot. A tile
  /// beyond the snapshot has no ground to draw, yet each one is a file the engine writes and a
  /// request it answers. A far view of a site of 16 tiles asked for 1,024 of them, and the world
  /// took 14.5 s to load where its 16 tiles take a fraction of that. The design is not bound by the
  /// snapshot, so its tiles are wanted as before.
  ///
  /// A world tile that is drawn whole and that `full` names is wanted as [#FULL]. Other tiles and
  /// the design are never full.
  static List<Wanted> wanted(
      double x,
      double z,
      double view,
      double near,
      double keep,
      Tiles whole,
      Tiles world,
      Tiles full,
      int limit,
      List<SceneTile.Layer> layers) {
    // A circle of this radius holds more than `limit` tiles, so no larger one is worth walking.
    double radius = Math.min(Math.max(view, 0), TILE_BLOCKS * Math.ceil(Math.sqrt(limit)) * 1.8);
    long txMin = Math.floorDiv((long) Math.floor(x - radius), TILE_BLOCKS);
    long txMax = Math.floorDiv((long) Math.floor(x + radius), TILE_BLOCKS);
    long tzMin = Math.floorDiv((long) Math.floor(z - radius), TILE_BLOCKS);
    long tzMax = Math.floorDiv((long) Math.floor(z + radius), TILE_BLOCKS);
    record Spot(long tx, long tz, int detail, double distance) {}
    var found = new ArrayList<Spot>();
    for (long tz = tzMin; tz <= tzMax; tz++) {
      for (long tx = txMin; tx <= txMax; tx++) {
        double d = distance(x, z, tx, tz);
        if (d > radius) continue;
        boolean drawnWhole = d <= near || (d <= keep && whole.has(tx, tz));
        found.add(new Spot(tx, tz, drawnWhole ? WHOLE : SKIN, d));
      }
    }
    found.sort(
        Comparator.comparingDouble(Spot::distance)
            .thenComparingLong(Spot::tz)
            .thenComparingLong(Spot::tx));
    var result = new ArrayList<Wanted>();
    for (var layer : layers) {
      int taken = 0;
      for (int i = 0; i < found.size() && taken < limit; i++) {
        var spot = found.get(i);
        if (layer == SceneTile.Layer.WORLD && !world.has(spot.tx(), spot.tz())) continue;
        int detail = spot.detail();
        if (layer == SceneTile.Layer.WORLD && detail == WHOLE && full.has(spot.tx(), spot.tz()))
          detail = FULL;
        result.add(new Wanted(new Id(layer, spot.tx(), spot.tz(), detail), spot.distance()));
        taken++;
      }
    }
    result.sort(Comparator.comparingDouble(Wanted::distance));
    return result;
  }

  /// The distance from a point to the nearest point of a tile.
  static double distance(double x, double z, long tx, long tz) {
    double dx = Math.max(Math.max(TILE_BLOCKS * tx - x, x - (TILE_BLOCKS * tx + TILE_BLOCKS)), 0);
    double dz = Math.max(Math.max(TILE_BLOCKS * tz - z, z - (TILE_BLOCKS * tz + TILE_BLOCKS)), 0);
    return Math.hypot(dx, dz);
  }

  /// The distance from a point to the middle of a tile.
  static double centerDistance(double x, double z, long tx, long tz) {
    return Math.hypot(
        TILE_BLOCKS * tx + TILE_BLOCKS / 2.0 - x, TILE_BLOCKS * tz + TILE_BLOCKS / 2.0 - z);
  }

  /// Groups the missing tiles into tiles requests of [#TILE_BLOCK_TILES] on a side, nearest first.
  static List<Batch> batches(List<Wanted> missing) {
    return batches(missing, TILE_BLOCK_TILES);
  }

  /// Groups the missing tiles into requests, nearest first. Tiles are grouped by layer and the
  /// aligned `side` by `side` block they lie in, and each request is the smallest rectangle round
  /// its group, so no tile is asked for twice. How a tile is to be drawn does not divide a group:
  /// grouped by that as well, the whole tiles and the skins of one block made two requests whose
  /// rectangles overlapped, and the engine answered for the same tiles twice.
  static List<Batch> batches(List<Wanted> missing, int side) {
    if (side < 1 || side * side > MAX_TILES_PER_REQUEST)
      throw new IllegalArgumentException("A request names 1 to 25 tiles");
    record Group(SceneTile.Layer layer, long bx, long bz) {}
    var groups = new LinkedHashMap<Group, List<Wanted>>();
    for (var w : missing) {
      var id = w.id();
      var key = new Group(id.layer(), Math.floorDiv(id.tx(), side), Math.floorDiv(id.tz(), side));
      groups.computeIfAbsent(key, k -> new ArrayList<>()).add(w);
    }
    var batches = new ArrayList<Batch>();
    for (Map.Entry<Group, List<Wanted>> group : groups.entrySet()) {
      var members = group.getValue();
      long txMin = Long.MAX_VALUE;
      long txMax = Long.MIN_VALUE;
      long tzMin = Long.MAX_VALUE;
      long tzMax = Long.MIN_VALUE;
      for (var w : members) {
        txMin = Math.min(txMin, w.id().tx());
        txMax = Math.max(txMax, w.id().tx());
        tzMin = Math.min(tzMin, w.id().tz());
        tzMax = Math.max(tzMax, w.id().tz());
      }
      batches.add(new Batch(group.getKey().layer(), txMin, txMax, tzMin, tzMax, members));
    }
    batches.sort(Comparator.comparingDouble(Batch::distance));
    return batches;
  }
}
