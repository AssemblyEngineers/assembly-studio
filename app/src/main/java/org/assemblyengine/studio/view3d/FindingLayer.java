package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;

/// A marker at each cell a finding points at, colored by the finding's severity, which a click on
/// can pick.
///
/// The layer is given the findings the list shows, each with an id of the caller's choosing, and
/// draws a box on every cell they list. A finding lists at most 16 cells, but findings are many, so
/// the layer builds at most [#MAX_CELLS] boxes and leaves out the rest; [#omitted] says how many.
/// List and focus queries read the requested markers immediately. Picking waits for the associated
/// meshes to be published, and does no I/O.
///
/// Safe from any thread.
public final class FindingLayer implements AutoCloseable {
  /// A cell of the world.
  public record Cell(int x, int y, int z) {}

  /// One finding's marker.
  ///
  /// @param id names the finding to the caller, who is told it back when a click picks the marker
  /// @param severity `error`, `warning`, `info` or anything else for a finding with no severity
  /// @param cells the cells the finding points at
  public record Marker(int id, String severity, List<Cell> cells) {
    public Marker {
      cells = List.copyOf(cells);
    }
  }

  /// The most cells that get a box, so the mesh stays small however many findings there are.
  static final int MAX_CELLS = 20_000;

  // Opacity of a marker as a byte, and how far it stands off its cell, in 1/64 block. A marker is
  // larger than a plan's box so it shows on top of one.
  private static final int OPACITY = 235;
  private static final int MARGIN = 10;

  private final LayerBuild build;
  private final Runnable changed;
  private volatile List<Marker> markers = List.of();
  private volatile boolean visible = true;

  /// @param changed called, on no particular thread, when the boxes or the visibility change
  public FindingLayer(Runnable changed) {
    this(changed, SwingUtilities::invokeLater);
  }

  FindingLayer(Runnable changed, Executor publishOn) {
    this.changed = changed;
    this.build = new LayerBuild("studio-finding-layer", changed, publishOn);
  }

  /// Replaces the markers.
  public synchronized void show(List<Marker> next) {
    if (build.isClosed()) return;
    var held = List.copyOf(next);
    if (markers.equals(held) && (build.isBuilding() || !build.meshes().isEmpty())) {
      // An unchanged mesh can name a new finding in the list. Retire the old frame anyway.
      changed.run();
      return;
    }
    markers = held;
    if (held.stream().anyMatch(marker -> !marker.cells().isEmpty()))
      build.replace(() -> meshes(held));
    else build.clear();
  }

  /// Shows or hides the markers. Hidden markers are not drawn and not picked.
  public synchronized void setVisible(boolean show) {
    if (visible == show) return;
    visible = show;
    changed.run();
  }

  public boolean isVisible() {
    return visible;
  }

  /// Whether this visible layer is still preparing the meshes for its current markers.
  public synchronized boolean isBuilding() {
    return visible && build.isBuilding();
  }

  /// The boxes to draw: none while hidden.
  public List<TileMesh> meshes() {
    return visible ? build.meshes() : List.of();
  }

  /// How many markers have at least one cell.
  public int count() {
    return (int) markers.stream().filter(m -> !m.cells().isEmpty()).count();
  }

  /// How many cells have no box because there are more than [#MAX_CELLS].
  public int omitted() {
    int total = markers.stream().mapToInt(m -> m.cells().size()).sum();
    return Math.max(0, total - MAX_CELLS);
  }

  /// The lowest cell of a finding, which the camera looks at, or empty when it has none.
  public Optional<Cell> focus(int id) {
    for (Marker marker : markers)
      if (marker.id() == id && !marker.cells().isEmpty())
        return Optional.of(marker.cells().getFirst());
    return Optional.empty();
  }

  /// The marker the ray enters first among cells no higher than `cutLevel`, or empty for none.
  public Optional<Integer> pick(Ray ray, Integer cutLevel) {
    int top = cutLevel == null ? Integer.MAX_VALUE : cutLevel;
    double reach = MARGIN / (double) VertexLayout.UNITS;
    double[] low = new double[3];
    double[] high = new double[3];
    double best = Double.POSITIVE_INFINITY;
    Integer found = null;
    int seen = 0;
    for (Marker marker : pickableMarkers()) {
      for (Cell cell : marker.cells()) {
        if (seen++ >= MAX_CELLS) return Optional.ofNullable(found);
        if (cell.y() > top) continue;
        low[0] = cell.x() - reach;
        low[1] = cell.y() - reach;
        low[2] = cell.z() - reach;
        high[0] = cell.x() + 1 + reach;
        high[1] = cell.y() + 1 + reach;
        high[2] = cell.z() + 1 + reach;
        var crossing = ray.crossing(low, high);
        if (crossing != null && crossing[0] < best) {
          best = crossing[0];
          found = marker.id();
        }
      }
    }
    return Optional.ofNullable(found);
  }

  private synchronized List<Marker> pickableMarkers() {
    // Take the input and mesh readiness together, then walk the immutable input outside the lock.
    return meshes().isEmpty() ? List.of() : markers;
  }

  private static List<TileMesh> meshes(List<Marker> markers) {
    // One build for each color, since a quad carries its color and a mesh is one tile's quads.
    var bySwatch = new LinkedHashMap<Integer, List<Run>>();
    int taken = 0;
    for (Marker marker : markers) {
      int swatch = MarkStyle.severitySwatch(marker.severity());
      for (Cell cell : marker.cells()) {
        if (taken++ >= MAX_CELLS) break;
        bySwatch
            .computeIfAbsent(swatch, s -> new ArrayList<>())
            .add(
                new Run(
                    cell.x(), cell.y(), cell.z(), 1, Role.WRITE, List.of(), null, false, false));
      }
    }
    var tiles = new ArrayList<TileMesh>();
    for (var entry : bySwatch.entrySet())
      tiles.addAll(
          HighlightMesh.build(
              "finding:" + entry.getKey(),
              entry.getValue(),
              HighlightMesh.Look.layer(entry.getKey(), OPACITY, false, MARGIN),
              MAX_CELLS));
    return List.copyOf(tiles);
  }

  @Override
  public synchronized void close() {
    boolean hadMarkers = !markers.isEmpty();
    markers = List.of();
    build.close();
    if (hadMarkers) changed.run();
  }
}
