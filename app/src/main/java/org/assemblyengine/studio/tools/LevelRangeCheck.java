package org.assemblyengine.studio.tools;

import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.Timer;
import org.assemblyengine.studio.api.Contributions.Footprint;
import org.assemblyengine.studio.api.Contributions.ReachableLevels;

/// One drawing's active level query. The provider may return an answer immediately or warm a
/// background calculation. A late answer can refine the next pick, but cannot repeat a submission.
final class LevelRangeCheck {
  private static final long TIMEOUT_NANOS = 2_000_000_000L;

  private final Timer retry = new Timer(80, event -> poll());
  private final Consumer<Optional<ReachableLevels>> completed;
  private ToolSession.LevelReach source;
  private Optional<Footprint> footprint = Optional.empty();
  private long deadline;
  private boolean expired;

  LevelRangeCheck(Consumer<Optional<ReachableLevels>> completed) {
    this.completed = completed;
  }

  void begin(ToolSession.LevelReach reach, Optional<Footprint> corners) {
    clear();
    source = reach;
    footprint = corners;
    if (reach != null && range().isEmpty()) awaitAnswer();
  }

  Optional<ReachableLevels> range() {
    return source == null ? Optional.empty() : source.of(footprint);
  }

  boolean checking() {
    return retry.isRunning();
  }

  boolean timedOut() {
    return expired;
  }

  /// A later query may see a changed site binding even with the same footprint.
  boolean shouldWait(Optional<ReachableLevels> answer) {
    if (answer.isPresent()) {
      retry.stop();
      expired = false;
      return false;
    }
    if (source == null || expired) return false;
    if (!checking()) awaitAnswer();
    return true;
  }

  private void awaitAnswer() {
    deadline = System.nanoTime() + TIMEOUT_NANOS;
    retry.start();
  }

  private void poll() {
    if (!checking()) return;
    var answer = range();
    if (answer.isEmpty() && System.nanoTime() - deadline < 0) return;
    retry.stop();
    expired = answer.isEmpty();
    completed.accept(answer);
  }

  void clear() {
    retry.stop();
    expired = false;
    var previous = source;
    var corners = footprint;
    source = null;
    footprint = Optional.empty();
    if (previous != null) previous.cancel(corners);
  }
}
