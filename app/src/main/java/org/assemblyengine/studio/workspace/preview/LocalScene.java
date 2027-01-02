package org.assemblyengine.studio.workspace.preview;

import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
import java.util.function.DoublePredicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.view3d.AnnotationCanvas;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.DesignLayer;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.SceneSource.DesignCells;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.WalkingEye;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Checked;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Surface;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.jspecify.annotations.Nullable;

/// Draws a local site's world in the 3D view from the tiles `ae serve` builds.
///
/// A running engine and an accepted snapshot supply the scene. Textures are optional. Missing setup
/// inputs expose their command beside the explanation, and an untextured scene keeps its archive
/// chooser available without blocking navigation.
///
/// All scene ownership runs on the event thread. Snapshot and site extents are read off it. The
/// first view frames design element boxes and nearby terrain, or the snapshot and then site bounds.
/// The target height comes from the terrain surface, never the world's full underground range.
public final class LocalScene implements AutoCloseable {
  /// The first thing missing, in the order a user fixes them.
  public enum Kind {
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
  public record Gate(
      Kind kind, String title, String text, @Nullable String snapshot, Optional<Path> archive) {
    public static @Nullable Gate engine(LanguageServer lsp, boolean trusted) {
      return engine(lsp, trusted, false);
    }

    private static @Nullable Gate engine(LanguageServer lsp, boolean trusted, boolean world) {
      if (!trusted) {
        return new Gate(
            Kind.UNTRUSTED,
            world ? "World not trusted" : "Site not trusted",
            world
                ? "Trust this world before starting its engine."
                : "Trust this site before starting its engine.",
            null,
            Optional.empty());
      }
      var state = lsp.state();
      if (state == LanguageServer.State.UNAVAILABLE || state == LanguageServer.State.STOPPED) {
        boolean stopped = EngineReadiness.stopped(lsp);
        // The sentence names the step its button takes: Restart engine, or Choose engine…. Where
        // a restart can't help there is no button, and the editor's banner gives the reason.
        var next =
            !stopped
                ? world
                    ? "Choose an engine to draw this assembly."
                    : "Choose an engine to draw this site."
                : lsp.restartCanHelp()
                    ? world
                        ? "Restart the engine to draw this assembly."
                        : "Restart the engine to draw this site."
                    : world
                        ? "The engine didn’t start, so this assembly can’t be drawn."
                        : "The engine didn’t start, so this site can’t be drawn.";
        return new Gate(
            Kind.NO_SERVICE,
            stopped ? "Engine stopped" : "No engine chosen",
            next,
            null,
            Optional.empty());
      }
      return null;
    }

    static Gate of(LanguageServer lsp, Optional<Path> archive) {
      return of(lsp, lsp.context(), archive, false);
    }

    private static Gate of(
        LanguageServer lsp,
        Optional<LanguageContext> context,
        Optional<Path> archive,
        boolean world) {
      var engine = engine(lsp, true, world);
      if (engine != null) return engine;
      var state = lsp.state();
      var snapshot = context.map(LanguageContext::snapshot).map(LanguageContext.Input::selector);
      if (snapshot.isEmpty()) {
        if (state == LanguageServer.State.RELOADING) {
          return new Gate(Kind.STARTING, "Waiting for the engine", "", null, Optional.empty());
        }
        return new Gate(
            Kind.NO_SNAPSHOT,
            "No world snapshot yet",
            world
                ? "Fetch a world snapshot to draw the terrain for this assembly."
                : "Fetch a world snapshot to draw the terrain for this site.",
            null,
            Optional.empty());
      }
      return new Gate(Kind.READY, "", "", snapshot.get(), archive);
    }

    Gate withArchive(@Nullable Checked validated) {
      return new Gate(
          kind, title, text, snapshot, Optional.ofNullable(validated).map(Checked::path));
    }
  }

  /// Opens the streamer for a snapshot and an archive. A seam so a test can watch which streamers
  /// are made and ended.
  @FunctionalInterface
  public interface Streamers {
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
  public interface OpeningListener {
    void changed(@Nullable String sentence, int completed, int total);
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
  static final String READING_WORLD = "Reading the world’s tiles";

  private static final ThreadPoolExecutor EXTENTS = previewWorkers(2, "studio-scene-extent-");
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
  private final SiteScope scope;
  private final LanguageServer lsp;
  private final SceneAssets assets;
  private final View3dPane pane;
  private final SwitchingScene scene;
  private final Streamers streamers;
  private final Timer pause;
  private final Timer openingClock;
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
  private TileStreamer.@Nullable PreviewProgress previewProgress;
  private final AtomicBoolean meshUpdateQueued = new AtomicBoolean();
  private final AtomicReference<@Nullable FramingRequest> framingRequested =
      new AtomicReference<>();
  // Only the framing worker touches these. Existing tiles need no second scan for the same point.
  private final Map<String, @Nullable Ground> groundCache = new HashMap<>();
  private @Nullable SnapshotExtent groundExtent;
  private @Nullable Active groundScene;
  private final AtomicBoolean framingQueued = new AtomicBoolean();
  private boolean drivePending;
  // The detail of the note that part of the view is not drawn, as it is on show, or null.
  private @Nullable String shownLeftOut;
  private Supplier<Optional<Path>> chooser = this::askForArchive;
  private @Nullable Consumer<String> archiveChoiceFeedback;
  private BooleanSupplier trusted = () -> true;
  private Runnable trustSite = () -> {};
  private Runnable chooseEngine = () -> {};

  /// What the 3D view says while Studio finds out which world snapshot the engine uses.
  static final String READING_SNAPSHOT = "Reading the world snapshot…";

  private Runnable chooseSnapshot = () -> {};
  private BooleanSupplier choosingSnapshot = () -> false;
  private final List<Runnable> archiveListeners = new ArrayList<>();
  private OpeningListener openingListener = (stage, completed, total) -> {};
  private @Nullable Opening opening;
  private @Nullable ActionContext actions;

  public void attachActions(ActionContext actions) {
    this.actions = actions;
  }

  private static final String CHOOSE_ARCHIVE = "scene.choose-assets";

  private record AssetNotice(boolean hint, @Nullable String problem) {}

  private AssetNotice assetNotice = new AssetNotice(false, null);
  private @Nullable Active active;
  private @Nullable SolveStatus solveStatus;
  private boolean closed;
  // Which layers are shown. They are the window's and outlive a streamer, so a scene rebuilt for
  // another snapshot draws the layers as they were.
  private boolean worldShown = true;
  private boolean designShown = true;
  private @Nullable ElementSelection selection;
  private Consumer<String> reveal = name -> {};
  // The element the last click chose, so the readout's account of the pick is dropped only when the
  // selection moves somewhere else.
  private @Nullable String picked;
  private Runnable tilesChanged = () -> {};
  private Runnable worldDrawn = () -> {};

  public void solveStatus(@Nullable SolveStatus next) {
    if (Objects.equals(solveStatus, next)) return;
    solveStatus = next;
    if (active != null) active.design.solveStatus(next);
  }

  /// One streamer and what framing needs to know about it.
  private static final class Active {
    final TileStreamer streamer;
    final String snapshot;
    final @Nullable Checked archive;
    Optional<SnapshotExtent> extent = Optional.empty();
    @Nullable FutureTask<Void> extentRead;
    boolean extentKnown;
    boolean framed;
    @Nullable SnapshotExtent framedExtent;
    List<LanguageServer.Element> framedElements = List.of();
    final SceneDesign design;
    boolean receivedTiles;
    boolean opening = true;
    boolean worldLoaded;
    @Nullable String failure;
    @Nullable Throwable designFailure;

    Active(TileStreamer streamer, String snapshot, @Nullable Checked archive, SceneDesign design) {
      this.streamer = streamer;
      this.snapshot = snapshot;
      this.archive = archive;
      this.design = design;
    }
  }

  private record FramingRequest(
      Active scene,
      SnapshotExtent extent,
      List<TileMesh> meshes,
      List<LanguageServer.Element> elements,
      boolean ready) {}

  private record Ground(double squaredDistance, double height) {
    Ground closer(@Nullable Ground other) {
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
  public LocalScene(
      Path site,
      LanguageServer lsp,
      AssetArchiveStore store,
      GameAssets games,
      View3dPane pane,
      SwitchingScene scene,
      Streamers streamers,
      int pauseMillis) {
    this(SiteScope.legacy(site), lsp, store, games, pane, scene, streamers, pauseMillis);
  }

  public LocalScene(
      SiteScope scope,
      LanguageServer lsp,
      AssetArchiveStore store,
      GameAssets games,
      View3dPane pane,
      SwitchingScene scene,
      Streamers streamers,
      int pauseMillis) {
    this.scope = scope;
    var site = scope.root();
    this.site = site;
    this.lsp = lsp;
    this.pane = pane;
    this.scene = scene;
    this.streamers = streamers;
    this.openingClock = new Timer(1000, event -> renderProgress());
    this.loadingNotice = new Timer(LOADING_NOTICE_MILLIS, event -> loadingNoticeDue());
    loadingNotice.setRepeats(false);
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
    pane.onOptionChange(this::driveSoon);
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
    pane.drawnElements(
        () -> active == null || !designShown ? Set.of() : active.streamer.design().drawn());
    pane.elementPickSource(
        () -> active == null || !designShown ? List.of() : active.streamer.design().elements(),
        ray ->
            active == null || designPickPending(active)
                ? Optional.empty()
                : active.design.pickCell(ray));
    pane.pointerCells(this::cellAt);
    pane.onScenePick((ray, keepSelection) -> {
      if (!closed && active != null && !designPickPending(active)) {
        var current = selection == null ? picked : selection.current();
        active.design.pick(ray, keepSelection, current);
      }
    });
    this.assets =
        new SceneAssets(scope, store, games, this::archiveChecked, this::archiveWriteProblem);
    reconcile();
  }

  public void onOpening(OpeningListener listener) {
    openingListener = listener;
    notifyOpening();
  }

  private void opening(@Nullable OpeningStage stage, int completed, int total) {
    opening(stage, completed, total, false);
  }

  private void opening(@Nullable OpeningStage stage, int completed, int total, boolean reading) {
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
      endLoading("Timed out while " + stage.label.toLowerCase(Locale.ROOT) + ".", true);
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

  private void publishProgress(TileStreamer.@Nullable PreviewProgress next) {
    if (Objects.equals(previewProgress, next)) return;
    previewProgress = next;
    pane.showPreviewProgress(next);
  }

  TileStreamer.@Nullable PreviewProgress previewProgress() {
    return previewProgress;
  }

  void useProgressClock(LongSupplier clock) {
    nanoTime = clock;
    started = lastAdvancement = nanoTime.getAsLong();
  }

  private void cancelLoading() {
    if (opening != null) endLoading(null, false);
  }

  private void endLoading(@Nullable String details, boolean failed) {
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
      if (previous != null && previous.stage() == OpeningStage.ARCHIVE) assets.cancelOpeningCheck();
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

  private String loadFailureMessage(@Nullable Active from, OpeningStage stage) {
    boolean world = from != null && hasQuads(from.streamer.meshes());
    boolean design = from != null && from.streamer.designCells() != DesignCells.NONE;
    return switch (stage) {
      case ARCHIVE -> "Studio couldn’t read the asset settings for the preview.";
      case EXTENT ->
          scope.world() == null
              ? "Studio couldn’t prepare the site preview."
              : "Studio couldn’t prepare the assembly preview.";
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
  public void bindSetup(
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

  public Optional<Path> selectedArchive() {
    return assets.selected();
  }

  public SceneAssets archiveChoices() {
    return assets;
  }

  public void checkArchiveGameWith(Supplier<SceneAssets.GameCheck> check, Consumer<String> report) {
    assets.checkGameWith(check);
    archiveChoiceFeedback = report;
  }

  public Runnable onArchiveChange(Runnable listener) {
    archiveListeners.add(listener);
    return () -> archiveListeners.remove(listener);
  }

  public void onTilesChanged(Runnable listener) {
    tilesChanged = listener;
  }

  /// Runs each time a scene finishes opening its world.
  public void onWorldDrawn(Runnable listener) {
    worldDrawn = listener;
  }

  /// The digest of the world snapshot the scene has drawn, or nothing while it is still opening one
  /// or after it failed to.
  public Optional<String> drawnWorld() {
    var from = active;
    if (closed || from == null || from.opening || !from.worldLoaded) return Optional.empty();
    if (from.failure != null || from.designFailure != null) return Optional.empty();
    return Optional.ofNullable(SiteArtifacts.digest(from.snapshot));
  }

  public void clearArchive() {
    assets.clear();
  }

  /// Joins the scene to the window's selection: a click on a design cell selects its element and
  /// shows its source through `reveal`, and any selection, from whichever surface, marks that
  /// element's cells.
  public void bindSelection(ElementSelection from, Consumer<String> showSource) {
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
  public void toggleWorld() {
    if (hasScene()) showLayers(!worldShown, designShown);
  }

  /// Shows or hides the design's tiles.
  public void toggleDesign() {
    if (hasScene()) showLayers(worldShown, !designShown);
  }

  /// Chooses which layers are shown, as a remembered view has them. They apply to the scene now
  /// drawing, if there is one, and to each one built after it.
  public void showLayers(boolean world, boolean design) {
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
  public boolean worldShown() {
    return worldShown;
  }

  /// The cell a ray reaches first among what the view draws: a face of the world or a cell of the
  /// design, whichever is nearer.
  private View3dPane.PointerPick cellAt(Ray ray) {
    var current = active;
    if (closed || current == null || designPickPending(current))
      return cancelled -> Optional.empty();
    // The streamer gives only the tiles it shows, so a hidden world has no face to point at. What
    // the scene holds is read here, on the event thread, and only the faces are read on the
    // worker.
    return pointerPick(
        ray,
        pane.cutRegion(),
        current.streamer.meshes(),
        pane.dimmedAlong(ray),
        current.design.pickCell(ray));
  }

  /// The search for the cell a ray reaches first among `meshes` and the design's cell on it. Every
  /// scene's pointer is answered here, so what is and is not a cell is decided once.
  static View3dPane.PointerPick pointerPick(
      Ray ray,
      @Nullable CutRegion cut,
      List<org.assemblyengine.studio.view3d.TileMesh> meshes,
      DoublePredicate dimmed,
      Optional<DesignLayer.Picked> design) {
    return cancelled -> {
      var world = WorldCellPick.pick(ray, cut, meshes, cancelled);
      var solid = nearest(ray, world, design);
      boolean through =
          design
              .map(cell -> WorldCellPick.distance(ray, cell.x(), cell.y(), cell.z()))
              .filter(far ->
                  WorldCellPick.showsThrough(ray, cut, meshes, world, far, dimmed, cancelled))
              .isPresent();
      // A cell that shows through dimmed ground is read as though no ground were in front of it.
      return through ? nearest(ray, null, design).map(seen -> seen.shownThrough(solid)) : solid;
    };
  }

  /// A cell of the design in front of the world's face is what the builder sees there, and one
  /// behind it is hidden by the ground, unless see-through dims that ground. The floor under a tile
  /// hides what is behind it as the ground does, and is no cell itself.
  static Optional<View3dPane.Pointed> nearest(
      Ray ray, WorldCellPick.@Nullable Hit world, Optional<DesignLayer.Picked> design) {
    if (design.isPresent()) {
      var cell = design.get();
      if (world == null
          || WorldCellPick.distance(ray, cell.x(), cell.y(), cell.z()) <= world.distance())
        return Optional.of(
            new View3dPane.Pointed(new Point(cell.x(), cell.y(), cell.z()), cell.owner()));
    }
    return Optional.ofNullable(world)
        .flatMap(WorldCellPick.Hit::named)
        // A named hit is one with a cell.
        .map(hit -> new View3dPane.Pointed(Objects.requireNonNull(hit.cell()), null, hit.exact()));
  }

  /// Whether the design's tiles are shown.
  public boolean designShown() {
    return designShown;
  }

  /// Selects the element at the camera's target, the keyboard's way to pick.
  public void selectAtTarget() {
    if (closed || designPickPending(active) || pane.pickDeclarationAtTarget()) return;
    if (active != null && pane.canPickSceneCells()) active.design.pickAtTarget();
    else if (pane.hasSceneDeclarationsToPick())
      pane.pickNote("No declaration at the camera target.");
  }

  public @Nullable String selectAtTargetUnavailable() {
    if (designPickPending(active)) return "The design cells are still being read.";
    return (hasScene() && pane.canPickSceneCells()) || pane.hasSceneDeclarationsToPick()
        ? null
        : "There are no design cells or outlines to select in the 3D view.";
  }

  public Optional<Annotation.Position> annotationAt(Ray ray) {
    return annotationDesignPick(ray).map(AnnotationCanvas.DesignPick::cell);
  }

  public Optional<AnnotationCanvas.DesignPick> annotationDesignPick(Ray ray) {
    if (closed || active == null || designPickPending(active) || !pane.canPickSceneCells())
      return Optional.empty();
    return active
        .design
        .pickCell(ray)
        .map(cell ->
            new AnnotationCanvas.DesignPick(
                new Annotation.Position(cell.x(), cell.y(), cell.z()),
                Optional.ofNullable(cell.owner())));
  }

  private static boolean designPickPending(@Nullable Active current) {
    if (current == null) return false;
    var streamer = current.streamer;
    // The cells used to answer a ray and the tiles used to draw it arrive separately. A retained
    // design during that handoff provides neither a current hit nor an authoritative miss.
    return streamer.isVisible(SceneTile.Layer.DESIGN)
        && (streamer.design().holdsOlderCells() || streamer.designCells() == DesignCells.OLDER);
  }

  /// Whether a tile scene is open. Declaration outlines can be drawn independently of it.
  public boolean hasScene() {
    return !closed && active != null;
  }

  public @Nullable String layerUnavailable(SceneTile.Layer layer) {
    if (hasScene()) return null;
    if (closed)
      return scope.world() == null
          ? "The site preview is closed."
          : "The assembly preview is closed.";
    var gate = setupGate(lsp.context());
    return switch (gate.kind()) {
      case UNTRUSTED, NO_SERVICE -> gate.text();
      case STARTING -> "Waiting for the engine to start.";
      case NO_SNAPSHOT -> missingSnapshotReason(layer);
      case READY ->
          abandoned
              ? (scope.world() == null
                  ? "Retry loading the site preview."
                  : "Retry loading the assembly preview.")
              : (scope.world() == null
                  ? "The site preview is getting ready."
                  : "The assembly preview is getting ready.");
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
  private void choose(@Nullable String element) {
    picked = element;
    // A click in the 3D view is a deliberate pick, so it replaces an element the Inspector holds.
    if (selection != null) selection.select(element, null, ElementSelection.Origin.PICKED);
    if (element != null) reveal.accept(element);
  }

  /// Replaces how the archive is chosen, for a test with no window.
  public void chooseWith(Supplier<Optional<Path>> replacement) {
    chooser = replacement;
  }

  /// Asks for an asset archive, remembers it for the site and rebuilds the scene with it.
  public CompletableFuture<Void> chooseArchive() {
    if (closed) return CompletableFuture.completedFuture(null);
    var chosen = chooser.get();
    if (closed || chosen.isEmpty()) return CompletableFuture.completedFuture(null);
    var report = archiveChoiceFeedback;
    if (report == null) return chooseArchive(chosen.get());
    report.accept("Checking the asset archive…");
    assets.pick(
        chosen.get(),
        Surface.PREVIEW,
        null,
        approval ->
            report.accept(
                approval.message() == null ? "Asset archive selected." : approval.message()));
    return CompletableFuture.completedFuture(null);
  }

  /// Accepts a path already checked by the desktop texture builder, or chosen in a host that does
  /// not supply a game check.
  public CompletableFuture<Void> chooseArchive(Path path) {
    var saved = assets.choose(path);
    reconcile();
    return saved;
  }

  private void archiveChecked() {
    reconcile();
    notifyArchiveListeners();
  }

  private void notifyArchiveListeners() {
    List.copyOf(archiveListeners).forEach(Runnable::run);
  }

  private void archiveWriteProblem(
      SceneAssets.Setting setting, SceneAssets.@Nullable WriteProblem problem) {
    var owner =
        switch (setting) {
          case ARCHIVE -> "archive-settings";
          case HINT -> "archive-hint";
        };
    pane.showPreviewProblem(
        owner,
        problem == null
            ? null
            : new TileStreamer.PreviewProgress(
                problem.message(), 0, 0, problem.cause().toString(), null, problem.retry()));
  }

  private Optional<Path> askForArchive() {
    var start = assets.selected().map(Path::getParent).orElse(site);
    return FilePickers.file(pane, "Choose asset archive", "Use asset archive", start, "zip");
  }

  private Gate setupGate(Optional<LanguageContext> context) {
    // A site that isn't trusted always has a gate that says so.
    return trusted.getAsBoolean()
        ? Gate.of(lsp, context, Optional.empty(), scope.world() != null)
        : Objects.requireNonNull(Gate.engine(lsp, false, scope.world() != null));
  }

  /// Brings the streamer in line with the service, the snapshot and the archive. Cheap when nothing
  /// they hold has changed, so the workspace calls it on every change of the service.
  public void reconcile() {
    if (closed || abandoned) return;
    var context = lsp.context();
    var gate = setupGate(context);
    if (gate.kind() != Kind.NO_SNAPSHOT) pane.outlineSetupNotice(null);
    boolean pending = PreviewData.updating(lsp);
    // Restart briefly clears the accepted context. Keep the current drawing while it is replaced.
    if (pending && active != null && gate.kind() == Kind.STARTING) {
      pane.updating(true);
      return;
    }
    var previous = assets.selected();
    boolean ready = gate.kind() == Kind.READY;
    var registry =
        ready
            ? context
                .map(LanguageContext::registry)
                .map(LanguageContext.Input::selector)
                .orElse(null)
            : null;
    assets.useRegistry(registry);
    showAssetNotice(ready);
    reconcileScene(gate, pending);
    if (!previous.equals(assets.selected())) notifyArchiveListeners();
  }

  private void reconcileScene(Gate gate, boolean pending) {
    if (gate.kind() == Kind.UNTRUSTED) {
      pane.updating(false);
      end();
      pane.showEmpty(
          gate.title(),
          gate.text(),
          scope.world() == null ? "Trust this site…" : "Trust this world…",
          "language.trust",
          trustSite);
      return;
    }
    if (pending) pane.updating(true);
    if (gate.kind() != Kind.READY) {
      showUnavailableScene(gate, pending);
      return;
    }
    reconcileReadyScene(gate, pending);
  }

  private void showUnavailableScene(Gate gate, boolean pending) {
    if (!pending) pane.updating(false);
    if (gate.kind() == Kind.STARTING) {
      if (opening != null && opening.stage() == OpeningStage.ARCHIVE) opening(null, 0, 0);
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
    } else if (EngineReadiness.stopped(lsp) && !lsp.restartCanHelp()) {
      pane.showEmpty(gate.title(), gate.text());
    } else {
      String id = EngineReadiness.stopped(lsp) ? "language.restart" : "language.choose-engine";
      pane.showEmpty(
          gate.title(), gate.text(), Actions.get(id).name(), id, () -> requestEngine(id));
    }
  }

  /// Keep the current scene while a replacement archive is checked. A new snapshot must never start
  /// a streamer with an archive left over from the previous choice.
  private void reconcileReadyScene(Gate gate, boolean pending) {
    if (assets.checking()) {
      if (active == null) opening(OpeningStage.ARCHIVE, 0, 0);
      return;
    }
    var validated = assets.validated();
    if (active != null && active.snapshot.equals(gate.snapshot()) && active.archive == validated) {
      if (!pending || !active.receivedTiles) active.design.sync();
      if (!pending) pane.updating(false);
      if (!active.framed) driveView();
      meshesChanged(active);
      return;
    }
    startScene(gate.withArchive(validated), pending, validated);
  }

  private void startScene(Gate gate, boolean pending, @Nullable Checked validated) {
    end();
    pane.updating(pending);
    pane.notice(null);
    pane.showEmpty("No scene yet", "");
    opening(OpeningStage.EXTENT, 0, 0);
    // Only a ready gate starts a scene, and a ready gate names its snapshot.
    var snapshot = Objects.requireNonNull(gate.snapshot());
    TileStreamer streamer;
    try {
      streamer = streamers.open(site, gate.archive(), snapshot);
    } catch (RuntimeException refused) {
      endLoading(refused.toString(), true);
      return;
    }
    var design = new SceneDesign(pane, streamer, lsp, this::choose);
    var next = new Active(streamer, snapshot, validated, design);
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

  private void useSceneSource(@Nullable TileStreamer streamer) {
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
                var capture = SnapshotExtent.read(scope, from.snapshot);
                var extent =
                    capture.or(() -> SnapshotExtent.extent(SnapshotExtent.readSiteBounds(scope)));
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
          "No area was available for world snapshot "
              + from.snapshot
              + (scope.world() == null ? " or the site." : " or the world."),
          true);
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
          extent.centerX(),
          extent.centerZ(),
          viewBlocks(distance),
          blockPixels(distance),
          walkingEye(),
          cutRegion());
      return;
    }
    var camera = pane.camera();
    now.streamer.view(
        camera.x(),
        camera.z(),
        viewBlocks(camera.distance()),
        blockPixels(camera.distance()),
        walkingEye(),
        cutRegion());
  }

  /// The walking eye's x and z in blocks while the camera walks, and empty while it orbits. World
  /// tiles within reach of it are built with every quad, so a building's lower interiors are drawn.
  /// Walking moves the eye through camera changes, which already call [#driveSoon].
  private Optional<WalkingEye> walkingEye() {
    var eye = pane.walkingEye();
    return eye == null ? Optional.empty() : Optional.of(new WalkingEye(eye[0], eye[2]));
  }

  /// The active 3D cut region, or none. A cut makes the world tiles it opens up full.
  private Optional<CutRegion> cutRegion() {
    return Optional.ofNullable(pane.cutRegion());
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
      for (@Nullable FramingRequest request;
          (request = framingRequested.getAndSet(null)) != null; ) {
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
            // There is a camera only where there is ground to frame.
            double groundHeight = Objects.requireNonNull(best).height();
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
    worldDrawn.run();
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

  private static @Nullable Ground support(TileMesh mesh, SnapshotExtent extent) {
    double nearest = Double.POSITIVE_INFINITY;
    double surface = Double.NEGATIVE_INFINITY;
    var vertices = mesh.vertices();
    int start = vertices.position();
    for (int quad = 0; quad < mesh.quadCount(); quad++) {
      int offset = start + quad * 4 * TileMesh.VERTEX_BYTES;
      // The floor under a tile looks up and spans all of it, so over a hole in the ground it
      // would be the nearest surface and the view would be framed on the bottom of the world.
      if (VertexLayout.isBackstop(vertices, offset)) continue;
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

  private static Optional<Camera> cameraAt(
      Camera base, SnapshotExtent extent, @Nullable Ground ground) {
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

  private void showAssetNotice(boolean ready) {
    var problem = ready ? assets.checkProblem() : null;
    boolean untextured =
        assets.checking() ? active != null && active.archive == null : assets.validated() == null;
    var next =
        new AssetNotice(ready && untextured && problem == null && !assets.hintDismissed(), problem);
    if (next.equals(assetNotice)) return;
    assetNotice = next;
    if (next.hint()) {
      pane.assetHint(true, this::requestArchive, this::requestDismissAssetHint);
    } else if (next.problem() != null) {
      pane.noticeAction(
          "Studio couldn’t check the asset archive.",
          "Choose asset archive…",
          CHOOSE_ARCHIVE,
          this::requestArchive,
          next.problem());
    } else {
      pane.clearNoticeAction(CHOOSE_ARCHIVE);
    }
  }

  public boolean offeringAssets() {
    return assetNotice.hint();
  }

  private void requestDismissAssetHint() {
    if (actions == null) dismissAssetHint();
    else MenuBars.dispatch(actions, "scene.dismiss-asset-hint");
  }

  public void dismissAssetHint() {
    if (closed || !offeringAssets()) return;
    assets.dismissHint();
    showAssetNotice(true);
  }

  private void requestArchive() {
    if (actions != null) MenuBars.dispatch(actions, "scene.choose-assets");
    else chooseArchive();
  }

  public void retry() {
    abandoned = false;
    assets.retry();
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
  public Optional<TileStreamer> streamer() {
    return Optional.ofNullable(active).map(a -> a.streamer);
  }

  /// Ends the streamer with the workspace. Safe to call twice.
  @Override
  public void close() {
    if (closed) return;
    closed = true;
    assets.close();
    showAssetNotice(false);
    pane.outlineSetupNotice(null);
    end();
    archiveListeners.clear();
  }
}
