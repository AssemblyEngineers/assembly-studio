package org.assemblyengine.studio.tools;

import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.Timer;
import org.assemblyengine.studio.api.Contributions.Footprint;
import org.assemblyengine.studio.api.Contributions.ReachableLevels;
import org.jspecify.annotations.Nullable;

/// One drawing's active level query. The provider may return an answer immediately or warm a
/// background calculation. A late answer can refine the next pick, but cannot repeat a submission.
final class LevelRangeCheck {
  private static final long TIMEOUT_NANOS = 2_000_000_000L;

  private final Timer retry = new Timer(80, event -> poll());
  private final Consumer<Optional<ReachableLevels>> completed;
  private @Nullable Query current;
  private long deadline;
  private boolean expired;

  private record Query(ToolSession.LevelReach source, Optional<Footprint> footprint) {}

  LevelRangeCheck(Consumer<Optional<ReachableLevels>> completed) {
    this.completed = completed;
  }

  void begin(ToolSession.@Nullable LevelReach reach, Optional<Footprint> corners) {
    clear();
    if (reach == null) return;
    current = new Query(reach, corners);
    refresh();
  }

  void refresh() {
    var query = current;
    if (query == null || checking()) return;
    // An unchecked answer can settle one binding. A later binding can start asynchronous work.
    var answer = range();
    if (current != query) return;
    expired = false;
    if (answer.isEmpty()) awaitAnswer();
  }

  Optional<ReachableLevels> range() {
    var query = current;
    if (query == null) return Optional.empty();
    var answer = query.source().of(query.footprint());
    return current == query ? answer : Optional.empty();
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
    if (current == null || expired) return false;
    if (!checking()) awaitAnswer();
    return true;
  }

  private void awaitAnswer() {
    deadline = System.nanoTime() + TIMEOUT_NANOS;
    retry.start();
  }

  private void poll() {
    if (!checking()) return;
    var query = current;
    var answer = range();
    // A provider can publish changes synchronously and retire this query during its call.
    if (current != query) return;
    if (answer.isEmpty() && System.nanoTime() - deadline < 0) return;
    retry.stop();
    expired = answer.isEmpty();
    completed.accept(answer);
  }

  void clear() {
    retry.stop();
    expired = false;
    var previous = current;
    current = null;
    if (previous != null) previous.source().cancel(previous.footprint());
  }
}
