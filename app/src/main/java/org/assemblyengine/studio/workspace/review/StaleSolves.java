package org.assemblyengine.studio.workspace.review;

import org.assemblyengine.studio.cli.Invocation;
import org.jspecify.annotations.Nullable;

/// Solve everything out of date, as the window's solve commands start and stop it: Review runs the
/// command and holds the review set it opens. Every method runs on the event thread.
public interface StaleSolves {
  /// Why Solve everything out of date cannot run now, or null when it can.
  @Nullable String solveOutOfDateReason(boolean engineReady);

  /// Runs `ae solve --stale` and opens its review set.
  void solveOutOfDate(@Nullable Invocation invocation);

  /// Whether a solve of everything out of date is running, which Cancel solve stops.
  boolean staleSolveRunning();

  /// Stops a running solve of everything out of date, from Cancel solve.
  void cancelStaleSolve();
}
