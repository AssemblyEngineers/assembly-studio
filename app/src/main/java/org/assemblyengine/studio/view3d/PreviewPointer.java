package org.assemblyengine.studio.view3d;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.view3d.View3dPane.Pointed;
import org.assemblyengine.studio.view3d.View3dPane.PointerPick;
import org.jspecify.annotations.Nullable;

/// Owns pointing in the preview from rest and pick through display, copy and zoom.
///
/// The event thread owns the pointer and all results. It captures a pick for one pixel and
/// projection; the serial worker searches only the captured input. Cancellation saves work, and
/// delivery must still prove the request is current. A scene publication can arrive on either
/// thread, so its revision also guards results already queued for delivery.
///
/// A live reading is tied to the view under the pointer. Copy position is history: leaving the
/// view, moving the camera or missing a cell keeps it. A new approximate reading replaces an exact
/// one. A source or cut change retires the matching copy history. A mode change clears the live
/// reading, and comparison clears both because it replaces the entire preview.
final class PreviewPointer implements AutoCloseable {
  private static final int REST_MILLIS = 80;
  // The same tolerance that distinguishes a click from a drag.
  static final int TRAVEL_PIXELS = 4;

  record Pixel(int x, int y) {
    boolean near(Pixel other) {
      return Math.abs(x - other.x) <= TRAVEL_PIXELS && Math.abs(y - other.y) <= TRAVEL_PIXELS;
    }

    boolean inside(SceneProjection view) {
      return view.area().contains(x, y);
    }
  }

  record SlicePoint(Pointed cell, String coordinates) {}

  /// The ray's entry depth into the drawn cell's bounds. This can also use the proxy cell of a far
  /// skin, whose reported column has no copyable level.
  record ZoomAnchor(Pixel pixel, SceneProjection view, double depth) {}

  private record SceneHit(Pixel pixel, Pointed cell) {}

  private record CopyPosition(ViewMode mode, Pointed cell) {}

  private record Request(
      Pixel pixel, SceneProjection view, Ray ray, long revision, AtomicBoolean cancelled) {
    Request(Pixel pixel, SceneProjection view, long revision) {
      this(
          pixel,
          view,
          SceneProjection.rayAt(view.camera(), view.width(), view.height(), pixel.x(), pixel.y()),
          revision,
          new AtomicBoolean());
    }
  }

  private final Supplier<SceneProjection> projection;
  private final Runnable readoutChanged;
  private final AtomicLong publication = new AtomicLong();
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "studio-pointer-pick");
        thread.setDaemon(true);
        return thread;
      });
  private final Timer rest = new Timer(REST_MILLIS, event -> pick(worker));

  private long observedPublication;
  private @Nullable Function<Ray, Optional<PointerPick>> sceneCells;
  private ViewMode mode = ViewMode.SCENE;
  private boolean comparing;
  private boolean closed;
  private @Nullable Pixel scenePixel;
  private @Nullable Request pending;
  private @Nullable SceneHit sceneHit;
  private @Nullable ZoomAnchor anchor;
  private @Nullable SlicePoint sliceHit;
  private @Nullable CopyPosition copy;

  PreviewPointer(Supplier<SceneProjection> projection, Runnable readoutChanged) {
    this.projection = projection;
    this.readoutChanged = readoutChanged;
    rest.setRepeats(false);
  }

  void sceneCells(Function<Ray, Optional<PointerPick>> atRay) {
    sceneCells = atRay;
  }

  /// A readback can arrive after the pointer's rest timer. Retry the tracked pixel while preserving
  /// any zoom anchor carried by the camera gesture.
  void sceneFrameReady() {
    if (sceneActive() && scenePixel != null && pending == null && !rest.isRunning()) rest.start();
  }

  @Nullable Pointed shown() {
    if (mode == ViewMode.SCENE) return sceneHit == null ? null : sceneHit.cell();
    return sliceHit == null ? null : sliceHit.cell();
  }

  String sliceCoordinates() {
    return sliceHit == null ? "" : sliceHit.coordinates();
  }

  @Nullable Pointed lastPointed() {
    return copy == null ? null : copy.cell();
  }

  boolean moved(Pixel pixel) {
    if (!sceneActive()) return false;
    if (!pixel.inside(projection.get())) return leftScene();
    boolean expired = sceneHit != null && !pixel.near(sceneHit.pixel());
    if (expired) sceneHit = null;
    if (anchor != null && !pixel.near(anchor.pixel())) anchor = null;
    scenePixel = pixel;
    cancelPick();
    rest.restart();
    return expired;
  }

  boolean leftScene() {
    scenePixel = null;
    return resetScene(null);
  }

  void modeChanged(ViewMode next) {
    mode = next;
    leftScene();
    sliceHit = null;
  }

  void comparisonChanged(boolean shown) {
    comparing = shown;
    leftScene();
    sliceHit = null;
    if (shown) copy = null;
  }

  void slicePointed(@Nullable SlicePoint next) {
    if (closed || comparing || !isSlice(mode)) return;
    sliceHit = next;
    if (next != null) copy = new CopyPosition(mode, next.cell());
  }

  void sliceViewChanged(int layer, int section) {
    sliceHit = null;
    if (copy == null) return;
    var cell = copy.cell().cell();
    if ((copy.mode() == ViewMode.PLAN && cell.y() != layer)
        || (copy.mode() == ViewMode.ELEVATION && cell.z() != section)) copy = null;
  }

  void slicePanned() {
    sliceHit = null;
  }

  void sliceSourceChanged() {
    sliceHit = null;
    if (copy != null && isSlice(copy.mode())) copy = null;
  }

  private static boolean isSlice(ViewMode view) {
    return view == ViewMode.PLAN || view == ViewMode.ELEVATION;
  }

  void sceneInputsChanged() {
    if (copy != null && copy.mode() == ViewMode.SCENE) copy = null;
    resetScene(null);
  }

  /// A new publication may change what the ray reaches without a mouse or camera event. The pane
  /// coalesces those notifications on the event thread; a pick can notice the change sooner.
  void scenePublished() {
    publication.incrementAndGet();
  }

  boolean refreshPublication() {
    long current = publication.get();
    if (observedPublication == current) return false;
    observedPublication = current;
    return resetScene(null);
  }

  void viewportChanged() {
    resetScene(null);
    sliceHit = null;
  }

  boolean clipChanged() {
    return scenePixel != null && !scenePixel.inside(projection.get()) && leftScene();
  }

  /// How far across the view the pointer is, as a share of its width from the left.
  double across() {
    return scenePixel == null ? 0 : (double) scenePixel.x() / projection.get().width();
  }

  @Nullable ZoomAnchor zoomAnchorAt(Pixel pixel) {
    if (anchor == null || !sceneActive() || publication.get() != observedPublication) return null;
    var view = projection.get();
    return pixel.near(anchor.pixel()) && pixel.inside(view) && sameProjection(anchor.view(), view)
        ? anchor
        : null;
  }

  /// Only the zoom that consumed the current anchor can carry it into the new camera. Applying this
  /// before notifying camera listeners prevents a listener's invalidation from being undone.
  void cameraMoved(@Nullable ZoomAnchor used) {
    @Nullable ZoomAnchor carried = null;
    if (used != null && used == anchor && observedPublication == publication.get()) {
      var view = projection.get();
      if (sameDimensions(used.view(), view) && used.pixel().inside(view))
        carried = new ZoomAnchor(used.pixel(), view, view.camera().distance());
    }
    resetScene(carried);
  }

  private boolean resetScene(@Nullable ZoomAnchor nextAnchor) {
    cancelPick();
    boolean expired = sceneHit != null;
    sceneHit = null;
    anchor = nextAnchor;
    // A miss leaves the pixel tracked, so camera and scene changes still get another look.
    if (sceneActive() && scenePixel != null && scenePixel.inside(projection.get())) rest.restart();
    else {
      scenePixel = null;
      anchor = null;
      rest.stop();
    }
    return expired;
  }

  private boolean sceneActive() {
    return !closed && !comparing && mode == ViewMode.SCENE;
  }

  void restNow() {
    pick(Runnable::run);
  }

  /// Reads what the pointer would read at `pixel`, without moving its own reading. The answer
  /// arrives on the event thread.
  void read(Pixel pixel, Consumer<Optional<Pointed>> answer) {
    if (!sceneActive() || sceneCells == null || !pixel.inside(projection.get())) return;
    var request = new Request(pixel, projection.get(), publication.get());
    var search = sceneCells.apply(request.ray()).orElse(null);
    if (search == null) return;
    worker.execute(() -> {
      var found = search.find(() -> false);
      SwingUtilities.invokeLater(() -> {
        if (sceneActive()) answer.accept(found);
      });
    });
  }

  private void pick(Executor executor) {
    boolean expired = refreshPublication();
    rest.stop();
    var request = beginPick();
    if (expired) readoutChanged.run();
    if (request == null || isCancelled(request)) return;
    // A request is made only with a source, and closing cancels it.
    var search = Objects.requireNonNull(sceneCells).apply(request.ray()).orElse(null);
    if (search == null) {
      // An incompatible frame defers the query. It does not miss the cell or retire a zoom anchor.
      if (request == pending) pending = null;
      return;
    }
    // Capturing a search can call back into the pane, including closing it.
    if (!isCancelled(request)) executor.execute(() -> search(request, search));
  }

  private @Nullable Request beginPick() {
    if (!sceneActive() || scenePixel == null || sceneCells == null) return null;
    var view = projection.get();
    if (!scenePixel.inside(view)) {
      if (leftScene()) readoutChanged.run();
      return null;
    }
    cancelPick();
    pending = new Request(scenePixel, view, observedPublication);
    return pending;
  }

  private void search(Request request, PointerPick search) {
    if (isCancelled(request)) return;
    var found = search.find(() -> isCancelled(request));
    if (isCancelled(request)) return;
    if (SwingUtilities.isEventDispatchThread()) deliver(request, found);
    else SwingUtilities.invokeLater(() -> deliver(request, found));
  }

  private boolean isCancelled(Request request) {
    return request.cancelled().get() || publication.get() != request.revision();
  }

  private void deliver(Request request, Optional<Pointed> found) {
    if (request != pending || isCancelled(request)) return;
    var current = projection.get();
    // Swing can lay out the pane before dispatching its resize event. Check the live projection
    // and clip before accepting a result, and use the original ray to compute its anchor.
    if (!sameProjection(request.view(), current) || !request.pixel().inside(current)) {
      if (resetScene(null)) readoutChanged.run();
      return;
    }
    var cell = found.filter(hit -> hit.cell() != null).orElse(null);
    var nextAnchor = cell == null ? null : anchorAt(request, cell);
    // A background publication can arrive while the event thread evaluates the answer.
    if (isCancelled(request)) return;
    pending = null;
    sceneHit = cell == null ? null : new SceneHit(request.pixel(), cell);
    anchor = nextAnchor;
    if (cell != null) copy = new CopyPosition(ViewMode.SCENE, cell);
    readoutChanged.run();
  }

  private static boolean sameProjection(SceneProjection first, SceneProjection second) {
    return sameDimensions(first, second) && first.camera().equals(second.camera());
  }

  private static boolean sameDimensions(SceneProjection first, SceneProjection second) {
    return first.width() == second.width() && first.height() == second.height();
  }

  private static @Nullable ZoomAnchor anchorAt(Request request, Pointed found) {
    // Zooming puts the camera's target at the anchor's depth, and nearby see-through is a sphere
    // about the target. At the depth of a cell seen through the ground, the sphere would leave the
    // ground over it and hide the cell, and the camera would end up under the ground.
    var cell = found.solid();
    if (cell == null) return null;
    // Camera rays advance one unit along the view for each unit along the ray.
    double depth = WorldCellPick.distance(request.ray(), cell.x(), cell.y(), cell.z());
    return depth > 0 && Double.isFinite(depth)
        ? new ZoomAnchor(request.pixel(), request.view(), depth)
        : null;
  }

  private void cancelPick() {
    if (pending == null) return;
    pending.cancelled().set(true);
    pending = null;
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    leftScene();
    sliceHit = null;
    copy = null;
    sceneCells = null;
    worker.shutdownNow();
  }
}
