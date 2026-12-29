package org.assemblyengine.studio.workspace.preview;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.Overlaps;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.view3d.CellRun;
import org.assemblyengine.studio.view3d.SliceSource;

/// The recorded demo's cells, as the plan and elevation modes read them.
///
/// A demo site has no live `ae serve`, so its design cells are the recorded cells of its elements,
/// the same ones the schematic draws, with the cells two elements both write that a conflict
/// finding names. They are brought to the shape the live design layer gives (see [CellRun]), so the
/// modes draw both through one path. The recording is a few runs, so it is held whole; a source of
/// a real site never is.
public final class DemoSlices implements SliceSource {
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private volatile List<CellRun> runs = List.of();
  private volatile Optional<Extent> extent = Optional.empty();
  private volatile Set<CellRun.Kind> kinds = Set.of();

  /// Replaces the cells with a new reading of the site and tells the listeners.
  public void set(Map<String, List<Run>> cells, Overlaps.Result overlaps) {
    var next = new ArrayList<CellRun>();
    for (var entry : cells.entrySet()) {
      for (var run : entry.getValue()) {
        var kind =
            run.takenBy() != null
                ? CellRun.Kind.TAKEN
                : CellRun.Kind.valueOf(run.role().toUpperCase(java.util.Locale.ROOT));
        next.add(
            new CellRun(
                run.x(),
                run.y(),
                run.z(),
                run.length(),
                kind,
                List.of(entry.getKey()),
                run.block()));
      }
    }
    for (var overlap : overlaps.overlaps()) {
      var run = overlap.run();
      next.add(
          new CellRun(
              run.x(),
              run.y(),
              run.z(),
              run.length(),
              CellRun.Kind.CONFLICT,
              List.of(overlap.element(), overlap.other()),
              // The recording says what a conflict's cells are, which a live design's do not.
              run.block()));
    }
    runs = List.copyOf(next);
    extent = boxOf(runs);
    kinds = runs.stream().map(CellRun::kind).collect(Collectors.toUnmodifiableSet());
    for (var listener : listeners) listener.run();
  }

  private static Optional<Extent> boxOf(List<CellRun> runs) {
    if (runs.isEmpty()) return Optional.empty();
    int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
    for (var run : runs) {
      minX = Math.min(minX, run.x());
      maxX = Math.max(maxX, run.lastX());
      minY = Math.min(minY, run.y());
      maxY = Math.max(maxY, run.y());
      minZ = Math.min(minZ, run.z());
      maxZ = Math.max(maxZ, run.z());
    }
    return Optional.of(new Extent(minX, minY, minZ, maxX, maxY, maxZ));
  }

  /// A face in the recorded design mesh names its cell. The recorded runs name its element.
  public Optional<String> ownerAt(Point cell) {
    return runs.stream()
        .filter(run -> run.kind() == CellRun.Kind.WRITE || run.kind() == CellRun.Kind.ADOPT)
        .filter(run -> run.y() == cell.y() && run.z() == cell.z())
        .filter(run -> run.x() <= cell.x() && cell.x() <= run.lastX())
        .map(CellRun::owner)
        .findFirst();
  }

  @Override
  public Slice slice(Plane plane, int at, int limit) {
    var found = new ArrayList<CellRun>();
    for (var run : runs) {
      if ((plane == Plane.LAYER ? run.y() : run.z()) != at) continue;
      if (found.size() >= limit) return new Slice(found, true);
      found.add(run);
    }
    return new Slice(found, false);
  }

  @Override
  public Set<CellRun.Kind> kinds() {
    return kinds;
  }

  @Override
  public Optional<Extent> extent() {
    return extent;
  }

  @Override
  public int nearest(Plane plane, int middle) {
    int best = middle;
    long distance = Long.MAX_VALUE;
    for (var run : runs) {
      int at = plane == Plane.LAYER ? run.y() : run.z();
      long delta = Math.abs((long) at - middle);
      if (delta < distance || (delta == distance && at < best)) {
        best = at;
        distance = delta;
      }
    }
    return best;
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }
}
