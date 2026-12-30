package org.assemblyengine.studio.workspace.worldchange;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// Owns the latest completed operation for one open site. Transitions and callbacks run on the
/// event thread. A newer operation takes over the site's single pending record, even if an earlier
/// operation could still be retried.
public final class SiteOperationVerification {
  interface Progress {
    /// Null means the record is absent. An unreadable record fails the load.
    CompletableFuture<@Nullable State> load();

    CompletableFuture<Void> save(State state);
  }

  /// The identity binds close approval to one revision and one attempt to save it. A terminal state
  /// also has a checkpoint because removing the previous record can fail.
  public static final class Checkpoint {
    private final State state;
    private final CompletableFuture<Void> completion;

    private Checkpoint(State state, CompletableFuture<Void> completion) {
      this.state = state;
      this.completion = completion;
    }

    public State state() {
      return state;
    }

    public boolean sameRevision(@Nullable Checkpoint other) {
      return other != null && state == other.state;
    }

    public boolean pending() {
      return !completion.isDone();
    }

    public boolean failed() {
      return completion.isCompletedExceptionally();
    }

    public boolean saved() {
      return completion.isDone() && !failed();
    }

    public void whenFinished(Runnable ready) {
      completion.whenCompleteAsync((ignored, failure) -> ready.run(), SwingUtilities::invokeLater);
    }
  }

  private final Path site;
  private final OperationFollowThrough followThrough;
  private final @Nullable Progress progress;
  private final Consumer<State> changed;
  private final Consumer<Checkpoint> saveNotice;
  private final Runnable reportUnreadable;
  private @Nullable Checkpoint checkpoint;
  private boolean unreadable;
  private boolean closed;
  private long latestSettlement;

  public SiteOperationVerification(
      Path site,
      OperationFollowThrough.Runner runner,
      @Nullable Progress progress,
      Consumer<State> changed,
      Consumer<Checkpoint> saveNotice,
      Runnable reportUnreadable) {
    this.site = site.toAbsolutePath().normalize();
    this.followThrough = new OperationFollowThrough(runner, () -> !closed, this::advanced);
    this.progress = progress;
    this.changed = changed;
    this.saveNotice = saveNotice;
    this.reportUnreadable = reportUnreadable;
  }

  @Nullable State state() {
    return followThrough.state();
  }

  /// A snapshot held for its block list is unavailable to automatic input discovery.
  public @Nullable String stagedSnapshot() {
    var current = state();
    return current != null && current.waitingForRegistry() ? current.snapshot() : null;
  }

  public @Nullable Checkpoint checkpoint() {
    return checkpoint;
  }

  @Nullable String unavailableReason() {
    if (!closed && unreadable) return "Studio couldn’t read saved verification progress.";
    return followThrough.unavailableReason();
  }

  public boolean isCurrent(@Nullable State expected) {
    return !closed && state() == expected;
  }

  /// Restored progress has no settlement from this session, even if its operation is identical.
  boolean ownsSettlement(Path runSite, long settlement) {
    return !closed && settlement > 0 && settlement == latestSettlement && site.equals(runSite);
  }

  /// Only verified completions advance the order. A later refusal leaves the last completed
  /// operation available to check even if its notification has not arrived yet.
  public void completed(Operation operation, boolean refresh, long settlement) {
    if (closed || settlement <= latestSettlement || !site.equals(operation.site())) return;
    latestSettlement = settlement;
    followThrough.completed(operation, refresh);
  }

  /// Confirmation can run a nested event loop. It grants permission only for the state shown.
  void resume(State reviewed) {
    if (isCurrent(reviewed)) followThrough.resume();
  }

  /// Completes after restored progress has been published on the event thread. Startup can then
  /// distinguish a staged snapshot from a saved input without reading the record again.
  public CompletableFuture<Void> restorePending() {
    if (closed || progress == null) return CompletableFuture.completedFuture(null);
    return progress
        .load()
        .handleAsync(
            (saved, failure) -> {
              if (isCurrent(null)) restoreLoaded(saved, failure);
              return null;
            },
            SwingUtilities::invokeLater);
  }

  /// A saved operation must never displace work that this window has already accepted.
  private void restoreLoaded(@Nullable State saved, @Nullable Throwable failure) {
    if (failure != null) {
      unreadable = true;
      reportUnreadable.run();
    } else if (saved != null && site.equals(saved.operation().site())) {
      followThrough.restore(saved);
    }
  }

  private void advanced(State state) {
    unreadable = false;
    if (progress != null) saveCheckpoint(state, false);
    changed.accept(state);
  }

  /// Saves the same frozen state without resuming a read, check or comparison.
  public @Nullable Checkpoint retrySave(@Nullable Checkpoint failed) {
    if (closed || failed == null || checkpoint != failed || !failed.failed()) return null;
    return saveCheckpoint(failed.state(), true);
  }

  /// Admission can observe a failed write before its status notification reaches the event queue.
  public boolean showSaveFailure() {
    var current = checkpoint;
    if (closed || current == null || !current.failed()) return false;
    saveNotice.accept(current);
    return true;
  }

  private Checkpoint saveCheckpoint(State state, boolean retry) {
    var store = Objects.requireNonNull(progress); // A checkpoint is made only where there is one.
    var attempt = new Checkpoint(state, store.save(state));
    checkpoint = attempt;
    // Initial success needs no message. A retry also clears the previous failure on success.
    attempt.whenFinished(() -> {
      if (!closed && checkpoint == attempt && (retry || attempt.failed()))
        saveNotice.accept(attempt);
    });
    return attempt;
  }

  /// Already queued writes still belong to this site. Closing retires callbacks, not those writes.
  public void close() {
    closed = true;
  }
}
