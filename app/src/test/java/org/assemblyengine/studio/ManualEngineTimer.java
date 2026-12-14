package org.assemblyengine.studio;

import java.time.Duration;
import java.util.PriorityQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import org.assemblyengine.studio.lsp.EngineTimer;

/// Time for the engine client's deadlines that moves only when the test moves it, so a test can
/// reach a fifteen second notice or a two minute timeout at once. Every engine a session starts
/// shares it.
public final class ManualEngineTimer {
  private record Task(Duration due, long order, Runnable run) {}

  private final PriorityQueue<Task> tasks =
      new PriorityQueue<>((a, b) -> {
        int byDue = a.due().compareTo(b.due());
        return byDue != 0 ? byDue : Long.compare(a.order(), b.order());
      });
  private Duration now = Duration.ZERO;
  private long order;

  /// What a session takes: a timer for each engine it starts.
  public Supplier<EngineTimer> timers() {
    return Engine::new;
  }

  /// How long the test has moved time on.
  public synchronized Duration now() {
    return now;
  }

  /// Moves time on by `step`, running each task that falls due on the calling thread, in order.
  public void advance(Duration step) {
    Duration target;
    synchronized (this) {
      target = now.plus(step);
    }
    while (true) {
      Task next;
      synchronized (this) {
        next = tasks.peek();
        if (next == null || next.due().compareTo(target) > 0) {
          now = target;
          return;
        }
        tasks.poll();
        now = next.due();
      }
      next.run().run();
    }
  }

  /// Moves time on to `elapsed` since the test began, if it is not there yet.
  public void advanceTo(Duration elapsed) {
    Duration step;
    synchronized (this) {
      step = elapsed.minus(now);
    }
    if (!step.isNegative()) advance(step);
  }

  private final class Engine implements EngineTimer {
    private volatile boolean shut;

    @Override
    public Runnable schedule(Runnable task, Duration delay) {
      if (shut) throw new RejectedExecutionException("Timer shut down");
      Task scheduled;
      synchronized (ManualEngineTimer.this) {
        scheduled = new Task(now.plus(delay), order++, task);
        tasks.add(scheduled);
      }
      return () -> {
        synchronized (ManualEngineTimer.this) {
          tasks.remove(scheduled);
        }
      };
    }

    @Override
    public void shutdown() {
      shut = true;
    }
  }

  /// The tasks not yet due, for a test that checks nothing is left waiting.
  public synchronized int pending() {
    return tasks.size();
  }
}
