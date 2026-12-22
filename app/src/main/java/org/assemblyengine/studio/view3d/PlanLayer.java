package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;
import org.assemblyengine.studio.artifacts.PlanCells.Content;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;

/// The world before and after the selected plan: the blocks the plan changes, as they were and as
/// they would be, with the changed cells marked over them.
///
/// The layer is empty until a plan is loaded and again after [#clear]. A load reads the plan's
/// cells and draws them on a thread of its own (see [ComparisonBuild]); a load that is superseded
/// by another, or by a clear, changes nothing. Memory is bounded by what the reader keeps, which is
/// its business to limit, and by [#MAX_RUNS] boxes in the marks.
///
/// Reads and writes of the state are safe from any thread. Everything GL-side is the renderer's.
public final class PlanLayer implements AutoCloseable {
  /// What reading a plan gave.
  ///
  /// @param cells the changed cells that were read
  /// @param truncated whether the plan has more changed cells than the reader kept
  /// @param worldIsBefore whether the plan was made from the world snapshot now drawn. When it was
  ///   not, Before draws the blocks the plan recorded and not the world's own.
  /// @param failure why nothing could be drawn, or null
  public record Loaded(
      List<Change> cells, boolean truncated, boolean worldIsBefore, String failure) {
    public Loaded {
      cells = List.copyOf(cells);
    }

    public static Loaded failed(String why) {
      return new Loaded(List.of(), false, true, why);
    }
  }

  /// The box a plan's changed cells fill, in blocks.
  public record Extent(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

  /// What the layer says about the plan it was last given.
  ///
  /// @param plan the plan's label
  /// @param extent where its changed cells are, or null when none could be drawn
  /// @param worldIsBefore whether the plan was made from the world snapshot now drawn
  /// @param failure why none could be drawn, or null
  public record State(
      String plan,
      int added,
      int replaced,
      int removed,
      boolean truncated,
      boolean drawnInFull,
      Extent extent,
      boolean worldIsBefore,
      String failure) {}

  /// The most boxes the marks are built from, so a plan whose cells are all apart is a mesh of
  /// bounded size. Cells past it have no mark, and [State#drawnInFull] says so.
  static final int MAX_RUNS = ReviewLayer.MAX_RUNS;

  private final Runnable changed;
  private final int maxRuns;
  private final ComparisonBuild build;
  private volatile State state;
  private volatile boolean visible = true;

  /// @param world the scene the plan is drawn over, whose textures its blocks take
  /// @param changed called, on no particular thread, when what is drawn or the state changes
  public PlanLayer(SceneSource world, Runnable changed) {
    this(world, changed, MAX_RUNS);
  }

  /// A layer that marks at most `maxRuns` boxes, for a test that cannot build 100,000.
  PlanLayer(SceneSource world, Runnable changed, int maxRuns) {
    this.maxRuns = maxRuns;
    this.changed = changed;
    this.build = new ComparisonBuild("studio-plan-layer", world, changed);
  }

  /// Reads a plan's cells with `read`, off the calling thread, and draws them. The previous plan
  /// goes at once, so the layer never shows one plan under another's label.
  ///
  /// @param plan what the plan is called in the readout
  public void load(String plan, Supplier<Loaded> read) {
    build.show(
        () -> {
          state = null;
        },
        () -> {
          var loaded = read.get();
          var compared = compared(loaded);
          var next = describe(plan, loaded, compared.changes().size() <= maxRuns);
          return new ComparisonBuild.Work(
              compared,
              () -> {
                state = next;
              });
        });
  }

  /// Draws nothing, as when no plan is selected.
  public void clear() {
    build.clear(() -> {
      state = null;
    });
  }

  /// The world changed: its textures, or a tile that has some of the plan's cells.
  void worldChanged() {
    build.worldChanged();
  }

  /// Shows or hides the plan. A hidden layer keeps it.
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

  /// Both sides of the plan, or [SceneComparison#NONE] while it is hidden or not ready.
  public SceneComparison comparison() {
    return visible ? build.comparison() : SceneComparison.NONE;
  }

  private static State describe(String plan, Loaded loaded, boolean drawnInFull) {
    if (loaded.failure() != null)
      return new State(plan, 0, 0, 0, false, true, null, true, loaded.failure());
    int[] counts = new int[Kind.values().length];
    int minX = Integer.MAX_VALUE;
    int minY = Integer.MAX_VALUE;
    int minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE;
    int maxY = Integer.MIN_VALUE;
    int maxZ = Integer.MIN_VALUE;
    for (var cell : loaded.cells()) {
      counts[cell.kind().ordinal()]++;
      minX = Math.min(minX, cell.x());
      minY = Math.min(minY, cell.y());
      minZ = Math.min(minZ, cell.z());
      maxX = Math.max(maxX, cell.x());
      maxY = Math.max(maxY, cell.y());
      maxZ = Math.max(maxZ, cell.z());
    }
    var extent = loaded.cells().isEmpty() ? null : new Extent(minX, minY, minZ, maxX, maxY, maxZ);
    return new State(
        plan,
        counts[Kind.ADDED.ordinal()],
        counts[Kind.REPLACED.ordinal()],
        counts[Kind.REMOVED.ordinal()],
        loaded.truncated(),
        drawnInFull,
        extent,
        loaded.worldIsBefore(),
        null);
  }

  /// The plan's cells as the comparison takes them.
  static ComparisonBuild.Compared compared(Loaded loaded) {
    var ordered = new ArrayList<>(loaded.cells());
    ordered.sort(
        Comparator.comparingInt(Change::y).thenComparingInt(Change::z).thenComparingInt(Change::x));
    var changes = new ArrayList<ReviewLayer.Box>();
    for (var row : rows(ordered, Change::kind)) {
      var first = row.getFirst();
      changes.add(
          new ReviewLayer.Box(
              first.element(),
              -1,
              marked(first.kind()),
              first.x(),
              first.y(),
              first.z(),
              row.size(),
              1));
    }
    return new ComparisonBuild.Compared(
        blocks(ordered.stream().filter(cell -> cell.kind() != Kind.ADDED).toList(), Change::from),
        blocks(ordered.stream().filter(cell -> cell.kind() != Kind.REMOVED).toList(), Change::to),
        changes,
        loaded.worldIsBefore());
  }

  private static ReviewLayer.Kind marked(Kind kind) {
    return switch (kind) {
      case ADDED -> ReviewLayer.Kind.ADDED;
      case REPLACED -> ReviewLayer.Kind.CHANGED;
      case REMOVED -> ReviewLayer.Kind.REMOVED;
    };
  }

  private static List<Run> blocks(List<Change> cells, Function<Change, Content> side) {
    var runs = new ArrayList<Run>();
    for (var row : rows(cells, side)) {
      var first = row.getFirst();
      var block = side.apply(first);
      runs.add(
          new Run(
              first.x(),
              first.y(),
              first.z(),
              row.size(),
              Role.WRITE,
              List.of(),
              block.block(),
              false,
              false,
              block.properties()));
    }
    return runs;
  }

  /// Splits ordered cells into rows along x of cells that follow one another and share `trait`.
  private static List<List<Change>> rows(List<Change> ordered, Function<Change, ?> trait) {
    var rows = new ArrayList<List<Change>>();
    int start = 0;
    for (int i = 1; i <= ordered.size(); i++) {
      if (i < ordered.size() && follows(ordered.get(i - 1), ordered.get(i), trait)) continue;
      rows.add(ordered.subList(start, i));
      start = i;
    }
    return rows;
  }

  private static boolean follows(Change last, Change next, Function<Change, ?> trait) {
    return next.y() == last.y()
        && next.z() == last.z()
        && next.x() == last.x() + 1
        && trait.apply(next).equals(trait.apply(last));
  }

  @Override
  public void close() {
    build.close();
  }
}
