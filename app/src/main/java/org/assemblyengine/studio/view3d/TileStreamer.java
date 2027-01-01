package org.assemblyengine.studio.view3d;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneClient.TileRef;
import org.assemblyengine.studio.serve.SceneClient.Tiles;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeError;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/// Streams scene tiles at the detail level needed for the current view.
///
/// Requests missing tiles in batches of up to four per layer, prioritized by the distance from the
/// camera target to the nearest point on a tile. Whole meshes and skins use Engine detail 0. Below
/// half a projected pixel per block at the target, every tile uses a skin. A higher threshold
/// restores near detail to prevent repeated switches during small changes in zoom.
///
/// Reply and tile workers read files and build meshes. A separate scheduler can expire a load even
/// if the read ignores interruption. Listeners run asynchronously on a notifier executor.
///
/// Meshes and design cell status are published together in an immutable snapshot under the streamer
/// lock. The render thread reads it without that lock. Atlas snapshots are published separately, so
/// rendering can read them without waiting for archive construction.
///
/// Replanning replaces unsent work and retires requests with no tiles still wanted. A batch with
/// any wanted tiles can still reply. Only its still-scheduled tiles can become loads, and a load
/// must still own its tile when it settles. Late arrival cannot renew retired work.
///
/// A cached mesh at the other detail can stand in while its replacement loads. Under memory
/// pressure the streamer reduces detail at the far edge of the view first, then drops distant tiles
/// if needed. Temporary stand-ins can use up to another quarter of the cache budget.
///
/// Design requests name the retained compile. When it changes, older meshes can stay on screen
/// while replacements load. A `Content modified` or `no_design` refusal blocks further requests for
/// that compile, since retrying the same identity cannot change the answer. [DesignLayer] tracks
/// the cells used for picking and highlighting.
public final class TileStreamer implements SceneSource, AutoCloseable {
  /// What a streamer needs of its surroundings.
  ///
  /// @param site the site directory, which the tile paths of a reply are relative to
  /// @param assets the asset archive's path as the engine is told it, relative to the site unless
  ///   absolute, or empty for none
  /// @param snapshot the selector of the stored snapshot
  /// @param near tiles nearer than this many blocks to the point the camera looks at are whole, and
  ///   the others are skins
  /// @param maxTiles the most tiles of a layer wanted at once
  /// @param budgetBytes the most vertex bytes the cache keeps, but for the meshes that stand in for
  ///   tiles whose own are loading
  /// @param workers the threads that parse tiles
  /// @param maxRequests the requests to the engine in flight at once
  public record Config(
      Path site,
      Optional<String> assets,
      Optional<String> compile,
      Optional<String> registry,
      String snapshot,
      List<SceneTile.Layer> layers,
      double near,
      int maxTiles,
      long budgetBytes,
      int workers,
      int maxRequests) {
    public Config {
      layers = List.copyOf(layers);
      if (layers.isEmpty()) throw new IllegalArgumentException("A streamer needs a layer");
      if (workers < 1 || maxRequests < 1 || maxTiles < 1 || budgetBytes < 1)
        throw new IllegalArgumentException("A streamer needs positive bounds");
    }

    /// The world and design layers, with the bounds of [#world]. The design layer is requested only
    /// while the streamer holds a compile identity.
    public static Config scene(Path site, Optional<String> assets, String snapshot) {
      var world = world(site, assets, snapshot);
      return new Config(
          world.site(),
          world.assets(),
          world.compile(),
          world.registry(),
          world.snapshot(),
          List.of(SceneTile.Layer.WORLD, SceneTile.Layer.DESIGN),
          world.near(),
          world.maxTiles(),
          world.budgetBytes(),
          world.workers(),
          world.maxRequests());
    }

    /// The world layer of `snapshot`, with the bounds a desktop takes: whole tiles within four
    /// tiles of the point the camera looks at, at most 1,024 tiles, 512 MiB of vertices and a
    /// worker for most of the cores. The tiles are a circle that holds a region of 10,000 chunks
    /// (625 tiles, corners included) seen from its middle. The bytes hold the whole tiles, at most
    /// 69 of them and 3 MiB or so each on real terrain, and the skins beyond them, a fifth of a MiB
    /// each. A small count kept only the tiles nearest the camera, and a view zoomed out showed a
    /// patch.
    ///
    /// Six requests are out at once. The engine builds them at the same time, and the first view of
    /// a sandbox site of 43 tiles was shown 3.4 to 3.7 s after the engine was ready with six, 3.7
    /// to 4.4 s with four, and 8.1 to 8.8 s with two requests of 25 tiles.
    public static Config world(Path site, Optional<String> assets, String snapshot) {
      int workers = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() - 1));
      return new Config(
          site,
          assets,
          Optional.empty(),
          Optional.empty(),
          snapshot,
          List.of(SceneTile.Layer.WORLD),
          4 * TilePlan.TILE_BLOCKS,
          1024,
          512L * 1024 * 1024,
          workers,
          6);
    }
  }

  /// Why the design layer is not being asked for.
  public enum DesignRefusal {
    /// The retained compile has no design cells, so there is nothing to draw until one has.
    NO_DESIGN,
    /// The identity is not the engine's retained compile any more, so a newer one is due.
    CONTENT_MODIFIED
  }

  private static final String NO_ARCHIVE = "none";

  private static final AtomicInteger POOLS = new AtomicInteger();
  // Retrying must not stack up native reads that a filesystem will not interrupt.
  private static final Semaphore TILE_READS = new Semaphore(16);
  private static final Semaphore ARCHIVE_READS = new Semaphore(4);
  private static final ScheduledThreadPoolExecutor DEADLINES =
      new ScheduledThreadPoolExecutor(
          1, Thread.ofPlatform().daemon().name("studio-tile-deadlines").factory());
  private static final ExecutorService NOTIFICATION_FALLBACK =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("studio-tile-notification-fallback").factory());

  static {
    DEADLINES.setRemoveOnCancelPolicy(true);
  }

  private final SceneClient client;
  private final Config config;
  private final TileReader tileReader;
  private final AtlasMaker atlasMaker;
  // Serialize replacement construction through publication. Code holding lock never waits here.
  private final ReentrantLock atlasMaking = new ReentrantLock();
  private final long readTimeoutNanos;
  private final ThreadPoolExecutor workers;
  private final ThreadPoolExecutor replies;
  private final ExecutorService notifier;
  private final AtomicBoolean notifying = new AtomicBoolean();
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  @Nullable private volatile Runnable worldSettled;
  private final List<Consumer<Throwable>> failureListeners = new CopyOnWriteArrayList<>();
  private final List<BiConsumer<SceneTile.Layer, Throwable>> loadFailureListeners =
      new CopyOnWriteArrayList<>();
  private final DesignLayer design;

  /// What the readers of the scene see: the meshes to draw and which design cells they are.
  private record Shown(List<TileMesh> world, List<TileMesh> design, DesignCells cells) {
    static final Shown NOTHING = new Shown(List.of(), List.of(), DesignCells.NONE);
  }

  // Replaced, never changed, and only while holding lock. Read with no lock by any thread.
  private volatile Shown shown = Shown.NOTHING;

  private final Object lock = new Object();
  // Everything below is guarded by lock.
  private final MeshCache cache;
  private final Map<TilePlan.Id, String> known = new HashMap<>();
  // The compile each design tile in `known` was built for, so a new compile finds them out of date.
  private final Map<TilePlan.Id, String> builtFor = new HashMap<>();
  private final Set<SceneTile.Layer> hidden = EnumSet.noneOf(SceneTile.Layer.class);
  private Optional<String> compile;
  @Nullable private DesignRefusal refusal;
  private final Map<TilePlan.Id, Sent> scheduled = new HashMap<>();
  private final Set<Sent> inFlight = new HashSet<>();
  private final Map<TilePlan.Id, Load> loads = new HashMap<>();
  private final Set<TilePlan.Id> completed = new HashSet<>();
  private volatile WorldStatus world =
      new WorldStatus(new WorldProgress(0, 0, false), WorldStage.IDLE);
  private final Set<TilePlan.Id> empty = new HashSet<>();
  private Map<TilePlan.Id, TilePlan.Wanted> wanted = Map.of();
  private List<TilePlan.Wanted> nearestFirst = List.of();
  private List<TilePlan.Batch> pending = List.of();
  @Nullable private volatile AtlasBuilder atlas;
  private double cameraX;
  private double cameraZ;
  private double viewDistance;
  private double blockPixels = Double.POSITIVE_INFINITY;
  private TilePlan.Reveal reveal = TilePlan.Reveal.NONE;
  // Whether a block is so small in the picture that every tile is a skin.
  private boolean allSkins;
  // No tile farther than this from the point the camera looks at is whole, because the cache has
  // no room for it. Infinite while the cache has room.
  private double wholeReach = Double.POSITIVE_INFINITY;
  private static final int SIZES_KEPT = 16384;
  // The wanted tiles left out because even their skins did not fit the cache.
  private final Set<TilePlan.Id> shed = new HashSet<>();
  // The bytes of each mesh that has been in the cache, which say whether a tile would fit whole
  // without loading it to see.
  private final Map<TilePlan.Id, Long> sizes = new HashMap<>();
  private boolean viewed;
  // The tiles the snapshot holds, beyond which no world tile is asked for.
  private TilePlan.Tiles worldTiles = (tx, tz) -> true;
  private boolean paused;
  private int dropped;
  private boolean closed;

  @FunctionalInterface
  interface TileReader {
    SceneTile read(Path site, String path) throws IOException;
  }

  @FunctionalInterface
  interface AtlasMaker {
    AtlasBuilder make(String fingerprint, Optional<Path> archive) throws IOException;
  }

  public TileStreamer(SceneClient client, Config config) {
    this(client, config, SceneTile::read);
  }

  TileStreamer(SceneClient client, Config config, TileReader tileReader) {
    this(client, config, tileReader, Duration.ofSeconds(45));
  }

  TileStreamer(SceneClient client, Config config, TileReader tileReader, Duration readTimeout) {
    this(client, config, tileReader, readTimeout, AtlasBuilder::new);
  }

  TileStreamer(
      SceneClient client,
      Config config,
      TileReader tileReader,
      Duration readTimeout,
      AtlasMaker atlasMaker) {
    this.client = client;
    this.atlasMaker = atlasMaker;
    this.config = config;
    this.tileReader = tileReader;
    this.readTimeoutNanos = readTimeout.toNanos();
    this.cache = new MeshCache(config.budgetBytes());
    this.compile = config.compile();
    try {
      this.atlas = new AtlasBuilder(NO_ARCHIVE, Optional.empty());
    } catch (IOException impossible) {
      throw new IllegalStateException(impossible);
    }
    int pool = POOLS.incrementAndGet();
    var threads = new AtomicInteger();
    this.workers =
        new ThreadPoolExecutor(
            config.workers(),
            config.workers(),
            0,
            TimeUnit.MILLISECONDS,
            new PriorityBlockingQueue<>(),
            task -> daemon(task, "studio-tiles-" + pool + "-" + threads.incrementAndGet()));
    this.replies =
        new ThreadPoolExecutor(
            config.maxRequests(),
            config.maxRequests(),
            0,
            TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(config.maxRequests()),
            task -> daemon(task, "studio-tile-reply-" + pool));
    // Without prestarted threads, first tasks would skip the nearest-first queue.
    workers.prestartAllCoreThreads();
    this.notifier =
        Executors.newSingleThreadExecutor(task -> daemon(task, "studio-tiles-notify-" + pool));
    this.design = new DesignLayer(client, config.site(), this::fire, this::designFailed);
    design.compile(compile);
  }

  private static Thread daemon(Runnable task, String name) {
    var thread = new Thread(task, name);
    thread.setDaemon(true);
    return thread;
  }

  /// Updates the view without a projected block size. Distance from the camera target and the cache
  /// budget still govern which tiles use whole meshes.
  public void view(double x, double z, double distance) {
    view(x, z, distance, Double.POSITIVE_INFINITY);
  }

  /// Updates the desired tiles without waiting for the engine or reading tile files.
  ///
  /// @param x the camera target's world x coordinate in blocks
  /// @param z the camera target's world z coordinate in blocks
  /// @param distance the requested view radius around the target in world blocks
  /// @param blockPixels the projected width of one block at the target in device pixels
  public void view(double x, double z, double distance, double blockPixels) {
    view(x, z, distance, blockPixels, TilePlan.Reveal.NONE);
  }

  /// As [#view(double, double, double, double)], also saying what the view asks to see inside: the
  /// walking eye and the cut region. World tiles the eye is in or near, and those a cut opens up,
  /// are built with every quad ([TilePlan#FULL]) and the rest stay shells.
  public void view(
      double x,
      double z,
      double distance,
      double blockPixels,
      Optional<WalkingEye> eye,
      Optional<CutRegion> cut) {
    view(x, z, distance, blockPixels, new TilePlan.Reveal(eye, cut));
  }

  /// The walking eye the streamer was last told of, or empty while the view orbits. Tests read it
  /// to see that the scene passes the eye on.
  public Optional<WalkingEye> walkingEye() {
    synchronized (lock) {
      return reveal.eye();
    }
  }

  void view(double x, double z, double distance, double blockPixels, TilePlan.Reveal reveal) {
    boolean changed;
    List<TilePlan.Wanted> next;
    synchronized (lock) {
      if (closed) return;
      cameraX = x;
      cameraZ = z;
      viewDistance = distance;
      this.blockPixels = blockPixels;
      this.reveal = reveal;
      allSkins = TilePlan.allSkins(blockPixels, allSkins);
      viewed = true;
      changed = replan(true);
      next = nearestFirst;
    }
    send(takeRequests());
    wantCells(next);
    if (changed) fire();
  }

  /// Plans tiles under the lock. Whole tiles already in the plan have a wider distance threshold to
  /// avoid swapping detail near the boundary, subject to zoom and the cache limit.
  private List<TilePlan.Wanted> plan() {
    double near = allSkins ? -1 : Math.min(config.near(), wholeReach);
    double keep = allSkins ? -1 : Math.min(config.near() + TilePlan.KEEP_MARGIN, wholeReach);
    var before = wanted;
    var layers = config.layers();
    return TilePlan.wanted(
        cameraX,
        cameraZ,
        viewDistance,
        near,
        keep,
        (tx, tz) -> {
          for (var layer : layers)
            for (int detail : new int[] {TilePlan.WHOLE, TilePlan.FULL})
              if (before.containsKey(new TilePlan.Id(layer, tx, tz, detail))) return true;
          return false;
        },
        worldTiles,
        (tx, tz) ->
            // No eye and no cut is the common case, which asks no mesh for its top.
            !reveal.equals(TilePlan.Reveal.NONE) && TilePlan.full(tx, tz, reveal, topOf(tx, tz)),
        config.maxTiles(),
        drawnLayers());
  }

  /// The highest block of a world tile's geometry, from any mesh of it that is loaded. Every form
  /// of a tile keeps its highest quad, so the answer does not depend on which form is there.
  private OptionalInt topOf(long tx, long tz) {
    for (int detail : new int[] {TilePlan.FULL, TilePlan.WHOLE, TilePlan.SKIN}) {
      var entry = loaded(new TilePlan.Id(SceneTile.Layer.WORLD, tx, tz, detail));
      if (entry != null) return OptionalInt.of(entry.mesh().bounds().maxY());
    }
    return OptionalInt.empty();
  }

  /// Restricts requests to world tiles that intersect the snapshot's block bounds. The maximum
  /// coordinates are exclusive. Until bounds are supplied, any world tile in view is eligible.
  public void worldArea(long minX, long minZ, long maxX, long maxZ) {
    if (maxX <= minX || maxZ <= minZ) return;
    long txMin = Math.floorDiv(minX, TilePlan.TILE_BLOCKS);
    long txMax = Math.floorDiv(maxX - 1, TilePlan.TILE_BLOCKS);
    long tzMin = Math.floorDiv(minZ, TilePlan.TILE_BLOCKS);
    long tzMax = Math.floorDiv(maxZ - 1, TilePlan.TILE_BLOCKS);
    boolean changed;
    synchronized (lock) {
      if (closed) return;
      worldTiles = (tx, tz) -> tx >= txMin && tx <= txMax && tz >= tzMin && tz <= tzMax;
      if (!viewed) return;
      changed = replan(true);
    }
    send(takeRequests());
    if (changed) fire();
  }

  /// Works out the tiles wanted and the requests for the missing ones again, with the lock held,
  /// and returns whether the tiles wanted changed. With `roomy`, a cache that had no room for the
  /// farther whole tiles is given back as many of them as it has room for ([#roomiestReach]): the
  /// camera has come closer or moved off, and the limit was for another view.
  private boolean replan(boolean roomy) {
    if (roomy && wholeReach != Double.POSITIVE_INFINITY) wholeReach = roomiestReach();
    var next = plan();
    var map = new LinkedHashMap<TilePlan.Id, TilePlan.Wanted>();
    for (var w : next) map.put(w.id(), w);
    boolean changed = !map.keySet().equals(wanted.keySet());
    wanted = map;
    nearestFirst = next;
    if (changed) {
      retireUnwanted();
      completed.retainAll(wanted.keySet());
      empty.retainAll(wanted.keySet());
      // The view is another, so what did not fit the last one is tried again.
      shed.clear();
    }
    pending = TilePlan.batches(missing(false));
    publishShown();
    return changed;
  }

  /// Estimates how far whole detail can extend under the cache budget. Call with the lock held.
  ///
  /// Consider upgrades nearest first. Tiles at the same distance share a threshold, so estimate the
  /// added bytes for the entire group together. Sizes can come from the cache or an earlier load.
  /// Allow a trial load when the whole size is unknown.
  private double roomiestReach() {
    double had = wholeReach;
    wholeReach = Double.POSITIVE_INFINITY;
    var roomy = plan();
    wholeReach = had;
    long cost = 0;
    var farther = new ArrayList<TilePlan.Wanted>();
    for (var tile : roomy) {
      if (TilePlan.isWholeSized(tile.id().detail()) && tile.distance() > had) {
        farther.add(tile);
        cost += size(tile.id().withDetail(TilePlan.SKIN));
      } else {
        cost += size(tile.id());
      }
    }
    farther.sort(Comparator.comparingDouble(TilePlan.Wanted::distance));
    long budget = config.budgetBytes();
    for (int from = 0; from < farther.size(); ) {
      double distance = farther.get(from).distance();
      int to = from;
      long more = 0;
      for (; to < farther.size() && farther.get(to).distance() == distance; to++) {
        var id = farther.get(to).id();
        more += size(id) - size(id.withDetail(TilePlan.SKIN));
      }
      if (cost + more > budget) return Math.nextDown(distance);
      cost += more;
      from = to;
    }
    return Double.POSITIVE_INFINITY;
  }

  /// The bytes of a tile's mesh, or 0 when it has never been in the cache.
  private long size(TilePlan.Id id) {
    var entry = loaded(id);
    if (entry != null) return entry.bytes();
    return sizes.getOrDefault(id, 0L);
  }

  /// Asks for the cells picking and the highlight read, for the design tiles in view.
  private void wantCells(List<TilePlan.Wanted> tiles) {
    Optional<String> forCompile;
    synchronized (lock) {
      if (closed || paused || refusal != null) return;
      forCompile = compile;
    }
    design.ensure(forCompile, tiles, cameraX, cameraZ);
  }

  /// Gives the identity of the retained compile that design tiles are asked for, or none to draw no
  /// design. A new identity asks for the design tiles in view again. The previous tiles and slices
  /// stay on screen until replacements arrive. The same identity changes nothing.
  public void setCompile(Optional<String> next) {
    List<TilePlan.Wanted> now;
    synchronized (lock) {
      if (closed || compile.equals(next)) return;
      compile = next;
      refusal = null;
      empty.removeIf(id -> id.layer() == SceneTile.Layer.DESIGN);
      completed.removeIf(id -> id.layer() == SceneTile.Layer.DESIGN);
      retireUnwanted();
      if (next.isEmpty()) {
        for (var id : List.copyOf(builtFor.keySet())) {
          var key = known.remove(id);
          if (key != null) cache.remove(key);
          builtFor.remove(id);
        }
      }
      if (viewed) {
        var map = new LinkedHashMap<TilePlan.Id, TilePlan.Wanted>();
        var again = plan();
        for (var w : again) map.put(w.id(), w);
        wanted = map;
        nearestFirst = again;
        pending = TilePlan.batches(missing(false));
      }
      publishShown();
      now = nearestFirst;
    }
    design.compile(next);
    send(takeRequests());
    wantCells(now);
    fire();
  }

  /// The compile identity design tiles are asked for, or empty.
  public Optional<String> compile() {
    synchronized (lock) {
      return compile;
    }
  }

  /// Why design is not being asked for, or empty while it is, or while there is no compile to ask
  /// it for.
  public Optional<DesignRefusal> designRefusal() {
    synchronized (lock) {
      return Optional.ofNullable(refusal);
    }
  }

  /// Shows or hides a layer's tiles. Nothing is requested or dropped, so showing it again is
  /// immediate. Safe from any thread.
  public void setVisible(SceneTile.Layer layer, boolean visible) {
    synchronized (lock) {
      if (closed || (visible ? !hidden.remove(layer) : !hidden.add(layer))) return;
      publishShown();
    }
    fire();
  }

  /// Whether a layer's tiles are drawn.
  public boolean isVisible(SceneTile.Layer layer) {
    synchronized (lock) {
      return !hidden.contains(layer);
    }
  }

  /// The cells of the design and the highlight of an element, for picking and selection.
  public DesignLayer design() {
    return design;
  }

  /// The layers that have tiles to draw: the design's only with a compile to name it by.
  private List<SceneTile.Layer> drawnLayers() {
    var layers = new ArrayList<SceneTile.Layer>();
    for (var layer : config.layers())
      if (layer != SceneTile.Layer.DESIGN || compile.isPresent()) layers.add(layer);
    return layers;
  }

  /// A request for design, tiles or cells, failed. The two refusals that asking again cannot change
  /// are remembered against the compile that was asked about, and anything else is reported as a
  /// failure to load.
  private void designFailed(Optional<String> asked, Throwable cause) {
    boolean noDesign = cause instanceof ServeError.Rejected rejected && rejected.noDesign();
    boolean modified = cause instanceof ServeError.ContentModified;
    if (!noDesign && !modified) {
      failed(SceneTile.Layer.DESIGN, cause);
      return;
    }
    synchronized (lock) {
      if (closed) return;
      // A refusal for a compile that has been replaced says nothing about the new one.
      if (compile.equals(asked))
        refusal = noDesign ? DesignRefusal.NO_DESIGN : DesignRefusal.CONTENT_MODIFIED;
    }
    fire();
  }

  /// Asks the engine again for every tile in view, for when the snapshot or the design behind them
  /// changed. A tile whose key is the same is not read again, and the old meshes stay on screen
  /// until their replacements arrive.
  public void refresh() {
    synchronized (lock) {
      if (closed) return;
      empty.clear();
      completed.clear();
      pending = TilePlan.batches(missing(true));
    }
    send(takeRequests());
  }

  @Override
  public @Nullable TextureAtlas atlas() {
    var current = atlas;
    return current == null ? null : current.atlas();
  }

  /// The textures the meshes are drawn with, which say whether a face hides what is behind it. For
  /// tests that read the faces of a mesh.
  @Nullable AtlasBuilder textures() {
    return atlas;
  }

  @Override
  public List<TileMesh> meshes() {
    return shown.world();
  }

  @Override
  public List<TileMesh> designMeshes() {
    return shown.design();
  }

  @Override
  public List<TileMesh> highlightMeshes() {
    return design.highlightMeshes();
  }

  @Override
  public @Nullable BlockMeshes blocks() {
    var current = atlas;
    return current == null ? null : current.blocks();
  }

  @Override
  public DesignCells designCells() {
    return shown.cells();
  }

  /// Publishes the drawable meshes and their design freshness together under the lock. A renderer
  /// can see that a visible mesh belongs to an older compile without consulting mutable cache
  /// state.
  private void publishShown() {
    var world = new ArrayList<TileMesh>();
    var design = new ArrayList<TileMesh>();
    boolean designHidden = hidden.contains(SceneTile.Layer.DESIGN);
    boolean drawn = false;
    boolean older = false;
    String identity = compile.orElse(null);
    for (var w : nearestFirst) {
      var layer = w.id().layer();
      if (layer != SceneTile.Layer.WORLD && layer != SceneTile.Layer.DESIGN) continue;
      if (hidden.contains(layer)) continue;
      var entry = tileToDraw(w.id());
      if (entry == null) continue;
      if (layer == SceneTile.Layer.WORLD) {
        world.add(entry.mesh());
        continue;
      }
      design.add(entry.mesh());
      if (entry.mesh().quadCount() == 0) continue;
      if (!java.util.Objects.equals(identity, builtFor.get(entry.id()))) older = true;
      drawn = true;
    }
    var cells =
        designHidden || !drawn ? DesignCells.NONE : older ? DesignCells.OLDER : DesignCells.CURRENT;
    shown = new Shown(List.copyOf(world), List.copyOf(design), cells);
  }

  private MeshCache.@Nullable Entry tileToDraw(TilePlan.Id id) {
    var entry = loaded(id);
    if (entry != null) return entry;
    // Until the mesh asked for arrives, another form of the same tile stands in for it.
    for (int detail : TilePlan.standIns(id.detail())) {
      entry = loaded(id.withDetail(detail));
      if (entry != null) return entry;
    }
    return null;
  }

  /// Protects wanted meshes and their visible stand-ins during cache eviction. Treat the arriving
  /// mesh as available even before `known` records it, so its stand-in can be evicted.
  private boolean drawnForView(MeshCache.Entry entry, TilePlan.Id arriving) {
    var id = entry.id();
    if (wanted.containsKey(id)) return true;
    for (int detail : new int[] {TilePlan.FULL, TilePlan.WHOLE, TilePlan.SKIN}) {
      var other = id.withDetail(detail);
      if (detail == id.detail() || !wanted.containsKey(other)) continue;
      boolean standsIn = false;
      for (int in : TilePlan.standIns(detail)) standsIn |= in == id.detail();
      if (standsIn && !other.equals(arriving) && loaded(other) == null) return true;
    }
    return false;
  }

  /// Counts exact-detail world tiles wanted by the current view, not every tile in the snapshot.
  ///
  /// @param leftOut how many of them are not drawn and not on their way, because the cache has no
  ///   room for them
  public record WorldProgress(int completed, int total, boolean loading, int leftOut) {
    public WorldProgress(int completed, int total, boolean loading) {
      this(completed, total, loading, 0);
    }
  }

  /// The preview's notice; exact engine/file details stay out of the headline.
  public record PreviewProgress(
      String message,
      int completed,
      int total,
      @Nullable String details,
      @Nullable Runnable stop,
      @Nullable Runnable retry) {}

  /// The work holding the current world view open, in pipeline order.
  public enum WorldStage {
    IDLE,
    ENGINE,
    FILES
  }

  private record WorldStatus(WorldProgress progress, WorldStage stage) {}

  public WorldStage worldStage() {
    return world.stage();
  }

  public WorldProgress worldProgress() {
    return world.progress();
  }

  private void publishWorld() {
    int total = 0;
    int done = 0;
    int leftOut = 0;
    WorldStage stage = WorldStage.IDLE;
    for (var tile : nearestFirst) {
      var id = tile.id();
      if (id.layer() != SceneTile.Layer.WORLD) continue;
      total++;
      if (shed.contains(id)) leftOut++;
      if (completed.contains(id) || known.containsKey(id)) done++;
      var request = scheduled.get(id);
      if (request != null) {
        if (request.reading) stage = WorldStage.FILES;
        else if (stage == WorldStage.IDLE) stage = WorldStage.ENGINE;
      }
    }
    if (stage == WorldStage.IDLE) {
      for (var batch : pending) {
        if (batch.layer() != SceneTile.Layer.WORLD) continue;
        stage = WorldStage.ENGINE;
        break;
      }
    }
    world =
        new WorldStatus(new WorldProgress(done, total, stage != WorldStage.IDLE, leftOut), stage);
  }

  /// Notifies an opening preview when a world reply contains no meshes to announce.
  public void onWorldSettled(@Nullable Runnable listener) {
    worldSettled = listener;
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }

  @Override
  public void removeChangeListener(Runnable listener) {
    listeners.remove(listener);
  }

  /// Calls `listener` with the reason a request or a tile failed. The tile is asked for again the
  /// next time it comes into view.
  public void onFailure(Consumer<Throwable> listener) {
    failureListeners.add(listener);
  }

  /// Reports the affected layer as well as the original failure.
  public void onLoadFailure(BiConsumer<SceneTile.Layer, Throwable> listener) {
    loadFailureListeners.add(listener);
  }

  /// The count of quads left out of meshes because a vertex did not fit 16 bits.
  public int droppedQuads() {
    synchronized (lock) {
      return dropped;
    }
  }

  /// Whether every tile wanted has been loaded or has failed, with nothing queued or asked for. A
  /// seam for tests, which would otherwise sleep to know the work is done.
  public boolean idle() {
    synchronized (lock) {
      return inFlight.isEmpty() && scheduled.isEmpty() && pending.isEmpty() && design.idle();
    }
  }

  /// Whether the last view was from so far that every tile is drawn as a skin. A seam for the tests
  /// of what drives the view, which would otherwise have to tell it from the meshes that arrive.
  public boolean allSkins() {
    synchronized (lock) {
      return allSkins;
    }
  }

  /// Whether [#close] has run, which a workspace's tests use to see that a replaced or abandoned
  /// streamer was ended.
  public boolean isClosed() {
    synchronized (lock) {
      return closed;
    }
  }

  /// The vertex bytes the cache holds.
  public long cachedBytes() {
    synchronized (lock) {
      return cache.bytes();
    }
  }

  @Override
  public void close() {
    synchronized (lock) {
      if (closed) return;
      closed = true;
      cancelWork();
      wanted = Map.of();
      nearestFirst = List.of();
      cache.clear();
      known.clear();
      builtFor.clear();
      atlas = null;
      publishShown();
      publishWorld();
    }
    design.close();
    workers.shutdown();
    replies.shutdown();
    notifier.shutdown();
  }

  /// Abandons pending work but leaves the tiles already drawn in place.
  public void stopLoading() {
    synchronized (lock) {
      if (closed || paused) return;
      paused = true;
      cancelWork();
      publishWorld();
    }
    design.cancelReads();
    fire();
  }

  private void cancelWork() {
    pending = List.of();
    // Cancelling a future can invoke its completion inline. Revoke batch ownership first so
    // settlement ignores the cancellation callback.
    var out = List.copyOf(inFlight);
    inFlight.clear();
    for (var sent : out) {
      sent.atlasFailures.clear();
      sent.cancel();
    }
    for (var load : loads.values()) load.cancel();
    loads.clear();
    scheduled.clear();
  }

  private void retireUnwanted() {
    // Revoke ownership before interrupting a read. A read can still finish after cancellation.
    for (var it = scheduled.entrySet().iterator(); it.hasNext(); ) {
      var entry = it.next();
      var id = entry.getKey();
      if (wanted.containsKey(id)
          && (id.layer() != SceneTile.Layer.DESIGN || compile.equals(entry.getValue().compile)))
        continue;
      it.remove();
      var load = loads.remove(id);
      if (load != null) load.cancel();
    }
    for (var it = inFlight.iterator(); it.hasNext(); ) {
      var sent = it.next();
      if (sent.batch.missing().stream().anyMatch(tile -> scheduled.get(tile.id()) == sent))
        continue;
      it.remove();
      sent.atlasFailures.clear();
      sent.cancel();
    }
  }

  /// Waits for the threads to end after [#close], so a test can remove the files they were using.
  /// Returns whether they ended in time.
  boolean awaitStopped(long seconds) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    for (ExecutorService pool : List.of(workers, replies, notifier)) {
      long left = deadline - System.nanoTime();
      if (left <= 0 || !pool.awaitTermination(left, TimeUnit.NANOSECONDS)) return false;
    }
    return true;
  }

  // Requests

  /// The tiles wanted that are not loaded and not already being asked for. With `again`, a loaded
  /// tile counts as missing, so its key is checked with the engine.
  private List<TilePlan.Wanted> missing(boolean again) {
    var missing = new ArrayList<TilePlan.Wanted>();
    for (var w : nearestFirst) {
      if (paused || scheduled.containsKey(w.id()) || shed.contains(w.id())) continue;
      if (w.id().layer() == SceneTile.Layer.DESIGN && (refusal != null || compile.isEmpty()))
        continue;
      if (!again
          && (current(w.id())
              || empty.contains(w.id())
              || (w.id().layer() == SceneTile.Layer.WORLD && completed.contains(w.id())))) continue;
      missing.add(w);
    }
    return missing;
  }

  private MeshCache.@Nullable Entry loaded(TilePlan.Id id) {
    String key = known.get(id);
    return key == null ? null : cache.get(key);
  }

  /// Whether the tile is loaded and, for a design tile, was built for the compile held now.
  private boolean current(TilePlan.Id id) {
    if (loaded(id) == null) return false;
    return id.layer() != SceneTile.Layer.DESIGN
        || compile.equals(Optional.ofNullable(builtFor.get(id)));
  }

  private final class Sent {
    final TilePlan.Batch batch;
    final Optional<String> compile;
    volatile boolean reading;
    // Assigned under lock before dispatching the reply task.
    @Nullable String fingerprint;
    // Guarded by lock. An unanswered batch keeps failures until its reply identifies the archive.
    final Map<String, Throwable> atlasFailures = new HashMap<>();
    // Cancellation propagates to the connection. It frees the pending slot and signals the Engine
    // if the request is still pending. Settlement still checks whether this batch owns the reply.
    @Nullable private volatile CompletableFuture<Tiles> request;
    @Nullable private volatile FutureTask<Void> replyTask;
    @Nullable private volatile ScheduledFuture<?> deadline;

    Sent(TilePlan.Batch batch, Optional<String> compile) {
      this.batch = batch;
      this.compile = compile;
    }

    void cancel() {
      var asked = request;
      if (asked != null) asked.cancel(false);
      var task = replyTask;
      if (task != null) {
        if (replies.remove(task)) task.cancel(false);
        else SceneClient.interruptRead(task);
      }
      var timer = deadline;
      if (timer != null) timer.cancel(false);
    }
  }

  /// Takes the requests that may go out now, marking their tiles as asked for.
  private List<Sent> takeRequests() {
    var out = new ArrayList<Sent>();
    synchronized (lock) {
      while (!closed && !paused && inFlight.size() < config.maxRequests() && !pending.isEmpty()) {
        var batch = pending.get(0);
        pending = pending.subList(1, pending.size());
        boolean design = batch.layer() == SceneTile.Layer.DESIGN;
        // A design request needs a compile the engine has not refused.
        if (design && (compile.isEmpty() || refusal != null)) continue;
        var open = new ArrayList<TilePlan.Wanted>();
        for (var w : batch.missing())
          if (wanted.containsKey(w.id()) && !scheduled.containsKey(w.id())) open.add(w);
        if (open.isEmpty()) continue;
        var sent =
            new Sent(
                new TilePlan.Batch(
                    batch.layer(),
                    batch.txMin(),
                    batch.txMax(),
                    batch.tzMin(),
                    batch.tzMax(),
                    open),
                design ? compile : Optional.empty());
        for (var tile : open) scheduled.put(tile.id(), sent);
        inFlight.add(sent);
        out.add(sent);
      }
      publishWorld();
    }
    return out;
  }

  private void send(List<Sent> sent) {
    for (var one : sent) {
      try {
        synchronized (lock) {
          if (!inFlight.contains(one)) continue;
          one.deadline =
              DEADLINES.schedule(
                  () -> timeOut(one, "The engine did not return scene tiles."),
                  150,
                  TimeUnit.SECONDS);
        }
        var batch = one.batch;
        var asked =
            client.tiles(
                new TilesRequest(
                    config.assets(),
                    one.compile,
                    TilePlan.ENGINE_DETAIL,
                    List.of(batch.layer()),
                    batch.region(),
                    config.registry(),
                    config.snapshot()));
        one.request = asked;
        boolean retired;
        synchronized (lock) {
          retired = !inFlight.contains(one);
        }
        // Retired while it was being sent, before there was a request to cancel.
        if (retired) asked.cancel(false);
        asked.whenComplete((reply, failure) -> {
          try {
            dispatchReply(one, reply, failure);
          } catch (Throwable refused) {
            failBatch(one, refused);
          }
        });
      } catch (Throwable failure) {
        failBatch(one, failure);
      }
    }
  }

  private void dispatchReply(Sent sent, @Nullable Tiles reply, @Nullable Throwable failure) {
    if (failure != null) {
      failBatch(sent, failure);
      return;
    }
    synchronized (lock) {
      if (!inFlight.contains(sent)) return;
      var asking = sent.deadline;
      if (asking != null) asking.cancel(false);
      sent.reading = true;
      // A request that did not fail has a reply.
      var tiles = Objects.requireNonNull(reply);
      sent.fingerprint = tiles.assets().orElse(NO_ARCHIVE);
      sent.atlasFailures.keySet().removeIf(fingerprint -> !fingerprint.equals(sent.fingerprint));
      sent.deadline =
          DEADLINES.schedule(
              () -> timeOut(sent, "The asset archive could not be read in time."),
              30,
              TimeUnit.SECONDS);
      sent.replyTask = new FutureTask<>(() -> readReply(sent, tiles), null);
      publishWorld();
    }
    fire();
    replies.execute(sent.replyTask);
  }

  private void readReply(Sent sent, Tiles reply) {
    BatchResult result;
    try {
      result = readBatch(sent, reply);
    } catch (Throwable failure) {
      failBatch(sent, failure);
      return;
    }
    completeBatch(sent, result);
  }

  /// Settles against the published atlas or prepares a replacement off the streamer lock. The
  /// builder stays local until the batch that prepared it publishes it under the streamer lock. A
  /// retired batch drops the builder, even if its read completed successfully.
  private @Nullable BatchResult readBatch(Sent sent, Tiles reply) throws Throwable {
    synchronized (lock) {
      if (!inFlight.contains(sent)) return null;
      // Closing drops the atlas only once it has taken every batch out of flight.
      var published = Objects.requireNonNull(atlas);
      if (published.fingerprint().equals(sent.fingerprint))
        return settleBatch(sent, reply, published, null);
    }
    atlasMaking.lockInterruptibly();
    try {
      synchronized (lock) {
        if (!inFlight.contains(sent)) return null;
        var published = Objects.requireNonNull(atlas);
        if (published.fingerprint().equals(sent.fingerprint))
          return settleBatch(sent, reply, published, null);
        var failure = sent.atlasFailures.get(sent.fingerprint);
        if (failure != null) throw failure;
      }
      var target = readArchive(sent, reply.assets().isPresent());
      if (target == null) return null;
      synchronized (lock) {
        // Settlement checks ownership again because a read can finish after cancellation.
        return settleBatch(sent, reply, target, null);
      }
    } finally {
      atlasMaking.unlock();
    }
  }

  private @Nullable AtlasBuilder readArchive(Sent sent, boolean archive) throws Throwable {
    ARCHIVE_READS.acquire();
    try {
      synchronized (lock) {
        if (!inFlight.contains(sent)) return null;
      }
      // Assigned before the task that reads the reply was made.
      return atlasMaker.make(
          Objects.requireNonNull(sent.fingerprint),
          archive ? config.assets().map(config.site()::resolve) : Optional.empty());
    } catch (Throwable failure) {
      rememberArchiveFailure(sent, failure);
      throw failure;
    } finally {
      ARCHIVE_READS.release();
    }
  }

  private void rememberArchiveFailure(Sent reader, Throwable failure) {
    // Cancellation belongs to the batch, even when the provider reports it without an interrupt.
    if (failure instanceof CancellationException
        || failure instanceof InterruptedException
        || failure instanceof InterruptedIOException
        || failure instanceof ClosedByInterruptException
        || Thread.currentThread().isInterrupted()) return;
    synchronized (lock) {
      if (!inFlight.contains(reader)) return;
      // An overlapping retry may fail too. Each batch keeps the first failure it shared.
      for (var sent : inFlight)
        if (sent.fingerprint == null || sent.fingerprint.equals(reader.fingerprint))
          sent.atlasFailures.putIfAbsent(reader.fingerprint, failure);
    }
  }

  /// How many replies wait for another to make the atlas, for tests.
  int atlasWaiters() {
    return atlasMaking.getQueueLength();
  }

  /// How many tile reads wait for a worker, for tests that hold the first read until every tile of
  /// a view waits, so that the reads go nearest first whenever the engine's replies arrive.
  int readsWaiting() {
    return workers.getQueue().size();
  }

  private void timeOut(Sent sent, String reason) {
    // Publish the timeout before cancelling so the cancellation callback cannot win settlement.
    failBatch(sent, new TimeoutException(reason));
    sent.cancel();
  }

  private record BatchResult(List<Load> tasks, @Nullable Throwable failure) {}

  /// Revokes ownership and updates the scene under lock. Notifications and dispatch follow outside
  /// both locks, so no later archive read has to wait for them.
  private @Nullable BatchResult settleBatch(
      Sent sent,
      @Nullable Tiles reply,
      @Nullable AtlasBuilder target,
      @Nullable Throwable failure) {
    if (!inFlight.remove(sent)) return null;
    sent.atlasFailures.clear();
    if (sent.deadline != null) sent.deadline.cancel(false);
    List<Load> tasks = List.of();
    if (failure == null) {
      try {
        // A batch settled without a failure brings its reply and the atlas for it.
        tasks = acceptTiles(sent, Objects.requireNonNull(reply), Objects.requireNonNull(target));
      } catch (Throwable bad) {
        failure = bad;
      }
    }
    for (var tile : sent.batch.missing()) {
      var id = tile.id();
      if (scheduled.get(id) != sent) continue;
      var load = loads.get(id);
      if (failure == null && load != null) continue;
      if (load != null) {
        loads.remove(id);
        load.cancel();
      }
      scheduled.remove(id);
      if (failure == null) {
        empty.add(id);
        completed.add(id);
      }
    }
    publishWorld();
    return new BatchResult(tasks, failure);
  }

  private void failBatch(Sent sent, Throwable failure) {
    BatchResult result;
    synchronized (lock) {
      result = settleBatch(sent, null, null, failure);
    }
    completeBatch(sent, result);
  }

  private void completeBatch(Sent sent, @Nullable BatchResult result) {
    if (result == null) return;
    var failure = result.failure();
    if (failure != null) {
      if (sent.batch.layer() == SceneTile.Layer.DESIGN)
        designFailed(sent.compile, unwrapped(failure));
      else failed(SceneTile.Layer.WORLD, failure);
    } else {
      for (var load : result.tasks()) load.dispatch();
    }
    fire();
    send(takeRequests());
    reportFatal(failure);
  }

  private List<Load> acceptTiles(Sent sent, Tiles reply, AtlasBuilder target) {
    if (atlas != target) {
      for (var load : loads.values()) {
        scheduled.remove(load.id, load.sent);
        load.cancel();
      }
      loads.clear();
      atlas = target;
      cache.clear();
      known.clear();
      builtFor.clear();
      completed.clear();
      empty.clear();
      shed.clear();
      sizes.clear();
      pending = TilePlan.batches(missing(false));
    }
    // Both mesh representations use the same detail-0 tile file. Recover the requested
    // representation from the batch before looking up the mesh key.
    var asked = new HashMap<TilePlan.Id, TilePlan.Id>();
    for (var tile : sent.batch.missing())
      asked.put(tile.id().withDetail(TilePlan.WHOLE), tile.id());
    var tasks = new ArrayList<Load>();
    for (TileRef ref : reply.tiles()) {
      var id = asked.get(new TilePlan.Id(ref.layer(), ref.tx(), ref.tz(), TilePlan.WHOLE));
      if (id == null || scheduled.get(id) != sent || loads.containsKey(id)) continue;
      var key = meshKey(ref, id);
      if (cache.get(key) != null) {
        known.put(id, key);
        sent.compile.ifPresent(name -> builtFor.put(id, name));
        scheduled.remove(id);
        completed.add(id);
      } else {
        var task =
            new Load(ref, id, Objects.requireNonNull(wanted.get(id)).distance(), sent, target);
        loads.put(id, task);
        tasks.add(task);
      }
    }
    publishShown();
    return tasks;
  }

  private static void reportFatal(@Nullable Throwable failure) {
    if (failure instanceof Error fatal) {
      var thread = Thread.currentThread();
      thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
    }
  }

  /// The key a tile's mesh is cached under: the engine's key, and for a skin a key of its own,
  /// since it is a different mesh of the same file.
  private static String meshKey(TileRef ref, TilePlan.Id id) {
    return switch (id.detail()) {
      case TilePlan.SKIN -> ref.key() + "#skin";
      case TilePlan.FULL -> ref.key() + "#full";
      default -> ref.key();
    };
  }

  private static Throwable unwrapped(Throwable failure) {
    return failure instanceof CompletionException wrapped && wrapped.getCause() != null
        ? wrapped.getCause()
        : failure;
  }

  // Loading

  private final class Load implements Runnable, Comparable<Load> {
    private final TileRef ref;
    private final TilePlan.Id id;
    private final double distance;
    private final Sent sent;
    private final AtlasBuilder target;
    private final FutureTask<Void> task = new FutureTask<>(this::read, null);
    @Nullable private ScheduledFuture<?> deadline;

    Load(TileRef ref, TilePlan.Id id, double distance, Sent sent, AtlasBuilder target) {
      this.ref = ref;
      this.id = id;
      this.distance = distance;
      this.sent = sent;
      this.target = target;
    }

    void dispatch() {
      try {
        synchronized (lock) {
          if (loads.get(id) != this) return;
          deadline =
              DEADLINES.schedule(
                  () -> {
                    settle(
                        null,
                        new TimeoutException(
                            "Scene tile could not be read in time: " + ref.path()));
                    cancel();
                  },
                  readTimeoutNanos,
                  TimeUnit.NANOSECONDS);
          workers.execute(this);
        }
      } catch (Throwable refused) {
        settle(null, refused);
      }
    }

    void cancel() {
      if (deadline != null) deadline.cancel(false);
      if (workers.remove(this)) task.cancel(false);
      else SceneClient.interruptRead(task);
    }

    @Override
    public int compareTo(Load other) {
      return Double.compare(distance, other.distance);
    }

    @Override
    public void run() {
      task.run();
    }

    private void read() {
      synchronized (lock) {
        if (loads.get(id) != this) return;
      }
      try {
        TILE_READS.acquire();
      } catch (InterruptedException cancelled) {
        Thread.currentThread().interrupt();
        settle(null, cancelled);
        return;
      }
      MeshBuilder.Built built;
      try {
        var tile = tileReader.read(config.site(), ref.path());
        if (!tile.assets().orElse(NO_ARCHIVE).equals(target.fingerprint()))
          throw new IOException("The tile was built with another asset archive than the atlas");
        built = MeshBuilder.build(meshKey(ref, id), tile, target, formOf(id, tile));
      } catch (Throwable failure) {
        settle(null, failure);
        return;
      } finally {
        TILE_READS.release();
      }
      settle(built, null);
    }

    private void settle(MeshBuilder.@Nullable Built built, @Nullable Throwable failure) {
      boolean replanned = false;
      synchronized (lock) {
        // Only the current load can publish data or failure. Cancellation and timeout can revoke
        // ownership while a read continues, or a newer request can take over this tile.
        if (!loads.remove(id, this)) return;
        scheduled.remove(id, sent);
        if (deadline != null) deadline.cancel(false);
        if (failure == null) {
          try {
            // A read that did not fail built a mesh.
            replanned = store(Objects.requireNonNull(built));
            // Making room may have changed how this tile is wanted, or left it out.
            if (wanted.containsKey(id) && !shed.contains(id)) completed.add(id);
            publishShown();
          } catch (Throwable bad) {
            failure = bad;
          }
        }
        publishWorld();
      }
      if (failure != null) failed(id.layer(), failure);
      if (replanned) send(takeRequests());
      fire();
      reportFatal(failure);
    }

    /// Puts the mesh in the cache and returns whether making room for it changed the tiles wanted.
    private boolean store(MeshBuilder.Built built) {
      dropped += built.dropped();
      forget(
          cache.put(
              new MeshCache.Entry(id, built.mesh()),
              cameraX,
              cameraZ,
              entry -> drawnForView(entry, id)));
      String key = built.mesh().key();
      var stored = cache.get(key);
      // The sizes are of the tiles of a session, a few dozen bytes each. Past a great many they
      // are forgotten, and a tile is then tried whole once more.
      if (sizes.size() >= SIZES_KEPT) sizes.clear();
      sizes.put(id, (long) built.mesh().vertices().capacity());
      if (stored == null) return false;
      String old = known.put(id, key);
      sent.compile.ifPresent(name -> builtFor.put(id, name));
      if (old != null && !old.equals(key)) cache.remove(old);
      return relieve();
    }
  }

  /// How a tile's mesh is built: a skin for skin detail, every quad of a design tile or of a full
  /// world tile, and otherwise the shell of a world tile.
  private static MeshBuilder.Form formOf(TilePlan.Id id, SceneTile tile) {
    if (id.detail() == TilePlan.SKIN) return MeshBuilder.Form.SKIN;
    if (tile.layer() != SceneTile.Layer.WORLD) return MeshBuilder.Form.ALL;
    return id.detail() == TilePlan.FULL ? MeshBuilder.Form.FULL : MeshBuilder.Form.SHELL;
  }

  private void forget(List<MeshCache.Entry> removed) {
    for (var gone : removed)
      if (known.remove(gone.id(), gone.mesh().key())) builtFor.remove(gone.id());
  }

  /// Enforces the cache budget under the lock. Reduce whole detail farthest first, keeping whole
  /// meshes as stand-ins where possible. If exact-detail meshes still exceed the budget, omit the
  /// farthest until the next view change. Cap stand-ins at a quarter of the budget in extra storage
  /// so slow replacements cannot keep growing the cache.
  ///
  /// @return whether reducing whole detail changed the desired tiles
  private boolean relieve() {
    long budget = config.budgetBytes();
    if (cache.bytes() <= budget) return false;
    boolean replanned = false;
    var own = ownFarthestFirst();
    long need = bytes(own) - budget;
    double reach = wholeReach;
    for (var entry : own) {
      if (!TilePlan.isWholeSized(entry.id().detail())) continue;
      double distance = Objects.requireNonNull(wanted.get(entry.id())).distance();
      // Tiles as far as one that goes go with it, since the reach is a distance.
      if (need <= 0 && distance < reach) break;
      reach = Math.min(reach, Math.nextDown(distance));
      need -= entry.bytes();
    }
    if (reach < wholeReach) {
      wholeReach = reach;
      replanned = replan(false);
      own = ownFarthestFirst();
    }
    long held = bytes(own);
    for (var entry : own) {
      if (held <= budget) break;
      cache.remove(entry.mesh().key());
      forget(List.of(entry));
      completed.remove(entry.id());
      shed.add(entry.id());
      held -= entry.bytes();
    }
    long most = budget + budget / 4;
    if (cache.bytes() > most) {
      var standing = new ArrayList<MeshCache.Entry>();
      for (var entry : cache.entries()) if (!wanted.containsKey(entry.id())) standing.add(entry);
      standing.sort(
          Comparator.comparingDouble((MeshCache.Entry e) ->
                  TilePlan.centerDistance(cameraX, cameraZ, e.id().tx(), e.id().tz()))
              .reversed());
      for (var entry : standing) {
        if (cache.bytes() <= most) break;
        cache.remove(entry.mesh().key());
        forget(List.of(entry));
      }
    }
    return replanned;
  }

  /// The meshes that are a wanted tile's own, the farthest tile first.
  private List<MeshCache.Entry> ownFarthestFirst() {
    var own = new ArrayList<MeshCache.Entry>();
    for (var entry : cache.entries()) if (wanted.containsKey(entry.id())) own.add(entry);
    own.sort(
        Comparator.comparingDouble(
                (MeshCache.Entry e) -> Objects.requireNonNull(wanted.get(e.id())).distance())
            .reversed()
            .thenComparing(e -> e.mesh().key()));
    return own;
  }

  private static long bytes(List<MeshCache.Entry> entries) {
    long bytes = 0;
    for (var entry : entries) bytes += entry.bytes();
    return bytes;
  }

  // Notification

  private void failed(SceneTile.Layer layer, Throwable failure) {
    var cause = unwrapped(failure);
    notify(() -> {
      for (var listener : failureListeners) invoke(() -> listener.accept(cause));
      for (var listener : loadFailureListeners) invoke(() -> listener.accept(layer, cause));
    });
  }

  /// Calls listeners once however many settlements or changes came before the observer ran.
  private void fire() {
    if (notifier.isShutdown()) notifying.set(false);
    if (!notifying.compareAndSet(false, true)) return;
    notify(() -> {
      notifying.set(false);
      for (var listener : listeners) invoke(listener);
      var settled = worldSettled;
      if (settled != null && !worldProgress().loading()) invoke(settled);
    });
  }

  private void notify(Runnable delivery) {
    try {
      notifier.execute(delivery);
    } catch (RejectedExecutionException refused) {
      if (!isClosed()) NOTIFICATION_FALLBACK.execute(delivery);
      else notifying.set(false);
    }
  }

  private static void invoke(Runnable listener) {
    try {
      listener.run();
    } catch (RuntimeException failure) {
      LoggerFactory.getLogger(TileStreamer.class)
          .warn("A 3D view listener failed", TraceOnly.of(failure));
    }
  }
}
