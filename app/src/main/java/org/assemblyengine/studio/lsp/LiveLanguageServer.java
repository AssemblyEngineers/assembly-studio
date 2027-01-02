package org.assemblyengine.studio.lsp;

import static org.assemblyengine.studio.lsp.LspValues.integer;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ObjLongConsumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lsp.CheckProgress.RefreshStamp;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Buffer;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Publication;
import org.jspecify.annotations.Nullable;

/// A bounded, asynchronous stdio connection to an explicitly selected AE command.
///
/// The command is `ae serve`, started without a snapshot or registry. The stored files it compiles
/// against are chosen afterwards with [#setContext], so one process serves whichever context the
/// maintainer picks.
///
/// Nothing a caller on the event thread does here waits for the process. Every message goes into an
/// [Outbox] and the writer thread encodes and writes it, so a slow pipe delays the writes and
/// leaves the callers alone. Locks on this object are held for in-memory work only, never across a
/// write, a wait or a process start.
///
/// Once initialized, a process that exits unexpectedly is started again with the open documents and
/// chosen context. A failed handshake stops immediately, as do three crashes in a minute.
///
/// `ae serve` writes the site's scene tiles and cells files from processes of its own. A caller
/// does not wait for a process it closes or replaces, so a process for the same site starts only
/// once every earlier one of that site and all their descendants have ended, or been killed after
/// the polite shutdown's bound. Two processes Studio started never write one site's files together.
public final class LiveLanguageServer implements LanguageServer {

  /// After this long without an answer Studio says the engine is slow, and keeps waiting.
  private static final int SLOW_START_SECONDS = 15;

  /// Bounds the operating system's launch call, not the live process's handshake.
  private static final int PROCESS_LAUNCH_TIMEOUT_SECONDS = 60;

  private static final String GAVE_UP = "The engine stopped three times in a minute.";
  private static final String INITIALIZE_FAILURE = "The engine didn’t finish starting.";
  private static final String START_FAILURE = "Studio couldn’t start the engine.";
  private static final String OUT_OF_MEMORY =
      "The engine’s reply needs more memory than Studio has.";
  private static final String READ_FAILURE = "Studio failed while reading from the engine.";
  private static final String MESSAGE_OUT_OF_MEMORY =
      "A message to the engine needs more memory than Studio has.";
  private static final String WRITE_FAILURE = "Studio failed while writing to the engine.";

  /// The processes of each site, shared by every server in the JVM.
  private static final SiteSuccession SITES = new SiteSuccession();

  private final List<String> argv;
  private final Path cwd;

  /// The site's real path, the key of its processes in [#SITES].
  private final Path site;

  private final @Nullable WorldLaunch worldLaunch;
  private WorldInspection.@Nullable Read activeWorld;

  /// The whole environment the process gets, or null to give it the one Studio has.
  private final @Nullable Map<String, String> environment;

  private static final Executor LAUNCHERS =
      new ThreadPoolExecutor(
          0,
          4,
          30,
          TimeUnit.SECONDS,
          new SynchronousQueue<>(),
          Thread.ofPlatform().daemon().name("ae-lsp-launch-", 0).factory());

  @FunctionalInterface
  interface ProcessStarter {
    Process start(ProcessBuilder builder) throws IOException;
  }

  @FunctionalInterface
  interface LaunchDeadline {
    /// Reports a slow start and a launch deadline; returns what cancels both.
    Runnable schedule(Runnable slow, Runnable expired);
  }

  // The constructor's restart() assigns it, since nothing has closed the server yet, and it is
  // never cleared.
  @SuppressWarnings("NullAway.Init")
  private volatile ServeTransport transport;

  /// What every connection of this server asks of it. `broken` and `ended` do not take this lock
  /// before they start a thread of their own, so a connection may call them from under any lock.
  /// `writeFailed` takes it at once, on a writer thread that holds none.
  private final ServeTransport.Owner connectionOwner =
      new ServeTransport.Owner() {
        @Override
        public void broken(ServeTransport target, String message) {
          fail(target, message, null);
        }

        @Override
        public void writeFailed(ServeTransport target, Error error) {
          broke(target, error, true);
        }

        @Override
        public void ended(List<CompletableFuture<Object>> left, ConnectionEnding ending) {
          endRequests(left, ending);
        }
      };

  private final ProcessStarter starter;
  private final LaunchDeadline launchDeadline;

  /// The key of the one unsent `ae/elements` request worth keeping.
  private static final Object REFRESH = new Object();

  /// How a reply with cells is read. A test has it throw, since no reply can make it.
  volatile ElementSnapshot.CellDecoding cellDecoding = ElementSnapshot.CellResponse::decode;

  // Under this server's lock.
  private final CrashBudget crashes;
  private final EngineTimer timer;
  private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<Runnable> sourceListeners = new CopyOnWriteArrayList<>();
  private final AtomicLong designSourceRevision = new AtomicLong();
  private final AtomicLong ids = new AtomicLong();
  private final DocumentLifecycle documents = new DocumentLifecycle();
  private final DiagnosticDecoder decoder;
  private final SavedDocumentWrites written;
  private final EngineOutput output = new EngineOutput();
  private volatile @Nullable Process process;
  private final SiteWatch siteWatch;
  private volatile State state = State.RELOADING;
  private volatile @Nullable Exit exit;
  private final ContextSelection inputs;
  private volatile List<String> namespaces = List.of();
  private volatile @Nullable Status status;
  private final EngineNotices notices = new EngineNotices();

  /// Keeps transport diagnostics separate from the explanation that belongs in the interface.
  public static final class RequestFailure extends IOException {
    private final String detail;
    private final @Nullable ConnectionEnding ending;

    RequestFailure(String headline, String detail) {
      this(headline, detail, null);
    }

    private RequestFailure(String headline, String detail, @Nullable ConnectionEnding ending) {
      super(headline);
      this.detail = detail;
      this.ending = ending;
    }

    /// The failure of a request whose connection ended before it was answered.
    static RequestFailure ended(ConnectionEnding ending) {
      return new RequestFailure(
          ending.sentence(), "Connection ended: " + ending.name().toLowerCase(Locale.ROOT), ending);
    }

    public String details() {
      return detail;
    }

    /// How the connection ended, when that is why the request failed.
    public Optional<ConnectionEnding> ending() {
      return Optional.ofNullable(ending);
    }
  }

  public static final class RequestTimeout extends TimeoutException {
    private final String method;

    RequestTimeout(String method) {
      super("The engine didn’t answer in time.");
      this.method = method;
    }

    public String details() {
      return method;
    }
  }

  /// Listeners hear on the reader thread, with the generation `receive` checked.
  private final NotificationListeners subscribers = new NotificationListeners();

  // Each handler is given the generation of the connection the notification was read from.
  private final Map<String, ObjLongConsumer<Map<String, @Nullable Object>>> notifications =
      Map.of(
          "textDocument/publishDiagnostics", this::diagnosticsMessage,
          "ae/resync", (params, epoch) -> resync(epoch),
          "ae/status", this::statusMessage,
          "ae/compile/stopped", this::compileStopped,
          "ae/worker/stopped", this::workerStopped,
          "ae/tool/preview",
              (Map<String, @Nullable Object> params, long epoch) ->
                  subscribers.publish("ae/tool/preview", params, epoch),
          "ae/job/progress",
              (Map<String, @Nullable Object> params, long epoch) ->
                  subscribers.publish("ae/job/progress", params, epoch));

  /// The latest `ae/status` the service sent.
  ///
  /// @param compile the number of the compile that published it
  /// @param context the context generation that compile used
  /// @param checks each check's state, in the order the service lists them
  public record Status(
      long compile, long context, Map<String, String> checks, java.util.OptionalInt pendingSolves) {
    public Status {
      checks = Collections.unmodifiableMap(new LinkedHashMap<>(checks));
    }
  }

  private record CellRead(long generation, ElementSnapshot.Binding binding, ElementKey key) {}

  private volatile ElementSnapshot elementView = ElementSnapshot.EMPTY;
  // Under this server's lock: the versions of the latest status.
  private @Nullable Object statusVersions;
  // Its held query and announcements are used under this server's lock.
  private final CheckProgress progress = new CheckProgress();
  // Under this server's lock, the cache belongs to elementView's binding and generation.
  private final Map<ElementKey, ElementCells> cachedCells = new HashMap<>();
  private final Set<CellRead> loadingCells = ConcurrentHashMap.newKeySet();
  // Rows can remain visible during a restart. Only a report from the new engine can back reads.
  private long elementGeneration;
  private volatile long generation;
  private volatile boolean initialized;
  private volatile boolean closed;

  /// Starts the given command in the site directory without blocking the caller.
  public LiveLanguageServer(List<String> argv, Path cwd) {
    this(argv, cwd, null);
  }

  /// Starts the command and, once it is initialized, selects the stored files of `inherited` again
  /// when it is not null.
  public LiveLanguageServer(List<String> argv, Path cwd, @Nullable LanguageContext inherited) {
    this(argv, cwd, inherited, Clock.systemUTC());
  }

  /// As above, with the clock that dates crashes, so a test can move time.
  LiveLanguageServer(
      List<String> argv, Path cwd, @Nullable LanguageContext inherited, Clock clock) {
    this(argv, cwd, null, inherited, clock);
  }

  /// Starts the command with exactly `environment` as its environment, or Studio's own when it is
  /// null. Studio supplies the engine's fixed environment for `ae serve`.
  public LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited) {
    this(argv, cwd, environment, inherited, Clock.systemUTC());
  }

  /// As above, keeping its deadlines on `timer`.
  public LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited,
      EngineTimer timer) {
    this(argv, cwd, environment, inherited, timer, new SavedDocumentWrites());
  }

  LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited,
      EngineTimer timer,
      SavedDocumentWrites written) {
    this(argv, cwd, environment, inherited, timer, written, null);
  }

  LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited,
      EngineTimer timer,
      SavedDocumentWrites written,
      @Nullable WorldLaunch launch) {
    this(
        argv,
        cwd,
        environment,
        inherited,
        Clock.systemUTC(),
        ProcessBuilder::start,
        null,
        timer,
        written,
        launch);
  }

  private LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited,
      Clock clock) {
    this(argv, cwd, environment, inherited, clock, ProcessBuilder::start, null);
  }

  LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited,
      Clock clock,
      ProcessStarter starter,
      @Nullable LaunchDeadline launchDeadline) {
    this(
        argv,
        cwd,
        environment,
        inherited,
        clock,
        starter,
        launchDeadline,
        EngineTimer.wallClock(),
        new SavedDocumentWrites());
  }

  /// As above, with every seam a test can drive: the clock, the process start, the launch deadline
  /// and the timer.
  LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited,
      Clock clock,
      ProcessStarter starter,
      @Nullable LaunchDeadline launchDeadline,
      EngineTimer timer,
      SavedDocumentWrites written) {
    this(argv, cwd, environment, inherited, clock, starter, launchDeadline, timer, written, null);
  }

  private LiveLanguageServer(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable LanguageContext inherited,
      Clock clock,
      ProcessStarter starter,
      @Nullable LaunchDeadline launchDeadline,
      EngineTimer timer,
      SavedDocumentWrites written,
      @Nullable WorldLaunch launch) {
    this.timer = timer;
    this.written = written;
    this.starter = starter;
    this.launchDeadline =
        launchDeadline != null
            ? launchDeadline
            : (slow, expired) -> {
              var late = timer.schedule(slow, Duration.ofSeconds(SLOW_START_SECONDS));
              var scheduled =
                  timer.schedule(expired, Duration.ofSeconds(PROCESS_LAUNCH_TIMEOUT_SECONDS));
              return () -> {
                late.run();
                scheduled.run();
              };
            };
    this.crashes = new CrashBudget(clock);
    this.environment = environment == null ? null : Map.copyOf(environment);
    if (argv.isEmpty()) throw new IllegalArgumentException("Empty command");
    this.argv = List.copyOf(argv);
    this.cwd = cwd.toAbsolutePath().normalize();
    this.worldLaunch = launch;
    this.site = launch == null ? realPath(this.cwd) : launch.expected().format().root();
    var assembly = launch == null ? null : Path.of(launch.expected().assembly().name());
    this.decoder = new DiagnosticDecoder(site, assembly);
    this.siteWatch =
        new SiteWatch(
            site,
            assembly,
            written,
            relative -> {
              synchronized (this) {
                return documents.buffer(relative);
              }
            },
            watchedChanges());
    this.inputs = new ContextSelection(inherited);
    restart();
  }

  /// The namespaces `ae serve` advertised in `initialize`, empty before it answers.
  public List<String> serveNamespaces() {
    return namespaces;
  }

  /// The latest `ae/status`, or empty before the service has published a compile.
  public Optional<Status> status() {
    return Optional.ofNullable(status);
  }

  @Override
  public Optional<DesignCheck> completedDesignCheck() {
    var latest = status;
    if (latest == null || !latest.checks().containsKey("source")) return Optional.empty();
    return Optional.of(
        new DesignCheck(latest.compile(), latest.checks().get("source").equals("passed")));
  }

  @Override
  public synchronized Optional<LanguageContext> context() {
    return Optional.ofNullable(inputs.confirmed());
  }

  @Override
  public synchronized boolean checkedWithChosenInputs() {
    return status == null || inputs.matchesCompile(status.context());
  }

  @Override
  public synchronized Optional<LanguageContext> chosenContext() {
    return Optional.ofNullable(inputs.chosen());
  }

  @Override
  public Optional<String> notice() {
    return notices.headline();
  }

  @Override
  public Optional<Refusal> refusal() {
    return Optional.ofNullable(notices.refusal());
  }

  @Override
  public Optional<CheckStop> checkStop() {
    var stopped = notices.compile();
    return stopped == null
        ? Optional.empty()
        : Optional.of(new CheckStop(stopped.headline(), stopped.reason(), canRetryDesignChecks()));
  }

  Optional<String> noticeDetails() {
    return notices.details();
  }

  @Nullable EngineNotice problemNotice() {
    return notices.problem();
  }

  @Override
  public synchronized Optional<Throwable> savedInputFailure() {
    return Optional.ofNullable(inputs.refusal());
  }

  @Override
  public synchronized boolean selectingSavedInputs() {
    return inputs.restoring();
  }

  synchronized boolean canRetrySavedInputs() {
    return currentConnection(generation) && inputs.canRetry();
  }

  synchronized void retrySavedInputs() {
    if (canRetrySavedInputs()) restoreInputs();
  }

  boolean canRetryDesignChecks() {
    var current = notices.compile();
    return initialized && !closed && current != null && current.retry() && !checkingDesign();
  }

  void retryDesignChecks() {
    if (canRetryDesignChecks()) refreshForDesignCheck();
  }

  @Override
  public long connectionGeneration() {
    var target = transport;
    return target == null ? 0 : target.epoch();
  }

  /// The launched process's site, only while this transport still owns the epoch.
  Optional<Path> connectedSite(long epoch) {
    var target = transport;
    return target != null
            && target.epoch() == epoch
            && target.process() != null
            && !target.terminal()
            && !target.retiring()
            && (worldLaunch == null || initialized)
        ? Optional.of(site)
        : Optional.empty();
  }

  synchronized Optional<WorldInspection.Read> worldRead() {
    return initialized ? Optional.ofNullable(activeWorld) : Optional.empty();
  }

  synchronized Optional<WorldInspection.World> world() {
    return worldRead().map(WorldInspection.Read::world);
  }

  @Override
  public void restart() {
    synchronized (this) {
      if (closed) return;
      crashes.clear();
      startNew();
    }
    changed();
  }

  private void startNew() {
    var previous = transport;
    if (previous != null) previous.retire(initialized, ConnectionEnding.REPLACED);
    siteWatch.release();
    // The next connection reads every file afresh, so no earlier write is an echo for it. A
    // session's connect builds a new server, which starts here too.
    written.clear();
    process = null;
    state = State.RELOADING;
    initialized = false;
    activeWorld = null;
    var next = new ServeTransport(++generation, ids, timer, connectionOwner);
    transport = next;
    var earlier = SITES.enter(site, next);
    documents.inheritFindings();
    elementView = elementView.asStale();
    cachedCells.clear();
    inputs.reconnecting();
    status = null;
    statusVersions = null;
    progress.reconnected();
    notices.begin();
    exit = null;
    namespaces = List.of();
    output.begin(next.epoch());
    StudioDiagnostics.record(
        "engine launching generation="
            + next.epoch()
            + " slowMs="
            + TimeUnit.SECONDS.toMillis(SLOW_START_SECONDS)
            + " launchDeadlineMs="
            + TimeUnit.SECONDS.toMillis(PROCESS_LAUNCH_TIMEOUT_SECONDS));
    try {
      next.deadline(
          launchDeadline.schedule(
              () -> markSlow(next), () -> Thread.ofVirtual().start(() -> expireLaunch(next))));
      if (earlier.isEmpty()) LAUNCHERS.execute(() -> start(next));
      else Thread.ofVirtual().start(() -> startAfter(next, earlier));
    } catch (RuntimeException failure) {
      next.ended().complete(null);
      Thread.ofVirtual().start(() -> startupFailed(next, START_FAILURE, failure));
    }
  }

  /// Starts the transport once the earlier processes of the site have ended. One that outlasts the
  /// bound of its polite shutdown is killed with its descendants, so the two never write together.
  private void startAfter(ServeTransport target, List<SiteSuccession.Member> earlier) {
    SITES.awaitPredecessors(earlier, target.epoch());
    try {
      LAUNCHERS.execute(() -> start(target));
    } catch (RuntimeException failure) {
      target.ended().complete(null);
      startupFailed(target, START_FAILURE, failure);
    }
  }

  /// Waits up to `time` for every process Studio closed or replaced, and their descendants, to end,
  /// and returns whether they all did. A test calls it before deleting a site it worked in.
  public static boolean awaitClosed(Duration time) {
    return SITES.awaitClosed(time);
  }

  /// Conversion needs every writer of this root to stop, including a connection still in use.
  public static boolean awaitSite(Path canonicalRoot, Duration time) {
    return SITES.awaitSite(canonicalRoot, time);
  }

  private static Path realPath(Path path) {
    try {
      return path.toRealPath();
    } catch (IOException | SecurityException missing) {
      return path;
    }
  }

  private void expireLaunch(ServeTransport target) {
    synchronized (this) {
      if (closed || target != transport || target.terminal() || target.launchReturned()) return;
      target.expireStartup();
    }
    startupFailed(target, START_FAILURE, new IOException("Process launch did not return."));
  }

  private void markSlow(ServeTransport target) {
    synchronized (this) {
      if (closed || target != transport || target.terminal() || initialized) return;
      notices.markSlow();
    }
    StudioDiagnostics.record("engine slow to start generation=" + target.epoch());
    changed();
  }

  @Override
  public boolean startingSlowly() {
    return notices.slowStart() && state == State.RELOADING;
  }

  /// The engine's own reason for not starting, or null when `failure` isn't a refusal it explained.
  private @Nullable Refusal refusalIn(@Nullable Throwable failure) {
    var cause = failure instanceof CompletionException ? failure.getCause() : failure;
    if (cause instanceof IOException problem
        && !(problem instanceof ServeRefusal)
        && (worldLaunch != null || problem instanceof NewerWorld.Refused)) {
      var message = Objects.toString(problem.getMessage(), START_FAILURE);
      boolean retry =
          !(problem instanceof NewerWorld.Refused)
              && (!(problem instanceof WorldLaunch.Closed closedWorld) || closedWorld.retry);
      return new Refusal(message, problem.toString(), retry);
    }
    if (!(cause instanceof ServeRefusal refusal)) return null;
    // A folder in the newer form stays one however often the engine starts.
    return refusal
        .messageForPeople()
        .map(said -> new Refusal(said, refusal.codeAndData(), !NewerWorld.at(site)))
        .orElse(null);
  }

  private void startupFailed(ServeTransport target, String reason, @Nullable Throwable failure) {
    startupFailed(target, reason, failure, null);
  }

  /// @param why the system's reason for not starting the process, for the log
  private void startupFailed(
      ServeTransport target, String reason, @Nullable Throwable failure, @Nullable String why) {
    synchronized (this) {
      if (closed || target != transport || target.terminal() || initialized) return;
      target.finish(ConnectionEnding.EXITED);
      siteWatch.release();
      process = null;
      var details = new ArrayList<>(output.snapshot());
      var refusal = refusalIn(failure);
      if (refusal != null) details.add(refusal.details());
      else if (failure != null) details.add(failure.toString());
      exit = new Exit(String.join(" ", argv), cwd.toString(), -1, List.copyOf(details));
      if (refusal != null) notices.startupRefused(reason, refusal);
      else notices.startupFailed(reason);
      state = State.STOPPED;
      var words =
          "engine startup failed generation="
              + target.epoch()
              + " pid="
              + (target.process() == null ? "not started" : target.process().pid())
              + (why == null ? "" : ": " + why);
      // A process that had already ended did so by itself.
      if (target.process() != null && target.process().isAlive()) target.stopLogged();
      if (failure == null) StudioDiagnostics.warn(words);
      else StudioDiagnostics.warn(words, TraceOnly.of(failure));
    }
    if (target.process() != null) kill(target.process());
    changed();
  }

  /// Settles the requests a connection still held when it ended, which its transport hands over.
  private void endRequests(List<CompletableFuture<Object>> left, ConnectionEnding ending) {
    Thread.ofVirtual()
        .start(() -> {
          // Waits out whoever holds the lock, so the state and generation that end this
          // transport, and any replacement for it, are in place before a caller hears that its
          // request ended. A caller that then sees the old generation as ready would keep the
          // dead engine's worker session ids.
          synchronized (this) {
          }
          for (var request : left) request.completeExceptionally(RequestFailure.ended(ending));
        });
  }

  private void start(ServeTransport target) {
    if (target.terminal()) {
      target.ended().complete(null);
      return;
    }
    Process spawned = null;
    IOException unstartable = null;
    try {
      var read = worldLaunch == null ? null : worldLaunch.inspect(target, argv, environment);
      var world = read == null ? null : read.world();
      // Launch, initialize and watch the same site used for process succession. A caller's
      // alias may be redirected after the session chose its site.
      var builder = new ProcessBuilder(argv).directory(site.toFile());
      if (environment != null) {
        builder.environment().clear();
        builder.environment().putAll(environment);
      }
      // Before the process exists, so that a file saved while it reads the site counts as untold.
      var designs = SavedDocumentWrites.designs(site);
      if (world == null) NewerWorld.requireOlderForm(site);
      else world.checkCurrent();
      if (target.closing()) {
        target.ended().complete(null);
        return;
      }
      Process p;
      try {
        p = spawned = starter.start(builder);
      } catch (IOException e) {
        unstartable = e;
        throw e;
      }
      target.markLaunchReturned();
      registerChildProcess(p, target);
      synchronized (this) {
        if (closed || target != transport || target.terminal() || target.startupExpired()) {
          // Whatever ended the connection before it had a process has been logged.
          target.stopLogged();
          kill(p);
          return;
        }
        target.attach(p);
        process = p;
        exit = null;
        written.reading(designs);
      }
      startTransportWorkers(p, target);
      target
          .request("initialize", ServeHandshake.parameters(site, world), null, false)
          .whenComplete(
              onReader(
                  target,
                  (result, failure) -> completeInitialization(p, target, read, result, failure)));
    } catch (IOException | RuntimeException e) {
      launchFailed(target, spawned, e, unstartable);
    }
  }

  /// @param unstartable what the system threw for a process it did not start, or null
  private void launchFailed(
      ServeTransport target,
      @Nullable Process spawned,
      Exception failure,
      @Nullable IOException unstartable) {
    if (spawned == null) target.ended().complete(null);
    else if (target.process() == null) {
      target.stopLogged();
      kill(spawned);
    }
    // Only the system's refusal to start the process is known to hold no more than the program, the
    // folder and the reason.
    var why = unstartable == null ? null : unstartable.getMessage();
    StudioDiagnostics.warn(
        "engine startup error type="
            + failure.getClass().getSimpleName()
            + (why == null ? "" : ": " + why));
    startupFailed(target, START_FAILURE, failure, why);
  }

  private void registerChildProcess(Process p, ServeTransport target) {
    // Registered so quitting Studio, or an abrupt exit, also ends the compile process and worker
    // that ae serve starts. The polite step is the protocol's shutdown and exit, because only
    // exit makes ae serve remove its job directories and its .ae/jobs/serve-<n> lock file; the
    // registry escalates to killing the tree if that is not enough.
    ChildProcesses.shared()
        .register(
            "language server",
            p,
            ignored -> {
              synchronized (this) {
                target.retire(initialized && target == transport, ConnectionEnding.CLOSED);
              }
            },
            target.exitWritten());
    ChildProcesses.shared()
        .ended(p)
        .whenComplete((ignored, failure) -> target.ended().complete(null));
  }

  private void startTransportWorkers(Process p, ServeTransport target) {
    long epoch = target.epoch();
    StudioDiagnostics.record("engine initialize generation=" + epoch + " pid=" + p.pid());
    Thread.ofVirtual().start(() -> read(p, target));
    Thread.ofVirtual().start(() -> output.read(p.getErrorStream(), epoch));
    Thread.ofVirtual().start(() -> siteWatch.watch(p, epoch, target.watchesRegistered()));
    Thread.ofVirtual()
        .start(() -> {
          try {
            int status = p.waitFor();
            stopped(p, target, status);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
  }

  private void completeInitialization(
      Process p,
      ServeTransport target,
      WorldInspection.@Nullable Read read,
      Object result,
      Throwable failure) {
    if (failure != null) {
      startupFailed(target, INITIALIZE_FAILURE, failure);
      return;
    }
    try {
      var advertised = ServeHandshake.namespaces(result);
      // Under the lock that changeDocument takes, so a change made meanwhile is either
      // in the text opened here or queued after the open, never ahead of it.
      synchronized (this) {
        if (target != transport || target.terminal() || closed) return;
        target.started();
        namespaces = advertised;
        notifyMessage("initialized", Map.of());
        activeWorld = read;
        initialized = true;
        restoreInputs();
        documents.openBuffers().forEach(this::sendOpen);
        state = State.READY;
      }
      StudioDiagnostics.record("engine ready generation=" + target.epoch() + " pid=" + p.pid());
      changed();
      refreshElements(target.epoch(), true);
    } catch (RuntimeException e) {
      startupFailed(target, INITIALIZE_FAILURE, e);
    }
  }

  private void stopped(Process p, ServeTransport target, int status) {
    // A descendant that outlives ae serve, such as a process still writing scene tiles, has no
    // client left; ending it here is what lets the site's next process start.
    kill(p);
    logExit(p, target, status);
    synchronized (this) {
      // Inside the lock, so the requests it fails are told only after the state below has left
      // ready and a replacement, if any, holds the next generation.
      target.finish(ConnectionEnding.EXITED);
      if (target != transport || p != process) return;
      boolean hadStarted = initialized;
      initialized = false;
      siteWatch.release();
      process = null;
      exit = new Exit(String.join(" ", argv), cwd.toString(), status, output.snapshot());
      state = State.STOPPED;
      if (!target.retiring() && !closed && hadStarted) {
        if (crashes.mayRetry()) startNew();
        else notices.startupFailed(GAVE_UP);
      }
    }
    changed();
  }

  /// Logged for a replaced connection too. What is read here is set before Studio asks a server to
  /// end, and needs no lock.
  private void logExit(Process p, ServeTransport target, int status) {
    var line =
        "engine exited status=" + status + " generation=" + target.epoch() + " pid=" + p.pid();
    if (target.endedByStudio() || closed) StudioDiagnostics.record(line);
    else StudioDiagnostics.warn(line);
  }

  /// The server's side of the site watch: which connection owns a batch, under this lock.
  SiteWatch.Changes watchedChanges() {
    return new SiteWatch.Changes() {
      @Override
      public boolean accepting(long epoch) {
        return epoch == generation && initialized && !closed;
      }

      @Override
      public boolean adopt(long epoch, Process p, Runnable install) {
        synchronized (LiveLanguageServer.this) {
          if (epoch != generation || closed || p != process) return false;
          install.run();
          return true;
        }
      }

      @Override
      public void fault(long epoch, Process p, @Nullable Exception failure) {
        boolean overflow = failure == null;
        if (epoch != generation || !p.isAlive() || !overflow && closed) return;
        var target = transport;
        if (!closed && target.epoch() == epoch) {
          // A file system failure names a path and the system's reason. Anything else may quote
          // a document.
          var logged =
              failure == null || failure instanceof IOException ? failure : TraceOnly.of(failure);
          target.logStop(overflow ? "watch overflow" : "watch failure", logged);
        }
        kill(p);
      }

      @Override
      public boolean report(List<Map<String, Object>> changes, boolean sourceChanged, long epoch) {
        return reportWatchedChanges(changes, sourceChanged, epoch, () -> telling(changes));
      }

      @Override
      public void rescan(long epoch) {
        rescanSite(epoch);
      }
    };
  }

  CompletableFuture<Void> watchedBatchProcessedForTest(
      BiConsumer<List<Map<String, Object>>, List<Map<String, Object>>> listener) {
    siteWatch.onBatchForTest(listener);
    return transport.watchesRegistered().copy();
  }

  private void read(Process p, ServeTransport target) {
    try (var in = new BufferedInputStream(p.getInputStream())) {
      try {
        while (!target.terminal()) {
          var message = LspFrames.read(in);
          if (!target.terminal()) receive(target, message);
        }
      } catch (Error error) {
        // Before the stream closes: a process that ended of that first would be started again.
        broke(target, error, false);
        throw error;
      }
    } catch (EOFException e) {
      if (!target.terminal()) {
        if (!closed && ServeTransport.stillRunning(p)) target.logStop("output ended", null);
        kill(p);
      }
    } catch (IOException | RuntimeException e) {
      fail(target, "Invalid language server frame: " + e.getMessage(), e);
    }
  }

  private void receive(ServeTransport target, Map<String, @Nullable Object> message) {
    // A reply completes its request here on the reader thread, before the next frame is read.
    if (target.answer(message)) return;
    if (target != transport || target.retiring()) return;
    if (!(message.get("method") instanceof String method)) return;
    Object id = message.get("id");
    if (id != null) {
      // ae serve never sends a request, so a client that cannot answer one loses nothing.
      send(
          Map.of(
              "jsonrpc",
              "2.0",
              "id",
              id,
              "error",
              Map.of("code", -32601, "message", "Method not found")));
      return;
    }
    var handler = notifications.get(method);
    if (handler == null) return;
    try {
      var params = message.get("params");
      // ae/resync carries nothing Studio reads, so one without params still resyncs.
      if (params == null && method.equals("ae/resync")) resync(target.epoch());
      else handler.accept(obj(params), target.epoch());
    } catch (RuntimeException malformed) {
      fail(target, "Invalid " + method + ": " + malformed.getMessage(), malformed);
    }
  }

  /// `continuation`, ending the connection for an `Error` it throws. It runs on the reader thread,
  /// where a future keeps what its continuation throws, so the connection would carry on unaware.
  private <T, R> Function<T, R> onReader(ServeTransport target, Function<T, R> continuation) {
    return value -> {
      try {
        return continuation.apply(value);
      } catch (Error error) {
        broke(target, error, false);
        throw error;
      }
    };
  }

  private <T> BiConsumer<T, Throwable> onReader(
      ServeTransport target, BiConsumer<T, Throwable> continuation) {
    return (value, failure) -> {
      try {
        continuation.accept(value, failure);
      } catch (Error error) {
        broke(target, error, false);
        throw error;
      }
    };
  }

  private void resync(long epoch) {
    synchronized (this) {
      if (!currentConnection(epoch)) return;
      documents.resync().forEach(this::sendChange);
    }
    refreshElements(epoch, true);
  }

  /// A compile published, so a stop it reported is over and the status says what it found.
  private void statusMessage(Map<String, @Nullable Object> params, long epoch) {
    if (!publishStatus(readStatus(params), params, epoch)) return;
    changed();
    // A compile can finish without changing any diagnostics. Its status is the publication
    // boundary, so fetch the newly bound elements even when no diagnostics notification arrives.
    refreshElements(epoch, false);
  }

  private static Status readStatus(Map<String, @Nullable Object> params) {
    var checks = new LinkedHashMap<String, String>();
    for (Object item : arr(params.get("checks"))) {
      var check = obj(item);
      checks.put(String.valueOf(check.get("name")), String.valueOf(check.get("state")));
    }
    var counts = params.get("counts") instanceof Map<?, ?> map ? map : Map.of();
    var pending = counts.get("pendingSolves");
    return new Status(
        integer(params.get("compile")),
        integer(params.get("context")),
        checks,
        pending instanceof Number n && n.longValue() >= 0 && n.longValue() <= Integer.MAX_VALUE
            ? java.util.OptionalInt.of(n.intValue())
            : java.util.OptionalInt.empty());
  }

  private synchronized boolean publishStatus(
      Status report, Map<String, @Nullable Object> params, long epoch) {
    // receive checked the transport before parsing. A restart can intervene before publication.
    if (!currentConnection(epoch)) return false;
    boolean matched =
        inputs.accountsForSavedInputs(report.context())
            && statusCoversOpenText(params.get("versions"));
    if (matched) documents.retireFindingsAwaitingStatus();
    documents.settleLinks(matched);
    notices.clearCompile();
    status = report;
    statusVersions = params.get("versions");
    return true;
  }

  private boolean statusCoversOpenText(@Nullable Object reportedVersions) {
    if (!(reportedVersions instanceof Map<?, ?> given)) return false;
    var open = fileVersions();
    if (given.size() != open.size()) return false;
    for (var entry : open.entrySet())
      if (!(given.get(entry.getKey()) instanceof Long version)
          || version.longValue() != entry.getValue()) return false;
    return true;
  }

  @Override
  public synchronized Optional<SavedInput> unchosenSavedInput() {
    return Optional.ofNullable(inputs.unchosenSavedInput());
  }

  @Override
  public java.util.OptionalInt pendingSolveCount() {
    var current = status;
    return current == null ? java.util.OptionalInt.empty() : current.pendingSolves();
  }

  @Override
  public synchronized java.util.OptionalLong answeredCompile() {
    var latest = status;
    if (latest == null) return java.util.OptionalLong.empty();
    boolean answered =
        (state == State.READY || state == State.PAUSED)
            && !checkingDesign()
            && inputs.matchesCompile(latest.context())
            && statusCoversOpenText(statusVersions);
    return answered ? java.util.OptionalLong.of(latest.compile()) : java.util.OptionalLong.empty();
  }

  /// A compile that ended early leaves the retained elements stale until a later one publishes.
  ///
  /// The engine answers the queries the stopped process held before it announces the stop, so a
  /// query refused by an announced stop waits here, still counted as a running check, and is
  /// settled only once the announcement says whether the check really ended.
  private void compileStopped(Map<String, @Nullable Object> params, long epoch) {
    var stop = CompileStop.of(params.get("reason"));
    RefreshStamp refused;
    boolean askAgain;
    synchronized (this) {
      if (!currentConnection(epoch)) return;
      refused = progress.announce();
      if (publishedText(params.get("versions"))) {
        // The process ended between checks. The engine keeps what the last check published and
        // seeds its next process from it, so no check was stopped. A query it refused only
        // missed that check's elements, and is asked once more for each published check, which
        // starts the next process. A process that ends again surfaces as a stop.
        // publishedText found a status.
        askAgain = refused != null && progress.askAgain(Objects.requireNonNull(status).compile());
        if (refused != null && !askAgain) recordCompileStop(stop, details(params), epoch);
        // The reason as Studio knows it, since the reply's own word is the engine's text.
        StudioDiagnostics.record(
            "engine compile process ended between checks reason="
                + Objects.requireNonNullElse(stop.word(), "unknown"));
      } else {
        recordCompileStop(stop, details(params), epoch);
        askAgain = stop.checksAgainByItself();
      }
    }
    // Asked before the refused query settles, so a caller never sees the check end in between.
    if (askAgain) refreshElements(epoch, false);
    if (refused != null) settleRefresh(refused);
    changed();
  }

  private static String details(Map<String, @Nullable Object> params) {
    return "ae/compile/stopped\n" + Json.encode(params);
  }

  /// Whether `versions`, those of a stopped compile, are the ones the last status published for the
  /// text open now, with the lock held.
  private boolean publishedText(@Nullable Object versions) {
    return status != null
        && versions != null
        && versions.equals(statusVersions)
        && statusCoversOpenText(versions);
  }

  private void workerStopped(Map<String, @Nullable Object> params, long epoch) {
    if (notices.workerStopped(params)) changed();
    subscribers.publish("ae/worker/stopped", params, epoch);
  }

  private void recordCompileStop(CompileStop stop, String details, long epoch) {
    markStale();
    if (state == State.READY) state = State.PAUSED;
    notices.compileStopped(stop, details, () -> output.lines(epoch));
  }

  /// Chooses the files the last process or connection had chosen. The service starts with none, and
  /// a stored file that has since gone is refused and shown, not replaced by another.
  private void restoreInputs() {
    var request = inputs.restore();
    if (request == null) return;
    requestSelection(request);
    changed();
  }

  @Override
  public synchronized CompletableFuture<LanguageContext> setContext(
      LanguageContext.Change snapshot, LanguageContext.Change registry) {
    if (!initialized || closed)
      return CompletableFuture.failedFuture(
          new RequestFailure(
              "The engine isn’t ready to use the selected files.", "Server not ready"));
    // Cancelling the caller's wait does not cancel the queued command or its state transition.
    return requestSelection(new ContextSelection.Request(snapshot, registry, false)).copy();
  }

  private CompletableFuture<LanguageContext> requestSelection(ContextSelection.Request request) {
    var params = request.parameters();
    var target = transport;
    inputs.sent(request);
    return target
        .request("ae/setContext", params, null, false)
        .thenApply(LanguageContext::parse)
        .whenComplete(
            onReader(
                target,
                (accepted, failure) -> finishSelection(target, request, accepted, failure)));
  }

  private void finishSelection(
      ServeTransport target,
      ContextSelection.Request request,
      @Nullable LanguageContext accepted,
      @Nullable Throwable failure) {
    boolean publish;
    synchronized (this) {
      if (failure == null) {
        if (target != transport || closed)
          throw new CompletionException(
              new RequestFailure(
                  "The engine restarted before it could use the selected files.",
                  "Engine restarted"));
        // A request that did not fail parsed a context.
        inputs.accepted(request, Objects.requireNonNull(accepted));
        notices.clearCompile();
        markStale();
        // Start the check before a listener sees the accepted inputs beside the previous status.
        refreshForDesignCheck();
        publish = true;
      } else {
        publish = target == transport && !closed && inputs.failed(request, failure);
      }
    }
    if (publish) changed();
  }

  private void diagnosticsMessage(Map<String, @Nullable Object> params, long epoch) {
    var target = transport;
    try {
      var document = URI.create((String) params.get("uri"));
      var file = path(Path.of(document).toAbsolutePath());
      var raw = params.get("diagnostics");
      var reportedVersion = params.get("version");
      @Nullable Integer version = null;
      if (reportedVersion != null) {
        if (!(reportedVersion instanceof Long number)
            || number < Integer.MIN_VALUE
            || number > Integer.MAX_VALUE) return;
        version = number.intValue();
      }
      boolean published =
          raw instanceof List<?> values && values.isEmpty()
              ? clearDiagnostics(file, version, epoch)
              : parseAndPublishDiagnostics(file, version, document, raw, epoch);
      if (!published) return;
      changed();
      refreshElements(epoch, false);
    } catch (RuntimeException malformed) {
      if (target.epoch() == epoch)
        fail(target, "Invalid diagnostic: " + malformed.getMessage(), malformed);
    }
  }

  private synchronized boolean clearDiagnostics(Path file, @Nullable Integer version, long epoch) {
    return currentConnection(epoch) && documents.clearFindings(file, version);
  }

  private boolean parseAndPublishDiagnostics(
      Path file, @Nullable Integer version, URI document, @Nullable Object raw, long epoch) {
    Publication publication;
    Map<Path, DocumentLifecycle.Buffer> buffers;
    synchronized (this) {
      publication = diagnosticPublication(file, version, epoch);
      if (publication == null) return false;
      buffers = documents.openBuffers();
    }
    return publishDiagnostics(
        epoch, publication, decoder.decode(publication, document, raw, buffers), buffers);
  }

  private synchronized @Nullable Publication diagnosticPublication(
      Path file, @Nullable Integer version, long epoch) {
    return currentConnection(epoch) ? documents.beginPublication(file, version) : null;
  }

  private synchronized boolean publishDiagnostics(
      long epoch,
      Publication publication,
      List<Diagnostic> list,
      Map<Path, DocumentLifecycle.Buffer> buffers) {
    if (!currentConnection(epoch)) return false;
    // A related buffer can change while decoding reads a saved file outside the lock.
    return documents.finishPublication(publication, list, buffers.equals(documents.openBuffers()));
  }

  private void refreshForDesignCheck() {
    refreshElements(generation, true);
  }

  private void refreshElements(long epoch, boolean newCheck) {
    final RefreshStamp stamp;
    final boolean beganChecking;
    final CompletableFuture<Object> query;
    final ServeTransport target;
    synchronized (this) {
      if (epoch != generation || closed) return;
      // The results of one check can trigger several reads as diagnostics and status arrive.
      if (newCheck) progress.newCheck();
      if (!currentConnection(epoch)) return;
      boolean wasChecking = checkingDesign();
      stamp = progress.next(epoch, fileVersions());
      beganChecking = !wasChecking && checkingDesign();
      // The outbox replaces unsent queries in enqueue order. Taking the stamp and enqueueing
      // together prevents an older refresh from replacing the only one that can publish.
      target = transport;
      query = sendRequest("ae/elements", null, REFRESH);
    }
    query.whenComplete(
        onReader(target, (result, failure) -> completeRefresh(stamp, result, failure)));
    if (beganChecking && checkingDesign()) changed();
  }

  private void completeRefresh(RefreshStamp stamp, Object result, @Nullable Throwable failure) {
    if (failure instanceof ServeRefusal refusal
        && refusal.compileStopped()
        && awaitAnnouncement(stamp, refusal)) return;
    try {
      if (failure != null) {
        if (failure instanceof ServeRefusal refusal && refusal.compileStopped())
          publishRefreshStop(stamp, refusal);
        return;
      }
      if (!currentRefresh(stamp)) return;
      try {
        var view = ElementSnapshot.decode(result);
        if (publishElementView(stamp, view)) changed();
      } catch (RuntimeException malformed) {
        rejectElementView(stamp, malformed);
      }
    } finally {
      settleRefresh(stamp);
    }
  }

  /// Holds the current query refused by a stop until [#compileStopped] reads its announcement. A
  /// time limit is the exception: a process that keeps inputs blocked after one refuses them with
  /// no announcement, so only the reply explains that stop.
  private synchronized boolean awaitAnnouncement(RefreshStamp stamp, ServeRefusal refusal) {
    return currentRefresh(stamp)
        && progress.hold(stamp, CompileStop.of(refusal.data().get("reason")));
  }

  private void publishRefreshStop(RefreshStamp stamp, ServeRefusal refusal) {
    synchronized (this) {
      if (!currentRefresh(stamp)) return;
      recordCompileStop(
          CompileStop.of(refusal.data().get("reason")), refusal.details(), stamp.generation());
    }
    changed();
  }

  private void settleRefresh(RefreshStamp stamp) {
    boolean finished;
    synchronized (this) {
      if (stamp.generation() != generation) return;
      boolean wasWaiting = checkingDesign();
      progress.settle(stamp);
      finished = wasWaiting && !checkingDesign();
    }
    if (finished) changed();
  }

  /// Tests ownership under the server lock at the point a report would change observed state.
  private boolean currentConnection(long epoch) {
    return epoch == generation
        && initialized
        && !closed
        && !transport.retiring()
        && !transport.terminal();
  }

  private synchronized boolean currentRefresh(RefreshStamp stamp) {
    return currentConnection(stamp.generation())
        && progress.latest(stamp)
        && stamp.versions().equals(fileVersions());
  }

  private synchronized void rejectElementView(RefreshStamp stamp, RuntimeException malformed) {
    if (currentRefresh(stamp) && process != null)
      fail(transport, "Invalid elements response: " + malformed.getMessage(), malformed);
  }

  private synchronized boolean publishElementView(RefreshStamp stamp, ElementSnapshot view) {
    if (!currentRefresh(stamp)) return false;
    var retained = view.retainingBindingFrom(elementView);
    if (retained.binding() != elementView.binding()) cachedCells.clear();
    elementView = retained;
    elementGeneration = stamp.generation();
    state = view.stale() ? State.PAUSED : State.READY;
    if (!view.stale()) notices.clearCompile();
    return true;
  }

  /// Returns identities for the current elements snapshot in matching order.
  public List<ElementKey> elementKeys() {
    return elementView.keys();
  }

  /// Fetches cells by exact element identity and snapshot.
  public synchronized CompletableFuture<ElementCells> elementCells(ElementKey key) {
    if (!elementView.contains(key))
      return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown element"));
    if (elementGeneration != generation)
      return CompletableFuture.failedFuture(ServeRefusal.superseded());
    return readElementCells(new CellRead(generation, elementView.binding(), key));
  }

  private CompletableFuture<ElementCells> readElementCells(CellRead read) {
    var target = transport;
    return sendRequest("ae/elementCells", cellArguments(read.key()))
        .thenApply(onReader(target, value -> receiveElementCells(read, value)));
  }

  private static Map<String, Object> cellArguments(ElementKey key) {
    return Map.of(
        "path", key.path(),
        "start", Map.of("line", key.line(), "character", key.character()),
        "snapshot", key.snapshot());
  }

  private boolean currentCellRead(CellRead read) {
    return read.generation() == generation && read.binding() == elementView.binding();
  }

  private ElementCells receiveElementCells(CellRead read, Object value) {
    if (!currentCellRead(read)) throw new CompletionException(ServeRefusal.superseded());
    try {
      var response = cellDecoding.decode(read.key(), value);
      synchronized (this) {
        // Restart and publication can both supersede the read while its runs are decoded.
        if (!currentCellRead(read)) throw ServeRefusal.superseded();
        var cells = elementView.cells(response);
        cachedCells.put(read.key(), cells);
        changed();
        return cells;
      }
    } catch (IOException failure) {
      throw new CompletionException(failure);
    }
  }

  @Override
  public synchronized Optional<BoundElementCells> boundElementCells() {
    return Optional.of(new BackgroundCells(elementView, generation));
  }

  private final class BackgroundCells implements BoundElementCells {
    private final ElementSnapshot view;
    private final long epoch;

    BackgroundCells(ElementSnapshot view, long epoch) {
      this.view = view;
      this.epoch = epoch;
    }

    @Override
    public List<Element> elements() {
      return view.elements();
    }

    @Override
    public boolean current() {
      synchronized (LiveLanguageServer.this) {
        return initialized
            && !closed
            && epoch == generation
            && elementGeneration == epoch
            && view.binding() == elementView.binding()
            && designCurrent();
      }
    }

    @Override
    public CompletableFuture<Optional<ElementCells>> read(String name) {
      CompletableFuture<Object> wire;
      ServeTransport connection;
      ElementKey key;
      synchronized (LiveLanguageServer.this) {
        if (!current()) return CompletableFuture.failedFuture(ServeRefusal.superseded());
        key = view.uniqueKey(name);
        if (key == null || !view.lowered(key))
          return CompletableFuture.completedFuture(Optional.empty());
        var cached = cachedCells.get(key);
        if (cached != null) return CompletableFuture.completedFuture(Optional.of(cached));
        connection = transport;
        wire = connection.request("ae/elementCells", cellArguments(key), null, true);
      }
      // Whole-site reads belong to their consumer. Caching every reply here would notify every
      // language listener and refresh the entire workspace for each element.
      var reply = wire.thenApply(onReader(connection, value -> decode(key, value)));
      reply.whenComplete((cells, failure) -> {
        if (reply.isCancelled()) wire.cancel(false);
      });
      return reply;
    }

    private Optional<ElementCells> decode(ElementKey key, Object value) {
      try {
        var cells = view.cells(cellDecoding.decode(key, value));
        if (!current()) throw ServeRefusal.superseded();
        return Optional.of(cells);
      } catch (IOException failure) {
        throw new CompletionException(failure);
      }
    }
  }

  private Path path(Path file) {
    var normalized = file.normalize();
    var base = normalized.startsWith(site) ? site : cwd;
    Path p = normalized.isAbsolute() ? base.relativize(normalized) : normalized;
    if (p.isAbsolute() || p.startsWith(".."))
      throw new IllegalArgumentException("Document outside site");
    return p;
  }

  private String uri(Path p) {
    return site.resolve(p).toUri().toString();
  }

  @Override
  public synchronized void openDocument(Path file, String text) {
    Path p = path(file);
    var before = documents.findingView();
    var opened = documents.open(p, text);
    markStale();
    if (initialized) sendOpen(p, opened);
    refreshForDesignCheck();
    if (documents.findingView() != before) changed();
  }

  @Override
  public synchronized void changeDocument(Path file, String text) {
    Path p = path(file);
    var before = documents.findingView();
    var old = documents.buffer(p);
    var replacement = documents.change(p, text);
    // change() has refused a file that is not open.
    if (!Objects.requireNonNull(old).text().equals(text)) designSourceRevision.incrementAndGet();
    markStale();
    if (initialized) sendChange(p, replacement);
    refreshForDesignCheck();
    if (documents.findingView() != before) changed();
  }

  @Override
  public boolean holdingBackErrors() {
    return documents.findingView().holdingBackErrors();
  }

  @Override
  public void watchedFilesChanged() {
    rescanSite(generation);
  }

  private void rescanSite(long epoch) {
    var files =
        worldLaunch == null
            ? List.of(Path.of("ae.lock"), Path.of("site.ae"))
            : List.of(
                Path.of("world.lock"),
                Path.of("world.ae"),
                Path.of(worldLaunch.expected().assembly().name(), "assembly.ae"));
    var changes = new ArrayList<Map<String, Object>>();
    for (var file : files) changes.add(Map.of("uri", uri(file), "type", 2));
    reportWatchedChanges(changes, false, epoch, () -> {});
  }

  @Override
  public void watchedFileChanged(Path file, FileEvent event) {
    reportWatchedChanges(
        List.of(Map.of("uri", uri(path(file)), "type", event.wire)), false, generation, () -> {});
  }

  @Override
  public void filesWritten(List<Path> files) {
    var inside = new ArrayList<Path>();
    for (var file : files) {
      try {
        inside.add(path(file));
      } catch (IllegalArgumentException outside) {
        // The engine reads only the site.
      }
    }
    siteWatch.written(inside, generation);
  }

  private void telling(List<Map<String, Object>> changes) {
    for (var change : changes)
      written.telling(site, Path.of(URI.create((String) change.get("uri"))));
  }

  /// `telling` notes what the changed files are now, for [#dateDesigns]. It and the report are one
  /// step, so a solve that finds nothing untold asks after the report is queued.
  private boolean reportWatchedChanges(
      List<Map<String, Object>> changes, boolean sourceChanged, long epoch, Runnable telling) {
    synchronized (this) {
      // Disk classification can finish after the connection that observed it was replaced.
      if (!currentConnection(epoch)) return false;
      telling.run();
      if (sourceChanged) designSourceRevision.incrementAndGet();
      markStale();
      notifyMessage("workspace/didChangeWatchedFiles", Map.of("changes", changes));
      if (changes.stream().anyMatch(this::libraryChange)) reopenLibraryDocuments();
    }
    refreshElements(epoch, true);
    if (sourceChanged && epoch == generation) sourceListeners.forEach(Runnable::run);
    return true;
  }

  private boolean libraryChange(Map<String, Object> change) {
    var file = site.relativize(Path.of(URI.create((String) change.get("uri"))));
    return file.equals(Path.of(worldLaunch == null ? "ae.lock" : "world.lock"))
        || DesignFiles.inLibraryStore(file);
  }

  /// The server takes a library's document only while the lock and the library's files allow it,
  /// and says nothing when it does not. So each is sent again after a change to either, behind the
  /// report of that change. Studio does not have to judge which the server holds: closing one it
  /// never took does nothing.
  private void reopenLibraryDocuments() {
    if (!initialized) return;
    for (var file : documents.openBuffers().keySet()) {
      if (!DesignFiles.inLibraryStore(file)) continue;
      var sent = documents.reissue(file);
      sendClose(file);
      sendOpen(file, sent);
    }
  }

  @Override
  public void saveDocument(Path file, String savedText) {
    written.remember(site.resolve(path(file)), savedText);
    publishDocumentSave(file, savedText);
  }

  @Override
  public SavedDocumentWrites savedDocumentWrites() {
    return written;
  }

  @Override
  public CompletableFuture<List<String>> dateDesigns() {
    return CompletableFuture.supplyAsync(
        () -> reportUntold(written.dateDesigns(site)),
        task -> Thread.ofVirtual().name("site-design-dates").start(task));
  }

  /// Reports the design files and kits the engine may not have as `found` has them, and returns
  /// them. The watcher hears of an outside save some seconds late, and until then the engine would
  /// solve the old text.
  private List<String> reportUntold(Map<Path, Map<String, Object>> found) {
    List<Path> untold;
    synchronized (this) {
      untold = written.untold(found);
    }
    if (!untold.isEmpty()) filesWritten(untold);
    return untold.stream().map(file -> SitePath.slashed(site.relativize(file))).toList();
  }

  @Override
  public void publishDocumentSave(Path file, String text) {
    Path p = path(file);
    // Only an open document has a didSave. The save's write record makes the watcher drop these
    // bytes, so any other file is reported here or the engine never hears of it. Reported outside
    // the lock, because a saved lock is a source edit and listeners are told of it.
    if (!publishOpenSave(p)) filesWritten(List.of(p));
  }

  private synchronized boolean publishOpenSave(Path p) {
    markStale();
    if (documents.buffer(p) == null) return false;
    if (initialized)
      queueDocument(
          p,
          false,
          () ->
              ServeTransport.notificationBody(
                  "textDocument/didSave", Map.of("textDocument", Map.of("uri", uri(p)))));
    written.toldSave(site.resolve(p));
    refreshForDesignCheck();
    return true;
  }

  @Override
  public synchronized void closeDocument(Path file) {
    Path p = path(file);
    markStale();
    var before = documents.findingView();
    if (documents.close(p) && initialized) sendClose(p);
    refreshForDesignCheck();
    if (documents.findingView() != before) changed();
  }

  private void sendClose(Path p) {
    queueDocument(
        p,
        false,
        () ->
            ServeTransport.notificationBody(
                "textDocument/didClose", Map.of("textDocument", Map.of("uri", uri(p)))));
  }

  private void sendOpen(Path p, Buffer d) {
    queueDocument(
        p,
        false,
        () ->
            validText(d.text())
                ? ServeTransport.notificationBody(
                    "textDocument/didOpen",
                    Map.of(
                        "textDocument",
                        Map.of(
                            "uri",
                            uri(p),
                            "languageId",
                            "ae",
                            "version",
                            d.version(),
                            "text",
                            d.text())))
                : null);
  }

  /// Queues a full-text change that replaces the unsent one for the same document, if that is the
  /// last message queued for it.
  private void sendChange(Path p, Buffer d) {
    queueDocument(
        p,
        true,
        () ->
            validText(d.text())
                ? ServeTransport.notificationBody(
                    "textDocument/didChange",
                    Map.of(
                        "textDocument",
                        Map.of("uri", uri(p), "version", d.version()),
                        "contentChanges",
                        List.of(Map.of("text", d.text()))))
                : null);
  }

  private void queueDocument(Path p, boolean replaceable, Supplier<byte[]> body) {
    var target = transport;
    if (target == null || target.process() == null) return;
    target.queue(p, replaceable, body);
  }

  /// The number of messages waiting for the writer thread.
  int unsent() {
    return transport.unsent();
  }

  private static boolean validText(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (!Character.isSurrogate(c)) continue;
      if (Character.isHighSurrogate(c)
          && i + 1 < text.length()
          && Character.isLowSurrogate(text.charAt(i + 1))) {
        i++;
        continue;
      }
      throw new IllegalArgumentException(
          "The document contains invalid Unicode text. Correct the text and restart the engine.");
    }
    return true;
  }

  @Override
  public CompletableFuture<Object> request(String method, @Nullable Map<String, Object> params) {
    return request(transport, method, params, false);
  }

  @Override
  public CompletableFuture<Object> backgroundRequest(
      String method, @Nullable Map<String, Object> params) {
    return request(transport, method, params, true);
  }

  @Override
  public CompletableFuture<Object> request(
      String method, @Nullable Map<String, Object> params, long expectedGeneration) {
    var target = transport;
    if (target == null || target.epoch() != expectedGeneration)
      return CompletableFuture.failedFuture(new EngineRestartedException());
    return request(target, method, params, false);
  }

  private CompletableFuture<Object> request(
      ServeTransport target,
      String method,
      @Nullable Map<String, Object> params,
      boolean background) {
    if (closed)
      return CompletableFuture.failedFuture(RequestFailure.ended(ConnectionEnding.CLOSED));
    if (!initialized || state == State.RELOADING)
      return CompletableFuture.failedFuture(
          new RequestFailure("The engine isn’t ready.", "Server not ready"));
    // Solve jobs use the Engine's own scratch directory. A legacy process must never write its
    // old layout into a converted world, even when the folder changed after initialization.
    if ("ae/job/start".equals(method) || "ae/job/discard".equals(method)) {
      try {
        if (worldLaunch == null) NewerWorld.requireOlderForm(site);
        else {
          var world = world();
          if (world.isEmpty())
            return CompletableFuture.failedFuture(new EngineRestartedException());
          world.orElseThrow().checkCurrent();
        }
      } catch (IOException failure) {
        return CompletableFuture.failedFuture(failure);
      }
    }
    var stopped = notices.worker();
    var result = target.request(method, params, null, background);
    if (stopped != null && (method.startsWith("ae/tool/") || method.startsWith("ae/job/"))) {
      result.thenRun(() -> {
        synchronized (this) {
          if (transport != target || !notices.clearWorker(stopped)) return;
        }
        changed();
      });
    }
    return result;
  }

  @Override
  public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
    // Only the tool namespace has notifications a client sends, and a narrow door keeps a caller
    // from writing protocol messages whose ordering rules this class does not know.
    if (!method.startsWith("ae/tool/"))
      throw new IllegalArgumentException("Not a client notification: " + method);
    return notify(transport, method, params, coalesceKey);
  }

  @Override
  public boolean notify(
      String method, Map<String, Object> params, Object coalesceKey, long expectedGeneration) {
    if (!method.startsWith("ae/tool/"))
      throw new IllegalArgumentException("Not a client notification: " + method);
    var target = transport;
    if (target == null || target.epoch() != expectedGeneration) return false;
    return notify(target, method, params, coalesceKey);
  }

  private boolean notify(
      ServeTransport target, String method, Map<String, Object> params, Object coalesceKey) {
    if (!initialized || closed || state == State.RELOADING) return false;
    return target.send(
        ServeTransport.notification(method, params), coalesceKey, () -> true, () -> {});
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener) {
    Objects.requireNonNull(listener);
    return subscribeWithGeneration(method, (params, epoch) -> listener.accept(params));
  }

  @Override
  public Runnable subscribeWithGeneration(
      String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
    return subscribers.subscribe(method, listener);
  }

  private CompletableFuture<Object> sendRequest(String method, @Nullable Object params) {
    return sendRequest(method, params, null);
  }

  /// Sends a request on the current connection. With a `key`, an unsent request of the same key is
  /// replaced and fails.
  private CompletableFuture<Object> sendRequest(
      String method, @Nullable Object params, @Nullable Object key) {
    return transport.request(method, params, key, false);
  }

  private void notifyMessage(String method, @Nullable Object params) {
    send(ServeTransport.notification(method, params));
  }

  private boolean send(Map<String, Object> message) {
    var target = transport;
    return target != null && target.send(message, null, () -> true, () -> {});
  }

  private static void kill(Process p) {
    ChildProcesses.shared().killAsync(p);
  }

  /// Ends the connection for an `Error` in reading it, handling what it said or writing to it.
  /// Studio doesn't start the engine again by itself: the next connection asks for the same things,
  /// so the same message would fail it the same way.
  private void broke(ServeTransport target, Error error, boolean writing) {
    Process p = null;
    synchronized (this) {
      if (target == transport && !target.terminal() && !target.retiring()) {
        // An abandoned connection is not started again when its process ends.
        target.abandon();
        p = target.process();
        // Before anything below allocates, so that running short again can't leave it running.
        if (p != null) signal(p);
        notices.startupFailed(failureSentence(error, writing));
        output.append(target.epoch(), error.toString());
      }
    }
    // Recorded for a connection already given up too, since the error is Studio's own.
    StudioDiagnostics.warn(
        "engine "
            + (writing ? "write" : "read")
            + " failed generation="
            + target.epoch()
            + " error="
            + error.getClass().getSimpleName(),
        TraceOnly.of(error));
    // Ends what the process started.
    if (p != null) kill(p);
  }

  private static String failureSentence(Error error, boolean writing) {
    if (error instanceof OutOfMemoryError) return writing ? MESSAGE_OUT_OF_MEMORY : OUT_OF_MEMORY;
    return writing ? WRITE_FAILURE : READ_FAILURE;
  }

  /// Signals the process and nothing else, through its handle: closing its streams, as the process
  /// itself would, can wait for a write that is under way.
  private static void signal(Process p) {
    try {
      p.toHandle().destroyForcibly();
    } catch (UnsupportedOperationException injected) {
      p.destroyForcibly();
    }
  }

  /// A connection broke. Starts on another thread, since a write fails on the writer thread and an
  /// enqueue may fail under this lock, and ends the process if `target` is still current.
  private void fail(ServeTransport target, String message, @Nullable Throwable cause) {
    if (target == null || target.terminal() || target.retiring()) return;
    Thread.ofVirtual()
        .start(() -> {
          Process p;
          synchronized (this) {
            if (target != transport || target.terminal() || target.retiring()) return;
            output.append(target.epoch(), message);
            // The message can quote a reply, so the log takes only what threw it.
            var words = "engine connection failed generation=" + target.epoch();
            if (cause == null) StudioDiagnostics.warn(words);
            else StudioDiagnostics.warn(words, TraceOnly.of(cause));
            target.abandon();
            p = target.process();
          }
          if (p != null) kill(p);
          else startupFailed(target, START_FAILURE, null);
        });
  }

  private static Map<String, @Nullable Object> obj(@Nullable Object o) {
    // A member the engine left out fails here, inside the handler that reports a malformed message.
    return Json.object(Objects.requireNonNull(o, "Missing member"));
  }

  private static List<@Nullable Object> arr(@Nullable Object o) {
    return Json.array(Objects.requireNonNull(o, "Missing member"));
  }

  private synchronized void markStale() {
    elementView = elementView.asStale();
  }

  private void changed() {
    if (Thread.holdsLock(this)) {
      Thread.ofVirtual().start(this::changed);
      return;
    }
    for (var listener : listeners) {
      try {
        listener.run();
      } catch (RuntimeException ignored) {
      }
    }
  }

  @Override
  public State state() {
    return state;
  }

  @Override
  public Runnable onChange(Runnable r) {
    listeners.add(r);
    return () -> listeners.remove(r);
  }

  @Override
  public List<Diagnostic> diagnostics() {
    return documents.findingView().findings();
  }

  @Override
  public List<Diagnostic> outcomes() {
    return documents.findingView().outcomes();
  }

  @Override
  public List<PlanFinding> planFindings() {
    return List.of();
  }

  @Override
  public boolean planStale() {
    return false;
  }

  @Override
  public synchronized Optional<String> buffer(Path p) {
    var d = documents.buffer(path(p));
    return d == null ? Optional.empty() : Optional.of(d.text());
  }

  @Override
  public List<Element> elements() {
    return elementView.elements();
  }

  @Override
  public synchronized Optional<ElementKey> retainedTarget(String name) {
    var view = elementView;
    // The engine marks a settled compile stale whenever it has findings, yet its retained binding
    // still answers requests. Only a check still in flight or text the binding did not see leaves
    // Studio unable to say which element the engine would resolve.
    if ((state != State.READY && state != State.PAUSED)
        || checkingDesign()
        || view.snapshot() == null
        || !view.versions().equals(fileVersions())) return Optional.empty();
    return Optional.ofNullable(view.uniqueKey(name));
  }

  @Override
  public synchronized Optional<ElementCells> elementCells(String name) {
    var view = elementView;
    var key = view.uniqueKey(name);
    if (state == State.STOPPED || elementGeneration != generation || key == null)
      return Optional.empty();
    var result = cachedCells.get(key);
    if (result == null) {
      var read = new CellRead(generation, view.binding(), key);
      if (loadingCells.add(read))
        readElementCells(read).whenComplete((v, e) -> loadingCells.remove(read));
    }
    return Optional.ofNullable(result);
  }

  @Override
  public boolean elementsStale() {
    return elementView.stale();
  }

  @Override
  public boolean checkingDesign() {
    return initialized && elementView.stale() && progress.unsettled();
  }

  @Override
  public long elementsRevision() {
    return progress.elementsRevision();
  }

  @Override
  public long designCheckRevision() {
    return progress.designCheckRevision();
  }

  @Override
  public long designSourceRevision() {
    return designSourceRevision.get();
  }

  @Override
  public Runnable onDesignChange(Runnable listener) {
    sourceListeners.add(listener);
    return () -> sourceListeners.remove(listener);
  }

  @Override
  public Optional<String> elementsSnapshot() {
    return Optional.ofNullable(elementView.snapshot());
  }

  @Override
  public Map<String, Integer> elementVersions() {
    return elementView.versions();
  }

  @Override
  public synchronized Map<String, Integer> fileVersions() {
    return documents.versions();
  }

  @Override
  public List<Component> components() {
    return List.of();
  }

  @Override
  public List<Kind> kinds() {
    return List.of();
  }

  @Override
  public Optional<CatalogEntry> catalog(String code) {
    return Optional.empty();
  }

  @Override
  public List<Reload> reloads() {
    return List.of();
  }

  @Override
  public Optional<Exit> exit() {
    return Optional.ofNullable(exit);
  }

  @Override
  public Completions complete(Path file, String text, int offset) {
    return new Completions(List.of(), null);
  }

  @Override
  public synchronized void close() {
    if (closed) return;
    closed = true;
    var active = transport;
    active.retire(initialized, ConnectionEnding.CLOSED);
    initialized = false;
    siteWatch.release();
    if (active.process() == null) state = State.STOPPED;
    timer.shutdown();
  }

  /// Captures everything owed to the next connection after this one stops accepting replies.
  synchronized @Nullable LanguageContext closeAndRetainSelection() {
    close();
    return inputs.forReconnect();
  }
}
