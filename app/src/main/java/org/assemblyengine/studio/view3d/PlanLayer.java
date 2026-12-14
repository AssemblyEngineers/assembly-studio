package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;

/// The cells the selected plan would change, drawn as boxes over the world and the design: the
/// cells it writes in one color and the cells it clears in another, hatched, so they differ by
/// pattern as well as by hue.
///
/// The layer is empty until a plan is loaded and again after [#clear]. A load reads the plan's
/// cells and builds the boxes on a thread of its own (see [LayerBuild]); a load that is superseded
/// by another, or by a clear, changes nothing. The cells are held only as boxes, so memory is
/// bounded by what the reader keeps, which is its business to limit, and by [#MAX_RUNS] boxes in
/// the mesh.
///
/// Reads and writes of the state are safe from any thread. Everything GL-side is the renderer's.
public final class PlanLayer implements AutoCloseable {
  /// What a plan does to a cell.
  public enum Kind {
    WRITE,
    CLEAR
  }

  /// One changed cell.
  public record Cell(int x, int y, int z, Kind kind) {}

  /// What reading a plan gave.
  ///
  /// @param cells the changed cells that were read
  /// @param truncated whether the plan has more changed cells than the reader kept
  /// @param failure why nothing could be drawn, or null
  public record Loaded(List<Cell> cells, boolean truncated, String failure) {
    public Loaded {
      cells = List.copyOf(cells);
    }
  }

  /// The box a plan's changed cells fill, in blocks.
  public record Extent(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

  /// What the layer says about the plan it was last given.
  ///
  /// @param plan the plan's label
  /// @param extent where its changed cells are, or null when none could be drawn
  /// @param failure why none could be drawn, or null
  public record State(
      String plan,
      int written,
      int cleared,
      boolean truncated,
      boolean drawnInFull,
      Extent extent,
      String failure) {}

  /// The most boxes the layer builds, so a plan whose cells are all apart (the worst case for run
  /// merging) is a mesh of bounded size: at most 6 quads of 64 bytes each per box, 96 MiB at this
  /// limit. Cells past it are left out and [State#drawnInFull] says so.
  static final int MAX_RUNS = 250_000;

  // Opacity of the boxes as a byte, and how far they stand off their cells, in 1/64 block. The
  // cleared boxes stand a little farther out so a clear next to a write is not hidden by it.
  private static final int WRITE_OPACITY = 140;
  private static final int CLEAR_OPACITY = 190;
  private static final int WRITE_MARGIN = 3;
  private static final int CLEAR_MARGIN = 4;

  private final Runnable changed;
  private final int maxRuns;
  private final LayerBuild build;
  private final AtomicLong sequence = new AtomicLong();
  private volatile State state;
  private volatile boolean visible = true;

  /// @param changed called, on no particular thread, when the boxes or the state change
  public PlanLayer(Runnable changed) {
    this(changed, MAX_RUNS);
  }

  /// A layer that builds at most `maxRuns` boxes, for a test that cannot build 250,000.
  PlanLayer(Runnable changed, int maxRuns) {
    this.maxRuns = maxRuns;
    this.build = new LayerBuild("studio-plan-layer", changed);
    this.changed = changed;
  }

  /// Reads a plan's cells with `read`, off the calling thread, and draws them. The previous plan's
  /// boxes go at once, so the layer never shows one plan under another's label.
  ///
  /// @param plan what the plan is called in the readout
  public void load(String plan, Supplier<Loaded> read) {
    long mine = sequence.incrementAndGet();
    state = null;
    build.replace(() -> {
      var loaded = read.get();
      var meshes = meshes(loaded.cells(), maxRuns);
      if (mine == sequence.get()) {
        state = describe(plan, loaded, meshes.drawnInFull());
        changed.run();
      }
      return meshes.tiles();
    });
  }

  /// Draws nothing, as when no plan is selected.
  public void clear() {
    sequence.incrementAndGet();
    state = null;
    build.clear();
  }

  /// Shows or hides the boxes. A hidden layer keeps its plan.
  public void setVisible(boolean show) {
    visible = show;
    changed.run();
  }

  public boolean isVisible() {
    return visible;
  }

  /// What the layer says about its plan, or null when none is selected or the read is still going.
  public State state() {
    return state;
  }

  /// The boxes to draw: none while hidden.
  public List<TileMesh> meshes() {
    return visible ? build.meshes() : List.of();
  }

  private static State describe(String plan, Loaded loaded, boolean drawnInFull) {
    if (loaded.failure() != null) return new State(plan, 0, 0, false, true, null, loaded.failure());
    int written = 0;
    int cleared = 0;
    int minX = Integer.MAX_VALUE;
    int minY = Integer.MAX_VALUE;
    int minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE;
    int maxY = Integer.MIN_VALUE;
    int maxZ = Integer.MIN_VALUE;
    for (Cell cell : loaded.cells()) {
      if (cell.kind() == Kind.WRITE) written++;
      else cleared++;
      minX = Math.min(minX, cell.x());
      minY = Math.min(minY, cell.y());
      minZ = Math.min(minZ, cell.z());
      maxX = Math.max(maxX, cell.x());
      maxY = Math.max(maxY, cell.y());
      maxZ = Math.max(maxZ, cell.z());
    }
    var extent = loaded.cells().isEmpty() ? null : new Extent(minX, minY, minZ, maxX, maxY, maxZ);
    return new State(plan, written, cleared, loaded.truncated(), drawnInFull, extent, null);
  }

  private record Built(List<TileMesh> tiles, boolean drawnInFull) {}

  private static Built meshes(List<Cell> cells, int maxRuns) {
    var written = runs(cells, Kind.WRITE);
    var cleared = runs(cells, Kind.CLEAR);
    boolean full = written.size() + cleared.size() <= maxRuns;
    var tiles = new ArrayList<TileMesh>();
    tiles.addAll(
        HighlightMesh.build(
            "plan:write",
            written,
            HighlightMesh.Look.layer(MarkStyle.WRITE, WRITE_OPACITY, false, WRITE_MARGIN),
            maxRuns));
    tiles.addAll(
        HighlightMesh.build(
            "plan:clear",
            cleared,
            HighlightMesh.Look.layer(MarkStyle.CLEAR, CLEAR_OPACITY, true, CLEAR_MARGIN),
            Math.max(0, maxRuns - written.size())));
    return new Built(List.copyOf(tiles), full);
  }

  /// The cells of one kind as runs along x, which is how the mesh builder merges faces.
  static List<Run> runs(List<Cell> cells, Kind kind) {
    var of = new ArrayList<Cell>();
    for (Cell cell : cells) if (cell.kind() == kind) of.add(cell);
    of.sort(Comparator.comparingInt(Cell::y).thenComparingInt(Cell::z).thenComparingInt(Cell::x));
    var runs = new ArrayList<Run>();
    var role = kind == Kind.WRITE ? Role.WRITE : Role.CLEAR;
    int i = 0;
    while (i < of.size()) {
      var first = of.get(i);
      int length = 1;
      // A cell a plan changes appears once, so a cell that does not follow the last by one starts
      // a run of its own.
      while (i + length < of.size()) {
        var next = of.get(i + length);
        var last = of.get(i + length - 1);
        if (next.y() != first.y() || next.z() != first.z() || next.x() != last.x() + 1) break;
        length++;
      }
      runs.add(
          new Run(first.x(), first.y(), first.z(), length, role, List.of(), null, false, false));
      i += length;
    }
    return runs;
  }

  @Override
  public void close() {
    sequence.incrementAndGet();
    build.close();
  }
}
