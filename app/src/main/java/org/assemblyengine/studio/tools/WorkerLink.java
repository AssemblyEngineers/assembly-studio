package org.assemblyengine.studio.tools;

import org.jspecify.annotations.Nullable;

/// What a tool session holds of the engine connection, apart from the drawing it serves.
///
/// Worker ids, the live worker and the cancellation guard belong to one connection and die with it.
/// The drawing is kept by the session and outlives them, so a restart replaces this link's worker
/// and the drawing opens a fresh one.
final class WorkerLink {
  private long generation;
  private long lifetime;
  private @Nullable LiveToolSession live;
  // The connection the host last reported, and whether the channel has ever reported a change.
  private long reported;
  private boolean reportedAny;

  WorkerLink(long generation) {
    this.generation = reported = generation;
  }

  /// The connection ids opened through this link belong to.
  long generation() {
    return generation;
  }

  /// Counts host disconnects. A cancel is sent only while it still matches the lifetime the id was
  /// opened in, so it cannot reach a replacement that hands out the same ids.
  long lifetime() {
    return lifetime;
  }

  @Nullable LiveToolSession live() {
    return live;
  }

  void adopt(LiveToolSession worker) {
    live = worker;
  }

  /// Drops the worker's local state. Only its cancellation may still use the retired id.
  @Nullable LiveToolSession retire() {
    var retired = live;
    live = null;
    if (retired != null) retired.retire();
    return retired;
  }

  /// A draft that kept its points reopens on the connection there is now.
  void rebind(long current) {
    generation = current;
  }

  /// A host disconnect invalidates ids even when the channel keeps a constant generation.
  void invalidate() {
    lifetime++;
  }

  /// Records the connection the host reports and says whether it cannot tell connections apart, so
  /// that every worker operation must end.
  boolean noteReport(long current) {
    if (current != reported) {
      reported = current;
      reportedAny = true;
    }
    return !reportedAny;
  }
}
