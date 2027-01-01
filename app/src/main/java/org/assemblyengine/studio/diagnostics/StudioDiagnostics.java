package org.assemblyengine.studio.diagnostics;

import java.awt.GraphicsConfiguration;
import java.awt.Toolkit;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// What Studio records about its own run: the launch, the steps it reached and the times the window
/// was held. The log writer takes each line on a thread of its own, so no caller waits for a file.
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

  private static final Logger LOG = LoggerFactory.getLogger(StudioDiagnostics.class);
  private static final long START = System.nanoTime();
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
    var process = ProcessHandle.current();
    LOG.info(
        "Studio launch pid={} java={} version={} options={} java2d=pending stage=entry",
        process.pid(),
        process.info().command().orElse("unavailable"),
        Runtime.version(),
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .map(StudioDiagnostics::safeOption)
            .toList());
    new StallWatchdog(StudioDiagnostics::warn).start();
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
      // A slow window is a measurement, not a fault, so the normal log leaves it out.
      latency = new EdtLatency(message -> LOG.debug("{}", message), System::nanoTime);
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

  /// A step Studio took. The words are logged as they are, so they must not hold a name or a text
  /// that the log may not keep.
  public static void record(String message) {
    LOG.info("{}", message);
  }

  /// A record that reports a failure.
  public static void warn(String message) {
    LOG.warn("{}", message);
  }

  /// A failure with what threw it. Pass [TraceOnly] when its message may not be logged.
  public static void warn(String message, Throwable failure) {
    LOG.warn("{}", message, failure);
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
