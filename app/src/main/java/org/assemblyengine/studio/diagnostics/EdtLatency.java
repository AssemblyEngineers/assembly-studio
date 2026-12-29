package org.assemblyengine.studio.diagnostics;

import java.awt.AWTEvent;
import java.awt.EventQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.jspecify.annotations.Nullable;

/// Times Swing dispatches, including repaint work, without inspecting event payloads or stacks.
final class EdtLatency extends EventQueue {
  private static final long SLOW = TimeUnit.MILLISECONDS.toNanos(16);
  private static final long QUIET = TimeUnit.MILLISECONDS.toNanos(500);
  private final Consumer<String> log;
  private final LongSupplier clock;
  private @Nullable Predicate<Throwable> failureHandler;
  private @Nullable LongConsumer measurement;
  private @Nullable Interaction active;
  private long lastMark;
  private long worst;
  private int slow;
  private long serial;
  private boolean dispatching;
  private long dispatchStart;
  private @Nullable Interaction marked;

  EdtLatency(Consumer<String> log, LongSupplier clock) {
    this.log = log;
    this.clock = clock;
  }

  void handleFailures(Predicate<Throwable> handler) {
    failureHandler = handler;
  }

  void measure(LongConsumer observer) {
    measurement = observer;
  }

  void mark(Interaction interaction) {
    if (marked == null) marked = interaction;
  }

  @Override
  public AWTEvent getNextEvent() throws InterruptedException {
    // Secondary loops wait for their next event while the outer dispatch is still on the stack.
    if (dispatching && EventQueue.isDispatchThread()) {
      dispatching = false;
      serial++;
      finish(dispatchStart, clock.getAsLong());
    }
    return super.getNextEvent();
  }

  @Override
  protected void dispatchEvent(AWTEvent event) {
    long start = clock.getAsLong();
    // A modal dialog starts a nested pump while its opening dispatch is still on the stack.
    // Keep the work leading to the pump; don't count time the user spends in the dialog.
    if (dispatching) finish(dispatchStart, start);
    if (active != null && start - lastMark >= QUIET) flush();
    long turn = ++serial;
    dispatching = true;
    dispatchStart = start;
    marked = null;
    try {
      super.dispatchEvent(event);
    } catch (Throwable failure) {
      if (failureHandler == null || !failureHandler.test(failure)) {
        if (failure instanceof Error error) throw error;
        if (failure instanceof RuntimeException problem) throw problem;
        throw new IllegalStateException(failure);
      }
    } finally {
      if (serial == turn) {
        dispatching = false;
        finish(start, clock.getAsLong());
      }
    }
  }

  private void finish(long start, long end) {
    long elapsed = end - start;
    if (measurement != null) measurement.accept(elapsed);
    if (marked != null) {
      if (active != marked) {
        if (active != null) flush();
        active = marked;
      }
      lastMark = end;
    }
    if (active != null) {
      worst = Math.max(worst, elapsed);
      if (elapsed > SLOW) slow++;
    } else if (elapsed > SLOW) {
      log.accept("EDT interaction=background blocksOver16ms=1 worstUs=" + elapsed / 1_000);
    }
  }

  private void flush() {
    log.accept(
        "EDT interaction=" + active + " blocksOver16ms=" + slow + " worstUs=" + worst / 1_000);
    active = null;
    slow = 0;
    worst = 0;
  }
}
