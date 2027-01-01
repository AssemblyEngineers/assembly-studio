package org.assemblyengine.studio.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Runs one invocation like [ProcessRunner] and hands each line of standard output to a listener as
/// it arrives, so a long command shows its progress before it exits.
///
/// The process, its limits, its cancellation and its registration with the child process registry
/// are all [ProcessRunner]'s, and the result is the one it would return for the same output. The
/// per-command parsers therefore still read the whole stream at the end, and nothing here replaces
/// them. A line that is not a JSON object is delivered as raw text, never dropped.
///
/// Run on a background thread. Listener calls are made on the event thread, in order, and a burst
/// of lines is delivered in batches so a chatty command cannot flood the event queue.
public final class StreamingRunner {
  /// One line of standard output.
  ///
  /// @param line the line as text, without its line feed
  /// @param fields the members of the line when it is a JSON object, or null when it is not, in
  ///   which case the line is all there is to show
  public record Event(String line, @Nullable Map<String, @Nullable Object> fields) {
    public Event {
      java.util.Objects.requireNonNull(line);
      if (fields != null) fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }

    /// Whether the line is not a JSON object.
    public boolean malformed() {
      return fields == null;
    }

    /// The line's `event` member, or null when it has none.
    public @Nullable String name() {
      return fields != null && fields.get("event") instanceof String name ? name : null;
    }
  }

  /// Receives a run's lines and then its result, both on the event thread.
  public interface Listener {
    void event(Event event);

    /// A scoped read inspects the world first. Recheck its target on the worker after inspection
    /// because the server listing or folder may have changed while the Engine was running.
    default void checkTarget() throws IOException {}

    /// Called once, after the last line, with the result [StreamingRunner#run] returns.
    default void finished(ProcessRunner.Result result) {}
  }

  /// The most lines delivered in one event-thread task, so painting and input stay ahead of output.
  private static final int BATCH = 200;

  private final ProcessRunner runner;
  private final WorldInspect inspection = new WorldInspect();
  private volatile boolean cancelled;
  private final Executor eventThread;

  public StreamingRunner(int limit) {
    this(new ProcessRunner(limit), SwingUtilities::invokeLater);
  }

  StreamingRunner(ProcessRunner runner, Executor eventThread) {
    this.runner = java.util.Objects.requireNonNull(runner);
    this.eventThread = java.util.Objects.requireNonNull(eventThread);
  }

  /// Ends the process and its descendants. May come from any thread; the end is reported by the
  /// result of [#run].
  public void cancel() {
    cancelled = true;
    runner.cancel();
    inspection.cancel();
  }

  /// Runs once. Does not wait for the event thread, so the listener may still be receiving the last
  /// lines and the result when this returns.
  ///
  /// @param listener who is told, or null to run exactly as [ProcessRunner] does
  public ProcessRunner.Result run(Invocation invocation, @Nullable Listener listener) {
    return run(invocation, listener, null);
  }

  /// A generic invocation cannot opt in to a world launch by carrying an inspection.
  ProcessRunner.Result staleSolve(Invocation invocation, Listener listener) {
    if (!StaleSolve.matches(invocation))
      return CommandLog.note(
          invocation,
          new ProcessRunner.StartupFailure(
              new IOException("Choose the solve for the open assembly again."),
              ProcessRunner.Lifecycle.notLaunched()),
          "not the solve of the open assembly");
    return inspected(invocation, listener);
  }

  ProcessRunner.Result fetch(Invocation invocation, @Nullable Listener listener) {
    return inspected(invocation, listener);
  }

  /// Only adapters that have validated their arguments may request the inspected path.
  private ProcessRunner.Result inspected(Invocation invocation, @Nullable Listener listener) {
    var expected = invocation.world();
    if (expected == null) return run(invocation, listener);
    // The check under way, for the log. None once the command is launched, which logs for itself.
    String checking = "world inspection";
    try {
      var current = PlanGeneration.inspectWorld(inspection, invocation, expected, true);
      // Inspection runs another process. A reviewed target may change while it is running.
      checking = "target changed";
      if (invocation.readTarget() != null && !FetchWorld.matchesReadTarget(invocation))
        throw new IOException(FetchWorld.TARGET_CHANGED);
      checking = "target check";
      if (listener != null) listener.checkTarget();
      checking = null;
      return run(invocation, listener, current);
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      ProcessRunner.Result result =
          cancelled
              ? new ProcessRunner.Cancelled(
                  new ProcessRunner.Evidence(
                      java.util.OptionalInt.empty(), new byte[0], new byte[0]),
                  ProcessRunner.Lifecycle.notLaunched())
              : new ProcessRunner.StartupFailure(
                  new IOException(CommandSupport.message(failure), failure),
                  ProcessRunner.Lifecycle.notLaunched());
      return checking == null ? result : CommandLog.note(invocation, result, checking);
    }
  }

  private ProcessRunner.Result run(
      Invocation invocation,
      @Nullable Listener listener,
      org.assemblyengine.studio.artifacts.WorldInspection.@Nullable World world) {
    if (listener == null) {
      try {
        return world == null ? runner.run(invocation) : runner.scoped(invocation, world, null);
      } catch (RuntimeException e) {
        noteThrown(invocation, e);
        throw e;
      }
    }
    var dispatch = new Dispatch(listener);
    var lines = new Lines(dispatch::event);
    ProcessRunner.Result result = null;
    try {
      result =
          world == null
              ? runner.run(invocation, lines::accept)
              : runner.scoped(invocation, world, lines::accept);
      return result;
    } catch (RuntimeException e) {
      // The listener must hear that the run is over, whatever the reason.
      result = noteThrown(invocation, e);
      throw e;
    } finally {
      lines.finish();
      dispatch.finished(result);
    }
  }

  /// The runner logs the results it returns, so what it throws is logged here.
  private static ProcessRunner.Result noteThrown(Invocation invocation, RuntimeException failure) {
    return CommandLog.note(
        invocation,
        new ProcessRunner.StartupFailure(
            new IOException(CommandSupport.message(failure), failure),
            ProcessRunner.Lifecycle.notLaunched()));
  }

  /// Reads one line as an event, keeping it as raw text when it is not a JSON object.
  public static Event parse(String line) {
    try {
      return new Event(line, EventFields.object(Json.parse(line)));
    } catch (RuntimeException e) {
      return new Event(line, null);
    }
  }

  /// Splits the byte stream into lines. Bytes are kept until the line feed, so a multibyte
  /// character split across two reads is decoded whole.
  private static final class Lines {
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private final Consumer<Event> out;
    private boolean sealed;

    Lines(Consumer<Event> out) {
      this.out = out;
    }

    synchronized void accept(byte[] chunk) {
      if (sealed) return;
      for (byte b : chunk) {
        if (b == '\n') emit();
        else pending.write(b);
      }
    }

    /// An interrupted read can still return bytes. Seal the stream before the terminal callback is
    /// queued, while still delivering any buffered line without a final line feed.
    synchronized void finish() {
      sealed = true;
      if (pending.size() > 0) emit();
    }

    private void emit() {
      String line = pending.toString(StandardCharsets.UTF_8);
      pending.reset();
      if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
      out.accept(parse(line));
    }
  }

  /// Carries lines from the drain thread to the event thread in order.
  private final class Dispatch {
    private final Listener listener;
    private final Queue<Runnable> pending = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();

    Dispatch(Listener listener) {
      this.listener = listener;
    }

    void event(Event event) {
      post(() -> listener.event(event));
    }

    void finished(ProcessRunner.@Nullable Result result) {
      if (result != null) post(() -> listener.finished(result));
    }

    private void post(Runnable task) {
      pending.add(task);
      schedule();
    }

    private void schedule() {
      if (scheduled.compareAndSet(false, true)) eventThread.execute(this::drain);
    }

    private void drain() {
      try {
        for (int i = 0; i < BATCH; i++) {
          var task = pending.poll();
          if (task == null) break;
          task.run();
        }
      } finally {
        scheduled.set(false);
        if (!pending.isEmpty()) schedule();
      }
    }
  }
}
