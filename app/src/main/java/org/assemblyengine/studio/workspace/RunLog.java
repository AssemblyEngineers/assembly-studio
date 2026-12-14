package org.assemblyengine.studio.workspace;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.function.LongSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.serve.JobClient;

/// The commands one workspace has run that stream their events, newest first, for the Run pane.
///
/// State changes on the event thread only. [#start] is the one call a command's own thread may
/// make: it hands back the run at once and the log adds it on the event thread, ahead of every
/// event the run will deliver there.
///
/// Memory is bounded twice. A run keeps its last [#MAX_EVENTS] events and counts the rest, and the
/// log keeps its last [#MAX_RUNS] runs by dropping the oldest finished one. A command's own output
/// limit bounds the bytes behind each run.
public final class RunLog {
  /// A well-formed plan refusal waiting on a solve is a next step, not a failed run.

  public enum State {
    RUNNING("Running"),
    FINISHED("Finished"),
    NEEDS_SOLVE("Needs solve"),
    FAILED("Failed"),
    CANCELLED("Cancelled");

    private final String label;

    State(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  /// One event of a run as the pane shows it.
  ///
  /// @param name the event's name, or null for a line that is not an event, whose text is the line
  /// @param text the fields that matter, or the raw line
  public record Line(String name, String text) {}

  /// Events kept for each run. A chatty command keeps its latest ones, which are the ones a person
  /// watching a long run needs.
  public static final int MAX_EVENTS = 1000;

  /// Runs kept. Running ones are never dropped, so a busy log can exceed this by what is running.
  public static final int MAX_RUNS = 20;

  /// The most characters of one line shown. The process result keeps the whole line.
  static final int MAX_LINE = 4000;

  private final List<Run> runs = new ArrayList<>();
  private final List<Runnable> listeners = new ArrayList<>();
  private final LongSupplier clock;
  private Run selected;
  private boolean disposed;
  private int nextId = 1;
  private long lastBackgroundEntry;

  public RunLog() {
    this(System::nanoTime);
  }

  RunLog(LongSupplier clock) {
    this.clock = clock;
  }

  /// One command's run. Its state is read on the event thread.
  public final class Run implements StreamingRunner.Listener {
    private final int id;
    private final String title;
    private final String command;
    private final Runnable canceller;
    private final boolean recorded;
    private final LocalCommandRuns.Entry local;
    private State lastLocalState;
    private boolean lastLocalCancellation;
    private final long startNanos;
    private final Deque<Line> lines = new ArrayDeque<>();
    private int dropped;
    private State state = State.RUNNING;
    private long endNanos;
    private boolean cancelRequested;

    private Run(int id, String title, String command, Runnable canceller, boolean recorded) {
      this(id, title, command, canceller, recorded, clock.getAsLong(), null);
    }

    private Run(
        int id,
        String title,
        String command,
        Runnable canceller,
        boolean recorded,
        long startNanos,
        LocalCommandRuns.Entry local) {
      this.id = id;
      this.title = title;
      this.command = command;
      this.canceller = canceller;
      this.recorded = recorded;
      this.startNanos = startNanos;
      this.local = local;
    }

    public int id() {
      return id;
    }

    /// What the run is for, such as `Fetch snapshot`.
    public String title() {
      return title;
    }

    /// The command as [org.assemblyengine.studio.cli.Invocation#preview] shows it.
    public String command() {
      return command;
    }

    public State state() {
      if (local != null) {
        if (local.running()) return State.RUNNING;
        if (local.releaseBlocked()) return State.FAILED;
        if (local.cancellationRequested()) return State.CANCELLED;
        if (local.planNeedsSolve()) return State.NEEDS_SOLVE;
        return local.succeeded() ? State.FINISHED : State.FAILED;
      }
      return state;
    }

    /// Whether the run replays a recording and executed nothing.
    public boolean recorded() {
      return recorded;
    }

    /// The kept events, oldest first.
    public List<Line> lines() {
      return List.copyOf(lines);
    }

    /// How many earlier events were dropped to stay within [#MAX_EVENTS].
    public int dropped() {
      return dropped;
    }

    /// The time since the run started, or its whole time once it ended.
    public Duration elapsed() {
      if (local != null) return Duration.ofNanos(local.elapsedNanos());
      long end = state == State.RUNNING ? clock.getAsLong() : endNanos;
      return Duration.ofNanos(Math.max(0, end - startNanos));
    }

    /// Whether cancel has been asked for and the process has not yet reported its end.
    public boolean cancelRequested() {
      if (local != null) return local.running() && local.cancellationRequested();
      return cancelRequested;
    }

    /// Asks the command to stop. The state changes to cancelled when the process reports its end,
    /// not before, so the pane never says a process stopped that has not.
    public void cancel() {
      if (local != null) {
        local.cancel(false);
        changed();
        return;
      }
      if (state != State.RUNNING || cancelRequested || canceller == null) return;
      cancelRequested = true;
      // Ending a process tree reads the process table, which is no work for the event thread.
      Thread.startVirtualThread(canceller);
      changed();
    }

    private boolean cancellable() {
      return state() == State.RUNNING && !cancelRequested() && (local != null || canceller != null);
    }

    private boolean refreshLocalState() {
      var state = state();
      boolean cancellation = cancelRequested();
      boolean changed = state != lastLocalState || cancellation != lastLocalCancellation;
      lastLocalState = state;
      lastLocalCancellation = cancellation;
      return changed;
    }

    LocalCommandRuns.Entry localEntry() {
      return local;
    }

    void checkLine(String text) {
      add(new Line(null, text));
    }

    void finishDesignCheck(boolean completed) {
      end(completed ? State.FINISHED : State.FAILED);
    }

    @Override
    public void event(StreamingRunner.Event event) {
      if (state != State.RUNNING) return;
      add(RunEventText.describe(event));
      changed();
    }

    @Override
    public void finished(ProcessRunner.Result result) {
      if (state != State.RUNNING) return;
      end(
          switch (result) {
            case ProcessRunner.Completed _ -> State.FINISHED;
            case ProcessRunner.Cancelled _ -> State.CANCELLED;
            default -> State.FAILED;
          });
    }

    /// Ends a run whose command reported nothing, such as one refused before it launched. Call it
    /// from a task queued after the command's own, so a result already on its way is not lost.
    void settle(String reason) {
      if (state != State.RUNNING) return;
      add(new Line(null, reason));
      end(State.FAILED);
    }

    private void end(State outcome) {
      endNanos = clock.getAsLong();
      state = outcome;
      changed();
    }

    private void add(Line line) {
      if (lines.size() == MAX_EVENTS) {
        lines.removeFirst();
        dropped++;
      }
      lines.addLast(line);
    }
  }

  /// Starts a run and returns it, from any thread.
  ///
  /// @param title what the run is for
  /// @param command the command as its invocation previews it
  /// @param canceller ends the command's process tree; called off the event thread, at most once
  public Run start(String title, String command, Runnable canceller) {
    Run run;
    synchronized (this) {
      run = new Run(nextId++, title, command, canceller, false);
    }
    runOnEventThread(() -> {
      if (disposed) {
        // The workspace closed while the command was starting: nothing shows it, so end it.
        run.cancel();
        return;
      }
      runs.addFirst(run);
      if (selected == null || selected.state() != State.RUNNING) selected = run;
      trim();
      changed();
    });
    return run;
  }

  /// Adds a finished run that replays recorded events, for the demo. Event thread only.
  public Run record(String title, String command, List<String> recordedLines) {
    Run run;
    synchronized (this) {
      run = new Run(nextId++, title, command, null, true);
    }
    for (var line : recordedLines) run.add(RunEventText.describe(StreamingRunner.parse(line)));
    run.end(State.FINISHED);
    runs.addFirst(run);
    selected = run;
    trim();
    changed();
    return run;
  }

  /// Solver reports are engine results, not a replay or a new CLI invocation.
  void solverReport(long startedAt, JobReport report, JobClient.Outcome outcome) {
    if (disposed) return;
    Run run;
    synchronized (this) {
      run = new Run(nextId++, "Solver job " + report.shortId(), "", null, false, startedAt, null);
    }
    for (var line : report.lines()) run.add(new Line(null, line));
    if (!report.reason().isEmpty()) run.add(new Line(null, report.reason()));
    runs.addFirst(run);
    selected = run;
    trim();
    run.end(
        switch (outcome) {
          case DONE -> State.FINISHED;
          case STOPPED, FAILED -> State.FAILED;
          case CANCELLED -> State.CANCELLED;
        });
  }

  Run designCheck(long startedAt, String file) {
    Run run;
    synchronized (this) {
      run = new Run(nextId++, "Checking design", "", null, false, startedAt, null);
    }
    run.add(
        new Line(
            null, file == null ? "Checking the design…" : "Checking changes to " + file + "…"));
    runs.addFirst(run);
    trim();
    select(run);
    return run;
  }

  long now() {
    return clock.getAsLong();
  }

  void refreshLocalRuns(List<LocalCommandRuns.Entry> newestFirst) {
    if (disposed) return;
    boolean updated = runs.removeIf(run -> run.local != null && !run.local.retained());
    if (selected != null && !runs.contains(selected)) {
      selected = runs.isEmpty() ? null : runs.getFirst();
    }
    for (var entry : newestFirst.reversed()) {
      if (entry.id <= lastBackgroundEntry) continue;
      if (findLocal(entry) == null) addLocal(entry);
      lastBackgroundEntry = entry.id;
      updated = true;
    }
    for (var run : runs) {
      if (run.local != null) updated |= run.refreshLocalState();
    }
    if (updated) changed();
  }

  void selectLocal(LocalCommandRuns.Entry entry) {
    if (disposed || !entry.retained()) return;
    var run = findLocal(entry);
    if (run == null) {
      run = addLocal(entry);
      changed();
    }
    select(run);
  }

  private Run findLocal(LocalCommandRuns.Entry entry) {
    for (var run : runs) if (run.local == entry) return run;
    return null;
  }

  private Run addLocal(LocalCommandRuns.Entry entry) {
    Run run;
    synchronized (this) {
      run = new Run(nextId++, entry.taskTitle(), entry.preview(), null, false, 0, entry);
    }
    runs.addFirst(run);
    if (selected == null || selected.state() != State.RUNNING) selected = run;
    trim();
    return run;
  }

  /// The runs, newest first.
  public List<Run> runs() {
    return Collections.unmodifiableList(new ArrayList<>(runs));
  }

  /// The run the pane shows, or null when there is none.
  public Run selected() {
    return selected;
  }

  public void select(Run run) {
    if (run == selected || (run != null && !runs.contains(run))) return;
    selected = run;
    changed();
  }

  /// Whether the selected run can be cancelled.
  public boolean cancellable() {
    return selected != null && selected.cancellable();
  }

  public void cancelSelected() {
    if (selected != null) selected.cancel();
  }

  public boolean hasFinished() {
    return runs.stream().anyMatch(run -> run.state() != State.RUNNING);
  }

  /// Removes every run that is no longer running.
  public void clearFinished() {
    runs.removeIf(run -> run.state() != State.RUNNING);
    if (selected != null && !runs.contains(selected))
      selected = runs.isEmpty() ? null : runs.get(0);
    changed();
  }

  public boolean anyRunning() {
    return runs.stream().anyMatch(run -> run.state() == State.RUNNING);
  }

  /// Calls the listener, on the event thread, whenever a run is added, changes or is removed.
  ///
  /// @return what removes the listener
  public Runnable onChange(Runnable listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  /// Cancels every running command and drops the listeners. Later results change nothing visible.
  public void dispose() {
    if (disposed) return;
    disposed = true;
    for (var run : List.copyOf(runs)) if (run.local == null) run.cancel();
    listeners.clear();
  }

  private void trim() {
    while (runs.size() > MAX_RUNS) {
      Run oldest = null;
      for (int i = runs.size() - 1; i >= 0 && oldest == null; i--) {
        if (runs.get(i).state() != State.RUNNING) oldest = runs.get(i);
      }
      if (oldest == null) return;
      runs.remove(oldest);
      if (oldest == selected) selected = runs.getFirst();
    }
  }

  private void changed() {
    for (var listener : List.copyOf(listeners)) listener.run();
  }

  private static void runOnEventThread(Runnable task) {
    if (SwingUtilities.isEventDispatchThread()) task.run();
    else SwingUtilities.invokeLater(task);
  }

  /// A duration as the pane shows it: tenths of a second under a minute, then whole seconds.
  static String format(Duration elapsed) {
    long tenths = elapsed.toMillis() / 100;
    if (tenths < 600) return (tenths / 10) + "." + (tenths % 10) + " s";
    long seconds = elapsed.toSeconds();
    if (seconds < 3600) return (seconds / 60) + " min " + (seconds % 60) + " s";
    return (seconds / 3600) + " h " + (seconds % 3600 / 60) + " min";
  }

  /// A one-line summary of a state and time for a run's row.
  static String summary(Run run) {
    String time = run.recorded() ? "recorded" : format(run.elapsed());
    String state =
        run.local != null && !run.local.running() && run.local.releaseBlocked()
            ? "May still be running"
            : run.state().label();
    return state + " · " + time;
  }
}
