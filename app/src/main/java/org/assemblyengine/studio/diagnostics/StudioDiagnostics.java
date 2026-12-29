package org.assemblyengine.studio.diagnostics;

import java.awt.GraphicsConfiguration;
import java.awt.Toolkit;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Diagnostics must not make a caller wait for a console, a pipe, or a filesystem.
public final class StudioDiagnostics {
  private record Stage(String name, long start) {}

  public enum Interaction {
    GRIP_DRAG_3D,
    GRIP_DRAG_TOP,
    GRIP_DRAG_SIDE,
    DESIGN_TYPING,
    VIEW_SWITCH,
    ELEMENT_SELECTION,
    INSPECTOR_EDIT,
    SOLVE_REVIEW,
    SITE_SCROLL
  }

  private static @Nullable EdtLatency latency;

  private static final long START = System.nanoTime();
  private static final ConcurrentLinkedQueue<String> REPORTS = new ConcurrentLinkedQueue<>();
  private static final AtomicInteger QUEUED = new AtomicInteger();
  private static volatile @Nullable Thread logger;
  private static final AtomicBoolean RUNNING = new AtomicBoolean();
  private static final AtomicReference<Stage> STAGE =
      new AtomicReference<>(new Stage("entry", START));
  private static final Set<Activity> ACTIVE = ConcurrentHashMap.newKeySet();
  private static final Set<String> SAFE_PROPERTIES =
      Set.of(
          "java.awt.headless",
          "sun.java2d.metal",
          "sun.java2d.opengl",
          "sun.java2d.d3d",
          "sun.java2d.xrender");

  private StudioDiagnostics() {}

  public static void start() {
    if (!RUNNING.compareAndSet(false, true)) return;
    logger =
        Thread.ofPlatform()
            .daemon()
            .name("studio-diagnostics-log")
            .start(() -> {
              var process = ProcessHandle.current();
              System.err.println(
                  Instant.now()
                      + " Studio launch pid="
                      + process.pid()
                      + " java="
                      + process.info().command().orElse("unavailable")
                      + " version="
                      + Runtime.version()
                      + " options="
                      + ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                          .map(StudioDiagnostics::safeOption)
                          .toList()
                      + " java2d=pending stage=entry");
              for (; ; ) {
                var next = REPORTS.poll();
                if (next != null) {
                  QUEUED.decrementAndGet();
                  System.err.println(next);
                } else LockSupport.park();
              }
            });
    LockSupport.unpark(logger);
    new StallWatchdog(StudioDiagnostics::record).start();
  }

  /// Installs the dispatch meter on the event thread, before the first window opens.
  public static void observeEdt() {
    edtLatency();
  }

  /// Labels the current event with a fixed name. Called only on the event thread.
  public static void interaction(Interaction interaction) {
    if (latency != null) latency.mark(interaction);
  }

  /// Routes extension listener failures from the same queue that records dispatch latency.
  public static void handleEdtFailures(Predicate<Throwable> handler) {
    edtLatency().handleFailures(handler);
  }

  static EdtLatency edtLatency() {
    if (latency == null) {
      latency = new EdtLatency(StudioDiagnostics::record, System::nanoTime);
      Toolkit.getDefaultToolkit().getSystemEventQueue().push(latency);
    }
    return latency;
  }

  static String safeOption(String option) {
    if (option.startsWith("-Xlog:")) return "-Xlog:[redacted]";
    if (option.startsWith("-Xbootclasspath:")) return "-Xbootclasspath:[redacted]";
    int delimiter = option.indexOf('=');
    if (delimiter >= 0) {
      String key = option.substring(0, delimiter);
      String value = option.substring(delimiter + 1);
      if (key.startsWith("-D")
          && SAFE_PROPERTIES.contains(key.substring(2))
          && (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false"))) return option;
      if (key.startsWith("-XX:") && value.matches("[0-9]+[kKmMgGtT]?")) return option;
      if (key.startsWith("-agent") || key.startsWith("-javaagent"))
        return "[agent option redacted]";
      return key + "=[redacted]";
    }
    if (option.startsWith("-agent") || option.startsWith("-javaagent"))
      return "[agent option redacted]";
    if (!option.startsWith("-")) return "[option value redacted]";
    return option;
  }

  public static void stage(String name) {
    var next = new Stage(name, System.nanoTime());
    STAGE.set(next);
    record("stage=" + name + " launchAgeMs=" + age(next.start(), START));
  }

  public static void windowPipeline(@Nullable GraphicsConfiguration configuration) {
    if (configuration == null) return;
    // The active configuration reveals a fallback that the requested VM flags cannot.
    record("java2d=" + configuration.getClass().getName());
  }

  public static void record(String message) {
    if (!RUNNING.get()) return;
    if (QUEUED.incrementAndGet() > 64) {
      QUEUED.decrementAndGet();
      return;
    }
    REPORTS.add(Instant.now() + " Studio " + message);
    LockSupport.unpark(logger);
  }

  public static final class Activity implements AutoCloseable {
    private final String name;
    private final long started = System.nanoTime();

    private Activity(String name) {
      this.name = name;
    }

    @Override
    public void close() {
      ACTIVE.remove(this);
    }
  }

  public static Activity activity(String name) {
    var activity = new Activity(name);
    if (RUNNING.get() && ACTIVE.size() < 512) ACTIVE.add(activity);
    return activity;
  }

  static String status(long now) {
    var stage = STAGE.get();
    List<String> longest =
        ACTIVE.stream()
            .sorted(java.util.Comparator.comparingLong(a -> a.started))
            .limit(12)
            .map(activity -> activity.name + ":" + age(now, activity.started) + "ms")
            .toList();
    return "stage="
        + stage.name()
        + " stageAgeMs="
        + age(now, stage.start())
        + " active="
        + longest;
  }

  static long age(long now, long then) {
    return Math.max(0, (now - then) / 1_000_000);
  }
}
