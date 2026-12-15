package org.assemblyengine.studio.workspace;

import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.SceneSource.DesignCells;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.View3dPane;

/// Draws a local site's world in the 3D view from the tiles `ae serve` builds.
///
/// A running engine and an accepted snapshot supply the scene. Textures are optional. Missing setup
/// inputs expose their command beside the explanation, and an untextured scene keeps its archive
/// chooser available without blocking navigation.
///
/// All scene ownership runs on the event thread. Snapshot and site extents are read off it. The
/// first view frames design element boxes and nearby terrain, or the snapshot and then site bounds.
/// The target height comes from the terrain surface, never the world's full underground range.
final class LocalScene implements AutoCloseable {
  /// The first thing missing, in the order a user fixes them.
  enum Kind {
    UNTRUSTED,
    NO_SERVICE,
    NO_SNAPSHOT,
    STARTING,
    READY
  }

  /// Whether the scene can be drawn, and if not, what the empty state says.
  ///
  /// @param snapshot the snapshot selector, set only when ready
  /// @param archive the usable optional asset archive
  record Gate(Kind kind, String title, String text, String snapshot, Optional<Path> archive) {
    static Gate engine(LanguageServer lsp, boolean trusted) {
      if (!trusted) {
        return new Gate(
            Kind.UNTRUSTED,
            "Site not trusted",
            "Trust this site before starting its engine.",
            null,
            Optional.empty());
      }
      var state = lsp.state();
      if (state == LanguageServer.State.UNAVAILABLE || state == LanguageServer.State.STOPPED) {
        boolean stopped = EngineReadiness.stopped(lsp);
        // The sentence names the step its button takes: Restart engine, or Choose engine….
        return new Gate(
            Kind.NO_SERVICE,
            stopped ? "Engine stopped" : "No engine chosen",
            stopped
                ? "Restart the engine to draw this site."
                : "Choose an engine to draw this site.",
            null,
            Optional.empty());
      }
      return null;
    }

    static Gate of(LanguageServer lsp, Optional<Path> archive) {
      var engine = engine(lsp, true);
      if (engine != null) return engine;
      var state = lsp.state();
      var snapshot =
          lsp.context().map(LanguageContext::snapshot).map(LanguageContext.Input::selector);
      if (snapshot.isEmpty()) {
        if (state == LanguageServer.State.RELOADING) {
          return new Gate(Kind.STARTING, "Waiting for the engine", "", null, Optional.empty());
        }
        return new Gate(
            Kind.NO_SNAPSHOT,
            "No world snapshot yet",
            "Fetch a world snapshot to draw the terrain for this site.",
            null,
            Optional.empty());
      }
      return new Gate(Kind.READY, "", "", snapshot.get(), archive);
    }
  }

  /// Opens the streamer for a snapshot and an archive. A seam so a test can watch which streamers
  /// are made and ended.
  @FunctionalInterface
  interface Streamers {
    TileStreamer open(Path site, Optional<Path> archive, String snapshot);

    /// The streamers of a real site: tiles requested from its language service.
    static Streamers over(LanguageServer lsp) {
      return (site, archive, snapshot) ->
          new TileStreamer(
              new SceneClient(ServeChannel.inBackground(lsp)),
              TileStreamer.Config.scene(site, archive.map(Path::toString), snapshot));
    }
  }

  /// What the preview's notice row says while the site opens, the same sentence the status bar
  /// repeats when the preview is hidden; null once nothing is loading.
  @FunctionalInterface
  interface OpeningListener {
    void changed(String sentence, int completed, int total);
  }

  private enum OpeningStage {
    ARCHIVE("Reading asset settings"),
    EXTENT("Finding the site area"),
    WORLD("Loading the world"),
    DESIGN("Drawing the design");

    final String label;

    OpeningStage(String label) {
      this.label = label;
    }
  }

  /// @param reading whether the world's tiles are being read and drawn, which on a far view takes
  ///   longer than the engine's answer, as against waiting for the engine
  private record Opening(OpeningStage stage, int completed, int total, boolean reading) {}

  // Reading tile files can outlast the Engine request, especially when the view spans many tiles.
  static final String READING_WORLD = "Reading the world's tiles";

  private static final ThreadPoolExecutor EXTENTS = previewWorkers(2, "studio-scene-extent-");
  private static final ThreadPoolExecutor ARCHIVES = previewWorkers(2, "studio-scene-archive-");
  private static final ThreadPoolExecutor FRAMING = previewWorkers(2, "studio-scene-framing-");

  private static ThreadPoolExecutor previewWorkers(int count, String name) {
    return new ThreadPoolExecutor(
        count,
        count,
        0,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(16),
        Thread.ofPlatform().daemon().name(name, 0).factory());
  }

  // The streamer sees this many times the camera's distance from its target, since the ground in
  // view reaches past the target, and never less than three tiles' worth.
  private static final double VIEW_FACTOR = 2;
  private static final double MIN_VIEW_BLOCKS = 192;

  // The camera frames the snapshot from this fraction of its longer side away.
  private static final double FRAMING_DISTANCE = 0.9;

  private static final int NOTICE_LIMIT = 120;

  private final Path site;
  private final LanguageServer lsp;
  private final AssetArchiveStore store;
  private final View3dPane pane;
  private final SwitchingScene scene;
  private final Streamers streamers;
  private final Timer pause;
  private final Timer openingClock;
  private final Timer archiveDeadline;
  // A camera move that swaps a few tiles is over in less time than a notice takes to read, and a
  // notice for it would only flash. So once the world has been shown, loading is said only when it
  // has gone on this long.
  static final int LOADING_NOTICE_MILLIS = 300;
  private final Timer loadingNotice;
  private boolean loadingNoticeDue;
  private LongSupplier nanoTime = System::nanoTime;
  private long started;
  private final Runnable cancelPreview = this::cancelLoading;
  private final Runnable retryPreview = this::requestRetry;
  private long lastAdvancement;
  private boolean abandoned;
  private TileStreamer.PreviewProgress previewProgress;
  private long archiveGeneration;
  private long archiveWriteGeneration;
  private long hintWriteGeneration;
  private FutureTask<Void> archiveRead;
  private boolean archiveReady;
  private final AtomicBoolean meshUpdateQueued = new AtomicBoolean();
  private final AtomicReference<FramingRequest> framingRequested = new AtomicReference<>();
  // Only the framing worker touches these. Existing tiles need no second scan for the same point.
  private final Map<String, Ground> groundCache = new HashMap<>();
  private SnapshotExtent groundExtent;
  private Active groundScene;
  private final AtomicBoolean framingQueued = new AtomicBoolean();
  private boolean drivePending;
  // The detail of the note that part of the view is not drawn, as it is on show, or null.
  private String shownLeftOut;
  private Supplier<Optional<Path>> chooser = this::askForArchive;
  private BooleanSupplier trusted = () -> true;
  private Runnable trustSite = () -> {};
  private Runnable chooseEngine = () -> {};

  /// What the 3D view says while Studio finds out which world snapshot the engine uses.
  static final String READING_SNAPSHOT = "Reading the world snapshot…";

  private Runnable chooseSnapshot = () -> {};
  private BooleanSupplier choosingSnapshot = () -> false;
  private final List<Runnable> archiveListeners = new ArrayList<>();
  private OpeningListener openingListener = (stage, completed, total) -> {};
  private Opening opening;
  private ActionContext actions;

  void attachActions(ActionContext actions) {
    this.actions = actions;
  }

  private Optional<Path> usableArchive = Optional.empty();
  private Optional<Path> archive = Optional.empty();
  // A site without its own archive can reuse an archive for the same game version.
  private final GameAssets games;
  // Whether the archive is the one known for the game of the site's block list, rather than one
  // the builder chose for this site.
  private boolean archiveOfGame;
  // The block list whose game the known archive was last looked for.
  private String gameLookedUp;
  // Whether the builder removed this site's archive, so none is taken up for it.
  private boolean archiveRemoved;
  private static final String ARCHIVE_WRITE_PROBLEM = "archive-settings";
  private static final String HINT_WRITE_PROBLEM = "archive-hint";
  private static final String CHOOSE_ARCHIVE = "scene.choose-assets";
  private boolean archiveCheckFailed;
  private boolean assetHintDismissed;
  private boolean offeringAssets;
  private Active active;
  private SolveStatus solveStatus;
  private boolean closed;
  // Which layers are shown. They are the window's and outlive a streamer, so a scene rebuilt for
  // another snapshot draws the layers as they were.
  private boolean worldShown = true;
  private boolean designShown = true;
  private ElementSelection selection;
  private Consumer<String> reveal = name -> {};
  // The element the last click chose, so the readout's account of the pick is dropped only when the
  // selection moves somewhere else.
  private String picked;
  private Runnable tilesChanged = () -> {};

  void solveStatus(SolveStatus next) {
    if (Objects.equals(solveStatus, next)) return;
    solveStatus = next;
    if (active != null) active.design.solveStatus(next);
  }

  /// One streamer and what framing needs to know about it.
  private static final class Active {
    final TileStreamer streamer;
    final String snapshot;
    final Optional<Path> archive;
    Optional<SnapshotExtent> extent = Optional.empty();
    FutureTask<Void> extentRead;
    boolean extentKnown;
    boolean framed;
    SnapshotExtent framedExtent;
    List<LanguageServer.Element> framedElements = List.of();
    SceneDesign design;
    boolean receivedTiles;
    boolean opening = true;
    boolean worldLoaded;
    String failure;
    Throwable designFailure;

    Active(TileStreamer streamer, String snapshot, Optional<Path> archive) {
      this.streamer = streamer;
      this.snapshot = snapshot;
      this.archive = archive;
    }
  }

  private record FramingRequest(
      Active scene,
      SnapshotExtent extent,
      List<TileMesh> meshes,
      List<LanguageServer.Element> elements,
      boolean ready) {}

  private record Ground(double squaredDistance, double height) {
    Ground closer(Ground other) {
      if (other == null) return this;
      return other.squaredDistance < squaredDistance
              || (other.squaredDistance == squaredDistance && other.height > height)
          ? other
          : this;
    }
  }

  /// Takes over a pane's scene for a local site and shows the first state of it.
  ///
  /// @param pauseMillis how long the camera must be still before the streamer is told
  LocalScene(
      Path site,
      LanguageServer lsp,
      AssetArchiveStore store,
      View3dPane pane,
      SwitchingScene scene,
      Streamers streamers,
      int pauseMillis) {
    this(site, lsp, store, GameAssets.in(null), pane, scene, streamers, pauseMillis);
  }

  /// @param games the archives Studio knows by game version, one of which a site with no archive of
  ///   its own draws with when it was built for the game of the site's block list
  LocalScene(
      Path site,
      LanguageServer lsp,
      AssetArchiveStore store,
      GameAssets games,
      View3dPane pane,
      SwitchingScene scene,
      Streamers streamers,
      int pauseMillis) {
    this.games = games;
    this.site = site;
    this.lsp = lsp;
    this.store = store;
    this.pane = pane;
    this.scene = scene;
    this.streamers = streamers;
    this.openingClock = new Timer(1000, event -> renderProgress());
    this.archiveDeadline =
        new Timer(5000, event -> archiveUnreadable("The archive check timed out."));
    archiveDeadline.setRepeats(false);
    this.loadingNotice = new Timer(LOADING_NOTICE_MILLIS, event -> loadingNoticeDue());
    loadingNotice.setRepeats(false);
    archiveReady = store.file() == null;
    if (!archiveReady) {
      long generation = archiveGeneration;
      readArchive(() -> {
        var saved = store.read();
        var usable = saved.filter(LocalScene::usableArchive);
        boolean dismissed = store.hintDismissed();
        boolean removed = store.removed();
        return () -> {
          if (closed || generation != archiveGeneration) return;
          assetHintDismissed |= dismissed;
          archiveRemoved = removed;
          archiveReady = true;
          archive = saved;
          usableArchive = usable;
          reconcile();
        };
      });
    }
    this.pause =
        new Timer(
            pauseMillis,
            event -> {
              try {
                driveView();
              } finally {
                drivePending = false;
              }
            });
    pause.setRepeats(false);
    pane.onCameraChange(camera -> driveSoon());
    // How large a block is in the pane says whether the tiles are whole or skins, and that follows
    // the pane's height and the scale of the display it is on as well as the camera. A pane made
    // taller, or moved to a display of another scale, is asked about again.
    pane.addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent event) {
            driveSoon();
          }
        });
    pane.addPropertyChangeListener("graphicsConfiguration", event -> driveSoon());
    pane.elementPickSource(
        () -> active == null || !designShown ? List.of() : active.streamer.design().elements(),
        ray -> active == null ? Optional.empty() : active.design.pickCell(ray));
    pane.pointerCells(this::cellAt);
    pane.onScenePick((ray, keepSelection) -> {
      if (!closed && active != null) {
        var current = selection == null ? picked : selection.current();
        active.design.pick(ray, keepSelection, current);
      }
    });
    reconcile();
  }

  void onOpening(OpeningListener listener) {
    openingListener = listener;
    notifyOpening();
  }

  private void opening(OpeningStage stage, int completed, int total) {
    opening(stage, completed, total, false);
  }

  private void opening(OpeningStage stage, int completed, int total, boolean reading) {
    var next = stage == null ? null : new Opening(stage, completed, total, reading);
    if (Objects.equals(opening, next)) return;
    long now = nanoTime.getAsLong();
    if (opening == null && next != null) {
      started = now;
      openingClock.start();
    }
    lastAdvancement = now;
    opening = next;
    if (next == null) {
      openingClock.stop();
      publishProgress(null);
    } else {
      renderProgress();
    }
    notifyOpening();
  }

  /// Tiles for a moved camera have been loading for [#LOADING_NOTICE_MILLIS], so the view says so
  /// if they still are. The timer calls this, and a test that cannot wait on one.
  void loadingNoticeDue() {
    loadingNotice.stop();
    loadingNoticeDue = true;
    if (active != null) updateOpening(active);
  }

  /// Whether loading is waiting to be said, for tests.
  boolean loadingNoticePending() {
    return loadingNotice.isRunning();
  }

  /// Sets how long loading goes unsaid, for tests that must not have the timer fire by itself.
  void loadingNoticeDelay(int millis) {
    loadingNotice.setInitialDelay(millis);
  }

  void renderProgress() {
    if (opening == null) return;
    long now = nanoTime.getAsLong();
    var stage = opening.stage();
    if (stage != OpeningStage.WORLD && now - lastAdvancement >= TimeUnit.SECONDS.toNanos(60)) {
      endLoading("Timed out while " + stage.label.toLowerCase(java.util.Locale.ROOT) + ".", true);
      return;
    }
    int total = opening.total(), completed = opening.completed();
    long waited = now - started;
    String message =
        progressMessage(stage, opening.reading(), total, completed, waited >= STILL_LOADING_NANOS);
    publishProgress(
        new TileStreamer.PreviewProgress(message, completed, total, null, cancelPreview, null));
    notifyOpening();
  }

  // One sentence for every view: no seconds counter, so it changes only when the percentage does
  // and once when the wait passes this mark.
  static final String LOADING_CANCELLED = "World not loaded. Design cells still show.";
  static final String LEFT_OUT_MESSAGE =
      "Part of the world snapshot is not drawn in a view this wide. Zoom in to see it.";

  /// How much of the view is not drawn, for the note's details. It is said as a share of the world
  /// snapshot in view and not as a count of the squares the view is loaded in, which are the view's
  /// own and nothing the builder chose or can act on.
  ///
  /// @param leftOut how many of the view's squares are not drawn, at least one
  /// @param total how many the view has
  static String leftOutDetail(int leftOut, int total) {
    if (leftOut >= total) return "None of the world snapshot in this view is drawn.";
    // A share that rounds to nothing or to all of it would say the opposite of the note.
    long percent = Math.clamp(Math.round(100.0 * leftOut / total), 1, 99);
    return "About " + percent + "% of the world snapshot in this view is not drawn.";
  }

  private static final String LEFT_OUT = "world-left-out";
  static final String LOADING_PARTLY = "World partly loaded. Design cells still show.";
  private static final long STILL_LOADING_NANOS = TimeUnit.SECONDS.toNanos(20);

  /// The sentence for loading the world, for tests: no stand-in engine holds a tile's file read.
  static String worldMessage(boolean reading, int total, int completed, boolean still) {
    return progressMessage(OpeningStage.WORLD, reading, total, completed, still);
  }

  private static String progressMessage(
      OpeningStage stage, boolean reading, int total, int completed, boolean still) {
    String work = stage == OpeningStage.WORLD && reading ? READING_WORLD : stage.label;
    if (still) work = "Still " + Character.toLowerCase(work.charAt(0)) + work.substring(1);
    if (still && stage == OpeningStage.WORLD) work += " after 20 s";
    return total > 0 ? work + ": " + (100 * completed / total) + "%" : work;
  }

  private void publishProgress(TileStreamer.PreviewProgress next) {
    if (Objects.equals(previewProgress, next)) return;
    previewProgress = next;
    pane.showPreviewProgress(next);
  }

  TileStreamer.PreviewProgress previewProgress() {
    return previewProgress;
  }

  void useProgressClock(LongSupplier clock) {
    nanoTime = clock;
    started = lastAdvancement = nanoTime.getAsLong();
  }

  private void cancelLoading() {
    if (opening != null) endLoading(null, false);
  }

  private void endLoading(String details, boolean failed) {
    var previous = opening;
    var from = active;
    // Read before stopping: what was drawn so far stays on screen, and the sentence must say so.
    boolean partlyDrawn = !failed && from != null && hasQuads(from.streamer.meshes());
    if (from != null) {
      from.opening = false;
      from.failure = failed ? details : "Cancelled";
      cancelExtent(from);
      from.streamer.stopLoading();
    } else {
      abandoned = true;
    }
    opening(null, 0, 0);
    pane.waitingForScene(false);
    pane.interruptSceneOpening();
    if (from != null) requestFraming(from, from.streamer.meshes());
    showLoadOutcome(failed ? "Preview loading failed" : "Preview loading cancelled");
    var stage = previous == null ? OpeningStage.WORLD : previous.stage();
    String message =
        failed ? loadFailureMessage(from, stage) : partlyDrawn ? LOADING_PARTLY : LOADING_CANCELLED;
    publishProgress(
        new TileStreamer.PreviewProgress(
            message,
            previous == null ? 0 : previous.completed(),
            previous == null ? 0 : previous.total(),
            details,
            null,
            retryPreview));
  }

  private static String loadFailureMessage(Active from, OpeningStage stage) {
    boolean world = from != null && hasQuads(from.streamer.meshes());
    boolean design = from != null && from.streamer.designCells() != DesignCells.NONE;
    return switch (stage) {
      case ARCHIVE -> "Studio could not read the asset settings for the preview.";
      case EXTENT -> "Studio could not prepare the site preview.";
      case DESIGN -> designFailureMessage(world);
      case WORLD ->
          world
              ? "The world snapshot did not load in full. Loaded terrain is still visible."
              : design
                  ? "The world snapshot did not load. Cells are still visible."
                  : "The world snapshot did not load.";
    };
  }

  private static String designFailureMessage(boolean worldVisible) {
    return worldVisible
        ? "The design preview did not update. The world snapshot is still visible."
        : "The design preview did not update.";
  }

  private void notifyOpening() {
    if (opening == null) openingListener.changed(null, 0, 0);
    else {
      var shown = previewProgress == null ? opening.stage().label : previewProgress.message();
      openingListener.changed(shown, opening.completed(), opening.total());
    }
  }

  void bindSetup(
      BooleanSupplier trusted, Runnable trustSite, Runnable chooseEngine, Runnable chooseSnapshot) {
    bindSetup(trusted, () -> false, trustSite, chooseEngine, chooseSnapshot);
  }

  /// @param choosingSnapshot whether Studio is still finding out which world snapshot the engine
  ///   uses, when having none chosen does not yet mean there is none
  void bindSetup(
      BooleanSupplier trusted,
      BooleanSupplier choosingSnapshot,
      Runnable trustSite,
      Runnable chooseEngine,
      Runnable chooseSnapshot) {
    this.choosingSnapshot = choosingSnapshot;
    this.trusted = trusted;
    this.trustSite = trustSite;
    this.chooseEngine = chooseEngine;
    this.chooseSnapshot = chooseSnapshot;
    reconcile();
  }

  Optional<Path> selectedArchive() {
    return archive;
  }

  Runnable onArchiveChange(Runnable listener) {
    archiveListeners.add(listener);
    return () -> archiveListeners.remove(listener);
  }

  void onTilesChanged(Runnable listener) {
    tilesChanged = listener;
  }

  void clearArchive() {
    if (closed) return;
    archiveOfGame = false;
    archiveRemoved = true;
    archive = Optional.empty();
    usableArchive = Optional.empty();
    archiveReady = true;
    archiveGeneration++;
    cancelArchiveRead();
    clearArchiveCheckProblem();
    saveArchive(
        ARCHIVE_WRITE_PROBLEM,
        store::clear,
        "Studio could not remove the saved asset archive for this site.");
    reconcile();
    List.copyOf(archiveListeners).forEach(Runnable::run);
  }

  private static boolean usableArchive(Path path) {
    try {
      SceneTile.requireRegularFile(path);
    } catch (IOException | RuntimeException unreadable) {
      return false;
    }
    try (var zip = new ZipFile(path.toFile())) {
      return zip.size() > 0;
    } catch (IOException | RuntimeException unreadable) {
      return false;
    }
  }

  /// Joins the scene to the window's selection: a click on a design cell selects its element and
  /// shows its source through `reveal`, and any selection, from whichever surface, marks that
  /// element's cells.
  void bindSelection(ElementSelection from, Consumer<String> showSource) {
    selection = from;
    reveal = showSource;
    from.onChange(name -> {
      if (closed) return;
      if (!Objects.equals(name, picked)) pane.pickNote(null);
      if (active != null) active.design.highlight(name);
    });
    if (active != null) active.design.highlight(from.current());
  }

  /// Shows or hides the world's tiles.
  void toggleWorld() {
    if (hasScene()) showLayers(!worldShown, designShown);
  }

  /// Shows or hides the design's tiles.
  void toggleDesign() {
    if (hasScene()) showLayers(worldShown, !designShown);
  }

  /// Chooses which layers are shown, as a remembered view has them. They apply to the scene now
  /// drawing, if there is one, and to each one built after it.
  void showLayers(boolean world, boolean design) {
    if (closed) return;
    boolean visibilityChanged = world != worldShown || design != designShown;
    worldShown = world;
    designShown = design;
    pane.designLayerShown(design);
    if (active == null) return;
    active.design.show(SceneTile.Layer.WORLD, world);
    active.design.show(SceneTile.Layer.DESIGN, design);
    if (visibilityChanged) pane.pointerSceneChanged();
  }

  /// Whether the world's tiles are shown.
  boolean worldShown() {
    return worldShown;
  }

  /// The cell a ray reaches first among what the view draws: a face of the world or a cell of the
  /// design, whichever is nearer.
  private View3dPane.PointerPick cellAt(Ray ray) {
    var current = active;
    if (closed || current == null) return cancelled -> Optional.empty();
    // The streamer gives only the tiles it shows, so a hidden world has no face to point at. What
    // the scene holds is read here, on the event thread, and only the faces are read on the
    // worker.
    return pointerPick(
        ray, pane.cutLevel(), current.streamer.meshes(), current.design.pickCell(ray));
  }

  /// The search for the cell a ray reaches first among `meshes` and the design's cell on it. Every
  /// scene's pointer is answered here, so what is and is not a cell is decided once.
  static View3dPane.PointerPick pointerPick(
      org.assemblyengine.studio.view3d.Ray ray,
      Integer cut,
      List<org.assemblyengine.studio.view3d.TileMesh> meshes,
      Optional<org.assemblyengine.studio.view3d.DesignLayer.Picked> design) {
    return cancelled ->
        nearest(
            ray,
            org.assemblyengine.studio.view3d.WorldCellPick.pick(ray, cut, meshes, cancelled),
            design);
  }

  /// A cell of the design in front of the world's face is what the builder sees there, and one
  /// behind it is hidden by the ground. The floor under a tile hides what is behind it as the
  /// ground does, and is no cell itself.
  static Optional<View3dPane.Pointed> nearest(
      org.assemblyengine.studio.view3d.Ray ray,
      org.assemblyengine.studio.view3d.WorldCellPick.Hit world,
      Optional<org.assemblyengine.studio.view3d.DesignLayer.Picked> design) {
    if (design.isPresent()) {
      var cell = design.get();
      if (world == null
          || org.assemblyengine.studio.view3d.WorldCellPick.distance(
                  ray, cell.x(), cell.y(), cell.z())
              <= world.distance())
        return Optional.of(
            new View3dPane.Pointed(
                new org.assemblyengine.studio.serve.Point(cell.x(), cell.y(), cell.z()),
                cell.owner()));
    }
    return Optional.ofNullable(world)
        .flatMap(org.assemblyengine.studio.view3d.WorldCellPick.Hit::named)
        .map(hit -> new View3dPane.Pointed(hit.cell(), null, hit.exact()));
  }

  /// Whether the design's tiles are shown.
  boolean designShown() {
    return designShown;
  }

  /// Selects the element at the camera's target, the keyboard's way to pick.
  void selectAtTarget() {
    if (closed || pane.pickDeclarationAtTarget()) return;
    if (active != null) active.design.pickAtTarget();
    else if (pane.hasSceneDeclarationsToPick())
      pane.pickNote("No declaration at the camera target.");
  }

  String selectAtTargetUnavailable() {
    return hasScene() || pane.hasSceneDeclarationsToPick()
        ? null
        : "There are no design cells or outlines to select in the 3D view.";
  }

  Optional<org.assemblyengine.studio.proposal.Annotation.Position> annotationAt(
      org.assemblyengine.studio.view3d.Ray ray) {
    if (closed || active == null) return Optional.empty();
    return active
        .design
        .pickCell(ray)
        .map(cell ->
            new org.assemblyengine.studio.proposal.Annotation.Position(
                cell.x(), cell.y(), cell.z()));
  }

  /// Whether a tile scene is open. Declaration outlines can be drawn independently of it.
  boolean hasScene() {
    return !closed && active != null;
  }

  String layerUnavailable(SceneTile.Layer layer) {
    if (hasScene()) return null;
    if (closed) return "The site preview is closed.";
    var gate = setupGate();
    return switch (gate.kind()) {
      case UNTRUSTED, NO_SERVICE -> gate.text();
      case STARTING -> "Waiting for the engine to start.";
      case NO_SNAPSHOT -> missingSnapshotReason(layer);
      case READY ->
          abandoned ? "Retry loading the site preview." : "The site preview is getting ready.";
    };
  }

  private String missingSnapshotReason(SceneTile.Layer layer) {
    if (choosingSnapshot.getAsBoolean()) return READING_SNAPSHOT;
    return switch (layer) {
      case WORLD -> "No world snapshot is selected.";
      case DESIGN -> "Showing design blocks needs a world snapshot and block list.";
    };
  }

  /// Selects an element chosen in the 3D view and shows its source, as a click in the schematic
  /// does.
  private void choose(String element) {
    picked = element;
    if (selection != null) selection.select(element);
    if (element != null) reveal.accept(element);
  }

  /// Replaces how the archive is chosen, for a test with no window.
  void chooseWith(Supplier<Optional<Path>> replacement) {
    chooser = replacement;
  }

  /// Asks for an asset archive, remembers it for the site and rebuilds the scene with it.
  CompletableFuture<Void> chooseArchive() {
    if (closed) return CompletableFuture.completedFuture(null);
    var chosen = chooser.get();
    if (chosen.isEmpty()) return CompletableFuture.completedFuture(null);
    archive = chosen.map(path -> path.toAbsolutePath().normalize());
    archiveOfGame = false;
    archiveRemoved = false;
    clearArchiveCheckProblem();
    long generation = ++archiveGeneration;
    Path selected = archive.orElseThrow();
    var saved =
        saveArchive(
            ARCHIVE_WRITE_PROBLEM,
            () -> store.save(selected),
            "Studio could not save the asset archive for this site.");
    readArchive(() -> {
      boolean usable = usableArchive(selected);
      return () -> {
        if (closed || generation != archiveGeneration) return;
        archiveReady = true;
        usableArchive = usable ? Optional.of(selected) : Optional.empty();
        reconcile();
        if (!usable) reportArchiveCheck("This file is not a readable asset archive: " + selected);
        List.copyOf(archiveListeners).forEach(Runnable::run);
      };
    });
    return saved;
  }

  /// Looks for the archive Studio knows for the game of the site's block list, when the site has
  /// none of its own and the builder did not remove it, before the scene is drawn: the archive is
  /// read for the game it was built for, so one of another version is never drawn with. Returns
  /// whether a look began.
  private boolean lookUpGameArchive() {
    if (archiveRemoved || games.directory() == null) return false;
    if (archive.isPresent() && !archiveOfGame) return false;
    var registry =
        lsp.context()
            .map(LanguageContext::registry)
            .map(LanguageContext.Input::selector)
            .orElse(null);
    if (registry == null || registry.equals(gameLookedUp)) return false;
    gameLookedUp = registry;
    archiveReady = false;
    long generation = archiveGeneration;
    readArchive(() -> {
      var found =
          GameAssets.registryGame(site, registry)
              .flatMap(games::known)
              .filter(LocalScene::usableArchive)
              .map(path -> path.toAbsolutePath().normalize());
      return () -> {
        if (closed || generation != archiveGeneration) return;
        archiveReady = true;
        boolean changed = !archive.equals(found);
        // A block list of another game leaves the archive of the first behind.
        archiveOfGame = found.isPresent();
        archive = found;
        usableArchive = found;
        reconcile();
        if (changed) List.copyOf(archiveListeners).forEach(Runnable::run);
      };
    });
    return true;
  }

  private void readArchive(Supplier<Runnable> read) {
    cancelArchiveRead();
    long generation = archiveGeneration;
    archiveRead =
        new FutureTask<>(
            () -> {
              try {
                var publish = read.get();
                SwingUtilities.invokeLater(() -> {
                  if (closed || generation != archiveGeneration) return;
                  archiveDeadline.stop();
                  archiveRead = null;
                  publish.run();
                });
              } catch (Throwable failure) {
                SwingUtilities.invokeLater(() -> {
                  if (!closed && generation == archiveGeneration)
                    archiveUnreadable(failure.toString());
                });
                if (failure instanceof Error fatal) {
                  var thread = Thread.currentThread();
                  thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
                }
              }
            },
            null);
    try {
      ARCHIVES.execute(archiveRead);
      archiveDeadline.restart();
    } catch (RejectedExecutionException refused) {
      SwingUtilities.invokeLater(() -> {
        if (!closed && generation == archiveGeneration) archiveUnreadable(refused.toString());
      });
    }
  }

  private void archiveUnreadable(String detail) {
    if (closed || archiveRead == null) return;
    cancelArchiveRead();
    archiveGeneration++;
    archiveReady = true;
    usableArchive = Optional.empty();
    // The archive is optional; inability to validate it must not delay world data.
    reconcile();
    reportArchiveCheck(detail);
  }

  private void reportArchiveCheck(String detail) {
    archiveCheckFailed = true;
    pane.noticeAction(
        "Could not check the asset archive.",
        "Choose asset archive…",
        CHOOSE_ARCHIVE,
        this::requestArchive,
        detail);
  }

  private void clearArchiveCheckProblem() {
    if (!archiveCheckFailed) return;
    archiveCheckFailed = false;
    pane.clearNoticeAction(CHOOSE_ARCHIVE);
    if (offeringAssets) pane.assetHint(true, this::requestArchive, this::requestDismissAssetHint);
  }

  private void cancelArchiveRead() {
    archiveDeadline.stop();
    var task = archiveRead;
    archiveRead = null;
    if (task == null) return;
    if (ARCHIVES.remove(task)) task.cancel(false);
    else SceneClient.interruptRead(task);
  }

  @FunctionalInterface
  private interface ArchiveWrite {
    void run() throws IOException;
  }

  private CompletableFuture<Void> saveArchive(String owner, ArchiveWrite write, String message) {
    long request =
        owner.equals(HINT_WRITE_PROBLEM) ? ++hintWriteGeneration : ++archiveWriteGeneration;
    pane.showPreviewProblem(owner, null);
    var saved = store.queueWrite(write::run);
    saved.whenComplete((ignored, failure) -> {
      if (failure != null)
        SwingUtilities.invokeLater(() -> {
          long latest =
              owner.equals(HINT_WRITE_PROBLEM) ? hintWriteGeneration : archiveWriteGeneration;
          if (!closed && latest == request)
            pane.showPreviewProblem(
                owner,
                new TileStreamer.PreviewProgress(
                    message,
                    0,
                    0,
                    failure.toString(),
                    null,
                    () -> saveArchive(owner, write, message)));
        });
    });
    return saved;
  }

  private Optional<Path> askForArchive() {
    var start = archive.map(Path::getParent).orElse(site);
    return FilePickers.file(pane, "Choose asset archive", "Use asset archive", start, "zip");
  }

  private Gate setupGate() {
    return trusted.getAsBoolean() ? Gate.of(lsp, usableArchive) : Gate.engine(lsp, false);
  }

  /// Brings the streamer in line with the service, the snapshot and the archive. Cheap when nothing
  /// they hold has changed, so the workspace calls it on every change of the service.
  void reconcile() {
    if (closed || abandoned) return;
    var gate = setupGate();
    if (gate.kind() != Kind.NO_SNAPSHOT) pane.outlineSetupNotice(null);
    if (gate.kind() == Kind.UNTRUSTED) {
      pane.updating(false);
      end();
      showAssetHint(false);
      pane.showEmpty(gate.title(), gate.text(), "Trust this site…", "language.trust", trustSite);
      return;
    }
    boolean pending = PreviewData.updating(lsp);
    if (pending) pane.updating(true);
    // Restart briefly clears the accepted context. Do not discard the current drawing or send
    // more requests against the old context while its replacement is still being chosen.
    if (pending && active != null && gate.kind() == Kind.STARTING) return;
    showAssetHint(gate.kind() == Kind.READY && gate.archive().isEmpty());
    if (gate.kind() != Kind.READY) {
      showUnavailableScene(gate, pending);
      return;
    }
    reconcileReadyScene(gate, pending);
  }

  private void showUnavailableScene(Gate gate, boolean pending) {
    if (!pending) pane.updating(false);
    if (gate.kind() == Kind.STARTING) {
      pane.showEmpty(gate.title(), gate.text());
      return;
    }
    end();
    if (gate.kind() == Kind.NO_SNAPSHOT) {
      boolean reading = choosingSnapshot.getAsBoolean();
      pane.outlineSetupNotice(
          reading
              ? "Outlines only. " + READING_SNAPSHOT
              : "Outlines only. No world snapshot selected.");
      if (reading) pane.showEmpty(READING_SNAPSHOT, "");
      else pane.noWorldSnapshot(gate.text(), this::requestSnapshot);
    } else {
      String id = EngineReadiness.stopped(lsp) ? "language.restart" : "language.choose-engine";
      pane.showEmpty(
          gate.title(), gate.text(), Actions.get(id).name(), id, () -> requestEngine(id));
    }
  }

  /// Reuses streamed tiles while the snapshot and archive still identify the same scene.
  private void reconcileReadyScene(Gate gate, boolean pending) {
    if (!archiveReady || lookUpGameArchive()) {
      opening(OpeningStage.ARCHIVE, 0, 0);
      return;
    }
    if (active != null
        && active.snapshot.equals(gate.snapshot())
        && active.archive.equals(gate.archive())) {
      if (!pending || !active.receivedTiles) active.design.sync();
      if (!pending) pane.updating(false);
      if (!active.framed) driveView();
      meshesChanged(active);
      return;
    }
    startScene(gate, pending);
  }

  private void startScene(Gate gate, boolean pending) {
    end();
    pane.updating(pending);
    pane.notice(null);
    pane.showEmpty("No scene yet", "");
    opening(OpeningStage.EXTENT, 0, 0);
    TileStreamer streamer;
    try {
      streamer = streamers.open(site, gate.archive(), gate.snapshot());
    } catch (RuntimeException refused) {
      endLoading(refused.toString(), true);
      return;
    }
    var next = new Active(streamer, gate.snapshot(), gate.archive());
    next.design = new SceneDesign(pane, streamer, lsp, this::choose);
    if (actions != null) next.design.attachActions(actions);
    next.design.onShowWorld(() -> {
      if (actions != null) MenuBars.dispatch(actions, "scene.toggle-world");
      else toggleWorld();
    });
    active = next;
    next.design.solveStatus(solveStatus);
    if (selection != null) next.design.highlight(selection.current());
    next.design.show(SceneTile.Layer.WORLD, worldShown);
    next.design.show(SceneTile.Layer.DESIGN, designShown);
    next.design.sync();
    streamer.onChange(this::scheduleMeshUpdate);
    streamer.onLoadFailure(
        (layer, failure) -> SwingUtilities.invokeLater(() -> loadFailed(next, layer, failure)));
    useSceneSource(streamer);
    pane.useSlices(streamer.design());
    readExtent(next);
    driveView();
  }

  private void useSceneSource(TileStreamer streamer) {
    scene.use(streamer);
    pane.pointerSceneChanged();
  }

  private void scheduleMeshUpdate() {
    if (!meshUpdateQueued.compareAndSet(false, true)) return;
    SwingUtilities.invokeLater(() -> {
      meshUpdateQueued.set(false);
      var current = active;
      if (current != null) meshesChanged(current);
    });
  }

  private void readExtent(Active from) {
    from.extentRead =
        new FutureTask<>(
            () -> {
              try {
                var capture = SnapshotExtent.read(site, from.snapshot);
                var extent = capture.or(() -> SnapshotExtent.readSite(site));
                SwingUtilities.invokeLater(() -> extentRead(from, extent, capture));
              } catch (Throwable failure) {
                SwingUtilities.invokeLater(() -> failed(from, failure));
                if (failure instanceof Error fatal) {
                  var thread = Thread.currentThread();
                  thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
                }
              }
            },
            null);
    try {
      EXTENTS.execute(from.extentRead);
    } catch (RejectedExecutionException refused) {
      failed(from, refused);
    }
  }

  private static void cancelExtent(Active from) {
    var task = from.extentRead;
    if (task == null) return;
    from.extentRead = null;
    if (EXTENTS.remove(task)) task.cancel(false);
    else SceneClient.interruptRead(task);
  }

  /// Ends the streamer and shows nothing in its place.
  private void end() {
    pause.stop();
    loadingNotice.stop();
    loadingNoticeDue = false;
    drivePending = false;
    shownLeftOut = null;
    pane.showPreviewProblem(LEFT_OUT, null);
    opening(null, 0, 0);
    publishProgress(null);
    pane.finishSceneOpening();
    pane.waitingForScene(true);
    var old = active;
    active = null;
    pane.designNote(null);
    pane.pickNote(null);
    if (old == null) return;
    cancelExtent(old);
    old.design.close();
    framingRequested.set(null);
    pane.useSlices(null);
    useSceneSource(null);
    old.streamer.close();
  }

  /// @param capture the columns the snapshot holds, which is all the world there is to draw, or
  ///   empty when its file does not say
  private void extentRead(
      Active from, Optional<SnapshotExtent> extent, Optional<SnapshotExtent> capture) {
    if (closed || active != from || from.failure != null) return;
    from.extentKnown = true;
    from.extent = extent;
    capture.ifPresent(c -> from.streamer.worldArea(c.minX(), c.minZ(), c.maxX(), c.maxZ()));
    if (targetExtent(from).isEmpty() && !pane.cameraMoved()) {
      endLoading(
          "No area was available for world snapshot " + from.snapshot + " or the site.", true);
      return;
    }
    driveView();
    meshesChanged(from);
  }

  /// Whether a camera move is still waiting to drive the streamer, up to and including the moment
  /// `driveView` has run for it. Tests use it to know that the requests a move will make have been
  /// made. The timer's own `isRunning` is not that: it turns false when the pause ends, before the
  /// event thread has run the action, so a check made in between sees no move pending and the
  /// move's requests still to come.
  boolean drivePending() {
    return drivePending;
  }

  /// Has the streamer told where the camera is once the view has been still for the pause.
  private void driveSoon() {
    if (closed) return;
    drivePending = true;
    pause.restart();
  }

  /// Tells the streamer where the camera is. Until the camera is framed it is the middle of the
  /// snapshot's area that is asked about, and nothing is asked before that area is known.
  void driveView() {
    var now = active;
    if (closed || now == null || now.failure != null) return;
    if (lsp.state() == LanguageServer.State.RELOADING && lsp.context().isEmpty()) return;
    if ((!now.framed || !pane.cameraFramed()) && !pane.cameraMoved()) {
      var target = targetExtent(now);
      if (target.isEmpty()) return;
      var extent = target.get();
      double distance = FRAMING_DISTANCE * extent.span();
      now.streamer.view(
          extent.centerX(), extent.centerZ(), viewBlocks(distance), blockPixels(distance));
      return;
    }
    var camera = pane.camera();
    now.streamer.view(
        camera.x(), camera.z(), viewBlocks(camera.distance()), blockPixels(camera.distance()));
  }

  /// How many of the screen's pixels a block is across at the point a camera `distance` blocks off
  /// looks at, which says whether whole tiles would show anything skins do not. A pane with no size
  /// yet says nothing of it, so the tiles near the point are whole.
  private double blockPixels(double distance) {
    if (pane.getHeight() <= 0) return Double.POSITIVE_INFINITY;
    var screen = pane.getGraphicsConfiguration();
    double scale = screen == null ? 1 : screen.getDefaultTransform().getScaleY();
    return Camera.blockPixels(pane.getHeight() * scale, distance);
  }

  private static double viewBlocks(double distance) {
    return Math.max(MIN_VIEW_BLOCKS, VIEW_FACTOR * distance);
  }

  private void meshesChanged(Active from) {
    if (closed || active != from) return;
    tilesChanged.run();
    var meshes = from.streamer.meshes();
    revealFirstTiles(from, meshes);
    updateOpening(from);
    requestFraming(from, meshes);
  }

  private void requestFraming(Active from, List<TileMesh> meshes) {
    if (!hasQuads(meshes)) {
      if (!from.opening || !worldShown) noTerrainInView(from);
      return;
    }
    boolean ready = lsp.designCurrent();
    var elements = ready ? lsp.elements() : List.<LanguageServer.Element>of();
    if (from.framed && (!ready || elements.equals(from.framedElements))) return;
    var target = ready ? SnapshotExtent.design(elements).or(() -> from.extent) : from.extent;
    if (target.isEmpty() || (!ready && target.get().equals(from.framedExtent))) return;
    if (from.framed && ready) pane.awaitingCameraHome();
    framingRequested.set(new FramingRequest(from, target.get(), meshes, elements, ready));
    enqueueFraming();
  }

  /// Design meshes can finish the wait on their own when the world layer is hidden.
  private void revealFirstTiles(Active from, List<TileMesh> meshes) {
    if (from.receivedTiles) return;
    if (!hasQuads(meshes) && (worldShown || !hasQuads(from.streamer.designMeshes()))) return;
    from.receivedTiles = true;
    pane.waitingForScene(false);
  }

  private static boolean hasQuads(List<TileMesh> meshes) {
    return meshes.stream().anyMatch(mesh -> mesh.quadCount() > 0);
  }

  private void enqueueFraming() {
    if (!framingQueued.compareAndSet(false, true)) return;
    try {
      FRAMING.execute(this::drainFraming);
    } catch (RejectedExecutionException refused) {
      framingQueued.set(false);
      var request = framingRequested.getAndSet(null);
      if (request != null) SwingUtilities.invokeLater(() -> failed(request.scene(), refused));
    }
  }

  private void drainFraming() {
    try {
      for (FramingRequest request; (request = framingRequested.getAndSet(null)) != null; ) {
        var work = request;
        try {
          if (groundScene != work.scene() || !work.extent().equals(groundExtent)) {
            groundCache.clear();
            groundScene = work.scene();
            groundExtent = work.extent();
          }
          if (groundCache.size() > 2048) groundCache.clear();
          Ground best = null;
          for (var mesh : work.meshes()) {
            String key = mesh.key();
            if (!groundCache.containsKey(key)) groundCache.put(key, support(mesh, work.extent()));
            var tile = groundCache.get(key);
            if (tile != null) best = tile.closer(best);
          }
          var camera =
              includeElements(cameraAt(Camera.initial(), work.extent(), best), work.elements());
          if (camera.isPresent()) {
            double groundHeight = best.height();
            SwingUtilities.invokeLater(() -> frame(work, camera.get(), groundHeight));
          } else SwingUtilities.invokeLater(() -> noTerrainFrame(work));
        } catch (Throwable failure) {
          SwingUtilities.invokeLater(() -> failed(work.scene(), failure));
          if (failure instanceof Error fatal) throw fatal;
        }
      }
    } finally {
      framingQueued.set(false);
      if (framingRequested.get() != null) enqueueFraming();
    }
  }

  private void frame(FramingRequest request, Camera camera, double groundHeight) {
    var from = request.scene();
    if (!currentFraming(request)) return;
    boolean firstReadyFrame = request.ready() && !from.framed;
    from.framed = request.ready();
    from.framedExtent = request.extent();
    from.framedElements = request.elements();
    boolean design = SnapshotExtent.design(request.elements()).isPresent();
    var ground = design ? null : groundBox(request.extent(), groundHeight);
    boolean interrupted = from.failure != null || from.designFailure != null;
    boolean terrainOnly = !request.ready() && !from.opening && !PreviewData.updating(lsp);
    if (interrupted || terrainOnly) pane.frameCamera(camera, groundHeight, false, ground);
    else if (firstReadyFrame) pane.frameCamera(camera, groundHeight, design, ground);
    else pane.frameCameraHome(camera, ground);
  }

  private boolean currentFraming(FramingRequest request) {
    var from = request.scene();
    if (closed || from != active) return false;
    if (!request.ready()) return !from.framed;
    return request.elements().equals(lsp.elements())
        && targetExtent(from).filter(request.extent()::equals).isPresent();
  }

  private void noTerrainFrame(FramingRequest request) {
    var from = request.scene();
    if (!from.opening && !from.framed && currentFraming(request)) noTerrainInView(from);
  }

  private void noTerrainInView(Active from) {
    if (from.streamer.designCells() != DesignCells.NONE) pane.frameResidentDesign();
    else if (!from.opening) pane.finishSceneOpening();
  }

  /// The blocks of `extent` at the level of its ground, which the first view of a site with no
  /// design fits.
  private static SliceSource.Extent groundBox(SnapshotExtent extent, double groundHeight) {
    int level = (int) Math.floor(groundHeight);
    return new SliceSource.Extent(
        (int) extent.minX(),
        level,
        (int) extent.minZ(),
        (int) extent.maxX() - 1,
        level,
        (int) extent.maxZ() - 1);
  }

  /// Says so when part of the view is not drawn because the streamer has no room for it, which was
  /// a gap in the world with nothing said. While tiles are on their way the loading notice speaks,
  /// and this waits for it.
  void showLeftOut(TileStreamer.WorldProgress world) {
    int leftOut = world.loading() ? 0 : world.leftOut();
    // The view can take in more or fewer squares while as many are left out, and the share said
    // is then another one.
    String detail = leftOut == 0 ? null : leftOutDetail(leftOut, world.total());
    if (Objects.equals(detail, shownLeftOut)) return;
    shownLeftOut = detail;
    pane.showPreviewProblem(
        LEFT_OUT,
        detail == null
            ? null
            : new TileStreamer.PreviewProgress(LEFT_OUT_MESSAGE, 0, 0, detail, null, null));
  }

  private void updateOpening(Active from) {
    if (closed || active != from || from.failure != null) return;
    var world = from.streamer.worldProgress();
    showLeftOut(world);
    if (world.loading()) {
      showWorldLoading(from, world);
      return;
    }
    loadingNotice.stop();
    loadingNoticeDue = false;
    if (from.designFailure != null) {
      from.opening = false;
      opening(null, 0, 0);
      pane.interruptSceneOpening();
      showLoadOutcome("Preview loading failed");
      var message = designFailureMessage(hasQuads(from.streamer.meshes()));
      publishProgress(
          new TileStreamer.PreviewProgress(
              message, 0, 0, from.designFailure.toString(), null, retryPreview));
      return;
    }
    if (!from.opening) {
      opening(null, 0, 0);
      return;
    }
    if (world.total() == 0 && !from.extentKnown) return;
    if (!from.worldLoaded) {
      from.worldLoaded = true;
      pane.waitingForScene(false);
    }
    if (PreviewData.updating(lsp)) {
      opening(OpeningStage.DESIGN, 0, 0);
      return;
    }
    finishOpening(from, world);
  }

  /// Brief tile loads after the first view should leave the current preview undisturbed.
  private void showWorldLoading(Active from, TileStreamer.WorldProgress world) {
    if (opening == null && from.worldLoaded && !loadingNoticeDue) {
      if (!loadingNotice.isRunning()) loadingNotice.start();
      return;
    }
    opening(
        OpeningStage.WORLD,
        world.completed(),
        world.total(),
        from.streamer.worldStage() == TileStreamer.WorldStage.FILES);
  }

  private void finishOpening(Active from, TileStreamer.WorldProgress world) {
    from.opening = false;
    from.streamer.onWorldSettled(null);
    opening(null, 0, 0);
    if (!lsp.designCurrent() && from.framedExtent != null) pane.interruptSceneOpening();
    // The tile budget notice already explains terrain that exists but could not be drawn.
    if (!from.receivedTiles && worldShown && world.leftOut() == 0)
      pane.showEmpty(
          "No terrain at this position",
          "Choose a position inside the saved world snapshot.",
          "Go to coordinates…",
          "camera.go-to",
          () -> {
            if (actions != null) MenuBars.dispatch(actions, "camera.go-to");
            else pane.promptGoTo();
          });
  }

  private void showLoadOutcome(String title) {
    String retry = "scene.retry-loading";
    pane.showEmpty(title, "", "Retry", retry, () -> pane.runPreviewProgress(retry));
  }

  private Optional<SnapshotExtent> targetExtent(Active from) {
    if (!lsp.designCurrent()) return from.extent;
    return SnapshotExtent.design(lsp.elements()).or(() -> from.extent);
  }

  static Optional<Camera> framing(
      Camera base,
      SnapshotExtent extent,
      List<TileMesh> meshes,
      List<LanguageServer.Element> elements) {
    return includeElements(framing(base, extent, meshes), elements);
  }

  private static Optional<Camera> includeElements(
      Optional<Camera> ground, List<LanguageServer.Element> elements) {
    if (ground.isEmpty()) return ground;
    double low = Double.POSITIVE_INFINITY;
    double high = Double.NEGATIVE_INFINITY;
    for (var element : elements) {
      var box = element.box();
      if (box == null || box.minY() > box.maxY()) continue;
      low = Math.min(low, box.minY());
      high = Math.max(high, (double) box.maxY() + 1);
    }
    if (low > high) return ground;
    var camera = ground.get();
    low = Math.min(low, camera.y());
    high = Math.max(high, camera.y());
    return Optional.of(
        new Camera(
            camera.x(),
            (low + high) / 2,
            camera.z(),
            camera.yaw(),
            camera.pitch(),
            Math.max(camera.distance(), (high - low) * 1.15)));
  }

  /// Finds the nearest horizontal surface, choosing its top rather than the underground midpoint.
  static Optional<Camera> framing(Camera base, SnapshotExtent extent, List<TileMesh> meshes) {
    Ground best = null;
    for (var mesh : meshes) {
      var tile = support(mesh, extent);
      if (tile != null) best = tile.closer(best);
    }
    return cameraAt(base, extent, best);
  }

  private static Ground support(TileMesh mesh, SnapshotExtent extent) {
    double nearest = Double.POSITIVE_INFINITY;
    double surface = Double.NEGATIVE_INFINITY;
    var vertices = mesh.vertices();
    int start = vertices.position();
    for (int quad = 0; quad < mesh.quadCount(); quad++) {
      int offset = start + quad * 4 * TileMesh.VERTEX_BYTES;
      // The floor under a tile looks up and spans all of it, so over a hole in the ground it
      // would be the nearest surface and the view would be framed on the bottom of the world.
      if (org.assemblyengine.studio.view3d.VertexLayout.isBackstop(vertices, offset)) continue;
      double y = vertices.getShort(offset + 2) / 64.0;
      double minX = Double.POSITIVE_INFINITY;
      double minZ = Double.POSITIVE_INFINITY;
      double maxX = Double.NEGATIVE_INFINITY;
      double maxZ = Double.NEGATIVE_INFINITY;
      boolean horizontal = true;
      for (int vertex = 0; vertex < 4; vertex++) {
        int at = offset + vertex * TileMesh.VERTEX_BYTES;
        horizontal &= vertices.getShort(at + 2) / 64.0 == y;
        double x = mesh.bounds().ox() + vertices.getShort(at) / 64.0;
        double z = mesh.bounds().oz() + vertices.getShort(at + 4) / 64.0;
        minX = Math.min(minX, x);
        maxX = Math.max(maxX, x);
        minZ = Math.min(minZ, z);
        maxZ = Math.max(maxZ, z);
      }
      if (!horizontal || minX == maxX || minZ == maxZ) continue;
      double ax = vertices.getShort(offset + 2 * TileMesh.VERTEX_BYTES) - vertices.getShort(offset);
      double az =
          vertices.getShort(offset + 2 * TileMesh.VERTEX_BYTES + 4) - vertices.getShort(offset + 4);
      double bx =
          vertices.getShort(offset + 3 * TileMesh.VERTEX_BYTES)
              - vertices.getShort(offset + TileMesh.VERTEX_BYTES);
      double bz =
          vertices.getShort(offset + 3 * TileMesh.VERTEX_BYTES + 4)
              - vertices.getShort(offset + TileMesh.VERTEX_BYTES + 4);
      if (az * bx - ax * bz <= 0) continue;
      double dx = Math.max(0, Math.max(minX - extent.centerX(), extent.centerX() - maxX));
      double dz = Math.max(0, Math.max(minZ - extent.centerZ(), extent.centerZ() - maxZ));
      double distance = dx * dx + dz * dz;
      if (distance < nearest || (distance == nearest && y > surface)) {
        nearest = distance;
        surface = y;
      }
    }
    return Double.isFinite(surface) ? new Ground(nearest, surface) : null;
  }

  private static Optional<Camera> cameraAt(Camera base, SnapshotExtent extent, Ground ground) {
    if (ground == null) return Optional.empty();
    return Optional.of(
        new Camera(
            extent.centerX(),
            ground.height(),
            extent.centerZ(),
            base.yaw(),
            base.pitch(),
            FRAMING_DISTANCE * extent.span()));
  }

  private void failed(Active from, Throwable failure) {
    if (closed || active != from || from.failure != null) return;
    endLoading(failure.toString(), true);
  }

  private void loadFailed(Active from, SceneTile.Layer layer, Throwable failure) {
    if (closed || active != from || from.failure != null) return;
    if (layer == SceneTile.Layer.WORLD) failed(from, failure);
    else {
      from.designFailure = failure;
      updateOpening(from);
    }
  }

  private void requestRetry() {
    if (actions != null) MenuBars.dispatch(actions, "scene.retry-preview");
    else retry();
  }

  private void requestEngine(String id) {
    if (actions == null) chooseEngine.run();
    else MenuBars.dispatch(actions, id);
  }

  private void requestSnapshot() {
    if (actions != null) MenuBars.dispatch(actions, "server.fetch-world");
    else chooseSnapshot.run();
  }

  private void showAssetHint(boolean untextured) {
    boolean show = untextured && !assetHintDismissed;
    if (show == offeringAssets) return;
    offeringAssets = show;
    pane.assetHint(offeringAssets, this::requestArchive, this::requestDismissAssetHint);
  }

  boolean offeringAssets() {
    return offeringAssets;
  }

  private void requestDismissAssetHint() {
    if (actions == null) dismissAssetHint();
    else MenuBars.dispatch(actions, "scene.dismiss-asset-hint");
  }

  void dismissAssetHint() {
    if (!offeringAssets) return;
    assetHintDismissed = true;
    showAssetHint(false);
    try {
      saveArchive(
          HINT_WRITE_PROBLEM,
          store::dismissHint,
          "Studio could not save your choice to hide this hint.");
    } catch (RejectedExecutionException closedArchiveStore) {
      // The workspace has already closed.
    }
  }

  private void requestArchive() {
    if (actions != null) MenuBars.dispatch(actions, "scene.choose-assets");
    else chooseArchive();
  }

  void retry() {
    abandoned = false;
    end();
    reconcile();
  }

  /// One short line for a failure: the service's sentence for a refusal, else what the failure
  /// says.
  static String brief(Throwable failure) {
    String text;
    if (failure instanceof ServeError refusal) text = refusal.describe();
    else if (failure.getMessage() != null && !failure.getMessage().isBlank())
      text = failure.getMessage();
    else text = failure.getClass().getSimpleName();
    var line = text.lines().findFirst().orElse(text).strip();
    return line.length() <= NOTICE_LIMIT ? line : line.substring(0, NOTICE_LIMIT - 1) + "…";
  }

  /// The streamer now drawing, for tests.
  Optional<TileStreamer> streamer() {
    return Optional.ofNullable(active).map(a -> a.streamer);
  }

  /// Ends the streamer with the workspace. Safe to call twice.
  @Override
  public void close() {
    if (closed) return;
    pane.outlineSetupNotice(null);
    end();
    closed = true;
    cancelArchiveRead();
  }
}
