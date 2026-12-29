package org.assemblyengine.studio.lsp;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

/// Whether a design check is still running, counted by the `ae/elements` queries that read its
/// results.
///
/// A check runs while the latest query is unsettled. The engine answers the queries a stopped
/// process held before it announces the stop, so a query refused by a stop is held, still counted
/// as running, until the announcement says whether the check really ended. A time limit is the
/// exception, and so is a query older than the latest announcement, which came after it against the
/// engine's order.
///
/// The counters are atomics because [#unsettled], [#elementsRevision] and [#designCheckRevision]
/// are read without a lock. Everything else is used under the server's lock.
final class CheckProgress {
  /// One `ae/elements` query: its connection, its place in the sequence and the open versions it
  /// was asked for.
  record RefreshStamp(long generation, long sequence, Map<String, Integer> versions) {}

  private final AtomicLong refreshSequence = new AtomicLong();
  private final AtomicLong designCheckSequence = new AtomicLong();
  private final AtomicLong settledRefresh = new AtomicLong();
  // The query a stop refused that waits for the stop's announcement.
  private @Nullable RefreshStamp held;
  // The refresh sequence when the latest stop was announced.
  private long announcedThrough;
  // The compile whose elements were last asked for again after its process ended between checks.
  private long rereadCompile = -1;

  /// Counts a new design check, which a source, file or input change begins.
  void newCheck() {
    designCheckSequence.incrementAndGet();
  }

  /// Stamps the next query, for the connection `epoch` and the open `versions`.
  RefreshStamp next(long epoch, Map<String, Integer> versions) {
    return new RefreshStamp(epoch, refreshSequence.incrementAndGet(), versions);
  }

  /// Whether `stamp` is the latest query.
  boolean latest(RefreshStamp stamp) {
    return stamp.sequence() == refreshSequence.get();
  }

  /// Records that `stamp` has its answer.
  void settle(RefreshStamp stamp) {
    settledRefresh.accumulateAndGet(stamp.sequence(), Math::max);
  }

  /// Whether a query later than every settled one is still out.
  boolean unsettled() {
    return settledRefresh.get() < refreshSequence.get();
  }

  /// Holds `stamp`, refused by `stop`, for the stop's announcement, and says whether it did.
  boolean hold(RefreshStamp stamp, CompileStop stop) {
    if (stop == CompileStop.TIME_LIMIT || stamp.sequence() <= announcedThrough) return false;
    held = stamp;
    return true;
  }

  /// A stop was announced: returns the query it held, if any, and stops holding it.
  @Nullable RefreshStamp announce() {
    var refused = held;
    held = null;
    announcedThrough = refreshSequence.get();
    return refused;
  }

  /// Whether a query a stop refused between checks is asked once more for the published `compile`.
  /// It is, once for each published compile.
  boolean askAgain(long compile) {
    if (compile == rereadCompile) return false;
    rereadCompile = compile;
    return true;
  }

  /// A new connection holds nothing for an announcement of the old one.
  void reconnected() {
    held = null;
  }

  long elementsRevision() {
    return refreshSequence.get();
  }

  long designCheckRevision() {
    return designCheckSequence.get();
  }
}
