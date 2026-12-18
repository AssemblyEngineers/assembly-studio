package org.assemblyengine.studio.lsp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/// How many times an initialized engine may stop before Studio stops starting it again: fewer than
/// [#LIMIT] crashes inside [#WINDOW].
///
/// Not thread-safe. The server uses it only under its own lock.
final class CrashBudget {
  static final int LIMIT = 3;
  static final Duration WINDOW = Duration.ofSeconds(60);

  private final Clock clock;
  private final Deque<Instant> crashes = new ArrayDeque<>();

  CrashBudget(Clock clock) {
    this.clock = clock;
  }

  /// Dates a crash and says whether the service may be started again.
  boolean mayRetry() {
    var now = clock.instant();
    while (!crashes.isEmpty() && !crashes.peekFirst().plus(WINDOW).isAfter(now))
      crashes.removeFirst();
    crashes.addLast(now);
    return crashes.size() < LIMIT;
  }

  /// Forgets every crash, as a restart the maintainer asks for does.
  void clear() {
    crashes.clear();
  }
}
