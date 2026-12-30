package org.assemblyengine.studio.lifecycle;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// Treats cancellation as abandonment, because some native reads do not observe interruption.
public final class BackgroundRead<T extends @Nullable Object> {
  private static final Executor READERS =
      new ThreadPoolExecutor(
          0,
          8,
          30,
          TimeUnit.SECONDS,
          new SynchronousQueue<>(),
          Thread.ofPlatform().daemon().name("studio-discovery-", 0).factory());
  private static final ScheduledThreadPoolExecutor DEADLINES =
      new ScheduledThreadPoolExecutor(
          1, Thread.ofPlatform().daemon().name("studio-discovery-deadline").factory());

  static {
    DEADLINES.setRemoveOnCancelPolicy(true);
  }

  private final CompletableFuture<T> result = new CompletableFuture<>();
  private final FutureTask<T> task;
  private final Executor executor;

  public static Executor readers() {
    return READERS;
  }

  public BackgroundRead(Executor executor, Duration limit, Callable<T> read) {
    this(
        executor,
        expired -> {
          var alarm = DEADLINES.schedule(expired, limit.toNanos(), TimeUnit.NANOSECONDS);
          return () -> alarm.cancel(false);
        },
        read);
  }

  BackgroundRead(Executor executor, Function<Runnable, Runnable> schedule, Callable<T> read) {
    this.executor = executor;
    task =
        new FutureTask<>(read) {
          @Override
          protected void done() {
            if (isCancelled()) return;
            try {
              result.complete(get());
            } catch (ExecutionException failure) {
              result.completeExceptionally(failure.getCause());
            } catch (InterruptedException failure) {
              Thread.currentThread().interrupt();
              result.completeExceptionally(failure);
            }
          }
        };
    var cancelDeadline =
        schedule.apply(() ->
            Thread.ofVirtual()
                .start(() -> {
                  if (result.completeExceptionally(
                      new TimeoutException("Read exceeded its deadline"))) {
                    cancelTask();
                  }
                }));
    result.whenComplete((value, failure) -> cancelDeadline.run());
    try {
      executor.execute(task);
    } catch (RuntimeException failure) {
      result.completeExceptionally(failure);
      task.cancel(false);
    }
  }

  public CompletableFuture<T> result() {
    return result.copy();
  }

  public void cancel() {
    result.cancel(false);
    cancelTask();
  }

  private void cancelTask() {
    task.cancel(true);
    if (executor instanceof ThreadPoolExecutor pool) pool.remove(task);
  }
}
