package org.assemblyengine.studio.view3d;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

/// What Studio knows of the design's cells, apart from the tiles that draw them: which element owns
/// the cell under a ray, and the boxes that mark one element's cells.
///
/// The cells come from `ae/scene/designCells`, for the tiles the camera sees, and are kept in a
/// [DesignIndex] for one retained compile. A new compile keeps the previous cells for the slices
/// until its own first reply, without mixing the two or accepting late replies for the old one.
///
/// Threads. [#pick], [#highlighted] and [#highlightMeshes] only read memory, so they are safe on
/// the event thread. The files are read on virtual threads, and the boxes of a highlight are built
/// on a thread of their own, so neither waits on the event thread or the render thread. The index
/// is guarded by one lock, held only for the length of an insert or a lookup.
public final class DesignLayer implements SliceSource, AutoCloseable {
  /// The cell a pick found and what the engine plans for it.
  ///
  /// @param elements the owner, or the contenders of a conflict, which are two or more in ascending
  ///   code point order
  public record Picked(
      int x, int y, int z, List<String> elements, Role role, boolean held, boolean inPlace) {
    public Picked {
      elements = List.copyOf(elements);
    }

    /// The element a click selects: the owner, or the first contender.
    public String owner() {
      return elements.getFirst();
    }

    /// The contenders after the first, which are not selected. Empty unless the cell is a conflict.
    public List<String> others() {
      return elements.subList(1, elements.size());
    }
  }

  record Surface(org.assemblyengine.studio.serve.Point cell, double distance) {}

  // The rows the cells request covers, which the renderer cannot draw beyond (see VertexLayout).
  private static final int MIN_Y = -512;
  private static final int MAX_Y = 511;

  // The most tiles of cells kept, a little over a tile cache's worth of wanted tiles.
  private static final int KEEP_TILES = 256;

  // The engine connection refuses a request once 256 are unanswered, and a far view wants hundreds
  // of tiles. Sent all at once, their cells requests took every place, so a request of anything
  // else, such as the cells a checkpoint keeps, was refused as busy.
  static final int MAX_REQUESTS = 4;

  private final SceneClient client;
  private final Path site;
  private final Runnable changed;
  private final BiConsumer<Optional<String>, Throwable> failed;
  private final ExecutorService builder =
      Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "studio-design-highlight");
        thread.setDaemon(true);
        return thread;
      });

  // Told when the cells held change, not when only a highlight does.
  private final List<Runnable> cellListeners = new CopyOnWriteArrayList<>();

  private final Object lock = new Object();
  // Everything below is guarded by lock.
  private Optional<String> compile = Optional.empty();
  private DesignIndex index = new DesignIndex();
  private boolean holding;
  private final Set<Long> loading = new HashSet<>();
  private final Set<CompletableFuture<?>> outstanding = new HashSet<>();
  // The requests of the compile held that wait for a place, nearest first.
  private List<TilePlan.Batch> queued = List.of();
  private int inFlight;
  private long epoch;
  private long highlightGeneration;
  @Nullable private String highlighted;
  // Written under lock, read with none: the render thread asks for it every frame.
  private volatile List<TileMesh> highlight = List.of();
  private boolean closed;

  /// @param changed called, on no particular thread, when the cells or the highlight change
  /// @param failed called with the compile a request was made for and what it failed with
  DesignLayer(
      SceneClient client,
      Path site,
      Runnable changed,
      BiConsumer<Optional<String>, Throwable> failed) {
    this.client = client;
    this.site = site;
    this.changed = changed;
    this.failed = failed;
  }

  /// Names the compile to read, or clears the design when there is none.
  void compile(Optional<String> next) {
    synchronized (lock) {
      if (closed || compile.equals(next)) return;
      cancelReads();
      compile = next;
      holding = next.isPresent() && index.extent().isPresent();
      if (!holding) index = new DesignIndex();
      highlight = List.of();
      highlightGeneration++;
    }
    rebuild();
    changed.run();
    cellsChanged();
  }

  private void cellsChanged() {
    for (var listener : cellListeners) listener.run();
  }

  /// Asks for the cells of tiles the camera sees whose cells are not held and not being fetched,
  /// nearest first and at most [#MAX_REQUESTS] requests at a time. Ignored when `forCompile` is not
  /// the compile this layer holds.
  void ensure(Optional<String> forCompile, List<TilePlan.Wanted> tiles, double x, double z) {
    var missing = new ArrayList<TilePlan.Wanted>();
    List<TilePlan.Batch> batches;
    long asked;
    synchronized (lock) {
      if (closed || compile.isEmpty() || !compile.equals(forCompile)) return;
      asked = epoch;
      if (!holding) index.retain(x, z, KEEP_TILES);
      // What has not been sent is planned again for this view, so a tile it left is not asked for.
      for (var batch : queued)
        for (var tile : batch.missing()) loading.remove(tileKey(tile.id().tx(), tile.id().tz()));
      queued = List.of();
      for (var tile : tiles) {
        long id = tileKey(tile.id().tx(), tile.id().tz());
        if (tile.id().layer() != SceneTile.Layer.DESIGN
            || (!holding && index.has(tile.id().tx(), tile.id().tz()))
            || loading.contains(id)) continue;
        missing.add(tile);
      }
      queued = TilePlan.batches(missing, TilePlan.CELLS_BLOCK_TILES);
      for (var batch : queued)
        for (var tile : batch.missing()) loading.add(tileKey(tile.id().tx(), tile.id().tz()));
      batches = takeRequests();
    }
    // The check above matched it with the compile held, which is not empty.
    var named = forCompile.orElseThrow();
    for (var batch : batches) request(named, batch, asked);
  }

  /// Takes the requests that may be sent now, with the lock held.
  private List<TilePlan.Batch> takeRequests() {
    int free = Math.min(MAX_REQUESTS - inFlight, queued.size());
    if (free <= 0) return List.of();
    var out = List.copyOf(queued.subList(0, free));
    queued = List.copyOf(queued.subList(free, queued.size()));
    inFlight += free;
    return out;
  }

  private void request(String forCompile, TilePlan.Batch batch, long asked) {
    // Whole tiles, at every row the renderer draws.
    var region =
        new Span(
            new Point(
                TilePlan.TILE_BLOCKS * batch.txMin(), MIN_Y, TilePlan.TILE_BLOCKS * batch.tzMin()),
            new Point(
                TilePlan.TILE_BLOCKS * batch.txMax() + TilePlan.TILE_BLOCKS - 1,
                MAX_Y,
                TilePlan.TILE_BLOCKS * batch.tzMax() + TilePlan.TILE_BLOCKS - 1));
    try {
      var response = client.designCells(forCompile, region).orTimeout(150, TimeUnit.SECONDS);
      if (!track(asked, response)) return;
      response.whenComplete((reply, failure) -> {
        forget(response);
        if (failure != null) {
          arrived(forCompile, batch, asked, null, failure);
          return;
        }
        synchronized (lock) {
          if (closed || asked != epoch) return;
        }
        try {
          var read =
              reply.load(
                  site,
                  file -> {
                    var prepared = new DesignIndex();
                    prepared.add(file);
                    return prepared;
                  });
          if (!track(asked, read)) return;
          read.whenComplete((ready, unreadable) -> {
            forget(read);
            arrived(forCompile, batch, asked, ready, unreadable);
          });
        } catch (Throwable refused) {
          arrived(forCompile, batch, asked, null, refused);
          reportFatal(refused);
        }
      });
    } catch (Throwable refused) {
      arrived(forCompile, batch, asked, null, refused);
      reportFatal(refused);
    }
  }

  private boolean track(long asked, CompletableFuture<?> future) {
    synchronized (lock) {
      if (!closed && asked == epoch) {
        outstanding.add(future);
        return true;
      }
    }
    future.cancel(false);
    return false;
  }

  private void forget(CompletableFuture<?> future) {
    synchronized (lock) {
      outstanding.remove(future);
    }
  }

  private static void reportFatal(Throwable failure) {
    if (failure instanceof Error fatal) {
      var thread = Thread.currentThread();
      thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
    }
  }

  private void arrived(
      String forCompile,
      TilePlan.Batch batch,
      long asked,
      @Nullable DesignIndex prepared,
      @Nullable Throwable failure) {
    boolean current;
    List<TilePlan.Batch> next = List.of();
    synchronized (lock) {
      current = !closed && asked == epoch;
      if (current) {
        inFlight--;
        for (var tile : batch.missing()) loading.remove(tileKey(tile.id().tx(), tile.id().tz()));
        if (refusedForGood(failure)) {
          // The engine gives every tile of this compile the same answer, so the rest are not sent.
          for (var waiting : queued)
            for (var tile : waiting.missing())
              loading.remove(tileKey(tile.id().tx(), tile.id().tz()));
          queued = List.of();
        }
        next = takeRequests();
        if (failure == null) {
          // A request that did not fail has a prepared index.
          var ready = Objects.requireNonNull(prepared);
          if (holding) {
            index = ready;
            holding = false;
          } else {
            index.mergePrepared(ready);
          }
        }
      }
    }
    if (!current) return;
    for (var waiting : next) request(forCompile, waiting, asked);
    if (failure != null) {
      failed.accept(Optional.of(forCompile), unwrap(failure));
      cellsChanged();
      return;
    }
    rebuild();
    changed.run();
    cellsChanged();
  }

  /// Whether asking again for this compile cannot change the answer: it has no design cells, or it
  /// is not the engine's retained compile any more.
  private static boolean refusedForGood(@Nullable Throwable failure) {
    var cause = failure == null ? null : unwrap(failure);
    return cause instanceof ServeError.Rejected rejected && rejected.noDesign()
        || cause instanceof ServeError.ContentModified;
  }

  private static Throwable unwrap(Throwable failure) {
    while (failure instanceof CompletionException wrapped && wrapped.getCause() != null)
      failure = wrapped.getCause();
    return failure;
  }

  private static long tileKey(long tx, long tz) {
    return (tx << 32) ^ (tz & 0xffffffffL);
  }

  /// Whether no cells request is out, a seam for tests, which would otherwise sleep.
  boolean idle() {
    synchronized (lock) {
      return inFlight == 0 && queued.isEmpty();
    }
  }

  /// How many tiles of cells are held, for tests.
  public int tilesHeld() {
    synchronized (lock) {
      return index.tiles();
    }
  }

  /// The distinct names in the cells held now.
  public List<String> elements() {
    synchronized (lock) {
      return closed || holding ? List.of() : index.elements();
    }
  }

  /// The elements with cells to draw. While a new compile is read this is still the older one's, as
  /// the tiles on show are.
  public Set<String> drawn() {
    synchronized (lock) {
      return closed ? Set.of() : index.names();
    }
  }

  @Override
  public boolean loading() {
    return !idle();
  }

  @Override
  public boolean holdsOlderCells() {
    synchronized (lock) {
      return holding;
    }
  }

  /// The runs of one layer or section among the tiles held, for the plan and elevation modes.
  @Override
  public Slice slice(Plane plane, int at, int limit) {
    synchronized (lock) {
      return index.slice(plane, at, limit);
    }
  }

  @Override
  public Set<CellRun.Kind> kinds() {
    synchronized (lock) {
      return index.kinds();
    }
  }

  @Override
  public Optional<Extent> extent() {
    synchronized (lock) {
      return index.extent();
    }
  }

  @Override
  public int nearest(Plane plane, int midpoint) {
    synchronized (lock) {
      return index.nearest(plane, midpoint);
    }
  }

  @Override
  public void onChange(Runnable listener) {
    cellListeners.add(listener);
  }

  /// The first cell of the design the ray enters, outside the cut region, or empty for none. Cells
  /// not read yet cannot be found.
  public Optional<Picked> pick(Ray ray, @Nullable CutRegion cut) {
    synchronized (lock) {
      if (holding) return Optional.empty();
      return index
          .pick(ray, cut)
          .map(hit -> {
            var run = hit.run();
            return new Picked(
                hit.x(), hit.y(), hit.z(), run.elements(), run.role(), run.held(), run.inPlace());
          });
    }
  }

  @Nullable Surface pickLevel(Ray ray, @Nullable CutRegion cut) {
    synchronized (lock) {
      if (holding) return null;
      var hit = index.pick(ray, cut).orElse(null);
      return hit == null
          ? null
          : new Surface(
              new org.assemblyengine.studio.serve.Point(hit.x(), hit.y(), hit.z()), hit.distance());
    }
  }

  /// Marks the cells of an element, or clears the mark for null. The marks follow the cells held,
  /// so they grow as more of the design is read. No tile is requested for them.
  public void highlight(@Nullable String element) {
    synchronized (lock) {
      if (closed || java.util.Objects.equals(element, highlighted)) return;
      highlighted = element;
      highlight = List.of();
      highlightGeneration++;
    }
    rebuild();
    changed.run();
  }

  /// The element now marked, or null.
  public @Nullable String highlighted() {
    synchronized (lock) {
      return highlighted;
    }
  }

  /// The boxes that mark the highlighted element, for the renderer.
  public List<TileMesh> highlightMeshes() {
    return highlight;
  }

  /// Builds the boxes of the highlighted element from the cells now held, on the builder thread. A
  /// result for an element or compile that is no longer current is dropped.
  private void rebuild() {
    long generation;
    String element;
    long forEpoch;
    synchronized (lock) {
      if (closed || holding) return;
      element = highlighted;
      generation = ++highlightGeneration;
      forEpoch = epoch;
    }
    if (element == null) {
      synchronized (lock) {
        if (generation == highlightGeneration) highlight = List.of();
      }
      return;
    }
    try {
      builder.execute(() -> {
        List<DesignCellsFile.Run> runs;
        synchronized (lock) {
          if (closed || generation != highlightGeneration || forEpoch != epoch) return;
          runs = index.runsOf(element);
        }
        var meshes = HighlightMesh.build("highlight:" + generation, runs);
        synchronized (lock) {
          if (closed || generation != highlightGeneration || forEpoch != epoch) return;
          highlight = meshes;
        }
        changed.run();
      });
    } catch (RuntimeException closedBuilder) {
      // The layer is closed.
    }
  }

  void cancelReads() {
    synchronized (lock) {
      epoch++;
      inFlight = 0;
      queued = List.of();
      loading.clear();
      for (var pending : List.copyOf(outstanding)) pending.cancel(false);
      outstanding.clear();
    }
  }

  @Override
  public void close() {
    synchronized (lock) {
      closed = true;
      cancelReads();
      index = new DesignIndex();
      highlight = List.of();
    }
    builder.shutdownNow();
  }
}
