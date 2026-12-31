package org.assemblyengine.studio.workspace.run;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.LongSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// The commands and reports in one workspace's Run pane, in order of when they started.
///
/// State changes on the event thread only. [#start] is the one call a command's own thread may
/// make: it hands back the run at once and the log adds it on the event thread, ahead of every
/// event the run will deliver there.
///
/// The log owns up to [#MAX_RUNS] event and report rows, plus any that still need to finish. Local
/// rows reference the site's retained results, so their count and output limits come from
/// [LocalCommandRuns].
public final class RunLog {
  public enum State {
    RUNNING("Running"),
    FINISHED("Finished"),
    // The next step for a well-formed plan refusal that requires a solve.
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
  public record Line(@Nullable String name, String text) {}

  /// Events kept for each run. A chatty command keeps its latest ones, which are the ones a person
  /// watching a long run needs.
  public static final int MAX_EVENTS = 1000;

  /// Event and report rows kept by this log. Running rows can exceed this limit.
  public static final int MAX_RUNS = 20;

  /// The most characters of one line shown. The process result keeps the whole line.
  static final int MAX_LINE = 4000;

  private static final Comparator<Run> NEWEST_FIRST =
      Comparator.comparingLong((Run run) -> run.startNanos).thenComparingInt(Run::id).reversed();

  private final List<Run> runs = new ArrayList<>();
  // Clear finished hides retained results in this workspace without keeping their evidence alive.
  private final Set<LocalCommandRuns.Entry> clearedLocal =
      Collections.newSetFromMap(new WeakHashMap<>());
  private final List<Runnable> listeners = new ArrayList<>();
  private final LongSupplier clock;
  private @Nullable Run selected;
  private boolean disposed;
  private int nextId = 1;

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
    private final @Nullable Runnable canceller;
    private final boolean recorded;
    private final LocalCommandRuns.@Nullable Entry local;
    private @Nullable State lastLocalState;
    private boolean lastLocalCancellation;
    private boolean lastLocalWaiting;
    private boolean lastLocalTerminationUnconfirmed;
    private final long startNanos;
    private final Deque<Line> lines = new ArrayDeque<>();
    private int dropped;
    private State state = State.RUNNING;
    private long endNanos;
    private boolean cancelRequested;
    private boolean outcomeUnknown;
    // Where a survey stopped, for showing each place in the 3D view.
    private List<JobClient.Stop> stops = List.of();

    private Run(
        int id, String title, String command, @Nullable Runnable canceller, boolean recorded) {
      this(id, title, command, canceller, recorded, clock.getAsLong(), null);
    }

    private Run(
        int id,
        String title,
        String command,
        @Nullable Runnable canceller,
        boolean recorded,
        long startNanos,
        LocalCommandRuns.@Nullable Entry local) {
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
      return local == null ? command : local.preview();
    }

    public State state() {
      if (local != null) {
        if (local.running()) return State.RUNNING;
        if (local.releaseBlocked()) return State.FAILED;
        if (local.cancellationRequested()) return State.CANCELLED;
        if (local.planNeedsSolve()) return State.NEEDS_SOLVE;
        return local.succeeded() || local.hasReportOnlyResult() ? State.FINISHED : State.FAILED;
      }
      return state;
    }

    /// Whether the run replays a recording and executed nothing.
    public boolean recorded() {
      return recorded;
    }

    /// The places a survey stopped at, or none for another run.
    public List<JobClient.Stop> stops() {
      return stops;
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

    boolean waitingToStart() {
      return local != null && !local.launched() && local.running();
    }

    boolean reportOnly() {
      return local != null && local.hasReportOnlyResult() && state() == State.FINISHED;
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
      boolean waiting = waitingToStart();
      // Only a row that follows a local command is refreshed from one.
      boolean terminationUnconfirmed =
          Objects.requireNonNull(local).processTerminationUnconfirmed();
      boolean changed =
          state != lastLocalState
              || cancellation != lastLocalCancellation
              || waiting != lastLocalWaiting
              || terminationUnconfirmed != lastLocalTerminationUnconfirmed;
      lastLocalState = state;
      lastLocalCancellation = cancellation;
      lastLocalWaiting = waiting;
      lastLocalTerminationUnconfirmed = terminationUnconfirmed;
      return changed;
    }

    LocalCommandRuns.@Nullable Entry localEntry() {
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

    /// Keeps the row active for cancellation while Studio waits for process confirmation.
    public void holdForTermination() {
      outcomeUnknown = true;
      changed();
    }

    public void finishWithUnknownOutcome() {
      cancelRequested = false;
      end(State.FAILED);
    }

    /// A verified command with a single reply has no progress stream to finish the entry.
    public void completedWithoutEvents() {
      if (state == State.RUNNING) end(State.FINISHED);
    }

    /// Ends a run whose command reported nothing, such as one refused before it launched. Call it
    /// from a task queued after the command's own, so a result already on its way is not lost.
    public void settle(String reason) {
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
      addInStartOrder(run);
      if (selected == null || (runs.getFirst() == run && selected.state() != State.RUNNING))
        selected = run;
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
    addInStartOrder(run);
    selected = run;
    trim();
    changed();
    return run;
  }

  /// Solver reports are engine results, not a replay or a new CLI invocation.
  public void solverReport(long startedAt, JobReport report, JobClient.Outcome outcome) {
    jobReport("Solver job ", startedAt, report, outcome, List.of());
  }

  /// A survey's report, listed as a solve's is, with the places it stopped at.
  public void surveyReport(
      long startedAt, JobReport report, JobClient.Outcome outcome, List<JobClient.Stop> stops) {
    jobReport("Survey job ", startedAt, report, outcome, stops);
  }

  private void jobReport(
      String title,
      long startedAt,
      JobReport report,
      JobClient.Outcome outcome,
      List<JobClient.Stop> stops) {
    if (disposed) return;
    Run run;
    synchronized (this) {
      run = new Run(nextId++, title + report.shortId(), "", null, false, startedAt, null);
    }
    run.stops = List.copyOf(stops);
    for (var line : report.lines()) run.add(new Line(null, line));
    if (!report.reason().isEmpty()) run.add(new Line(null, report.reason()));
    addInStartOrder(run);
    selected = run;
    trim();
    run.end(
        switch (outcome) {
          case DONE -> State.FINISHED;
          case STOPPED, FAILED -> State.FAILED;
          case CANCELLED -> State.CANCELLED;
        });
  }

  Run designCheck(long startedAt, @Nullable String file) {
    Run run;
    synchronized (this) {
      run = new Run(nextId++, "Checking design", "", null, false, startedAt, null);
    }
    run.add(
        new Line(
            null, file == null ? "Checking the design…" : "Checking changes to " + file + "…"));
    addInStartOrder(run);
    trim();
    select(run);
    return run;
  }

  public long now() {
    return clock.getAsLong();
  }

  void refreshLocalRuns(List<LocalCommandRuns.Entry> newestFirst) {
    if (disposed) return;
    boolean updated = runs.removeIf(run -> run.local != null && !run.local.retained());
    Run newestAdded = null;
    // An older foreground command can become visible after a newer result was already listed.
    for (var entry : newestFirst.reversed()) {
      if (clearedLocal.contains(entry) || findLocal(entry) != null || !entry.retained()) continue;
      newestAdded = addLocal(entry);
    }
    restoreSelection();
    if (newestAdded != null
        && newestAdded == runs.getFirst()
        && (selected == null || selected.state() != State.RUNNING)) selected = newestAdded;
    for (var run : runs) {
      if (run.local != null) updated |= run.refreshLocalState();
    }
    if (updated || newestAdded != null) changed();
  }

  void selectLocal(LocalCommandRuns.Entry entry) {
    if (disposed || !entry.visibleInRunHistory() || !entry.retained()) return;
    var run = findLocal(entry);
    if (run == null) {
      // An explicit request from Findings can open a result hidden by Clear finished.
      clearedLocal.remove(entry);
      run = addLocal(entry);
      run.refreshLocalState();
    }
    select(run);
  }

  private @Nullable Run findLocal(LocalCommandRuns.Entry entry) {
    for (var run : runs) if (run.local == entry) return run;
    return null;
  }

  private Run addLocal(LocalCommandRuns.Entry entry) {
    Run run;
    synchronized (this) {
      run = new Run(nextId++, entry.historyTitle(), "", null, false, entry.startedAt(), entry);
    }
    addInStartOrder(run);
    return run;
  }

  private void addInStartOrder(Run run) {
    int insertion = Collections.binarySearch(runs, run, NEWEST_FIRST);
    runs.add(-insertion - 1, run);
  }

  /// The runs, newest first.
  public List<Run> runs() {
    return Collections.unmodifiableList(new ArrayList<>(runs));
  }

  /// The run the pane shows, or null when there is none.
  public @Nullable Run selected() {
    return selected;
  }

  public void select(@Nullable Run run) {
    if (run == selected || (run != null && !runs.contains(run))) return;
    selected = run;
    changed();
  }

  public void bind(CommandBindings commands) {
    commands.bind(
        "run.cancel", this::cancelSelected, () -> cancellable() ? null : "No command is running.");
    commands.bind(
        "run.clear-finished",
        this::clearFinished,
        () -> hasFinished() ? null : "No finished runs to clear.");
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
    boolean removed =
        runs.removeIf(run -> {
          if (run.state() == State.RUNNING) return false;
          if (run.local != null) clearedLocal.add(run.local);
          return true;
        });
    if (removed) {
      restoreSelection();
      changed();
    }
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
    long excess = runs.stream().filter(run -> run.local == null).count() - MAX_RUNS;
    for (int i = runs.size() - 1; i >= 0 && excess > 0; i--) {
      var run = runs.get(i);
      if (run.local != null || run.state() == State.RUNNING) continue;
      runs.remove(i);
      excess--;
    }
    restoreSelection();
  }

  private void restoreSelection() {
    if (selected != null && !runs.contains(selected))
      selected = runs.isEmpty() ? null : runs.getFirst();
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
    return stateLabel(run) + " · " + time;
  }

  static String stateLabel(Run run) {
    if (run.waitingToStart() && !run.cancelRequested()) return "Waiting to start";
    if (run.reportOnly()) return "Result available";
    if (run.local != null && !run.local.running() && run.local.terminationWasUnconfirmed())
      return run.local.processTerminationUnconfirmed() ? "May still be running" : "Outcome unknown";
    if (run.outcomeUnknown)
      return run.state() == State.RUNNING ? "May still be running" : "Outcome unknown";
    return run.state().label();
  }
}
