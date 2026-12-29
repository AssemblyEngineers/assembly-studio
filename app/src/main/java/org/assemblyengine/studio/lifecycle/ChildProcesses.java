package org.assemblyengine.studio.lifecycle;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

/// Owns every child process Studio starts and ends them when Studio quits.
///
/// Track descendants while they can still be found from the parent. A launcher can exit before its
/// descendants, which may continue to hold inherited pipe descriptors.
public final class ChildProcesses {
  /// The first, polite step of stopping a process, run before any signal is sent.
  @FunctionalInterface
  public interface StopStrategy {
    /// Asks the process to exit. Runs on its own thread, so a step that blocks on a stuck pipe
    /// delays nothing; the bounded waits and signals follow regardless of what it does.
    void requestExit(Process process) throws IOException;

    /// Closes standard input, which is the exit request for a process that reads until end of file.
    static StopStrategy closeInput() {
      return process -> process.getOutputStream().close();
    }
  }

  /// How long each stage of stopping waits for the whole tree to exit before escalating.
  public record Waits(Duration graceful, Duration terminate, Duration kill) {
    public static final Waits DEFAULT =
        new Waits(Duration.ofSeconds(2), Duration.ofSeconds(1), Duration.ofSeconds(1));

    public Waits {
      if (graceful.isNegative() || terminate.isNegative() || kill.isNegative())
        throw new IllegalArgumentException("waits must not be negative");
    }

    /// The longest one process can take to stop.
    Duration total() {
      return graceful.plus(terminate).plus(kill);
    }
  }

  /// A running child, for display and diagnosis.
  public record Running(String label, long pid) {}

  private static final ScheduledExecutorService TRACKER =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("studio-child-tracker").factory());
  private static final ChildProcesses SHARED = new ChildProcesses(Waits.DEFAULT);

  /// Time allowed beyond the per-process bound for threads to hand back before the rest are killed.
  private static final Duration JOIN_SLACK = Duration.ofSeconds(1);

  // Give the protocol time to deliver exit, not for the engine or a wrapper to finish.
  private static final Duration QUIT_HANDOFF = Duration.ofMillis(150);

  private static final class Entry {
    final String label;
    final Process process;
    final StopStrategy strategy;
    final @Nullable CompletableFuture<Void> exitWritten;
    final @Nullable ProcessHandle parent;
    final AtomicReference<List<ProcessHandle>> descendants = new AtomicReference<>(List.of());
    // Serializes concurrent stops of one process, so a second caller returns only once the first
    // has finished and the graceful step runs once.
    final ReentrantLock stopLock = new ReentrantLock();
    final CompletableFuture<Void> ended = new CompletableFuture<>();
    final int descendantLimit;
    // Command scans and exit observations share a monitor so neither can miss a handle found
    // by the other while deciding whether the tree ended.
    boolean descendantLimitExceeded;
    boolean descendantObservationLost;
    boolean directObservationLost;
    boolean parentExitScanned;
    // Set once a caller waits for the tree to end, so tracking outlives the entry's registration.
    volatile boolean watched;

    Entry(
        String label,
        Process process,
        StopStrategy strategy,
        @Nullable CompletableFuture<Void> exitWritten,
        int descendantLimit) {
      this.label = label;
      this.process = process;
      this.parent = processHandle(process);
      this.strategy = strategy;
      this.exitWritten = exitWritten;
      this.descendantLimit = descendantLimit;
    }
  }

  /// A bounded command tree shares the supervisor's observations from registration onward.
  public static final class CommandTracking {
    private final Entry entry;

    private CommandTracking(Entry entry) {
      this.entry = entry;
    }

    /// Refreshes the tree immediately. Exceeding the limit requires the runner to stop the command.
    public boolean refreshDescendants() {
      synchronized (entry) {
        rememberCommandDescendants(entry);
        return entry.descendantLimitExceeded;
      }
    }

    /// A cancelled command signals descendants first while its launcher still identifies the tree.
    public void killDescendantsFirst() {
      for (var child : entry.descendants.get()) {
        if (commandChildAlive(entry, child)) signal(child, true);
      }
      synchronized (entry) {
        if (!commandParentAlive(entry)) return;
      }
      try {
        entry.process.destroyForcibly();
      } catch (RuntimeException ignored) {
        // A signal attempt cannot establish whether the process has stopped.
      }
    }

    public CommandLiveness liveness() {
      return commandLiveness(entry);
    }

    /// Completes normally only when the launcher and every tracked descendant are confirmed dead.
    /// Failed or incomplete observation is permanent for this command.
    public CompletionStage<Void> termination() {
      return entry.ended.minimalCompletionStage();
    }
  }

  /// Liveness can change on a later scan. Lost observation remains sticky for the whole command.
  public record CommandLiveness(
      boolean directAlive,
      boolean descendantsAlive,
      boolean directUnknown,
      boolean descendantsUnknown,
      boolean trackedDescendants) {
    private boolean observationLost() {
      return directUnknown || descendantsUnknown;
    }

    private boolean alive() {
      return directAlive || descendantsAlive;
    }
  }

  private final Waits waits;

  private record Registry(boolean exiting, List<Entry> entries) {}

  private final AtomicReference<Registry> registry =
      new AtomicReference<>(new Registry(false, List.of()));

  public ChildProcesses(Waits waits) {
    this.waits = Objects.requireNonNull(waits);
  }

  /// The registry Studio itself uses.
  public static ChildProcesses shared() {
    return SHARED;
  }

  /// Tracks a started process until it exits. Returns a callback that deregisters it earlier.
  ///
  /// Once [#killAll] has run the process is killed at once instead, because Studio is exiting and
  /// nothing would stop it later.
  ///
  /// @param label a short name for the process, such as `ae` or `language server`
  public Runnable register(String label, Process process, StopStrategy strategy) {
    return register(label, process, strategy, null);
  }

  /// Tracks a process that can finish cleaning up after Studio has sent its protocol exit.
  public Runnable register(
      String label,
      Process process,
      StopStrategy strategy,
      @Nullable CompletableFuture<Void> exitWritten) {
    var entry =
        new Entry(
            Objects.requireNonNull(label),
            process,
            Objects.requireNonNull(strategy),
            exitWritten,
            0);
    register(entry);
    return () -> {
      // Do not forget a reparented descendant just because the direct child's consumer is done.
      if (registry.get().entries().contains(entry) && (parentAlive(entry) || !alive(entry)))
        remove(entry);
    };
  }

  public CommandTracking trackCommand(String label, Process process, int descendantLimit) {
    if (descendantLimit < 1) throw new IllegalArgumentException("limit must be positive");
    var entry =
        new Entry(
            Objects.requireNonNull(label),
            process,
            StopStrategy.closeInput(),
            null,
            descendantLimit);
    register(entry);
    return new CommandTracking(entry);
  }

  private void register(Entry entry) {
    for (; ; ) {
      var before = registry.get();
      if (before.exiting()) {
        rememberDescendants(entry);
        kill(entry);
        return;
      }
      var entries = new ArrayList<>(before.entries());
      entries.add(entry);
      if (registry.compareAndSet(before, new Registry(false, List.copyOf(entries)))) break;
    }
    rememberDescendants(entry);
    if (registry.get().exiting()) kill(entry);
    observe(entry);
  }

  /// The children that are still alive.
  public List<Running> running() {
    return snapshot().stream()
        .map(e -> new Running(e.label, e.parent == null ? -1 : e.parent.pid()))
        .toList();
  }

  public boolean isEmpty() {
    return snapshot().isEmpty();
  }

  /// Stops one owned child with the same grace period and tree cleanup as application quit. Call
  /// off the event thread. An exited or unregistered process needs no work.
  public void stop(Process process) {
    var target = find(process);
    if (target != null) stop(target);
  }

  /// Terminates a launched tree without doing process-table work or sending signals on the caller.
  public void killAsync(Process process) {
    Thread.ofVirtual()
        .name("studio-signal-child")
        .start(() -> {
          var target = find(process);
          if (target == null) signal(processHandle(process), true);
          else {
            rememberDescendants(target);
            kill(target);
          }
        });
  }

  private @Nullable Entry find(Process process) {
    return registry.get().entries().stream()
        .filter(e -> e.process == process)
        .findFirst()
        .orElse(null);
  }

  /// Completes once the process and every descendant Studio has seen of it have exited. An
  /// unregistered process is followed through its own exit only, since its tree is not tracked.
  public CompletableFuture<Void> ended(Process process) {
    var target = find(process);
    if (target == null) return process.onExit().thenApply(ignored -> null);
    target.watched = true;
    // The tracker may have seen the tree end before the flag was set and stopped looking.
    if (!stillRunning(target)) target.ended.complete(null);
    return target.ended.copy();
  }

  /// Looks at the process's descendants now, so one that the process leaves behind when it exits is
  /// still ended with its tree. Walks the process table, so call it off the event thread.
  public void remember(Process process) {
    var target = find(process);
    if (target != null) rememberDescendants(target);
  }

  /// Stops every registered child and its descendants, escalating from the strategy's polite step
  /// to terminate to kill. Blocks for at most the total of the waits plus a second, and is safe to
  /// call again or from several threads: a later call waits for the earlier one and finds nothing
  /// left to do. Call it off the event thread.
  public void stopAll() {
    var targets = snapshot();
    if (targets.isEmpty()) return;
    var threads = targets.stream().map(e -> Thread.ofVirtual().start(() -> stop(e))).toList();
    long deadline = System.nanoTime() + waits.total().plus(JOIN_SLACK).toNanos();
    try {
      for (var thread : threads) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || !thread.join(Duration.ofNanos(remaining))) break;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    // Anything still alive missed the bound or lost its stopping thread: end it without waiting.
    targets.stream().filter(ChildProcesses::alive).forEach(ChildProcesses::kill);
  }

  /// During confirmed Quit, let processes that received a protocol exit finish independently.
  /// Anything else is signalled without waiting for a pipe or for a process to exit.
  void handOffForQuit() {
    long deadline = System.nanoTime() + QUIT_HANDOFF.toNanos();
    var targets = snapshot();
    for (var target : targets) {
      if (target.exitWritten == null || target.exitWritten.isDone()) continue;
      Thread.ofVirtual().start(() -> requestExit(target));
    }
    try {
      for (var target : targets) {
        if (target.exitWritten == null || target.exitWritten.isDone() || !alive(target)) continue;
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) break;
        try {
          target.exitWritten.get(remaining, TimeUnit.NANOSECONDS);
        } catch (ExecutionException failure) {
          // A process that could not receive exit is signalled below.
        } catch (TimeoutException expired) {
          break;
        }
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } finally {
      var previous = registry.getAndSet(new Registry(true, List.of()));
      for (var target : previous.entries()) {
        if (target.exitWritten != null && target.exitWritten.state() == Future.State.SUCCESS)
          continue;
        rememberDescendants(target);
        kill(target);
      }
    }
  }

  /// Whether the process registry is closed to new children.
  public boolean exiting() {
    return registry.get().exiting();
  }

  /// Kills every registered child tree without waiting, for an abrupt exit where there is no time
  /// for politeness. Processes registered afterwards are killed on registration.
  public void killAll() {
    var previous = registry.getAndSet(new Registry(true, List.of()));
    previous.entries().forEach(ChildProcesses::kill);
  }

  private List<Entry> snapshot() {
    return registry.get().entries().stream().filter(ChildProcesses::alive).toList();
  }

  private void remove(Entry entry) {
    registry.updateAndGet(before -> {
      if (!before.entries().contains(entry)) return before;
      return new Registry(
          before.exiting(), before.entries().stream().filter(e -> e != entry).toList());
    });
  }

  private void observe(Entry entry) {
    TRACKER.schedule(
        () -> {
          if (find(entry.process) != entry && !entry.watched) return;
          rememberDescendants(entry);
          if (stillRunning(entry)) {
            observe(entry);
            return;
          }
          entry.ended.complete(null);
          remove(entry);
        },
        100,
        TimeUnit.MILLISECONDS);
  }

  private static boolean stillRunning(Entry entry) {
    if (entry.descendantLimit == 0) return alive(entry);
    var state = commandLiveness(entry);
    if (state.observationLost())
      entry.ended.completeExceptionally(
          new IllegalStateException("Studio couldn’t confirm that every process stopped."));
    return state.alive();
  }

  private void stop(Entry entry) {
    entry.stopLock.lock();
    try {
      rememberDescendants(entry);
      if (!alive(entry)) return;
      Thread.ofVirtual().start(() -> requestExit(entry));
      if (await(entry, waits.graceful())) return;
      rememberDescendants(entry);
      destroy(entry, false);
      if (await(entry, waits.terminate())) return;
      rememberDescendants(entry);
      kill(entry);
      await(entry, waits.kill());
    } catch (InterruptedException e) {
      kill(entry);
      Thread.currentThread().interrupt();
    } finally {
      entry.stopLock.unlock();
    }
  }

  private static void requestExit(Entry entry) {
    try {
      entry.strategy.requestExit(entry.process);
    } catch (IOException | RuntimeException ignored) {
      // Signal escalation does not depend on the polite step working.
    }
  }

  /// Whether the process and every handle in the tree exited within the time.
  private static boolean await(Entry entry, Duration time) throws InterruptedException {
    long deadline = System.nanoTime() + time.toNanos();
    try {
      if (!entry.process.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
        return false;
      for (var handle : entry.descendants.get()) {
        if (!handle.isAlive()) continue;
        try {
          handle.onExit().get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
          return false;
        } catch (ExecutionException e) {
          // Exit status is not needed, only that the process ended.
        }
      }
      return true;
    } catch (RuntimeException e) {
      // A process that cannot be observed cannot be confirmed stopped.
      return false;
    }
  }

  /// Ends the tree at once and does not wait.
  private static void kill(Entry entry) {
    destroy(entry, true);
  }

  private static void rememberDescendants(Entry entry) {
    if (entry.descendantLimit > 0) {
      synchronized (entry) {
        rememberCommandDescendants(entry);
      }
      return;
    }
    if (entry.parent == null || !entry.parent.isAlive()) return;
    try (var stream = entry.parent.descendants()) {
      var found = stream.toList();
      if (found.isEmpty() && entry.descendants.get().isEmpty()) return;
      entry.descendants.updateAndGet(previous -> {
        var handles = new LinkedHashSet<ProcessHandle>();
        previous.stream().filter(ProcessHandle::isAlive).forEach(handles::add);
        handles.addAll(found);
        return List.copyOf(handles);
      });
    } catch (RuntimeException e) {
      // Retain the previous observation if the process table cannot be read.
    }
  }

  private static void rememberCommandDescendants(Entry entry) {
    scanCommandDescendants(entry, commandParentAlive(entry));
  }

  private static void scanCommandDescendants(Entry entry, boolean parentAlive) {
    // Take one last snapshot after observing launcher exit. A later scan cannot find more
    // descendants through a launcher that is gone.
    if (entry.parentExitScanned) return;
    entry.parentExitScanned = !parentAlive;
    var handles = new LinkedHashSet<>(entry.descendants.get());
    try (var stream = entry.process.descendants()) {
      var found = stream.iterator();
      int scanned = 0;
      while (found.hasNext()) {
        if (scanned++ == entry.descendantLimit) {
          entry.descendantLimitExceeded = true;
          break;
        }
        var child = found.next();
        if (handles.size() == entry.descendantLimit && !handles.contains(child)) {
          entry.descendantLimitExceeded = true;
          break;
        }
        handles.add(child);
      }
    } catch (RuntimeException failure) {
      entry.descendantObservationLost = true;
    }
    entry.descendants.set(List.copyOf(handles));
  }

  private static CommandLiveness commandLiveness(Entry entry) {
    synchronized (entry) {
      boolean parentAlive = commandParentAlive(entry);
      if (!parentAlive) scanCommandDescendants(entry, false);
      boolean childAlive = false;
      var descendants = entry.descendants.get();
      for (var child : descendants) childAlive |= commandChildAlive(entry, child);
      return new CommandLiveness(
          parentAlive,
          childAlive,
          entry.directObservationLost,
          entry.descendantObservationLost || entry.descendantLimitExceeded,
          !descendants.isEmpty());
    }
  }

  private static boolean commandChildAlive(Entry entry, ProcessHandle child) {
    try {
      return child.isAlive();
    } catch (RuntimeException failure) {
      synchronized (entry) {
        entry.descendantObservationLost = true;
      }
      return true;
    }
  }

  private static boolean commandParentAlive(Entry entry) {
    try {
      return entry.process.isAlive();
    } catch (RuntimeException failure) {
      entry.directObservationLost = true;
      return true;
    }
  }

  /// Parent first, so that a supervising parent cannot restart what is being ended.
  private static void destroy(Entry entry, boolean forcibly) {
    signal(entry.parent, forcibly);
    for (var handle : entry.descendants.get()) signal(handle, forcibly);
  }

  private static void signal(@Nullable ProcessHandle handle, boolean forcibly) {
    if (handle == null) return;
    try {
      if (forcibly) handle.destroyForcibly();
      else handle.destroy();
    } catch (RuntimeException e) {
      // Already gone, or not ours to signal.
    }
  }

  private static boolean alive(Entry entry) {
    if (entry.descendantLimit > 0) return commandLiveness(entry).alive();
    return parentAlive(entry) || entry.descendants.get().stream().anyMatch(ProcessHandle::isAlive);
  }

  private static boolean parentAlive(Entry entry) {
    return entry.parent == null ? entry.process.isAlive() : entry.parent.isAlive();
  }

  private static @Nullable ProcessHandle processHandle(Process process) {
    try {
      return process.toHandle();
    } catch (UnsupportedOperationException unsupported) {
      // An injected Process adapter need not represent an operating-system child.
      return null;
    }
  }
}
