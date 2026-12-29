package org.assemblyengine.studio.extensions;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// Samples from outside the EDT. One pending heartbeat avoids flooding a stalled event queue.
public final class ExtensionWatchdog implements AutoCloseable {
  public record Identity(String name, String fingerprint, String loaderName, Set<String> classes) {
    public Identity {
      classes = Set.copyOf(classes);
    }
  }

  public record Stall(Identity extension, List<StackTraceElement> stack) {
    public Stall {
      stack = List.copyOf(stack);
    }
  }

  private final Thread eventThread;
  private final long timeout;
  private final LongSupplier clock;
  private final Consumer<Runnable> heartbeat;
  private final Consumer<Stall> stalled;
  private final List<Identity> identities = new CopyOnWriteArrayList<>();
  private final AtomicBoolean pending = new AtomicBoolean();
  private volatile long submitted;
  private boolean reported;
  private @Nullable ScheduledExecutorService timer;

  public ExtensionWatchdog(Thread eventThread, Consumer<Stall> stalled) {
    this(
        eventThread,
        Duration.ofMillis(Math.max(1, Long.getLong("studio.extensionWatchdogMillis", 3000L))),
        System::nanoTime,
        SwingUtilities::invokeLater,
        stalled);
  }

  ExtensionWatchdog(
      Thread eventThread,
      Duration timeout,
      LongSupplier clock,
      Consumer<Runnable> heartbeat,
      Consumer<Stall> stalled) {
    if (timeout.isNegative() || timeout.isZero())
      throw new IllegalArgumentException("Positive timeout required");
    this.eventThread = Objects.requireNonNull(eventThread);
    this.timeout = timeout.toNanos();
    this.clock = clock;
    this.heartbeat = heartbeat;
    this.stalled = stalled;
  }

  public void start() {
    timer =
        Executors.newSingleThreadScheduledExecutor(task -> {
          var thread = new Thread(task, "studio-extension-watchdog");
          thread.setDaemon(true);
          return thread;
        });
    timer.scheduleWithFixedDelay(this::tick, 0, Math.max(1, timeout / 4), TimeUnit.NANOSECONDS);
  }

  public void add(Identity identity) {
    identities.add(identity);
  }

  public void remove(Identity identity) {
    identities.remove(identity);
  }

  void tick() {
    if (!pending.get()) {
      submitted = clock.getAsLong();
      pending.set(true);
      reported = false;
      heartbeat.accept(() -> pending.set(false));
      return;
    }
    if (reported || clock.getAsLong() - submitted < timeout) return;
    StackTraceElement[] stack = eventThread.getStackTrace();
    for (var frame : stack) {
      for (var identity : identities) {
        if (identity.loaderName().equals(frame.getClassLoaderName())
            || (frame.getClassLoaderName() == null
                && identity.classes().contains(frame.getClassName()))) {
          reported = true;
          stalled.accept(new Stall(identity, List.of(stack)));
          return;
        }
      }
    }
  }

  @Override
  public void close() {
    if (timer != null) timer.shutdownNow();
    identities.clear();
  }
}
