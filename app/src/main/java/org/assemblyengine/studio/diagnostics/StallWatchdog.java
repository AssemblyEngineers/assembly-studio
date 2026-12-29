package org.assemblyengine.studio.diagnostics;

import java.awt.EventQueue;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/// Samples the EDT without asking the EDT, AppKit or an engine worker to produce the report.
final class StallWatchdog {
  private static final long FIRST = TimeUnit.SECONDS.toNanos(3);
  private static final long SECOND = TimeUnit.SECONDS.toNanos(10);
  private static final long REPEAT = TimeUnit.MINUTES.toNanos(1);
  private final Consumer<String> log;
  private final LongSupplier clock;
  private final Consumer<Runnable> post;
  private final Consumer<String> dump;
  private @Nullable Heartbeat outstanding;
  private long lastReport;
  private int reports;
  private volatile long edtId = -1;

  private static final class Heartbeat {
    final long posted;
    volatile boolean answered;

    Heartbeat(long posted) {
      this.posted = posted;
    }
  }

  StallWatchdog(Consumer<String> log) {
    this.log = log;
    this.clock = System::nanoTime;
    var ready = new Semaphore(0);
    var next = new java.util.concurrent.atomic.AtomicReference<@Nullable Runnable>();
    this.post =
        heartbeat -> {
          next.set(heartbeat);
          ready.release();
        };
    // Toolkit initialization may itself wait on AppKit. Do not start it on the sampler.
    Thread.ofPlatform()
        .daemon()
        .name("studio-edt-heartbeat-post")
        .start(() -> {
          try {
            while (true) {
              ready.acquire();
              // Each permit follows a set, and the next one waits for this heartbeat to run.
              var heartbeat = next.getAndSet(null);
              if (heartbeat != null) EventQueue.invokeLater(heartbeat);
            }
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
        });
    this.dump = this::threadDump;
  }

  StallWatchdog(
      Consumer<String> log,
      LongSupplier clock,
      Consumer<Runnable> post,
      @Nullable Consumer<String> dump) {
    this.log = log;
    this.clock = clock;
    this.post = post;
    this.dump = dump == null ? this::threadDump : dump;
  }

  void start() {
    Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("studio-edt-watchdog").factory())
        .scheduleAtFixedRate(this::tick, 0, 100, TimeUnit.MILLISECONDS);
  }

  void tick() {
    long now = clock.getAsLong();
    if (outstanding != null && outstanding.answered) {
      if (reports != 0) {
        log.accept("EDT recovered after " + StudioDiagnostics.age(now, outstanding.posted) + "ms");
      }
      outstanding = null;
      reports = 0;
    }
    if (outstanding == null) {
      var attempt = new Heartbeat(now);
      outstanding = attempt;
      post.accept(() -> {
        edtId = Thread.currentThread().threadId();
        attempt.answered = true;
      });
    } else if (reports == 0 && now - outstanding.posted >= FIRST
        || reports == 1 && now - outstanding.posted >= SECOND
        || reports >= 2 && now - lastReport >= REPEAT) {
      lastReport = now;
      reports++;
      dump.accept(
          "EDT blocked "
              + StudioDiagnostics.age(now, outstanding.posted)
              + "ms; "
              + StudioDiagnostics.status(now));
    }
  }

  private void threadDump(String headline) {
    var message = new StringBuilder(headline);
    try {
      var threads = ManagementFactory.getThreadMXBean();
      var targets = new LinkedHashSet<Long>();
      if (edtId >= 0) targets.add(edtId);
      var workerIds = new ArrayList<Long>();
      for (var thread : threads.getThreadInfo(threads.getAllThreadIds(), 0)) {
        if (thread == null) continue;
        String name = thread.getThreadName();
        if (name.startsWith("AWT-EventQueue")) targets.add(thread.getThreadId());
        else if (name.equals("studio-3d-render") || name.startsWith("ae-lsp-")) {
          if (workerIds.size() < 16) workerIds.add(thread.getThreadId());
        }
      }
      if (targets.isEmpty()) message.append("\nEDT has not started");
      for (var thread :
          threads.getThreadInfo(targets.stream().mapToLong(Long::longValue).toArray(), 48)) {
        append(message, thread);
        if (thread != null && thread.getLockOwnerId() >= 0) {
          message.append("\nLock owner:");
          append(message, threads.getThreadInfo(thread.getLockOwnerId(), 48));
        }
      }
      for (var thread :
          threads.getThreadInfo(workerIds.stream().mapToLong(Long::longValue).toArray(), 24)) {
        append(message, thread);
      }
    } catch (RuntimeException unavailable) {
      message
          .append("\nThread information unavailable: ")
          .append(unavailable.getClass().getSimpleName());
    }
    log.accept(message.toString());
  }

  private static void append(StringBuilder log, @Nullable ThreadInfo stack) {
    if (stack == null) return;
    log.append("\n\"")
        .append(stack.getThreadName())
        .append("\" id=")
        .append(stack.getThreadId())
        .append(' ')
        .append(stack.getThreadState());
    if (stack.getLockInfo() != null) log.append(" on ").append(stack.getLockInfo());
    if (stack.getLockOwnerId() >= 0) {
      log.append(" owned by \"")
          .append(stack.getLockOwnerName())
          .append("\" id=")
          .append(stack.getLockOwnerId());
    }
    for (var frame : stack.getStackTrace()) log.append("\n    at ").append(frame);
  }
}
