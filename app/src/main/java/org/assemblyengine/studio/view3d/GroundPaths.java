package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.view3d.GroundColumns.Heights;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.jspecify.annotations.Nullable;

/// Caches resident world planes for outlines, the active drawing and the 3D selection. The event
/// thread owns demand and published heights. The worker alone reads the sampled meshes' vertices.
final class GroundPaths implements AutoCloseable {
  private static final int MAX_SELECTION_COLUMNS = 16;

  record Column(long x, long z) {
    static @Nullable Column center(Shape shape) {
      if (!shape.footprint() || !(shape.value() instanceof MemberValue.PositionsValue path))
        return null;
      return center(path.points());
    }

    static @Nullable Column center(List<Point> points) {
      if (points.isEmpty()) return null;
      long minX = Long.MAX_VALUE, maxX = Long.MIN_VALUE;
      long minZ = Long.MAX_VALUE, maxZ = Long.MIN_VALUE;
      for (var point : points) {
        minX = Math.min(minX, point.x());
        maxX = Math.max(maxX, point.x());
        minZ = Math.min(minZ, point.z());
        maxZ = Math.max(maxZ, point.z());
      }
      return new Column(midpoint(minX, maxX), midpoint(minZ, maxZ));
    }

    // floor((low + high) / 2) without overflowing or rounding a negative center toward zero.
    private static long midpoint(long low, long high) {
      return (low & high) + ((low ^ high) >> 1);
    }
  }

  // Null heights are pending. A completed miss is cached just like a face.
  private record Sample(Set<TileMesh> meshes, @Nullable Heights heights) {
    Sample(Set<TileMesh> meshes) {
      this(meshes, meshes.isEmpty() ? Heights.NONE : null);
    }

    OptionalLong pathHeight() {
      return heights == null ? OptionalLong.empty() : heights.path();
    }
  }

  private record Work(
      Map<Column, Sample> samples, @Nullable TextureAtlas atlas, AtomicBoolean cancelled) {
    boolean obsolete(Map<Column, Sample> current) {
      // Dropping one request must not discard other work from the same batch.
      return samples.entrySet().stream().noneMatch(e -> current.get(e.getKey()) == e.getValue());
    }
  }

  private final ExecutorService worker;
  private final Map<Shape, Column> centers = new IdentityHashMap<>();
  private @Nullable Column draftColumn;
  private Set<Column> pathColumns = Set.of();
  private @Nullable Extent selection;
  private Set<Column> selectionColumns = Set.of();
  private Map<Column, Sample> columns = Map.of();
  private @Nullable SceneSource source;
  private Runnable changed = () -> {};
  private Runnable selectionChanged = () -> {};
  private List<TileMesh> world = List.of();
  private GroundTileIndex tiles = new GroundTileIndex(world);
  private @Nullable Span editingExtent;
  private @Nullable Work running;
  private boolean changeQueued;
  private boolean closed;

  GroundPaths() {
    this(
        Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("studio-ground-paths").factory()));
  }

  GroundPaths(ExecutorService worker) {
    this.worker = worker;
  }

  void connect(SceneSource worldSource, Runnable onChange, Runnable onSelectionChange) {
    source = worldSource;
    changed = onChange;
    selectionChanged = onSelectionChange;
    refresh();
  }

  OptionalLong height(Shape shape) {
    if (closed || shape == null) return OptionalLong.empty();
    var center = centers.get(shape);
    if (center == null) center = Column.center(shape);
    return height(center);
  }

  OptionalLong height(@Nullable Column column) {
    var sample = column == null ? null : columns.get(column);
    return sample == null ? OptionalLong.empty() : sample.pathHeight();
  }

  void trackSelection(@Nullable Extent extent) {
    if (closed || Objects.equals(selection, extent)) return;
    selection = extent;
    selectionColumns = footprint(extent);
    updateDemand(false);
  }

  private static Set<Column> footprint(@Nullable Extent extent) {
    if (extent == null || extent.maxY() < extent.minY()) return Set.of();
    long width = (long) extent.maxX() - extent.minX() + 1;
    long depth = (long) extent.maxZ() - extent.minZ() + 1;
    if (width <= 0
        || depth <= 0
        || width > MAX_SELECTION_COLUMNS
        || depth > MAX_SELECTION_COLUMNS
        || width * depth > MAX_SELECTION_COLUMNS) return Set.of();
    var columns = new HashSet<Column>();
    for (long x = extent.minX(); x <= extent.maxX(); x++)
      for (long z = extent.minZ(); z <= extent.maxZ(); z++) columns.add(new Column(x, z));
    return columns;
  }

  /// Every column must have a surface above the selection and still included by the cutaway.
  /// Equality would count a selected block's own top as terrain over it.
  boolean selectionBelowTerrain(@Nullable CutRegion cut) {
    if (selectionColumns.isEmpty()) return false;
    // The scene can republish the same tiles before its notification reaches the event thread.
    // Reconcile the sample owners before using them, retaining unchanged mesh instances.
    var meshes = residentMeshes();
    if (world != meshes) updateDemand(meshes, false);
    // Only a tracked selection has columns, and every one of them has a sample since demand was
    // last synced.
    long top = (long) Objects.requireNonNull(selection).maxY() + 1;
    for (var column : selectionColumns) {
      var heights = Objects.requireNonNull(columns.get(column)).heights();
      if (heights == null || heights.terrain().isEmpty()) return false;
      long surface = heights.terrain().getAsLong();
      if (surface <= top
          || (cut != null && cut.hidesPoint(column.x() + 0.5, surface, column.z() + 0.5)))
        return false;
    }
    return true;
  }

  /// Draft demand shares any matching outline sample and expires when the drawing ends.
  void trackDraft(@Nullable Column column) {
    if (closed || Objects.equals(draftColumn, column)) return;
    draftColumn = column;
    updateDemand(false);
  }

  void track(Stream<Shape> shapes, @Nullable Span extent) {
    if (closed) return;
    var tracked = new IdentityHashMap<Shape, Column>();
    shapes.forEach(shape -> {
      var center = centers.get(shape);
      if (center == null) center = Column.center(shape);
      if (center != null) tracked.put(shape, center);
    });
    centers.clear();
    centers.putAll(tracked);
    boolean extentChanged = !Objects.equals(editingExtent, extent);
    editingExtent = extent;
    updateDemand(extentChanged);
  }

  /// Called by the pane's existing scene notification, and synchronously on world replacement.
  void refresh() {
    if (closed) return;
    var meshes = residentMeshes();
    if (world == meshes) return;
    if (syncColumns(meshes, false)) changed.run();
    schedule();
  }

  private void updateDemand(boolean reset) {
    updateDemand(residentMeshes(), reset);
  }

  private void updateDemand(List<TileMesh> meshes, boolean reset) {
    if (syncColumns(meshes, reset)) queueChange();
    schedule();
  }

  private List<TileMesh> residentMeshes() {
    if (centers.isEmpty() && draftColumn == null && selectionColumns.isEmpty()) return List.of();
    return source == null ? world : source.meshes();
  }

  private boolean syncColumns(List<TileMesh> meshes, boolean reset) {
    pathColumns = new HashSet<>(centers.values());
    if (draftColumn != null) pathColumns.add(draftColumn);
    var demanded = new HashSet<>(pathColumns);
    demanded.addAll(selectionColumns);
    if (!reset && world == meshes && columns.keySet().equals(demanded)) return false;
    if (world != meshes) {
      world = meshes;
      tiles = new GroundTileIndex(world);
    }
    return updateColumns(demanded, reset);
  }

  private boolean updateColumns(Set<Column> demanded, boolean reset) {
    var next = new HashMap<Column, Sample>();
    for (var column : demanded) next.put(column, sampleFor(column, reset));
    boolean lostPlane =
        pathColumns.stream()
            .anyMatch(column -> {
              var previous = columns.get(column);
              return previous != null
                  && previous.pathHeight().isPresent()
                  && previous != next.get(column);
            });
    columns = next;
    if (running != null && running.obsolete(columns)) running.cancelled().set(true);
    return lostPlane;
  }

  private void queueChange() {
    if (changeQueued) return;
    changeQueued = true;
    // Demand can change inside a draft or outline update. Notify after that update unwinds.
    SwingUtilities.invokeLater(() -> {
      changeQueued = false;
      if (!closed) changed.run();
    });
  }

  private Sample sampleFor(Column column, boolean reset) {
    var matching = tiles.at(column);
    var previous = columns.get(column);
    // A replacement can use the same tile key. Compare by immutable mesh instance.
    return !reset && previous != null && previous.meshes().equals(matching)
        ? previous
        : new Sample(matching);
  }

  private void schedule() {
    // Rapid tile and shape changes can replace the demand, but only publication frees this slot.
    if (running != null) return;
    var pending = new HashMap<Column, Sample>();
    columns.forEach((column, sample) -> {
      if (sample.heights() == null) pending.put(column, sample);
    });
    if (pending.isEmpty()) return;
    // A resident mesh names atlas texels committed before that mesh was published. Later atlas
    // growth fills new slots, so work can retain the atlas along with its mesh instances.
    var work = new Work(pending, source == null ? null : source.atlas(), new AtomicBoolean());
    running = work;
    worker.execute(() -> compute(work));
  }

  private void compute(Work work) {
    Map<Column, Heights> result = Map.of();
    try {
      if (work.cancelled().get()) return;
      var requested = new HashMap<Column, Set<TileMesh>>();
      work.samples().forEach((column, sample) -> requested.put(column, sample.meshes()));
      result = GroundColumns.sample(requested, work.atlas(), work.cancelled()::get);
    } finally {
      var completed = result;
      SwingUtilities.invokeLater(() -> publish(work, completed));
    }
  }

  private void publish(Work work, Map<Column, Heights> heights) {
    if (closed) return;
    // A tile can change before the scene's coalesced notification reaches the event thread.
    refresh();
    running = null;
    boolean pathResolved = false;
    boolean selectionResolved = false;
    if (!work.cancelled().get()) {
      for (var entry : work.samples().entrySet()) {
        var column = entry.getKey();
        var sample = entry.getValue();
        if (columns.get(column) != sample) continue;
        var result = heights.getOrDefault(column, Heights.NONE);
        columns.put(column, new Sample(sample.meshes(), result));
        pathResolved |= result.path().isPresent() && pathColumns.contains(column);
        selectionResolved |= selectionColumns.contains(column);
      }
    }
    if (pathResolved) changed.run();
    if (selectionResolved) selectionChanged.run();
    schedule();
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    if (running != null) running.cancelled().set(true);
    running = null;
    source = null;
    changed = () -> {};
    selectionChanged = () -> {};
    centers.clear();
    draftColumn = null;
    pathColumns = Set.of();
    selection = null;
    selectionColumns = Set.of();
    world = List.of();
    tiles = new GroundTileIndex(world);
    columns = Map.of();
    worker.shutdownNow();
  }

  /// Indexes tile bounds only. Each model vertex is a signed short in tile-local units, which
  /// bounds overhangs and keeps this index small even with extreme path coordinates.
  private static final class GroundTileIndex {
    private static final int SIDE = TilePlan.TILE_BLOCKS;
    private static final int REACH = -Short.MIN_VALUE / VertexLayout.UNITS;
    private final Map<Region, List<TileMesh>> regions = new HashMap<>();

    GroundTileIndex(List<TileMesh> meshes) {
      for (var mesh : meshes)
        if (mesh.detail() == TilePlan.WHOLE && mesh.quadCount() != 0) add(mesh);
    }

    private void add(TileMesh mesh) {
      var b = mesh.bounds();
      long x0 = Math.max(b.minX(), (long) b.ox() - REACH);
      long x1 = Math.min(b.maxX(), (long) b.ox() + REACH);
      long z0 = Math.max(b.minZ(), (long) b.oz() - REACH);
      long z1 = Math.min(b.maxZ(), (long) b.oz() + REACH);
      if (x1 <= x0 || z1 <= z0) return;
      for (long z = Math.floorDiv(z0, SIDE); z <= Math.floorDiv(z1 - 1, SIDE); z++)
        for (long x = Math.floorDiv(x0, SIDE); x <= Math.floorDiv(x1 - 1, SIDE); x++)
          regions.computeIfAbsent(new Region(x, z), key -> new ArrayList<>()).add(mesh);
    }

    Set<TileMesh> at(Column column) {
      var tiles = Collections.newSetFromMap(new IdentityHashMap<TileMesh, Boolean>());
      var region = new Region(Math.floorDiv(column.x(), SIDE), Math.floorDiv(column.z(), SIDE));
      for (var mesh : regions.getOrDefault(region, List.of())) {
        var b = mesh.bounds();
        if (column.x() >= b.minX()
            && column.x() < b.maxX()
            && column.z() >= b.minZ()
            && column.z() < b.maxZ()) tiles.add(mesh);
      }
      return tiles;
    }

    private record Region(long x, long z) {}
  }
}
