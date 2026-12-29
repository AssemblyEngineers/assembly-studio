package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Path;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.lsp.SiteWatcher;

/// Coalesces site file events and command completions into UI refreshes without an engine session.
/// Subscribe on construction of the workspace and close with it. Callbacks run on the EDT; disk
/// discovery belongs in the subscriber's background worker. The initial watch registration also
/// requests a refresh, closing the gap between opening the site and watching it.
public final class ArtifactWatcher implements AutoCloseable {
  private static final int DEBOUNCE_MILLIS = 150;
  // The longest a change waits to be told. The debounce starts again with each event, so without
  // this a file written to without pause would never be told of at all.
  static final int LONGEST_WAIT_MILLIS = 1000;

  // Past this many paths a batch is no cheaper to filter than to check whole.
  private static final int MOST_PATHS = 4096;

  /// The wait for a quiet moment, which a test replaces with one it fires itself.
  interface Debounce {
    /// Starts the wait again, to end after `millis`, which is more than none.
    void restart(int millis);

    void stop();
  }

  /// What changed and has not been told of yet, and when to tell of it. All of it is touched only
  /// on the event thread. It is apart from the watching of files so that its timing can be tested
  /// with a clock and a wait the test moves, and no sleeping.
  static final class Batches {
    private final java.util.function.LongSupplier nanoTime;
    private final Debounce debounce;
    private final Consumer<java.util.List<Path>> tell;
    private final java.util.ArrayList<Path> pending = new java.util.ArrayList<>();
    private boolean unknown;
    // When the first change not yet told of arrived, in nanoseconds, or 0 when there is none.
    private long waitingSince;

    /// @param debounce makes the wait from what to run when it ends
    /// @param tell receives each batch: its paths, or null when they are not known
    Batches(
        java.util.function.LongSupplier nanoTime,
        java.util.function.Function<Runnable, Debounce> debounce,
        Consumer<java.util.List<Path>> tell) {
      this.nanoTime = nanoTime;
      this.debounce = debounce.apply(this::flush);
      this.tell = tell;
    }

    /// Something changed. The watcher sends no path for a change of folders and for its first
    /// registration: something changed and it cannot say what. That is not the same as nothing
    /// having changed, which an empty batch would be read as.
    void changed(java.util.List<Path> paths) {
      if (paths.isEmpty() || pending.size() + paths.size() > MOST_PATHS) unknown = true;
      else pending.addAll(paths);
      schedule();
    }

    /// Starts the wait for a quiet moment again, cut short so that the first change still waiting
    /// is told of no later than [#LONGEST_WAIT_MILLIS] after it came.
    private void schedule() {
      long now = nanoTime.getAsLong();
      if (waitingSince == 0) waitingSince = now == 0 ? 1 : now;
      int delay = delay((now - waitingSince) / 1_000_000);
      if (delay == 0) {
        // Told here and not by a wait of no length: starting a timer again takes back a firing
        // it has already posted, so events that keep coming would put it off without end.
        debounce.stop();
        flush();
        return;
      }
      debounce.restart(delay);
    }

    private void flush() {
      var batch = unknown ? null : java.util.List.copyOf(pending);
      pending.clear();
      unknown = false;
      waitingSince = 0;
      tell.accept(batch);
    }

    void stop() {
      debounce.stop();
    }
  }

  private static Debounce swingTimer(Runnable ended) {
    var timer = new Timer(DEBOUNCE_MILLIS, event -> ended.run());
    timer.setRepeats(false);
    return new Debounce() {
      @Override
      public void restart(int millis) {
        timer.setInitialDelay(millis);
        timer.restart();
      }

      @Override
      public void stop() {
        timer.stop();
      }
    };
  }

  private final Path root;
  private final Function<Path, OptionalLong> writtenAt;
  private final Runnable endDates;
  private final SiteWatcher watcher;
  private final Batches batches;
  private final CopyOnWriteArrayList<Consumer<java.util.List<Path>>> listeners =
      new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<java.util.function.LongConsumer> designListeners =
      new CopyOnWriteArrayList<>();
  // The watcher acknowledges its registration with an empty event before reporting changes.
  private boolean registering = true;
  private Consumer<java.util.List<Path>> inputsObserved = paths -> {};
  private volatile boolean closed;

  /// @param writtenAt when Studio wrote a file that still is as it left it
  /// @param endDates makes `writtenAt` answer for no file written until now
  public ArtifactWatcher(
      Path root,
      Function<Path, OptionalLong> writtenAt,
      Runnable endDates,
      Consumer<Exception> failure)
      throws IOException {
    this.root = root;
    this.writtenAt = writtenAt;
    this.endDates = endDates;
    batches =
        new Batches(
            System::nanoTime,
            ArtifactWatcher::swingTimer,
            batch -> {
              if (!closed) listeners.forEach(listener -> listener.accept(batch));
            });
    watcher =
        SiteWatcher.forWorkspace(
            root,
            changes -> {
              if (registering) {
                registering = false;
                refresh();
                return;
              }
              seen(
                  changes.stream()
                      .map(change -> Path.of(java.net.URI.create((String) change.get("uri"))))
                      .toList());
            },
            this::lost,
            exception ->
                SwingUtilities.invokeLater(() -> {
                  if (!closed) failure.accept(exception);
                }));
    Thread.ofVirtual().name("site-artifacts").start(watcher::run);
  }

  /// Returns an unsubscribe callback. Closing the watcher also releases every subscription.
  ///
  /// @param listener receives the paths that changed since it was last called, or null when they
  ///   are not known: a command finished, events were lost, or there were too many to list
  public Runnable onChange(Consumer<java.util.List<Path>> listener) {
    if (closed) return () -> {};
    listeners.add(listener);
    if (closed) listeners.remove(listener);
    refresh();
    return () -> listeners.remove(listener);
  }

  void onDesignChange(java.util.function.LongConsumer listener) {
    if (!closed) designListeners.add(listener);
  }

  /// Retire evidence as soon as a disk event arrives. The catalog read stays debounced, and a
  /// command's refresh request cannot stand in for an observation that inputs changed.
  void onFilesObserved(Consumer<java.util.List<Path>> listener) {
    inputsObserved = listener;
  }

  /// What the watch thread does with a notice. A test calls it for one that comes late.
  void seen(java.util.List<Path> paths) {
    long observed = System.nanoTime();
    var dates =
        paths.stream()
            .filter(path -> path.startsWith(root) && designFile(root.relativize(path)))
            .map(writtenAt)
            .toList();
    // A folder moved away and back leaves each file's stamp as it was, and what stood there in
    // between is reported under the other folder's name. So one design file without a date ends
    // them all.
    if (dates.stream().anyMatch(OptionalLong::isEmpty)) endDates.run();
    // A notice can come long after its write. A file Studio wrote and nothing has touched since
    // changed no later than that write. The latest change among the design files counts.
    var changed =
        dates.stream()
            .mapToLong(date -> date.orElse(observed))
            .reduce((first, second) -> first - second >= 0 ? first : second);
    reportFiles(paths, changed);
  }

  /// What the watch thread does when events were lost: a design file may have changed, or moved.
  void lost() {
    endDates.run();
    reportFiles(java.util.List.of(), OptionalLong.of(System.nanoTime()));
  }

  private void reportFiles(java.util.List<Path> paths, OptionalLong changed) {
    SwingUtilities.invokeLater(() -> {
      if (closed) return;
      inputsObserved.accept(paths.isEmpty() ? null : paths);
      changed.ifPresent(at -> designListeners.forEach(listener -> listener.accept(at)));
      batches.changed(paths);
    });
  }

  /// Requests the same debounced refresh after a local command or mutation finishes.
  public void refresh() {
    if (closed) return;
    SwingUtilities.invokeLater(() -> {
      if (!closed) batches.changed(java.util.List.of());
    });
  }

  /// How long to wait for quiet after an event that came `waited` milliseconds after the first one
  /// still untold.
  static int delay(long waited) {
    return (int) Math.max(0, Math.min(DEBOUNCE_MILLIS, LONGEST_WAIT_MILLIS - waited));
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    listeners.clear();
    designListeners.clear();
    SwingUtilities.invokeLater(batches::stop);
    // WatchService.close can wait for its event thread, so never close it on the EDT.
    Thread.ofVirtual()
        .start(() -> {
          try {
            watcher.close();
          } catch (IOException ignored) {
          }
        });
  }

  /// Whether a changed path is one the engine reads as part of the design: a design file or a kit
  /// file. One under any folder whose name starts with a dot is neither: the agent's runtime writes
  /// under `.claude`, and such a file there marked an open review as needing another check.
  static boolean designFile(Path relative) {
    var name = relative.toString();
    if (!name.endsWith(".ae") && !name.endsWith(".aekit")) return false;
    for (int i = 0; i < relative.getNameCount() - 1; i++)
      if (relative.getName(i).toString().startsWith(".")) return false;
    return true;
  }
}
