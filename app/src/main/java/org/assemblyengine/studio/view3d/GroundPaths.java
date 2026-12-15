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
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;

/// Caches resident world planes for the current outline columns. The event thread owns the
/// requested columns and published heights. A single background task reads the matching vertices.
final class GroundPaths implements AutoCloseable {
  record Column(long x, long z) {
    static Column center(Shape shape) {
      if (!shape.horizontalPath() || !(shape.value() instanceof MemberValue.PositionsValue path))
        return null;
      if (path.points().isEmpty()) return null;
      long minX = Long.MAX_VALUE, maxX = Long.MIN_VALUE;
      long minZ = Long.MAX_VALUE, maxZ = Long.MIN_VALUE;
      for (var point : path.points()) {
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

  // A null height is pending. A completed miss is cached just like a face.
  private record Sample(Set<TileMesh> meshes, OptionalLong height) {
    Sample(Set<TileMesh> meshes) {
      this(meshes, meshes.isEmpty() ? OptionalLong.empty() : null);
    }

    boolean visible() {
      return height != null && height.isPresent();
    }
  }

  private record Work(Map<Column, Sample> samples, AtomicBoolean cancelled) {
    boolean obsolete(Map<Column, Sample> current) {
      return samples.entrySet().stream().anyMatch(e -> current.get(e.getKey()) != e.getValue());
    }
  }

  private final ExecutorService worker;
  private final Map<Shape, Column> centers = new IdentityHashMap<>();
  private Map<Column, Sample> columns = Map.of();
  private SceneSource source;
  private Runnable changed = () -> {};
  private List<TileMesh> world = List.of();
  private Span editingExtent;
  private Work running;
  private boolean closed;

  GroundPaths() {
    this(
        Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("studio-ground-paths").factory()));
  }

  GroundPaths(ExecutorService worker) {
    this.worker = worker;
  }

  void connect(SceneSource worldSource, Runnable onChange) {
    source = worldSource;
    changed = onChange;
    refresh();
  }

  OptionalLong height(Shape shape) {
    if (closed || shape == null) return OptionalLong.empty();
    var center = centers.get(shape);
    if (center == null) center = Column.center(shape);
    var sample = center == null ? null : columns.get(center);
    return sample == null || sample.height() == null ? OptionalLong.empty() : sample.height();
  }

  void track(Stream<Shape> shapes, Span extent) {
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
    if (centers.isEmpty()) {
      world = List.of();
      if (!columns.isEmpty()) updateColumns(false);
      return;
    }
    var meshes = source == null ? world : source.meshes();
    if (!extentChanged
        && world == meshes
        && columns.keySet().equals(new HashSet<>(centers.values()))) return;
    world = meshes;
    updateColumns(extentChanged);
  }

  /// Called by the pane's existing scene notification, and synchronously on world replacement.
  void refresh() {
    if (closed || source == null || centers.isEmpty()) return;
    var meshes = source.meshes();
    if (world == meshes) return;
    world = meshes;
    if (updateColumns(false)) changed.run();
  }

  private boolean updateColumns(boolean reset) {
    var next = new HashMap<Column, Sample>();
    if (!centers.isEmpty()) {
      var tiles = new GroundTileIndex(world);
      for (var center : centers.values())
        next.computeIfAbsent(center, column -> sampleFor(column, tiles, reset));
    }
    boolean lostPlane =
        columns.entrySet().stream()
            .anyMatch(e -> e.getValue().visible() && next.get(e.getKey()) != e.getValue());
    columns = next;
    if (running != null && running.obsolete(columns)) running.cancelled().set(true);
    schedule();
    return lostPlane;
  }

  private Sample sampleFor(Column column, GroundTileIndex tiles, boolean reset) {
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
      if (sample.height() == null) pending.put(column, sample);
    });
    if (pending.isEmpty()) return;
    var work = new Work(pending, new AtomicBoolean());
    running = work;
    worker.execute(() -> compute(work));
  }

  private void compute(Work work) {
    Map<Column, OptionalLong> result = Map.of();
    try {
      if (work.cancelled().get()) return;
      var requested = new HashMap<Column, Set<TileMesh>>();
      work.samples().forEach((column, sample) -> requested.put(column, sample.meshes()));
      result = GroundColumns.sample(requested, work.cancelled()::get);
    } finally {
      var completed = result;
      SwingUtilities.invokeLater(() -> publish(work, completed));
    }
  }

  private void publish(Work work, Map<Column, OptionalLong> heights) {
    if (closed) return;
    // A tile can change before the scene's coalesced notification reaches the event thread.
    refresh();
    running = null;
    boolean resolved = false;
    if (!work.cancelled().get()) {
      for (var entry : work.samples().entrySet()) {
        var column = entry.getKey();
        var sample = entry.getValue();
        if (columns.get(column) != sample) continue;
        var height = heights.getOrDefault(column, OptionalLong.empty());
        columns.put(column, new Sample(sample.meshes(), height));
        resolved |= height.isPresent();
      }
    }
    if (resolved) changed.run();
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
    centers.clear();
    world = List.of();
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
