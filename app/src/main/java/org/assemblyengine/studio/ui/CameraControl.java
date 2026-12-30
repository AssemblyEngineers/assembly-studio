package org.assemblyengine.studio.ui;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.UnaryOperator;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.artifacts.RenderArchiveGuard;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.jspecify.annotations.Nullable;

/// The state behind the render panel's camera moves: which camera is wanted, whether the site's
/// asset archive is the one the render used, and the queue of runs.
///
/// A move edits the integers of the wanted camera and asks for one render. Studio does no pose
/// math. A move that lands on the default camera is a reset instead, because a default run would
/// render over the view's default images, which this feature never touches.
///
/// All methods run on the event thread.
final class CameraControl {
  static final String NEEDS_RENDER =
      "Render this view again with the current asset archive before moving the camera.";
  static final String NO_RENDER = "Select a rendered image to move its camera.";
  static final String NO_RUNNER = "Open a site with an engine to move the camera.";

  /// What the panel shows and keeps for the control.
  interface Host {
    /// The selected plan, or null.
    @Nullable String plan();

    /// The selected rendered entry of the view and image, in either slot, or null.
    RenderInspection.@Nullable Rendered selected();

    /// The camera of the view and image's moved entry, or null when it has none.
    @Nullable Camera recorded();

    /// The queue or the archive check changed what the controls may do.
    void changed();

    /// A run drew `camera`. The panel reloads its index and shows the moved image.
    void drawn(Camera camera, CameraRunner.Result result);

    /// A run did not draw. The panel keeps its image and says why.
    void failed(CameraRunner.Result result);

    /// A move would not change the camera, because it is at the end of its range.
    void limitReached();

    /// A move changed the camera, or it was reset, so a note about a limit no longer holds.
    void limitCleared();

    /// The camera went back to the default. The panel shows the default image.
    void showDefault();
  }

  private enum Archive {
    UNCHECKED,
    CHECKING,
    SAME,
    DIFFERENT,
    UNREADABLE
  }

  private final Host host;
  private final CameraQueue queue = new CameraQueue(this::start);
  private final RenderArchiveGuard guard = new RenderArchiveGuard();
  private @Nullable CameraRunner runner;
  private @Nullable Camera wanted;
  private @Nullable SwingWorker<?, ?> running;
  private @Nullable SwingWorker<?, ?> checking;
  private Archive archive = Archive.UNCHECKED;
  private @Nullable String checkedFor;
  private @Nullable Path archivePath;

  CameraControl(Host host) {
    this.host = Objects.requireNonNull(host);
  }

  void runner(@Nullable CameraRunner next) {
    runner = next;
    forget();
    host.changed();
  }

  boolean available() {
    return runner != null;
  }

  /// Whether a render of a moved camera is running or waiting.
  boolean busy() {
    return queue.busy();
  }

  /// The camera that the next move edits: the newest one asked for, else the recorded one, else the
  /// default.
  Camera current() {
    if (wanted != null) return wanted;
    var recorded = host.recorded();
    return recorded != null ? recorded : Camera.DEFAULT;
  }

  /// Why a move cannot run now, or null when it can.
  @Nullable String unavailable() {
    if (runner == null) return NO_RUNNER;
    var reason = runner.unavailable();
    if (reason != null) return reason;
    if (host.selected() == null) return NO_RENDER;
    return switch (archive) {
      case UNCHECKED, CHECKING -> "Checking the asset archive…";
      case DIFFERENT -> NEEDS_RENDER;
      case UNREADABLE -> "Studio couldn’t read the asset archive. " + NEEDS_RENDER;
      case SAME -> null;
    };
  }

  /// Applies one move to the wanted camera and asks for the render.
  void move(UnaryOperator<Camera> edit) {
    // The archive may have been replaced since the selection settled. A changed one is compared
    // again, and the move waits for the answer.
    checkArchive();
    if (unavailable() != null) return;
    var next = edit.apply(current());
    // At a limit the edit changes nothing, and a render would only draw the same picture again.
    if (next.equals(current())) {
      host.limitReached();
      return;
    }
    host.limitCleared();
    wanted = next;
    if (next.isDefault()) {
      cancelRuns();
      host.showDefault();
      host.changed();
      return;
    }
    queue.request(next);
    host.changed();
  }

  /// Goes back to the default image without running anything.
  void reset() {
    cancelRuns();
    host.limitCleared();
    wanted = Camera.DEFAULT;
    host.showDefault();
    host.changed();
  }

  /// The selection changed: drop the runs and the wanted camera, which belonged to the old one.
  void selectionChanged() {
    cancelRuns();
    wanted = null;
    host.changed();
  }

  /// The settled selection has a rendered entry. Compares the archive on a worker the first time,
  /// and again only when the entry or the archive changed.
  void checkArchive() {
    var entry = host.selected();
    if (runner == null || entry == null) return;
    var path = runner.archive();
    // The file's identity is part of the key, so an archive replaced at the same path is compared
    // again.
    String key =
        host.plan()
            + " "
            + entry.provenance().assets()
            + " "
            + path
            + " "
            + RenderArchiveGuard.identity(path);
    if (key.equals(checkedFor)) return;
    checkedFor = key;
    archivePath = path;
    if (checking != null) checking.cancel(true);
    if (path == null) {
      archive = Archive.DIFFERENT;
      host.changed();
      return;
    }
    archive = Archive.CHECKING;
    String recorded = entry.provenance().assets();
    var worker =
        new SwingWorker<RenderArchiveGuard.Match, Void>() {
          @Override
          protected RenderArchiveGuard.Match doInBackground() {
            return guard.compare(path, recorded);
          }

          @Override
          protected void done() {
            if (checking != this || isCancelled()) return;
            checking = null;
            try {
              archive =
                  switch (get()) {
                    case SAME -> Archive.SAME;
                    case DIFFERENT -> Archive.DIFFERENT;
                    case UNREADABLE -> Archive.UNREADABLE;
                  };
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return;
            } catch (ExecutionException | CancellationException e) {
              archive = Archive.UNREADABLE;
            }
            host.changed();
          }
        };
    checking = worker;
    worker.execute();
    host.changed();
  }

  /// Stops every run and forgets the archive answer, as when the panel closes.
  void close() {
    cancelRuns();
    forget();
  }

  private void forget() {
    if (checking != null) checking.cancel(true);
    checking = null;
    archive = Archive.UNCHECKED;
    checkedFor = null;
    archivePath = null;
  }

  private void cancelRuns() {
    boolean wasBusy = queue.busy();
    queue.cancel();
    if (running != null) running.cancel(true);
    running = null;
    if (wasBusy && runner != null) runner.cancel();
  }

  private void start(Camera camera, long ticket) {
    var entry = host.selected();
    String plan = host.plan();
    var path = archivePath;
    var worker =
        new SwingWorker<CameraRunner.Result, Void>() {
          @Override
          protected CameraRunner.Result doInBackground() {
            // A move is only asked for with a runner and a render selected, and a new selection
            // empties the queue.
            var shown = Objects.requireNonNull(entry);
            return Objects.requireNonNull(runner)
                .run(plan, shown.view(), shown.image(), path, camera);
          }

          @Override
          protected void done() {
            if (running != this) return;
            running = null;
            CameraRunner.Result result;
            try {
              result = get();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              queue.finished(ticket, false);
              return;
            } catch (ExecutionException | CancellationException e) {
              result =
                  new CameraRunner.Result(
                      false, "The render did not finish: " + e.getCause(), "", "");
            }
            finish(ticket, camera, result);
          }
        };
    running = worker;
    worker.execute();
  }

  private void finish(long ticket, Camera camera, CameraRunner.Result result) {
    // A result that comes after the selection changed belongs to the old selection.
    if (!queue.finished(ticket, result.rendered())) return;
    if (result.rendered()) host.drawn(camera, result);
    else {
      // The picture still shows the last camera that drew, so the next move starts from it.
      wanted = null;
      // A refusal may come from an archive that changed during the run: compare it again.
      checkArchive();
      host.failed(result);
    }
    host.changed();
  }
}
