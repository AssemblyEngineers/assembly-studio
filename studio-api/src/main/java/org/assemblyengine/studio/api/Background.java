package org.assemblyengine.studio.api;

import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// Context-owned background execution. Work runs off the EDT; exactly one success or failure
/// callback returns to the EDT unless the task or context has closed. Close requests interruption,
/// releases callbacks and suppresses late results. Work must cooperate with interruption and must
/// not touch Swing. Failures must remain failures, never synthetic successful results.
public interface Background {
  /// Schedules work from the event dispatch thread. A caller that no longer needs the result can
  /// close the returned registration on that thread, even while the work is running.
  ///
  /// @param <T> the result type
  /// @param work the computation to run off the event dispatch thread
  /// @param success receives the value returned by the computation
  /// @param failure receives the exception or error thrown by the computation
  /// @return a handle that requests cancellation and suppresses any pending callback
  <T extends @Nullable Object> Registration submit(
      Callable<T> work, Consumer<T> success, Consumer<Throwable> failure);
}
