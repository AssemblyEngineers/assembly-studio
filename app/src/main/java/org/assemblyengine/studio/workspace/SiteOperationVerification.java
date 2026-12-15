package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.OperationFollowThrough.State;

/// Owns the latest completed operation for one open site. Transitions and callbacks run on the
/// event thread. A newer operation takes over the site's single pending record, even if an earlier
/// operation could still be retried.
final class SiteOperationVerification {
  interface Progress {
    CompletableFuture<State> load();

    CompletableFuture<Void> save(State state);
  }

  private final Path site;
  private final OperationFollowThrough followThrough;
  private final Progress progress;
  private final Consumer<State> changed;
  private final Consumer<State> saveFailed;
  private boolean closed;
  private long latestSettlement;

  SiteOperationVerification(
      Path site,
      OperationFollowThrough.Runner runner,
      Progress progress,
      Consumer<State> changed,
      Consumer<State> saveFailed) {
    this.site = site.toAbsolutePath().normalize();
    this.followThrough = new OperationFollowThrough(runner, () -> !closed, this::advanced);
    this.progress = progress;
    this.changed = changed;
    this.saveFailed = saveFailed;
  }

  State state() {
    return followThrough.state();
  }

  String unavailableReason() {
    return followThrough.unavailableReason();
  }

  boolean isCurrent(State expected) {
    return !closed && state() == expected;
  }

  /// Only verified completions advance the order. A later refusal leaves the last completed
  /// operation available to check even if its notification has not arrived yet.
  void completed(Operation operation, boolean refresh, long settlement) {
    if (closed || settlement <= latestSettlement || !site.equals(operation.site())) return;
    latestSettlement = settlement;
    followThrough.completed(operation, refresh);
  }

  /// Confirmation can run a nested event loop. It grants permission only for the state shown.
  void resume(State reviewed) {
    if (isCurrent(reviewed)) followThrough.resume();
  }

  /// Loads progress without starting a read or letting an earlier session displace current work.
  void restorePending() {
    if (closed || progress == null) return;
    progress
        .load()
        .thenAcceptAsync(
            saved -> {
              if (saved != null && isCurrent(null) && site.equals(saved.operation().site()))
                followThrough.restore(saved);
            },
            SwingUtilities::invokeLater);
  }

  private void advanced(State state) {
    if (progress != null)
      progress
          .save(state)
          .whenCompleteAsync(
              (ignored, failure) -> {
                if (failure != null && isCurrent(state)) saveFailed.accept(state);
              },
              SwingUtilities::invokeLater);
    changed.accept(state);
  }

  /// Already queued writes still belong to this site. Closing retires callbacks, not those writes.
  void close() {
    closed = true;
  }
}
