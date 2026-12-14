package org.assemblyengine.studio.view3d;

import java.io.IOException;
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
import java.util.Optional;
import java.util.Set;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneClient.TileRef;
import org.assemblyengine.studio.serve.SceneClient.Tiles;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeError;

/// A [SceneSource] that loads the tiles a camera needs, at the detail its distance calls for.
///
/// The caller says where the camera is and how far it sees with [#view]. The streamer works out the
/// tiles, asks the engine for the missing ones in requests of four tiles of a layer, several at
/// once and nearest first, reads and meshes each tile file on a bounded pool of worker threads, and
/// keeps the meshes in a [MeshCache] with a byte budget. Tiles near the point the camera looks at
/// are whole and the others are skins, and both are made from the engine's tile of detail 0. From
/// so far that a block is less than half a pixel of the picture, every tile is a skin.
///
/// Threads. No call here reads a file, waits on the engine or parses, so [#view], [#meshes] and
/// [#atlas] are safe on the event thread. The bounded reply and tile workers do filesystem work. A
/// separate scheduler can expire work even if a read does not respond to interruption. Listeners
/// run on one notifier thread, never on the thread that changed something.
///
/// The render thread never waits on a lock that other work holds. What it and the event thread read
/// ([#atlas], [#meshes], [#designMeshes], [#designCells]) is an immutable snapshot that whoever
/// changed the tiles published, in the same step as the change, through a volatile field. Reading
/// it is a field read, however long a worker is parsing, meshing or reading an archive, or however
/// long the machine has held a thread that owns the lock.
///
/// Superseded work is dropped, not queued. Each [#view] replaces the list of requests not yet sent.
/// A request already sent cannot be taken back, but its reply asks for no tile the camera no longer
/// wants, and a queued tile task that is no longer wanted when a worker takes it does nothing.
///
/// A mesh is shown while its tile is wanted at its detail, or at the other detail when that is the
/// one in the cache, so moving does not leave a hole while the better mesh loads. The cache keeps
/// such a stand-in as long as it keeps a wanted tile's own mesh, so a full cache does not open the
/// hole either.
///
/// A cache too small for the view gives up detail before ground. The whole tiles farthest from the
/// camera are drawn as skins from then on, each keeping its whole mesh on screen until its skin is
/// in, so for that time the cache holds more than its budget, by a quarter of it at most. Only when
/// the skins alone are more than the budget are the farthest tiles left out, and those are asked
/// for again when the view next changes.
///
/// The design layer. When a [Config] lists it and [#setCompile] has given the identity of the
/// retained compile, design tiles are requested beside the world's, with that identity. A new
/// identity asks for every design tile in view again, and the old ones stay on screen until their
/// replacements arrive. An engine that answers `Content modified` or `no_design` is not asked for
/// design again until the identity changes, since asking again cannot change the answer. Each layer
/// can be hidden with [#setVisible] without a request. The cells that picking and the highlight use
/// are kept by a [DesignLayer], which follows the same view.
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
  private final long readTimeoutNanos;
  private final ThreadPoolExecutor workers;
  private final ThreadPoolExecutor replies;
  private final ExecutorService notifier;
  private final AtomicBoolean notifying = new AtomicBoolean();
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private volatile Runnable worldSettled;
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
  private DesignRefusal refusal;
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
  private volatile AtlasBuilder atlas;
  // Several replies of a first view come at once, and each reading the archive for itself held an
  // atlas of its own in direct memory. Only one makes an atlas at a time, and the one made waits
  // here for the others until a reply puts it on screen.
  private final ReentrantLock atlasMaking = new ReentrantLock();
  private final AtomicReference<AtlasBuilder> atlasMade = new AtomicReference<>();
  // An archive that could not be read, for the replies of the requests out when it failed, which
  // would each have read it again in turn and reported a timeout. Guarded by atlasMaking.
  private AtlasFailure atlasFailed;
  private final AtlasMaker atlasMaker;
  private double cameraX;
  private double cameraZ;
  private double viewDistance;
  private double blockPixels = Double.POSITIVE_INFINITY;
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

  private record AtlasFailure(String fingerprint, Throwable cause, Set<Sent> burst) {}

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

  /// As [#view(double, double, double, double)] for a caller that does not know how large the
  /// picture is: the tiles near the camera's point are whole however far the camera is from it.
  public void view(double x, double z, double distance) {
    view(x, z, distance, Double.POSITIVE_INFINITY);
  }

  /// Says where the camera is, in blocks, how far it sees, and how many pixels of the picture a
  /// block at the point it looks at is across. Tiles it no longer needs are dropped from the queue,
  /// and the ones it newly needs are requested nearest first. Cheap and safe from any thread.
  public void view(double x, double z, double distance, double blockPixels) {
    boolean changed;
    List<TilePlan.Wanted> next;
    synchronized (lock) {
      if (closed) return;
      cameraX = x;
      cameraZ = z;
      viewDistance = distance;
      this.blockPixels = blockPixels;
      allSkins = TilePlan.allSkins(blockPixels, allSkins);
      viewed = true;
      changed = replan(true);
      next = nearestFirst;
    }
    send(takeRequests());
    wantCells(next);
    if (changed) fire();
  }

  /// The tiles the view wants, with the lock held. A tile that is whole in the plan before this one
  /// stays whole a little beyond the distance that makes one so.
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
            if (before.containsKey(new TilePlan.Id(layer, tx, tz, TilePlan.WHOLE))) return true;
          return false;
        },
        worldTiles,
        config.maxTiles(),
        drawnLayers());
  }

  /// Says which columns the snapshot holds, in blocks, the highest ones excluded, so that no world
  /// tile beyond them is asked for. Until it is said, every tile in view may be.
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

  /// How far whole tiles may reach in this view for its meshes to fit the cache, with the lock
  /// held: infinitely, or to just short of the nearest tiles that would not fit whole.
  ///
  /// The tiles between the reach there is and the distance that makes a tile whole are taken
  /// nearest first, those of one distance together since the reach is a distance, and each costs
  /// its whole mesh in place of its skin. The bytes are those of the mesh in the cache, or of the
  /// mesh when it last was. A tile never seen whole costs nothing here, so it is tried, and
  /// [#relieve] draws the reach back in when it does not fit. Its bytes are known from then on, so
  /// it is not tried again.
  private double roomiestReach() {
    double had = wholeReach;
    wholeReach = Double.POSITIVE_INFINITY;
    var roomy = plan();
    wholeReach = had;
    long cost = 0;
    var farther = new ArrayList<TilePlan.Wanted>();
    for (var tile : roomy) {
      if (tile.id().detail() == TilePlan.WHOLE && tile.distance() > had) {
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
  public TextureAtlas atlas() {
    var current = atlas;
    return current == null ? null : current.atlas();
  }

  /// The textures the meshes are drawn with, which say whether a face hides what is behind it. For
  /// tests that read the faces of a mesh.
  AtlasBuilder textures() {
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
  public DesignCells designCells() {
    return shown.cells();
  }

  /// Replaces what the readers see with what the tiles held are now. Called, with the lock held, by
  /// every change to the tiles wanted, held, hidden or built for a compile, so that a reader never
  /// sees less than the change that came before its read.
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

  private MeshCache.Entry tileToDraw(TilePlan.Id id) {
    var entry = loaded(id);
    // Until the mesh asked for arrives, the other one of the same tile stands in for it.
    return entry != null ? entry : loaded(id.withDetail(TilePlan.otherDetail(id.detail())));
  }

  /// Whether the cache must keep `entry` for the view: it is a wanted tile's own mesh, or the mesh
  /// drawn in its place while its own is not loaded. `arriving` is the tile being stored now, which
  /// is not in `known` yet and needs no stand-in any more.
  private boolean drawnForView(MeshCache.Entry entry, TilePlan.Id arriving) {
    var id = entry.id();
    if (wanted.containsKey(id)) return true;
    var other = id.withDetail(TilePlan.otherDetail(id.detail()));
    return wanted.containsKey(other) && !other.equals(arriving) && loaded(other) == null;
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
      String message, int completed, int total, String details, Runnable stop, Runnable retry) {}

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
  public void onWorldSettled(Runnable listener) {
    worldSettled = listener;
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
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
      atlasMade.set(null);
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
    // A cancelled request settles at once on this thread, which must not find it still in flight.
    var out = List.copyOf(inFlight);
    inFlight.clear();
    for (var sent : out) sent.cancel();
    for (var load : loads.values()) load.cancel();
    loads.clear();
    scheduled.clear();
  }

  private void retireUnwanted() {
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

  private MeshCache.Entry loaded(TilePlan.Id id) {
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
    // The engine's answer. Cancelling it cancels the request at the engine and frees its place on
    // the connection, which six requests out at once would otherwise keep until it answered.
    private volatile CompletableFuture<Tiles> request;
    private volatile FutureTask<Void> replyTask;
    private volatile ScheduledFuture<?> deadline;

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
            settleBatch(one, null, null, refused);
          }
        });
      } catch (Throwable failure) {
        settleBatch(one, null, null, failure);
      }
    }
  }

  private void dispatchReply(Sent sent, Tiles reply, Throwable failure) {
    if (failure != null) {
      settleBatch(sent, null, null, failure);
      return;
    }
    synchronized (lock) {
      if (!inFlight.contains(sent)) return;
      sent.deadline.cancel(false);
      sent.reading = true;
      sent.deadline =
          DEADLINES.schedule(
              () -> timeOut(sent, "The asset archive could not be read in time."),
              30,
              TimeUnit.SECONDS);
      sent.replyTask = new FutureTask<>(() -> readReply(sent, reply), null);
      publishWorld();
    }
    fire();
    replies.execute(sent.replyTask);
  }

  private void readReply(Sent sent, Tiles reply) {
    synchronized (lock) {
      if (!inFlight.contains(sent)) return;
    }
    AtlasBuilder target;
    try {
      String fingerprint = reply.assets().orElse(NO_ARCHIVE);
      target = atlas;
      if (target == null) return;
      if (!target.fingerprint().equals(fingerprint))
        target = atlasFor(sent, fingerprint, reply.assets().isPresent());
      if (target == null) return;
    } catch (Throwable failure) {
      settleBatch(sent, null, null, failure);
      return;
    }
    settleBatch(sent, reply, target, null);
  }

  /// The atlas of the archive with `fingerprint` for `sent`: the one shown, the one another reply
  /// made, or a new one. Null once the streamer is closed. Throws what reading the archive threw
  /// for a request out when it did.
  private AtlasBuilder atlasFor(Sent sent, String fingerprint, boolean archive) throws Throwable {
    atlasMaking.lockInterruptibly();
    try {
      var shown = atlas;
      if (shown == null) return null;
      if (shown.fingerprint().equals(fingerprint)) return shown;
      var made = atlasMade.get();
      if (made != null && made.fingerprint().equals(fingerprint)) return made;
      var failed = atlasFailed;
      if (failed != null
          && failed.fingerprint().equals(fingerprint)
          && failed.burst().contains(sent)) throw failed.cause();
      ARCHIVE_READS.acquire();
      try {
        made =
            atlasMaker.make(
                fingerprint,
                archive ? config.assets().map(a -> config.site().resolve(a)) : Optional.empty());
      } catch (Throwable unreadable) {
        // A reply given up on is interrupted, which says nothing of the archive.
        if (!(unreadable instanceof InterruptedException
            || unreadable instanceof java.io.InterruptedIOException
            || unreadable instanceof java.nio.channels.ClosedByInterruptException
            || Thread.currentThread().isInterrupted())) {
          synchronized (lock) {
            atlasFailed = new AtlasFailure(fingerprint, unreadable, Set.copyOf(inFlight));
          }
        }
        throw unreadable;
      } finally {
        ARCHIVE_READS.release();
      }
      atlasMade.set(made);
      return made;
    } finally {
      atlasMaking.unlock();
    }
  }

  /// How many replies wait for another to make the atlas, for tests.
  int atlasWaiters() {
    return atlasMaking.getQueueLength();
  }

  private void timeOut(Sent sent, String reason) {
    settleBatch(sent, null, null, new TimeoutException(reason));
    sent.cancel();
  }

  private void settleBatch(Sent sent, Tiles reply, AtlasBuilder target, Throwable failure) {
    List<Load> tasks = List.of();
    synchronized (lock) {
      if (!inFlight.remove(sent)) return;
      if (sent.deadline != null) sent.deadline.cancel(false);
      if (failure == null) {
        try {
          tasks = acceptTiles(sent, reply, target);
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
    }
    if (failure != null) {
      if (sent.batch.layer() == SceneTile.Layer.DESIGN)
        designFailed(sent.compile, unwrapped(failure));
      else failed(SceneTile.Layer.WORLD, failure);
    } else {
      for (var load : tasks) load.dispatch();
    }
    fire();
    send(takeRequests());
    reportFatal(failure);
  }

  private List<Load> acceptTiles(Sent sent, Tiles reply, AtlasBuilder target) {
    if (!atlas.fingerprint().equals(target.fingerprint())) {
      for (var load : loads.values()) {
        scheduled.remove(load.id, load.sent);
        load.cancel();
      }
      loads.clear();
      atlas = target;
      // On screen now, so no reply needs it kept for it.
      atlasMade.compareAndSet(target, null);
      cache.clear();
      known.clear();
      builtFor.clear();
      completed.clear();
      empty.clear();
      shed.clear();
      sizes.clear();
      pending = TilePlan.batches(missing(false));
    }
    // How each tile of the request is to be drawn. The reply does not say: its file serves both.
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
        var task = new Load(ref, id, wanted.get(id).distance(), sent, atlas);
        loads.put(id, task);
        tasks.add(task);
      }
    }
    publishShown();
    return tasks;
  }

  private static void reportFatal(Throwable failure) {
    if (failure instanceof Error fatal) {
      var thread = Thread.currentThread();
      thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
    }
  }

  /// The key a tile's mesh is cached under: the engine's key, and for a skin a key of its own,
  /// since it is a different mesh of the same file.
  private static String meshKey(TileRef ref, TilePlan.Id id) {
    return id.detail() == TilePlan.SKIN ? ref.key() + "#skin" : ref.key();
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
    private ScheduledFuture<?> deadline;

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
        built =
            MeshBuilder.build(
                meshKey(ref, id),
                tile,
                target,
                id.detail() == TilePlan.SKIN
                    ? MeshBuilder.Form.SKIN
                    : tile.layer() == SceneTile.Layer.WORLD
                        ? MeshBuilder.Form.SHELL
                        : MeshBuilder.Form.ALL);
      } catch (Throwable failure) {
        settle(null, failure);
        return;
      } finally {
        TILE_READS.release();
      }
      settle(built, null);
    }

    private void settle(MeshBuilder.Built built, Throwable failure) {
      boolean replanned = false;
      synchronized (lock) {
        if (!loads.remove(id, this)) return;
        scheduled.remove(id, sent);
        if (deadline != null) deadline.cancel(false);
        if (failure == null) {
          try {
            replanned = store(built);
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

  private void forget(List<MeshCache.Entry> removed) {
    for (var gone : removed)
      if (known.remove(gone.id(), gone.mesh().key())) builtFor.remove(gone.id());
  }

  /// Makes room when the meshes the view draws are more than the cache may keep, with the lock
  /// held, and returns whether the tiles wanted changed.
  ///
  /// The whole tiles farthest from the camera become skins first, as many as bring the view's own
  /// meshes within the budget: [#wholeReach] is drawn in to just short of the nearest of them. Each
  /// keeps its whole mesh on screen until its skin is in. If the view's skins alone are more than
  /// the budget, the farthest tiles are left out, and they are asked for again when the view
  /// changes. Last, what only stands in for another mesh may take a quarter of the budget more and
  /// no more, the farthest going first, so a slow disk cannot fill the memory with them.
  private boolean relieve() {
    long budget = config.budgetBytes();
    if (cache.bytes() <= budget) return false;
    boolean replanned = false;
    var own = ownFarthestFirst();
    long need = bytes(own) - budget;
    double reach = wholeReach;
    for (var entry : own) {
      if (entry.id().detail() != TilePlan.WHOLE) continue;
      double distance = wanted.get(entry.id()).distance();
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
        Comparator.comparingDouble((MeshCache.Entry e) -> wanted.get(e.id()).distance())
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
      failure.printStackTrace();
    }
  }
}
