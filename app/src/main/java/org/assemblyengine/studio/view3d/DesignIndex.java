package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.jspecify.annotations.Nullable;

/// The design cells of one retained compile that Studio has read, kept by the tile whose columns
/// they lie in.
///
/// A run that crosses a tile's edge on x is cut there, so every run belongs to one tile and a tile
/// is added or dropped whole. The index answers two questions without any I/O: which cell a ray
/// meets first, and which runs an element owns or contests. It belongs to one compile and is
/// replaced, not edited, when the compile changes, so nothing here can describe a design the engine
/// no longer holds.
///
/// Not thread-safe: [DesignLayer] guards it.
final class DesignIndex {
  /// One tile's runs, with the extent a ray is first tested against.
  private record Column(
      long tx,
      long tz,
      List<Run> runs,
      int minY,
      int maxY,
      int minX,
      int maxX,
      int minZ,
      int maxZ,
      int[] layers,
      int[] sections) {}

  /// The cell a ray met first.
  ///
  /// @param run the run the cell is in
  /// @param distance how far along the ray, in lengths of its direction
  record Hit(int x, int y, int z, Run run, double distance) {}

  private static final int TILE = TilePlan.TILE_BLOCKS;

  // How far past the entry point, in lengths of the ray's direction, the cell is read.
  private static final double ENTRY_STEP = 1e-6;

  private final Map<Long, Column> columns = new HashMap<>();
  // Null until asked for after the columns change.
  private @Nullable Set<String> names;
  private @Nullable Set<CellRun.Kind> kinds;

  // Drops what was worked out from the columns, before they change.
  private void forget() {
    names = null;
    kinds = null;
  }

  private static long key(long tx, long tz) {
    return (tx << 32) ^ (tz & 0xffffffffL);
  }

  /// Whether the tile's cells have been added, even when it has none.
  boolean has(long tx, long tz) {
    return columns.containsKey(key(tx, tz));
  }

  int tiles() {
    return columns.size();
  }

  /// Adds the tiles whose columns the file's region covers whole. A tile already held is kept as it
  /// is: the same compile gives the same cells.
  void add(DesignCellsFile file) {
    forget();
    var min = file.region().min();
    var max = file.region().max();
    long txMin = Math.floorDiv(min.x() + TILE - 1, (long) TILE);
    long txMax = Math.floorDiv(max.x() + 1, (long) TILE) - 1;
    long tzMin = Math.floorDiv(min.z() + TILE - 1, (long) TILE);
    long tzMax = Math.floorDiv(max.z() + 1, (long) TILE) - 1;
    var fresh = new HashMap<Long, List<Run>>();
    for (long tz = tzMin; tz <= tzMax; tz++)
      for (long tx = txMin; tx <= txMax; tx++)
        if (!columns.containsKey(key(tx, tz))) fresh.put(key(tx, tz), new ArrayList<>());
    for (Run run : file.runs()) {
      long tz = Math.floorDiv(run.z(), (long) TILE);
      for (long tx = Math.floorDiv(run.x(), (long) TILE);
          tx <= Math.floorDiv(run.lastX(), (long) TILE);
          tx++) {
        var into = fresh.get(key(tx, tz));
        if (into == null) continue;
        var part = run.clipped((int) (tx * TILE), (int) (tx * TILE + TILE - 1));
        if (part != null) into.add(part);
      }
    }
    for (long tz = tzMin; tz <= tzMax; tz++) {
      for (long tx = txMin; tx <= txMax; tx++) {
        var runs = fresh.get(key(tx, tz));
        if (runs == null) continue;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        int west = Integer.MAX_VALUE;
        int east = Integer.MIN_VALUE;
        int north = Integer.MAX_VALUE;
        int south = Integer.MIN_VALUE;
        for (Run run : runs) {
          low = Math.min(low, run.y());
          high = Math.max(high, run.y());
          west = Math.min(west, run.x());
          east = Math.max(east, run.lastX());
          north = Math.min(north, run.z());
          south = Math.max(south, run.z());
        }
        columns.put(
            key(tx, tz),
            new Column(
                tx,
                tz,
                List.copyOf(runs),
                low,
                high,
                west,
                east,
                north,
                south,
                runs.stream().mapToInt(Run::y).distinct().sorted().toArray(),
                runs.stream().mapToInt(Run::z).distinct().sorted().toArray()));
      }
    }
  }

  /// Merges already built columns without clipping or scanning their runs under the caller's lock.
  void mergePrepared(DesignIndex ready) {
    forget();
    ready.columns.forEach(columns::putIfAbsent);
  }

  /// Drops the tiles farthest from the camera until at most `keep` remain.
  void retain(double cameraX, double cameraZ, int keep) {
    if (columns.size() <= keep) return;
    forget();
    var order = new ArrayList<>(columns.values());
    order.sort(
        Comparator.comparingDouble(
            column -> TilePlan.centerDistance(cameraX, cameraZ, column.tx(), column.tz())));
    for (var far : order.subList(keep, order.size())) columns.remove(key(far.tx(), far.tz()));
  }

  /// The first cell of the design that the ray enters, among cells outside the cut region, or empty
  /// when it enters none. Of two cells at the same distance the one earlier in the file wins.
  Optional<Hit> pick(Ray ray, @Nullable CutRegion cut) {
    Hit best = null;
    double[] low = new double[3];
    double[] high = new double[3];
    // The old cutaway left everything under a height, so a column wholly above it is passed over
    // and the column's box is cut down to it.
    int maxY =
        cut == null || cut.aboveLevel().isEmpty() ? Integer.MAX_VALUE : cut.aboveLevel().getAsInt();
    for (Column column : columns.values()) {
      if (column.runs().isEmpty() || column.minY() > maxY) continue;
      low[0] = column.tx() * TILE;
      high[0] = low[0] + TILE;
      low[2] = column.tz() * TILE;
      high[2] = low[2] + TILE;
      low[1] = column.minY();
      high[1] = Math.min(column.maxY(), maxY) + 1;
      if (ray.crossing(low, high) == null) continue;
      for (Run run : column.runs()) {
        if (run.y() > maxY) continue;
        // A region can take the middle of a run, which leaves the cells at either end.
        for (int[] piece : visiblePieces(run, cut)) {
          best = nearer(ray, run, piece[0], piece[1], best, low, high);
        }
      }
    }
    return Optional.ofNullable(best);
  }

  // The x ranges of a run that are outside the region: the run itself when its row is clear of it,
  // otherwise what is left of either end.
  private static List<int[]> visiblePieces(Run run, @Nullable CutRegion cut) {
    int first = run.x();
    int last = run.lastX();
    if (cut == null
        || run.y() < cut.minY()
        || run.y() > cut.maxY()
        || run.z() < cut.minZ()
        || run.z() > cut.maxZ()
        || last < cut.minX()
        || first > cut.maxX()) return List.of(new int[] {first, last});
    var pieces = new ArrayList<int[]>(2);
    if (first < cut.minX()) pieces.add(new int[] {first, cut.minX() - 1});
    if (last > cut.maxX()) pieces.add(new int[] {cut.maxX() + 1, last});
    return pieces;
  }

  private static @Nullable Hit nearer(
      Ray ray, Run run, int first, int last, @Nullable Hit best, double[] low, double[] high) {
    low[0] = first;
    high[0] = last + 1.0;
    low[1] = run.y();
    high[1] = run.y() + 1;
    low[2] = run.z();
    high[2] = run.z() + 1;
    var crossing = ray.crossing(low, high);
    if (crossing == null || (best != null && crossing[0] >= best.distance())) return best;
    // A step inside from the entry point, so a ray that enters through the end of a run is in
    // the end cell and not on the edge between it and its neighbour.
    double inside = Math.min(crossing[0] + ENTRY_STEP, (crossing[0] + crossing[1]) / 2);
    int cell = (int) Math.floor(ray.origin()[0] + ray.direction()[0] * inside);
    cell = Math.max(first, Math.min(last, cell));
    return new Hit(cell, run.y(), run.z(), run, crossing[0]);
  }

  /// The runs of one layer or section, at most `limit` of them, in tile order and then file order.
  /// A column is skipped without reading its runs when its extent says the slice misses it.
  SliceSource.Slice slice(SliceSource.Plane plane, int at, int limit) {
    long sectionTile = Math.floorDiv(at, TILE);
    var ordered = new ArrayList<Column>();
    for (Column column : columns.values()) {
      if (column.runs().isEmpty()) continue;
      boolean meets =
          plane == SliceSource.Plane.LAYER
              ? at >= column.minY() && at <= column.maxY()
              : column.tz() == sectionTile;
      if (meets) ordered.add(column);
    }
    ordered.sort(Comparator.comparingLong(Column::tz).thenComparingLong(Column::tx));
    var found = new ArrayList<CellRun>();
    for (Column column : ordered) {
      for (Run run : column.runs()) {
        if ((plane == SliceSource.Plane.LAYER ? run.y() : run.z()) != at) continue;
        if (found.size() >= limit) return new SliceSource.Slice(found, true);
        found.add(CellRun.of(run));
      }
    }
    return new SliceSource.Slice(found, false);
  }

  // Per-tile coordinate lists are built on arrival. Opening Top or Side never walks all runs.
  int nearest(SliceSource.Plane plane, int middle) {
    long distance = Long.MAX_VALUE;
    int best = middle;
    for (var column : columns.values()) {
      int[] values = plane == SliceSource.Plane.LAYER ? column.layers() : column.sections();
      int index = java.util.Arrays.binarySearch(values, middle);
      if (index >= 0) return middle;
      int insertion = -index - 1;
      for (int i = Math.max(0, insertion - 1); i < Math.min(values.length, insertion + 1); i++) {
        long delta = Math.abs((long) values[i] - middle);
        if (delta < distance || (delta == distance && values[i] < best)) {
          distance = delta;
          best = values[i];
        }
      }
    }
    return best;
  }

  /// The box that holds every run held, or empty when there are none.
  Optional<SliceSource.Extent> extent() {
    int[] box = null;
    for (Column column : columns.values()) {
      if (column.runs().isEmpty()) continue;
      if (box == null) {
        box =
            new int[] {
              column.minX(),
              column.minY(),
              column.minZ(),
              column.maxX(),
              column.maxY(),
              column.maxZ()
            };
        continue;
      }
      box[0] = Math.min(box[0], column.minX());
      box[1] = Math.min(box[1], column.minY());
      box[2] = Math.min(box[2], column.minZ());
      box[3] = Math.max(box[3], column.maxX());
      box[4] = Math.max(box[4], column.maxY());
      box[5] = Math.max(box[5], column.maxZ());
    }
    return box == null
        ? Optional.empty()
        : Optional.of(new SliceSource.Extent(box[0], box[1], box[2], box[3], box[4], box[5]));
  }

  /// The runs that belong to an element, owned or contested, in tile order and then file order.
  List<Run> runsOf(String element) {
    var found = new ArrayList<Run>();
    var ordered = new ArrayList<>(columns.values());
    ordered.sort(Comparator.comparingLong(Column::tz).thenComparingLong(Column::tx));
    for (Column column : ordered)
      for (Run run : column.runs()) if (run.elements().contains(element)) found.add(run);
    return found;
  }

  /// The distinct elements whose cells are held, in stable name order.
  List<String> elements() {
    return List.copyOf(names());
  }

  /// The same names to look one up in. They are kept until the columns change, since the 3D view
  /// asks each time it paints.
  Set<String> names() {
    if (names != null) return names;
    var found = new TreeSet<String>();
    for (var column : columns.values()) for (var run : column.runs()) found.addAll(run.elements());
    names = Collections.unmodifiableSet(found);
    return names;
  }

  /// The kinds of cell among those held, kept as the names are.
  Set<CellRun.Kind> kinds() {
    if (kinds != null) return kinds;
    var found = EnumSet.noneOf(CellRun.Kind.class);
    for (var column : columns.values())
      for (var run : column.runs()) found.add(CellRun.of(run).kind());
    kinds = Collections.unmodifiableSet(found);
    return kinds;
  }
}
