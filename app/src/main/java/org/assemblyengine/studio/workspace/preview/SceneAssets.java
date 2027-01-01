package org.assemblyengine.studio.workspace.preview;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.workspace.command.ArchiveSelection;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.BlockListGame;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Checked;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Decision;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Eligibility;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Surface;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Owns one site's archive choice on the event thread. A choice can be recorded before it can enter
/// a scene. Only the current check can publish a validated path, even if a superseded filesystem
/// operation cannot be interrupted.
public final class SceneAssets implements AutoCloseable {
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

  /// Captures the desktop's block list on the event thread. Inspection uses that list on a worker.
  /// Publication also checks that the desktop still accepts the same list.
  public record GameCheck(Supplier<BlockListGame> read, BooleanSupplier current) {}

  private sealed interface State permits Check, Resolved {
    Choice choice();
  }

  private record Check(Choice choice, Read<Resolved> read) implements State {}

  private record Resolved(
      Choice choice,
      @Nullable Checked archive,
      @Nullable String problem,
      boolean savedHintDismissed)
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

  public record WriteProblem(String message, Throwable cause, Runnable retry) {}

  private record Write(Setting setting, SaveQueue.Write action, String message) {}

  private final SiteScope site;
  private final AssetArchiveStore store;
  private final GameAssets games;
  private final ThreadPoolExecutor reads;
  private final int checkMillis;
  private final Runnable changed;
  private final BiConsumer<Setting, @Nullable WriteProblem> writeProblem;
  private final EnumMap<Setting, Write> writes = new EnumMap<>(Setting.class);
  private final List<Runnable> renderListeners = new ArrayList<>();
  private State state = Resolved.empty(Default.AUTOMATIC);
  private @Nullable Supplier<GameCheck> gameCheck;
  private @Nullable Read<Decision> pendingPick;
  private @Nullable WriteProblem archiveWriteProblem;
  private long revision;
  private boolean hintDismissed;
  private boolean closed;

  SceneAssets(
      SiteScope site,
      AssetArchiveStore store,
      GameAssets games,
      Runnable changed,
      BiConsumer<Setting, @Nullable WriteProblem> writeProblem) {
    this(site, store, games, changed, writeProblem, READS, CHECK_MILLIS);
  }

  SceneAssets(
      SiteScope site,
      AssetArchiveStore store,
      GameAssets games,
      Runnable changed,
      BiConsumer<Setting, @Nullable WriteProblem> writeProblem,
      ThreadPoolExecutor reads,
      int checkMillis) {
    this(site, store, games, changed, writeProblem, reads, checkMillis, true);
  }

  private SceneAssets(
      SiteScope site,
      AssetArchiveStore store,
      GameAssets games,
      Runnable changed,
      BiConsumer<Setting, @Nullable WriteProblem> writeProblem,
      ThreadPoolExecutor reads,
      int checkMillis,
      boolean restore) {
    this.site = site;
    this.store = store;
    this.games = games;
    this.changed = changed;
    this.writeProblem = writeProblem;
    this.reads = reads;
    this.checkMillis = checkMillis;
    if (restore && store.file() != null) check(Default.RESTORE, this::readSaved);
  }

  public static SceneAssets standaloneRender(Path site, AssetArchiveStore store) {
    return new SceneAssets(
        SiteScope.legacy(site),
        store,
        GameAssets.in(null),
        () -> {},
        (setting, problem) -> {},
        READS,
        CHECK_MILLIS,
        false);
  }

  void checkGameWith(Supplier<GameCheck> check) {
    gameCheck = check;
  }

  public long revision() {
    return revision;
  }

  public Runnable onRenderArchiveChange(Runnable listener) {
    renderListeners.add(listener);
    return () -> renderListeners.remove(listener);
  }

  /// Render may start from a checked site choice. A borrowed archive follows the preview's accepted
  /// block list, which need not be the one used by the saved plan.
  public Optional<Checked> renderArchive() {
    if (!(state.choice() instanceof Picked)) return Optional.empty();
    var archive = validated();
    if (archive == null || !ArchiveSelection.usableRenderPath(archive.path()))
      return Optional.empty();
    return Optional.of(archive);
  }

  public @Nullable WriteProblem archiveWriteProblem() {
    return archiveWriteProblem;
  }

  Optional<Path> selected() {
    if (state.choice() instanceof Picked picked) return Optional.of(picked.path());
    return Optional.ofNullable(validated()).map(Checked::path);
  }

  @Nullable Checked validated() {
    return state instanceof Resolved resolved ? resolved.archive() : null;
  }

  boolean checking() {
    return state instanceof Check;
  }

  @Nullable String checkProblem() {
    return state instanceof Resolved resolved ? resolved.problem() : null;
  }

  /// A missing or changed accepted block list invalidates a borrowed archive immediately. A site's
  /// explicit choice, including removal, takes precedence over borrowing.
  void useRegistry(@Nullable String registry) {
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
    nextChoice();
    var picked = new Picked(site.root().resolve(path).toAbsolutePath().normalize());
    check(picked, () -> validate(picked, false));
    return savePicked(picked);
  }

  /// The returned cancellation retires a pending check. Once shared, the queued write belongs to
  /// the site and survives closure of the originating form.
  public Runnable pick(
      Path path, Surface surface, @Nullable String planGame, Consumer<Decision> report) {
    if (closed) return () -> {};
    nextChoice();
    if (surface == Surface.RENDER && !ArchiveSelection.usableRenderPath(path)) {
      report.accept(Decision.refuse("Choose a valid path to the asset archive."));
      return () -> {};
    }
    var file = site.root().resolve(path).toAbsolutePath().normalize();
    var rules = gameCheck == null ? null : gameCheck.get();
    var request =
        new Read<Decision>(
            () ->
                ArchiveSelection.inspect(
                    file, surface, planGame, rules == null ? null : rules.read()),
            approval -> finishPick(surface, rules, approval, report),
            Decision::refuse);
    pendingPick = request;
    request.start();
    return () -> {
      if (pendingPick == request) {
        pendingPick = null;
        request.cancel();
      }
    };
  }

  private void finishPick(
      Surface surface, @Nullable GameCheck rules, Decision approval, Consumer<Decision> report) {
    pendingPick = null;
    if (closed) return;
    if (approval.eligibility() != Eligibility.REFUSED
        && rules != null
        && !rules.current().getAsBoolean())
      approval = Decision.refuse("The block list changed. Choose the archive again.");
    if (approval.eligibility() == Eligibility.SHARED) {
      cancelCheck();
      // A decision to share always carries the archive it shares.
      var archive = Objects.requireNonNull(approval.archive());
      var picked = new Picked(archive.path());
      state = new Resolved(picked, archive, null, false);
      savePicked(picked);
      publish();
    } else if (surface == Surface.PREVIEW) {
      // Every decision that doesn't share says why.
      approval = Decision.refuse(Objects.requireNonNull(approval.message()));
    }
    report.accept(approval);
  }

  private CompletableFuture<Void> savePicked(Picked picked) {
    return save(
        new Write(
            Setting.ARCHIVE,
            () -> store.save(picked.path()),
            "Studio couldn’t save the asset archive for this site."));
  }

  private void nextChoice() {
    revision++;
    if (pendingPick != null) pendingPick.fail("The site archive choice changed. Choose again.");
  }

  void clear() {
    if (closed) return;
    nextChoice();
    reset(Default.REMOVED);
    save(
        new Write(
            Setting.ARCHIVE,
            store::clear,
            "Studio couldn’t remove the saved asset archive for this site."));
    publish();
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
            "Studio couldn’t save your choice to hide this hint."));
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
      return validate(new Picked(site.root().resolve(saved.get()).toAbsolutePath()), dismissed);
    }
    var choice = store.removed() ? Default.REMOVED : Default.AUTOMATIC;
    return new Resolved(choice, null, null, dismissed);
  }

  private Resolved readKnown(Borrowed choice) {
    var archive =
        GameAssets.registryGame(site, choice.registry())
            .flatMap(games::known)
            .map(path -> previewArchive(path.toAbsolutePath().normalize()))
            .orElse(null);
    return new Resolved(choice, archive, null, false);
  }

  private static Resolved validate(Picked choice, boolean dismissed) {
    var path = choice.path();
    var archive = previewArchive(path);
    if (archive != null) return new Resolved(choice, archive, null, dismissed);
    return new Resolved(
        choice, null, "This file is not a readable asset archive: " + path, dismissed);
  }

  /// Restore recognizes an existing explicit setting, including older archives without metadata.
  /// The desktop's current block list constrains new choices rather than restoring preferences.
  private static @Nullable Checked previewArchive(Path path) {
    var result = ArchiveSelection.inspect(path, Surface.PREVIEW, null, null);
    return result.eligibility() == Eligibility.SHARED ? result.archive() : null;
  }

  private CompletableFuture<Void> save(Write write) {
    writes.put(write.setting(), write);
    reportWriteProblem(write.setting(), null);
    var saved = store.queueWrite(write.action());
    saved.whenComplete((ignored, failure) -> {
      if (failure != null)
        SwingUtilities.invokeLater(() -> {
          if (current(write)) {
            reportWriteProblem(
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

  private void reportWriteProblem(Setting setting, @Nullable WriteProblem problem) {
    writeProblem.accept(setting, problem);
    if (setting == Setting.ARCHIVE && archiveWriteProblem != problem) {
      archiveWriteProblem = problem;
      notifyRender();
    }
  }

  private boolean current(Write write) {
    return !closed && writes.get(write.setting()) == write;
  }

  private void check(Choice choice, Supplier<Resolved> read) {
    cancelCheck();
    var request =
        new Check(
            choice, new Read<>(read, this::finish, problem -> Resolved.failed(choice, problem)));
    state = request;
    request.read().start();
  }

  private void finish(Resolved result) {
    state = result;
    hintDismissed |= result.savedHintDismissed();
    publish();
  }

  private void publish() {
    changed.run();
    notifyRender();
  }

  private void notifyRender() {
    List.copyOf(renderListeners).forEach(Runnable::run);
  }

  private void reset(Choice choice) {
    cancelCheck();
    state = Resolved.empty(choice);
  }

  private void cancelCheck() {
    if (state instanceof Check pending) pending.read().cancel();
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    cancelCheck();
    if (pendingPick != null) pendingPick.cancel();
    writes.clear();
    renderListeners.clear();
  }

  /// Cancellation retires the delivery even if the worker already posted an event or the filesystem
  /// operation cannot be interrupted.
  private final class Read<T> {
    private final Timer deadline;
    private final FutureTask<Void> task;
    private final Consumer<T> publish;
    private final Function<String, T> failureResult;
    private boolean retired;

    Read(Supplier<T> read, Consumer<T> publish, Function<String, T> failureResult) {
      this.publish = publish;
      this.failureResult = failureResult;
      deadline = new Timer(checkMillis, event -> fail("The archive check timed out."));
      deadline.setRepeats(false);
      task = new FutureTask<>(() -> read(read), null);
    }

    private void start() {
      try {
        reads.execute(task);
        deadline.start();
      } catch (RejectedExecutionException refused) {
        SwingUtilities.invokeLater(() -> fail("Studio couldn’t start the archive check."));
      }
    }

    private void read(Supplier<T> read) {
      try {
        var result = read.get();
        SwingUtilities.invokeLater(() -> complete(result));
      } catch (Throwable failure) {
        SwingUtilities.invokeLater(() -> fail(failure.toString()));
        if (failure instanceof Error fatal) {
          var thread = Thread.currentThread();
          thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
        }
      }
    }

    private void complete(T result) {
      if (retired) return;
      retired = true;
      deadline.stop();
      publish.accept(result);
    }

    private void fail(String problem) {
      if (retired) return;
      cancel();
      publish.accept(failureResult.apply(problem));
    }

    private void cancel() {
      retired = true;
      deadline.stop();
      if (reads.remove(task)) task.cancel(false);
      else if (!task.isDone()) SceneClient.interruptRead(task);
    }
  }
}
