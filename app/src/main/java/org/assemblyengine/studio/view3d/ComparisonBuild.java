package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.jspecify.annotations.Nullable;

/// Builds the two sides of a [SceneComparison] on a thread of its own and holds the newest result.
///
/// Both sides, their marks and the cells hidden from the world are published together, so a changed
/// cell is never seen without the block that takes its place. When the world's textures or tiles
/// change, the sides are built again and the ones being drawn stay until the new ones are ready.
///
/// Safe from any thread.
final class ComparisonBuild implements AutoCloseable {
  private static final String BEFORE = "before:";
  private static final String AFTER = "after:";

  /// What to compare.
  ///
  /// @param before the blocks of the changed cells before the change
  /// @param after the blocks of the changed cells after it
  /// @param changes the changed cells, by how they change
  /// @param worldIsBefore whether the world as drawn already shows `before`
  /// @param overWorld whether both sides are drawn over the world's own blocks, as when neither
  ///   says what the world holds. Otherwise the world leaves the changed cells out.
  record Compared(
      List<Run> before,
      List<Run> after,
      List<ReviewLayer.Box> changes,
      boolean worldIsBefore,
      boolean overWorld) {
    private boolean isEmpty() {
      return before.isEmpty() && after.isEmpty() && changes.isEmpty();
    }

    /// The cells the world leaves out.
    HiddenCells cells() {
      if (overWorld) return HiddenCells.NONE;
      return HiddenCells.of(
          changes.stream().map(box -> ComparedCells.cells(box, 0, box.length())).toList());
    }
  }

  /// What a request comes to once it has been read.
  ///
  /// @param published run when the result is, under the same lock
  record Work(Compared compared, Runnable published) {}

  /// The comparison being drawn, with what it was built from.
  private record Built(
      Compared compared,
      BlockMeshes blocks,
      List<TileMesh> tiles,
      List<TileMesh> uncovered,
      SceneComparison scene) {}

  private final SceneSource world;
  private final Runnable changed;
  private final ExecutorService builder;
  private final Object lock = new Object();
  // Written under lock, read with none: the render thread asks for the meshes every frame.
  private volatile SceneComparison scene = SceneComparison.NONE;
  // Guarded by lock.
  private @Nullable Built built;
  private long generation;
  private boolean refreshing;
  private boolean closed;
  // The builder thread while it reads for a request, to interrupt when the request is superseded.
  private @Nullable Thread reading;

  /// @param name the builder thread's name
  /// @param changed called, on no particular thread, when the comparison changes
  ComparisonBuild(String name, SceneSource world, Runnable changed) {
    this.world = world;
    this.changed = changed;
    this.builder =
        Executors.newSingleThreadExecutor(task -> {
          var thread = new Thread(task, name);
          thread.setDaemon(true);
          return thread;
        });
  }

  SceneComparison comparison() {
    return scene;
  }

  /// Drops the comparison now and draws what `read` gives, which runs off the calling thread and
  /// may block. `dropped` runs with the drop. A read is interrupted when another request, a clear
  /// or a close supersedes it.
  void show(Runnable dropped, Supplier<Work> read) {
    long mine = drop(dropped);
    if (mine < 0) return;
    read(mine, read);
  }

  /// Draws what `read` gives, as [#show] does, and keeps drawing the last comparison until then.
  void replace(Supplier<Work> read) {
    long mine;
    synchronized (lock) {
      if (closed) return;
      mine = ++generation;
      stopReading();
    }
    read(mine, read);
  }

  private void read(long mine, Supplier<Work> read) {
    submit(() -> {
      synchronized (lock) {
        if (closed || mine != generation) return;
        reading = Thread.currentThread();
      }
      Work work;
      try {
        work = read.get();
      } finally {
        synchronized (lock) {
          reading = null;
          // An interrupt meant for this read must not reach the meshing that follows it.
          Thread.interrupted();
        }
      }
      publish(mine, build(work.compared(), null), work.published());
    });
  }

  private void stopReading() {
    if (reading != null) reading.interrupt();
  }

  /// Draws nothing and drops any build still running.
  void clear(Runnable dropped) {
    drop(dropped);
  }

  private long drop(Runnable dropped) {
    long mine;
    synchronized (lock) {
      if (closed) return -1;
      mine = ++generation;
      stopReading();
      built = null;
      scene = SceneComparison.NONE;
      dropped.run();
    }
    changed.run();
    return mine;
  }

  /// The world changed. A burst of changes, as a site's tiles come in, asks for one build.
  void worldChanged() {
    long mine;
    synchronized (lock) {
      if (closed || built == null || refreshing || !stale(built)) return;
      refreshing = true;
      mine = generation;
    }
    submit(() -> refresh(mine));
  }

  private void refresh(long mine) {
    Built last;
    synchronized (lock) {
      // Cleared first, so a change during the build asks for another.
      refreshing = false;
      if (closed || mine != generation) return;
      last = built;
    }
    if (last != null) publish(mine, build(last.compared(), last), () -> {});
  }

  private boolean stale(Built last) {
    return last.blocks() != ComparedCells.blocksOf(world)
        || !sameTiles(last.tiles(), tiles(last.scene().hidden()));
  }

  private static boolean sameTiles(List<TileMesh> one, List<TileMesh> other) {
    if (one.size() != other.size()) return false;
    for (int i = 0; i < one.size(); i++) if (one.get(i) != other.get(i)) return false;
    return true;
  }

  /// The world's tiles that have changed cells in them.
  private List<TileMesh> tiles(HiddenCells cells) {
    if (cells.isEmpty()) return List.of();
    return world.meshes().stream().filter(mesh -> UncoveredFaces.concerns(mesh, cells)).toList();
  }

  /// @param last the build this one replaces, whose blocks are kept when the textures are the same
  private Built build(Compared compared, @Nullable Built last) {
    var blocks = ComparedCells.blocksOf(world);
    var cells = last == null ? compared.cells() : last.scene().hidden();
    var tiles = tiles(cells);
    if (compared.isEmpty())
      return new Built(compared, blocks, tiles, List.of(), SceneComparison.NONE);
    // Only a cell the world leaves out can uncover the blocks around it.
    var uncovered =
        cells.isEmpty()
            ? List.<TileMesh>of()
            : blocks.plainFaces(
                AFTER + "uncovered",
                UncoveredFaces.find(compared.before(), compared.after(), cells, tiles, blocks));
    if (last != null && last.blocks() == blocks) {
      var drawn = last.scene();
      var kept = drawn.afterBlocks().stream().filter(m -> !last.uncovered().contains(m)).toList();
      var next =
          new SceneComparison(
              drawn.worldIsBefore(),
              drawn.beforeBlocks(),
              drawn.beforeMarks(),
              joined(kept, uncovered),
              drawn.afterMarks(),
              cells);
      return new Built(compared, blocks, tiles, uncovered, next);
    }
    // What a plan adds is not there before, and what it removes stays after as a ghost, so the
    // place a block was taken from can still be seen and pointed at.
    var there =
        compared.changes().stream().filter(b -> b.kind() != ReviewLayer.Kind.ADDED).toList();
    var before =
        ComparedCells.draw(
            BEFORE, compared.worldIsBefore() ? List.of() : compared.before(), there, blocks);
    var after = ComparedCells.draw(AFTER, compared.after(), compared.changes(), blocks);
    var next =
        new SceneComparison(
            compared.worldIsBefore(),
            before.blocks(),
            before.marks(),
            joined(after.blocks(), uncovered),
            after.marks(),
            cells);
    return new Built(compared, blocks, tiles, uncovered, next);
  }

  private static List<TileMesh> joined(List<TileMesh> one, List<TileMesh> other) {
    var all = new ArrayList<>(one);
    all.addAll(other);
    return List.copyOf(all);
  }

  private boolean superseded(long mine) {
    synchronized (lock) {
      return closed || mine != generation;
    }
  }

  private void publish(long mine, Built next, Runnable published) {
    synchronized (lock) {
      if (closed || mine != generation) return;
      built = next;
      scene = next.scene();
      published.run();
    }
    changed.run();
    // The world may have moved on during the build, when nothing was there to be stale.
    worldChanged();
  }

  private void submit(Runnable work) {
    try {
      builder.execute(work);
    } catch (RejectedExecutionException closedBuilder) {
      // Close has already retired the request.
    }
  }

  @Override
  public void close() {
    synchronized (lock) {
      closed = true;
      built = null;
      scene = SceneComparison.NONE;
    }
    builder.shutdownNow();
  }
}
