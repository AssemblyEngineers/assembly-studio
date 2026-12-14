package org.assemblyengine.studio.lsp;

import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/// Where the engine client keeps its deadlines: the slow start notice, the launch deadline, request
/// timeouts and the kill after a shutdown. Studio runs them on wall time. A test passes a timer it
/// moves itself, so a two-minute timeout is checked without waiting two minutes.
public interface EngineTimer {
  /// Runs `task` once `delay` has passed and returns what cancels it.
  ///
  /// @throws RejectedExecutionException once the timer is shut down
  Runnable schedule(Runnable task, Duration delay);

  /// Refuses new tasks. Ones already scheduled still run, so an engine that was closed is still
  /// killed if it never exits.
  void shutdown();

  /// A timer on wall time with one daemon thread of its own.
  static EngineTimer wallClock() {
    var executor =
        new ScheduledThreadPoolExecutor(
            1, Thread.ofPlatform().daemon().name("ae-lsp-timer").factory());
    // A request's timeout is cancelled when it is answered, which is nearly always, so cancelled
    // tasks leave the queue rather than wait out their delay.
    executor.setRemoveOnCancelPolicy(true);
    return new EngineTimer() {
      @Override
      public Runnable schedule(Runnable task, Duration delay) {
        var scheduled = executor.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
        return () -> scheduled.cancel(false);
      }

      @Override
      public void shutdown() {
        executor.shutdown();
      }
    };
  }
}
