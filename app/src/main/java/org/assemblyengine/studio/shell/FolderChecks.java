package org.assemblyengine.studio.shell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.lifecycle.BackgroundRead;

/// Owns the folder checks that are in flight for the recent sites.
///
/// At most one check runs per choice. An answer reaches its choice on the event thread only if that
/// check is still the current one, so a replaced or stopped check never changes a row that now
/// belongs to a newer check.
final class FolderChecks {
  private static final ThreadPoolExecutor READERS = readers();
  private static final Duration LIMIT = Duration.ofSeconds(10);

  private final Function<Path, FolderCheck> start;
  final boolean worlds;
  private final Map<RecentChoice, FolderCheck> inFlight = new HashMap<>();

  FolderChecks(Function<Path, FolderCheck> start) {
    this(start, false);
  }

  private FolderChecks(Function<Path, FolderCheck> start, boolean worlds) {
    this.start = start;
    this.worlds = worlds;
  }

  /// Checks on a shared pool of daemon threads, so a stalled disk delays only its own row.
  static FolderChecks onDisk(WorldOpening opening) {
    return new FolderChecks(
        path -> {
          var read = new BackgroundRead<>(READERS, LIMIT, () -> canSelect(path, opening));
          return new FolderCheck(read.result(), read::cancel);
        },
        opening == WorldOpening.WORLDS);
  }

  boolean running(RecentChoice choice) {
    return inFlight.containsKey(choice);
  }

  /// Starts a check, replacing any running one for the choice. `answer` runs on the event thread
  /// with the state the folder was found in.
  void begin(RecentChoice choice, BiConsumer<RecentChoice, RecentChoice.State> answer) {
    stop(choice);
    var attempt = start.apply(choice.site().path());
    inFlight.put(choice, attempt);
    attempt
        .result()
        .whenCompleteAsync(
            (found, failure) -> {
              if (inFlight.get(choice) != attempt) return;
              inFlight.remove(choice);
              answer.accept(
                  choice,
                  failure != null
                      ? failed(failure)
                      : found ? RecentChoice.State.AVAILABLE : RecentChoice.State.MISSING);
            },
            SwingUtilities::invokeLater);
  }

  private static RecentChoice.State failed(Throwable failure) {
    var cause = failure instanceof CompletionException ? failure.getCause() : failure;
    return cause instanceof NewerWorld.Refused
        ? RecentChoice.State.NEWER
        : RecentChoice.State.UNREACHABLE;
  }

  void stop(RecentChoice choice) {
    var attempt = inFlight.remove(choice);
    if (attempt != null) attempt.stop().run();
  }

  void stopAll() {
    var current = List.copyOf(inFlight.values());
    inFlight.clear();
    current.forEach(attempt -> attempt.stop().run());
  }

  private static ThreadPoolExecutor readers() {
    var pool =
        new ThreadPoolExecutor(
            8,
            8,
            30,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(1000),
            Thread.ofPlatform().daemon().name("studio-recent-site-", 0).factory());
    pool.allowCoreThreadTimeOut(true);
    return pool;
  }

  /// A candidate may be invalid or interrupted. Only the opening worker asks the Engine.
  static boolean canSelect(Path folder, WorldOpening opening) throws IOException {
    if (opening == WorldOpening.WORLDS && NewerWorld.inspectionRoot(folder).isPresent())
      return true;
    NewerWorld.requireOlderForm(folder);
    var siteFile = folder.resolve("site.ae");
    try {
      return Files.readAttributes(siteFile, BasicFileAttributes.class).isRegularFile()
          && Files.isReadable(siteFile)
          && siteFile.toRealPath().startsWith(folder.toRealPath());
    } catch (NoSuchFileException gone) {
      return false;
    }
  }
}
