package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneTile;

/// Owns one site's archive choice on the event thread. A choice can be recorded before it can enter
/// a scene. Only the current check can publish a validated path, even if a superseded filesystem
/// operation cannot be interrupted.
final class SceneAssets implements AutoCloseable {
  private static final ThreadPoolExecutor READS =
      new ThreadPoolExecutor(
          2,
          2,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(16),
          Thread.ofPlatform().daemon().name("studio-scene-archive-", 0).factory());
  private static final int CHECK_MILLIS = 5000;

  private sealed interface Choice permits Default, Picked, Borrowed {}

  private enum Default implements Choice {
    RESTORE,
    AUTOMATIC,
    REMOVED
  }

  private record Picked(Path path) implements Choice {}

  private record Borrowed(String registry) implements Choice {}

  /// The scene retains this instance for the lifetime of its atlas. Choosing a replacement at the
  /// same path still creates a new atlas.
  record Validated(Path path) {}

  private sealed interface State permits Check, Resolved {
    Choice choice();
  }

  private record Resolved(
      Choice choice, Validated archive, String problem, boolean savedHintDismissed)
      implements State {
    static Resolved empty(Choice choice) {
      return new Resolved(choice, null, null, false);
    }

    static Resolved failed(Choice choice, String problem) {
      return new Resolved(choice, null, problem, false);
    }
  }

  enum Setting {
    ARCHIVE,
    HINT
  }

  record WriteProblem(String message, Throwable cause, Runnable retry) {}

  private record Write(Setting setting, SaveQueue.Write action, String message) {}

  private final Path site;
  private final AssetArchiveStore store;
  private final GameAssets games;
  private final ThreadPoolExecutor reads;
  private final int checkMillis;
  private final Runnable changed;
  private final BiConsumer<Setting, WriteProblem> writeProblem;
  private final EnumMap<Setting, Write> writes = new EnumMap<>(Setting.class);
  private State state = Resolved.empty(Default.AUTOMATIC);
  private boolean hintDismissed;
  private boolean closed;

  SceneAssets(
      Path site,
      AssetArchiveStore store,
      GameAssets games,
      Runnable changed,
      BiConsumer<Setting, WriteProblem> writeProblem) {
    this(site, store, games, changed, writeProblem, READS, CHECK_MILLIS);
  }

  SceneAssets(
      Path site,
      AssetArchiveStore store,
      GameAssets games,
      Runnable changed,
      BiConsumer<Setting, WriteProblem> writeProblem,
      ThreadPoolExecutor reads,
      int checkMillis) {
    this.site = site;
    this.store = store;
    this.games = games;
    this.changed = changed;
    this.writeProblem = writeProblem;
    this.reads = reads;
    this.checkMillis = checkMillis;
    if (store.file() != null) check(Default.RESTORE, this::readSaved);
  }

  Optional<Path> selected() {
    if (state.choice() instanceof Picked picked) return Optional.of(picked.path());
    return Optional.ofNullable(validated()).map(Validated::path);
  }

  Validated validated() {
    return state instanceof Resolved resolved ? resolved.archive() : null;
  }

  boolean checking() {
    return state instanceof Check;
  }

  String checkProblem() {
    return state instanceof Resolved resolved ? resolved.problem() : null;
  }

  /// A missing or changed accepted block list invalidates a borrowed archive immediately. A site's
  /// explicit choice, including removal, takes precedence over borrowing.
  void useRegistry(String registry) {
    var choice = state.choice();
    if (closed
        || games.directory() == null
        || choice instanceof Picked
        || choice == Default.REMOVED
        || choice == Default.RESTORE) return;
    if (registry == null) {
      if (choice instanceof Borrowed) reset(Default.AUTOMATIC);
      return;
    }
    var borrowed = new Borrowed(registry);
    if (!borrowed.equals(choice)) check(borrowed, () -> readKnown(borrowed));
  }

  CompletableFuture<Void> choose(Path path) {
    if (closed) return CompletableFuture.completedFuture(null);
    var picked = new Picked(path.toAbsolutePath().normalize());
    var saved =
        save(
            new Write(
                Setting.ARCHIVE,
                () -> store.save(picked.path()),
                "Studio could not save the asset archive for this site."));
    check(picked, () -> validate(picked, false));
    return saved;
  }

  void clear() {
    if (closed) return;
    reset(Default.REMOVED);
    save(
        new Write(
            Setting.ARCHIVE,
            store::clear,
            "Studio could not remove the saved asset archive for this site."));
    changed.run();
  }

  boolean hintDismissed() {
    return hintDismissed;
  }

  void dismissHint() {
    if (closed) return;
    hintDismissed = true;
    save(
        new Write(
            Setting.HINT,
            store::dismissHint,
            "Studio could not save your choice to hide this hint."));
  }

  /// Cancel the preview's wait without undoing a choice already accepted by the settings queue.
  void cancelOpeningCheck() {
    if (state instanceof Check check) {
      var choice = check.choice();
      reset(choice instanceof Borrowed ? Default.AUTOMATIC : choice);
    }
  }

  /// Retry can pick up a repaired file or a newly installed archive for the same game.
  void retry() {
    if (closed || checking()) return;
    switch (state.choice()) {
      case Picked picked -> check(picked, () -> validate(picked, false));
      case Borrowed ignored -> reset(Default.AUTOMATIC);
      case Default choice -> {
        if (choice == Default.RESTORE) check(choice, this::readSaved);
      }
    }
  }

  private Resolved readSaved() {
    var saved = store.read();
    boolean dismissed = store.hintDismissed();
    if (saved.isPresent()) {
      // Scene requests resolve relative asset paths against the site.
      return validate(new Picked(site.resolve(saved.get()).toAbsolutePath()), dismissed);
    }
    var choice = store.removed() ? Default.REMOVED : Default.AUTOMATIC;
    return new Resolved(choice, null, null, dismissed);
  }

  private Resolved readKnown(Borrowed choice) {
    var archive =
        GameAssets.registryGame(site, choice.registry())
            .flatMap(games::known)
            .filter(SceneAssets::readableZip)
            .map(path -> new Validated(path.toAbsolutePath().normalize()))
            .orElse(null);
    return new Resolved(choice, archive, null, false);
  }

  private static Resolved validate(Picked choice, boolean dismissed) {
    var path = choice.path();
    if (readableZip(path)) return new Resolved(choice, new Validated(path), null, dismissed);
    return new Resolved(
        choice, null, "This file is not a readable asset archive: " + path, dismissed);
  }

  private static boolean readableZip(Path path) {
    try {
      SceneTile.requireRegularFile(path);
      try (var zip = new ZipFile(path.toFile())) {
        return zip.size() > 0;
      }
    } catch (IOException | RuntimeException unreadable) {
      return false;
    }
  }

  private CompletableFuture<Void> save(Write write) {
    writes.put(write.setting(), write);
    writeProblem.accept(write.setting(), null);
    var saved = store.queueWrite(write.action());
    saved.whenComplete((ignored, failure) -> {
      if (failure != null)
        SwingUtilities.invokeLater(() -> {
          if (current(write)) {
            writeProblem.accept(
                write.setting(),
                new WriteProblem(
                    write.message(),
                    failure,
                    () -> {
                      if (current(write))
                        save(new Write(write.setting(), write.action(), write.message()));
                    }));
          }
        });
    });
    return saved;
  }

  private boolean current(Write write) {
    return !closed && writes.get(write.setting()) == write;
  }

  private void check(Choice choice, Supplier<Resolved> read) {
    cancelCheck();
    var request = new Check(choice, read);
    state = request;
    try {
      reads.execute(request.task);
      request.deadline.start();
    } catch (RejectedExecutionException refused) {
      SwingUtilities.invokeLater(
          () -> finish(request, Resolved.failed(choice, refused.toString())));
    }
  }

  private void finish(Check request, Resolved result) {
    if (closed || state != request) return;
    request.deadline.stop();
    state = result;
    hintDismissed |= result.savedHintDismissed();
    changed.run();
  }

  private void reset(Choice choice) {
    cancelCheck();
    state = Resolved.empty(choice);
  }

  private void cancelCheck() {
    if (state instanceof Check request) request.cancel();
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    cancelCheck();
    writes.clear();
  }

  private final class Check implements State {
    private final Choice choice;
    private final Timer deadline;
    private final FutureTask<Void> task;

    Check(Choice choice, Supplier<Resolved> read) {
      this.choice = choice;
      deadline =
          new Timer(
              checkMillis,
              event -> {
                if (state != this || closed) return;
                cancel();
                finish(this, Resolved.failed(choice, "The archive check timed out."));
              });
      deadline.setRepeats(false);
      task = new FutureTask<>(() -> read(read), null);
    }

    @Override
    public Choice choice() {
      return choice;
    }

    private void read(Supplier<Resolved> read) {
      try {
        var result = read.get();
        SwingUtilities.invokeLater(() -> finish(this, result));
      } catch (Throwable failure) {
        SwingUtilities.invokeLater(() -> finish(this, Resolved.failed(choice, failure.toString())));
        if (failure instanceof Error fatal) {
          var thread = Thread.currentThread();
          thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
        }
      }
    }

    private void cancel() {
      deadline.stop();
      if (reads.remove(task)) task.cancel(false);
      else if (!task.isDone()) SceneClient.interruptRead(task);
    }
  }
}
