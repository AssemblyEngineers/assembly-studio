package org.assemblyengine.studio.lsp;

import static org.assemblyengine.studio.lsp.LspValues.integer;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Buffer;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Publication;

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
  private static final int MAX_BODY = 8 * 1024 * 1024;
  // Limit bytes on disk and UTF-16 units in open buffers. An optional location must not delay
  // the protocol reader or retain a large source snapshot.
  private static final int MAX_REPAIR_SOURCE = 1024 * 1024;

  /// The compile limit Studio asks `ae serve` for, in seconds. It is the contract's default, sent
  /// explicitly so the request timeout below can be derived from it.
  private static final int COMPILE_LIMIT_SECONDS = 120;

  /// A request that needs a compile may wait for one, so it outlives the compile limit.
  private static final int COMPILE_REQUEST_TIMEOUT_SECONDS = COMPILE_LIMIT_SECONDS + 30;

  /// After this long without an answer Studio says the engine is slow, and keeps waiting.
  private static final int SLOW_START_SECONDS = 15;

  /// Bounds the operating system's launch call, not the live process's handshake.
  private static final int PROCESS_LAUNCH_TIMEOUT_SECONDS = 60;

  private static final int OUTBOX_LIMIT = 1024;
  // The id of a connection's one `shutdown`. Request ids count up from 1.
  private static final long SHUTDOWN_ID = 0;
  // The requests a connection holds unanswered. Past them, a request is refused as busy.
  static final int MAX_PENDING = 256;
  // The most of them background streams hold. The tiles and cells of a far view once took every
  // place, and the cells read of an agent's checkpoint was refused.
  static final int MAX_BACKGROUND = 32;
  // The places background streams never take, kept for requests someone waits on.
  static final int RESERVED = 16;
  private static final int CRASH_LIMIT = 3;
  private static final Duration CRASH_WINDOW = Duration.ofSeconds(60);
  private static final String GAVE_UP = "The engine stopped three times in a minute.";
  private static final String INITIALIZE_FAILURE = "The engine didn’t finish starting.";
  private static final String START_FAILURE = "Studio couldn’t start the engine.";

  /// How long a closed process may take to end before the next one of its site kills it: the polite
  /// shutdown's deadline, after which [#retire] kills it anyway, and time for that kill.
  private static final Duration SUCCESSION_WAIT = Duration.ofSeconds(3);

  /// How long the next process then waits for the tree it killed.
  private static final Duration SUCCESSION_KILL_WAIT = Duration.ofSeconds(1);

  /// The processes of each site, by its real path, that are starting, running or not yet ended.
  private static final ConcurrentHashMap<Path, Set<Transport>> SITES = new ConcurrentHashMap<>();

  private final List<String> argv;
  private final Path cwd;

  /// The site's real path, the key of [#SITES].
  private final Path site;

  /// The whole environment the process gets, or null to give it the one Studio has.
  private final Map<String, String> environment;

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

  private static final class Transport {
    final long epoch;
    final StudioDiagnostics.Activity startup = StudioDiagnostics.activity("engine startup");
    final ExecutorService writer =
        Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("ae-lsp-writer").factory());
    final Outbox<Out> outbox = new Outbox<>(OUTBOX_LIMIT);
    final PendingRequests requests = new PendingRequests(MAX_PENDING, MAX_BACKGROUND, RESERVED);
    // Answered by the reply to `shutdown`, which no caller waits for and the end of the
    // connection does not fail: a process that exits instead is simply never sent `exit`.
    final CompletableFuture<Void> shutdownAnswered = new CompletableFuture<>();
    final CompletableFuture<Void> exitWritten = new CompletableFuture<>();
    final CompletableFuture<Void> watchesRegistered = new CompletableFuture<>();
    volatile Process process;
    // Completes once the process and its descendants have ended, or at once if none started.
    final CompletableFuture<Void> ended = new CompletableFuture<>();
    volatile boolean retiring;
    volatile boolean terminal;
    volatile boolean launchReturned;
    volatile boolean startupExpired;
    Runnable cancelDeadline = () -> {};

    Transport(long epoch) {
      this.epoch = epoch;
    }
  }

  private volatile Transport transport;
  private final ProcessStarter starter;
  private final LaunchDeadline launchDeadline;

  /// One message for the writer thread.
  ///
  /// @param shutdown whether the message is allowed on a retiring transport
  /// @param body the encoded frame body, or null when the message must not be sent after all
  /// @param live whether the message still matters when its turn comes
  /// @param dropped what to do when a newer message replaces it unsent
  private record Out(
      boolean shutdown,
      Supplier<byte[]> body,
      BooleanSupplier live,
      Runnable dropped,
      CompletableFuture<Void> written) {
    Out(boolean shutdown, Supplier<byte[]> body, BooleanSupplier live, Runnable dropped) {
      this(shutdown, body, live, dropped, null);
    }
  }

  /// The key of the one unsent `ae/elements` request worth keeping.
  private static final Object REFRESH = new Object();

  private final Clock clock;
  private final Deque<Instant> crashes = new ArrayDeque<>();
  private final EngineTimer timer;
  private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<Runnable> sourceListeners = new CopyOnWriteArrayList<>();
  private final AtomicLong designSourceRevision = new AtomicLong();
  private final AtomicLong ids = new AtomicLong();
  private final DocumentLifecycle documents = new DocumentLifecycle();
  private final SavedDocumentWrites written;
  private final List<String> errors = new ArrayList<>();
  private volatile Process process;
  private volatile SiteWatcher watcher;
  private volatile BiConsumer<List<Map<String, Object>>, List<Map<String, Object>>>
      watchedBatchProcessed = (observed, forwarded) -> {};
  private volatile State state = State.RELOADING;
  private volatile Exit exit;
  private final ContextSelection inputs;
  private volatile List<String> namespaces = List.of();
  private volatile Status status;
  private volatile Notice compileNotice;
  private volatile Notice workerNotice;
  private volatile String startupNotice;
  private volatile boolean slowStart;

  /// One reported stop. The same report remains current until it is cleared or replaced. The retry
  /// flag describes the report. Availability also depends on the running service.
  ///
  /// `output` is read each time the details are, because the engine's stderr lines for a stop
  /// arrive on another stream and may follow the notice. It yields nothing once a newer connection
  /// has begun, so a stop never shows the output of a process that is not the one that stopped.
  public record Notice(
      String headline, String report, boolean retry, String reason, Supplier<List<String>> output) {
    /// The report, then the recent engine output when there is any.
    public String details() {
      if (report == null) return null;
      var lines = output.get();
      if (lines.isEmpty()) return report;
      return report + "\n\nRecent engine output:\n" + String.join("\n", lines);
    }
  }

  /// The stderr lines kept for the connection `epoch`, or none once another connection has begun.
  private List<String> recentOutput(long epoch) {
    synchronized (errors) {
      return epoch == generation ? List.copyOf(errors) : List.of();
    }
  }

  /// Keeps transport diagnostics separate from the explanation that belongs in the interface.
  public static final class RequestFailure extends IOException {
    private final String detail;
    private final ConnectionEnding ending;

    RequestFailure(String headline, String detail) {
      this(headline, detail, null);
    }

    private RequestFailure(String headline, String detail, ConnectionEnding ending) {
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

    private RequestTimeout(String method) {
      super("The engine didn’t answer in time.");
      this.method = method;
    }

    public String details() {
      return method;
    }
  }

  // Each handler is given the generation of the connection the notification was read from.
  private final Map<String, ObjLongConsumer<Map<String, Object>>> notifications =
      Map.of(
          "textDocument/publishDiagnostics", this::diagnosticsMessage,
          "ae/resync", (params, epoch) -> resync(epoch),
          "ae/status", this::statusMessage,
          "ae/compile/stopped", this::compileStopped,
          "ae/worker/stopped", this::workerStopped,
          "ae/tool/preview", (params, epoch) -> publish("ae/tool/preview", params, epoch),
          "ae/job/progress", (params, epoch) -> publish("ae/job/progress", params, epoch));

  /// The notifications a caller may listen for, which `ae serve` sends for the tool sessions and
  /// jobs a client began.
  private static final Set<String> SUBSCRIBABLE =
      Set.of("ae/tool/preview", "ae/job/progress", "ae/worker/stopped");

  private final Map<String, CopyOnWriteArrayList<ObjLongConsumer<Map<String, Object>>>>
      subscribers = new ConcurrentHashMap<>();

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
  // Under this server's lock: the versions of the latest status, the query a stop refused that
  // waits for the stop's announcement, and the compile whose elements were last asked for again
  // after its process ended between checks.
  private Object statusVersions;
  private RefreshStamp refusedByStop;
  // The refresh sequence when the latest stop was announced. A refusal of an earlier query came
  // after its announcement, against the engine's order, and is not held for another.
  private long announcedThrough;
  private long rereadCompile = -1;
  // Under this server's lock, the cache belongs to elementView's binding and generation.
  private final Map<ElementKey, ElementCells> cachedCells = new HashMap<>();
  private final Set<CellRead> loadingCells = ConcurrentHashMap.newKeySet();
  // Rows can remain visible during a restart. Only a report from the new engine can back reads.
  private long elementGeneration;
  private volatile long generation;
  private final AtomicLong refreshSequence = new AtomicLong();
  private final AtomicLong designCheckSequence = new AtomicLong();
  private final AtomicLong settledRefresh = new AtomicLong();
  private volatile boolean initialized;
  private volatile boolean closed;

  /// Starts the given command in the site directory without blocking the caller.
  public LiveLanguageServer(List<String> argv, Path cwd) {
    this(argv, cwd, null);
  }

  /// Starts the command and, once it is initialized, selects the stored files of `inherited` again
  /// when it is not null.
  public LiveLanguageServer(List<String> argv, Path cwd, LanguageContext inherited) {
    this(argv, cwd, inherited, Clock.systemUTC());
  }

  /// As above, with the clock that dates crashes, so a test can move time.
  LiveLanguageServer(List<String> argv, Path cwd, LanguageContext inherited, Clock clock) {
    this(argv, cwd, null, inherited, clock);
  }

  /// Starts the command with exactly `environment` as its environment, or Studio's own when it is
  /// null. Studio supplies the engine's fixed environment for `ae serve`.
  public LiveLanguageServer(
      List<String> argv, Path cwd, Map<String, String> environment, LanguageContext inherited) {
    this(argv, cwd, environment, inherited, Clock.systemUTC());
  }

  /// As above, keeping its deadlines on `timer`.
  public LiveLanguageServer(
      List<String> argv,
      Path cwd,
      Map<String, String> environment,
      LanguageContext inherited,
      EngineTimer timer) {
    this(argv, cwd, environment, inherited, timer, new SavedDocumentWrites());
  }

  LiveLanguageServer(
      List<String> argv,
      Path cwd,
      Map<String, String> environment,
      LanguageContext inherited,
      EngineTimer timer,
      SavedDocumentWrites written) {
    this(
        argv,
        cwd,
        environment,
        inherited,
        Clock.systemUTC(),
        ProcessBuilder::start,
        null,
        timer,
        written);
  }

  private LiveLanguageServer(
      List<String> argv,
      Path cwd,
      Map<String, String> environment,
      LanguageContext inherited,
      Clock clock) {
    this(argv, cwd, environment, inherited, clock, ProcessBuilder::start, null);
  }

  LiveLanguageServer(
      List<String> argv,
      Path cwd,
      Map<String, String> environment,
      LanguageContext inherited,
      Clock clock,
      ProcessStarter starter,
      LaunchDeadline launchDeadline) {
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
      Map<String, String> environment,
      LanguageContext inherited,
      Clock clock,
      ProcessStarter starter,
      LaunchDeadline launchDeadline,
      EngineTimer timer,
      SavedDocumentWrites written) {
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
    this.clock = clock;
    this.environment = environment == null ? null : Map.copyOf(environment);
    if (argv.isEmpty()) throw new IllegalArgumentException("Empty command");
    this.argv = List.copyOf(argv);
    this.cwd = cwd.toAbsolutePath().normalize();
    this.site = realPath(this.cwd);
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
    var failedStartup = startupNotice;
    if (failedStartup != null) return Optional.of(failedStartup);
    var current = currentNotice();
    return current == null ? Optional.empty() : Optional.of(current.headline());
  }

  @Override
  public Optional<CheckStop> checkStop() {
    var stopped = compileNotice;
    return stopped == null
        ? Optional.empty()
        : Optional.of(new CheckStop(stopped.headline(), stopped.reason(), canRetryDesignChecks()));
  }

  private Notice currentNotice() {
    var compile = compileNotice;
    return compile == null ? workerNotice : compile;
  }

  Optional<String> noticeDetails() {
    var current = currentNotice();
    return current == null ? Optional.empty() : Optional.ofNullable(current.details());
  }

  Notice problemNotice() {
    return startupNotice == null ? currentNotice() : null;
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
    var current = compileNotice;
    return initialized && !closed && current != null && current.retry() && !checkingDesign();
  }

  void retryDesignChecks() {
    if (canRetryDesignChecks()) refreshForDesignCheck();
  }

  @Override
  public long connectionGeneration() {
    var target = transport;
    return target == null ? 0 : target.epoch;
  }

  /// The launched process's site, only while this transport still owns the epoch.
  Optional<Path> connectedSite(long epoch) {
    var target = transport;
    return target != null
            && target.epoch == epoch
            && target.process != null
            && !target.terminal
            && !target.retiring
        ? Optional.of(site)
        : Optional.empty();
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
    if (previous != null) retire(previous, initialized, ConnectionEnding.REPLACED);
    releaseWatcher();
    process = null;
    state = State.RELOADING;
    initialized = false;
    var next = new Transport(++generation);
    transport = next;
    var earlier = enter(next);
    documents.inheritFindings();
    elementView = elementView.asStale();
    cachedCells.clear();
    inputs.reconnecting();
    status = null;
    statusVersions = null;
    refusedByStop = null;
    compileNotice = null;
    workerNotice = null;
    startupNotice = null;
    slowStart = false;
    exit = null;
    namespaces = List.of();
    synchronized (errors) {
      errors.clear();
    }
    StudioDiagnostics.record(
        "engine launching generation="
            + next.epoch
            + " slowMs="
            + TimeUnit.SECONDS.toMillis(SLOW_START_SECONDS)
            + " launchDeadlineMs="
            + TimeUnit.SECONDS.toMillis(PROCESS_LAUNCH_TIMEOUT_SECONDS));
    try {
      next.cancelDeadline =
          launchDeadline.schedule(
              () -> markSlow(next), () -> Thread.ofVirtual().start(() -> expireLaunch(next)));
      if (earlier.isEmpty()) LAUNCHERS.execute(() -> start(next));
      else Thread.ofVirtual().start(() -> startAfter(next, earlier));
    } catch (RuntimeException failure) {
      next.ended.complete(null);
      Thread.ofVirtual().start(() -> startupFailed(next, START_FAILURE, failure));
    }
  }

  /// Counts the transport among its site's processes until it has ended, and returns the site's
  /// processes that were closed or replaced and have not ended yet. A process still in use by
  /// another server, such as a second window on the site, is not among them.
  private List<Transport> enter(Transport next) {
    SITES.compute(
        site,
        (key, transports) -> {
          var set = transports != null ? transports : ConcurrentHashMap.<Transport>newKeySet();
          set.add(next);
          return set;
        });
    next.ended.whenComplete((ignored, failure) ->
        SITES.computeIfPresent(
            site,
            (key, transports) -> {
              transports.remove(next);
              return transports.isEmpty() ? null : transports;
            }));
    return SITES.getOrDefault(site, Set.of()).stream()
        .filter(other -> other != next && (other.retiring || other.terminal))
        .filter(other -> !other.ended.isDone())
        .toList();
  }

  /// Starts the transport once the earlier processes of the site have ended. One that outlasts the
  /// bound of its polite shutdown is killed with its descendants, so the two never write together.
  private void startAfter(Transport target, List<Transport> earlier) {
    StudioDiagnostics.record(
        "engine waits for closed engines generation=" + target.epoch + " count=" + earlier.size());
    if (!awaitEnded(earlier, SUCCESSION_WAIT)) {
      for (var other : earlier) {
        var p = other.process;
        if (p != null && !other.ended.isDone()) kill(p);
      }
      if (!awaitEnded(earlier, SUCCESSION_KILL_WAIT))
        StudioDiagnostics.record("engine closed engine did not end generation=" + target.epoch);
    }
    try {
      LAUNCHERS.execute(() -> start(target));
    } catch (RuntimeException failure) {
      target.ended.complete(null);
      startupFailed(target, START_FAILURE, failure);
    }
  }

  private static boolean awaitEnded(Collection<Transport> transports, Duration time) {
    try {
      CompletableFuture.allOf(
              transports.stream().map(t -> t.ended).toArray(CompletableFuture[]::new))
          .get(time.toNanos(), TimeUnit.NANOSECONDS);
      return true;
    } catch (TimeoutException late) {
      return false;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } catch (ExecutionException unreachable) {
      return true;
    }
  }

  /// Waits up to `time` for every process Studio closed or replaced, and their descendants, to end,
  /// and returns whether they all did. A test calls it before deleting a site it worked in.
  public static boolean awaitClosed(Duration time) {
    var closed =
        SITES.values().stream()
            .flatMap(Set::stream)
            .filter(t -> (t.retiring || t.terminal) && !t.ended.isDone())
            .toList();
    return awaitEnded(closed, time);
  }

  private static Path realPath(Path path) {
    try {
      return path.toRealPath();
    } catch (IOException | SecurityException missing) {
      return path;
    }
  }

  private void expireLaunch(Transport target) {
    synchronized (this) {
      if (closed || target != transport || target.terminal || target.launchReturned) return;
      target.startupExpired = true;
    }
    startupFailed(target, START_FAILURE, new IOException("Process launch did not return."));
  }

  private void markSlow(Transport target) {
    synchronized (this) {
      if (closed || target != transport || target.terminal || initialized) return;
      slowStart = true;
    }
    StudioDiagnostics.record("engine slow to start generation=" + target.epoch);
    changed();
  }

  @Override
  public boolean startingSlowly() {
    return slowStart && state == State.RELOADING;
  }

  private void startupFailed(Transport target, String reason, Throwable failure) {
    synchronized (this) {
      if (closed || target != transport || target.terminal || initialized) return;
      finishTransport(target, ConnectionEnding.EXITED);
      releaseWatcher();
      process = null;
      var details = new ArrayList<String>();
      synchronized (errors) {
        details.addAll(errors);
      }
      if (failure != null) details.add(failure.toString());
      exit = new Exit(String.join(" ", argv), cwd.toString(), -1, List.copyOf(details));
      startupNotice = reason;
      state = State.STOPPED;
      StudioDiagnostics.record(
          "engine startup failed generation="
              + target.epoch
              + " pid="
              + (target.process == null ? "not started" : target.process.pid()));
    }
    if (target.process != null) kill(target.process);
    changed();
  }

  /// Ends a connection that is closed or replaced. In order: the connection stops accepting
  /// messages and drops the ones not yet written, every request waiting on it settles as `ending`,
  /// `shutdown` is sent, `exit` follows its reply, and a process still running two seconds later is
  /// killed. An impolite end, before the handshake finished, kills the process at once.
  private void retire(Transport target, boolean polite, ConnectionEnding ending) {
    if (target.terminal || target.retiring) return;
    target.cancelDeadline.run();
    target.retiring = true;
    var p = target.process;
    StudioDiagnostics.record(
        "engine detach generation="
            + target.epoch
            + " pid="
            + (p == null ? "not started" : p.pid())
            + " deadlineMs=2000");
    if (p == null || !polite) {
      finishTransport(target, ending);
      if (p != null) kill(p);
      return;
    }
    target.outbox.removeIf(out -> true);
    endRequests(target, ending);
    send(target, request(SHUTDOWN_ID, "shutdown", null), null, () -> true, () -> {});
    target.shutdownAnswered.thenRun(() -> {
      // Seen while ae serve is still their parent, so a process it leaves behind on exit,
      // such as one still writing scene tiles, is killed when it exits.
      ChildProcesses.shared().remember(p);
      byte[] exit = encode(notification("exit", null));
      enqueue(
          target, null, false, new Out(true, () -> exit, () -> true, () -> {}, target.exitWritten));
    });
    timer.schedule(
        () ->
            Thread.ofVirtual()
                .start(() -> {
                  if (!target.terminal) {
                    if (!target.exitWritten.isDone() || !ChildProcesses.shared().exiting()) kill(p);
                    finishTransport(target, ending);
                  }
                }),
        Duration.ofSeconds(2));
  }

  /// Settles every request still waiting on the connection as `ending`, and refuses any later one.
  private void endRequests(Transport target, ConnectionEnding ending) {
    var left = target.requests.end(ending);
    if (left.isEmpty()) return;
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

  private void finishTransport(Transport target, ConnectionEnding ending) {
    target.terminal = true;
    target.cancelDeadline.run();
    target.startup.close();
    target.outbox.removeIf(out -> true);
    target.writer.shutdown();
    endRequests(target, ending);
  }

  private void start(Transport target) {
    if (target.terminal) {
      target.ended.complete(null);
      return;
    }
    Process spawned = null;
    try {
      // Launch, initialize and watch the same site used for process succession. A caller's
      // alias may be redirected after the session chose its site.
      var builder = new ProcessBuilder(argv).directory(site.toFile());
      if (environment != null) {
        builder.environment().clear();
        builder.environment().putAll(environment);
      }
      Process p = spawned = starter.start(builder);
      target.launchReturned = true;
      registerChildProcess(p, target);
      synchronized (this) {
        if (closed || target != transport || target.terminal || target.startupExpired) {
          kill(p);
          return;
        }
        target.process = p;
        process = p;
        exit = null;
      }
      startTransportWorkers(p, target);
      sendRequest(target, "initialize", initializeParameters(), null)
          .whenComplete((result, failure) -> completeInitialization(p, target, result, failure));
    } catch (IOException | RuntimeException e) {
      if (spawned == null) target.ended.complete(null);
      else if (target.process == null) kill(spawned);
      StudioDiagnostics.record("engine startup error type=" + e.getClass().getSimpleName());
      startupFailed(target, START_FAILURE, e);
    }
  }

  private void registerChildProcess(Process p, Transport target) {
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
                retire(target, initialized && target == transport, ConnectionEnding.CLOSED);
              }
            },
            target.exitWritten);
    ChildProcesses.shared()
        .ended(p)
        .whenComplete((ignored, failure) -> target.ended.complete(null));
  }

  private void startTransportWorkers(Process p, Transport target) {
    long epoch = target.epoch;
    StudioDiagnostics.record("engine initialize generation=" + target.epoch + " pid=" + p.pid());
    Thread.ofVirtual().start(() -> read(p, target));
    Thread.ofVirtual().start(() -> stderr(p, epoch));
    Thread.ofVirtual().start(() -> watchSite(p, target));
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

  private Map<String, Object> initializeParameters() {
    var init = new LinkedHashMap<String, Object>();
    init.put("processId", ProcessHandle.current().pid());
    init.put("rootUri", site.toUri().toString());
    init.put(
        "capabilities",
        Map.of(
            "general",
            Map.of("positionEncodings", List.of("utf-16")),
            "textDocument",
            Map.of("hover", Map.of("contentFormat", List.of("markdown", "plaintext"))),
            // Without this the service sends no ae/status after a compile.
            "experimental",
            Map.of("ae", Map.of("status", true))));
    init.put(
        "initializationOptions",
        Map.of("ae", Map.of("serve", Map.of("compileLimit", COMPILE_LIMIT_SECONDS))));
    return init;
  }

  private void completeInitialization(
      Process p, Transport target, Object result, Throwable failure) {
    if (failure != null) {
      startupFailed(target, INITIALIZE_FAILURE, failure);
      return;
    }
    try {
      if (!(result instanceof Map<?, ?> reply) || !(reply.get("capabilities") instanceof Map<?, ?>))
        throw new IllegalArgumentException("Missing engine capabilities");
      var capabilities = obj(reply.get("capabilities"));
      Object encoding = capabilities.get("positionEncoding");
      if (encoding != null && !encoding.equals("utf-16"))
        throw new IllegalArgumentException("Unsupported position encoding");
      var advertised = serveNamespaces(capabilities);
      // Under the lock that changeDocument takes, so a change made meanwhile is either
      // in the text opened here or queued after the open, never ahead of it.
      synchronized (this) {
        if (target != transport || target.terminal || closed) return;
        target.cancelDeadline.run();
        target.startup.close();
        namespaces = advertised;
        notifyMessage("initialized", Map.of());
        initialized = true;
        restoreInputs();
        documents.openBuffers().forEach(this::sendOpen);
        state = State.READY;
      }
      StudioDiagnostics.record("engine ready generation=" + target.epoch + " pid=" + p.pid());
      changed();
      refreshElements(target.epoch, true);
    } catch (RuntimeException e) {
      startupFailed(target, INITIALIZE_FAILURE, e);
    }
  }

  private void stopped(Process p, Transport target, int status) {
    // A descendant that outlives ae serve, such as a process still writing scene tiles, has no
    // client left; ending it here is what lets the site's next process start.
    kill(p);
    synchronized (this) {
      // Inside the lock, so the requests it fails are told only after the state below has left
      // ready and a replacement, if any, holds the next generation.
      finishTransport(target, ConnectionEnding.EXITED);
      if (target != transport || p != process) return;
      boolean hadStarted = initialized;
      initialized = false;
      releaseWatcher();
      process = null;
      synchronized (errors) {
        exit = new Exit(String.join(" ", argv), cwd.toString(), status, List.copyOf(errors));
      }
      state = State.STOPPED;
      if (!target.retiring && !closed && hadStarted) {
        if (mayRetry()) startNew();
        else startupNotice = GAVE_UP;
      }
    }
    changed();
  }

  /// Dates a crash and says whether the service may be started again, with the lock held.
  private boolean mayRetry() {
    var now = clock.instant();
    while (!crashes.isEmpty() && !crashes.peekFirst().plus(CRASH_WINDOW).isAfter(now))
      crashes.removeFirst();
    crashes.addLast(now);
    return crashes.size() < CRASH_LIMIT;
  }

  /// Closes the watcher on another thread, since closing a watch service can wait on its poller.
  private void releaseWatcher() {
    var old = watcher;
    watcher = null;
    if (old == null) return;
    Thread.ofVirtual()
        .start(() -> {
          try {
            old.close();
          } catch (IOException ignored) {
          }
        });
  }

  private void watchSite(Process p, Transport target) {
    long epoch = target.epoch;
    try {
      var active =
          new SiteWatcher(
              site,
              reported -> {
                watchedSiteChanges(reported, epoch);
                if (reported.isEmpty()) target.watchesRegistered.complete(null);
              },
              () -> {
                if (epoch == generation && p.isAlive()) kill(p);
              },
              failure -> {
                if (epoch == generation && p.isAlive() && !closed) kill(p);
              });
      boolean stale;
      synchronized (this) {
        stale = epoch != generation || closed || p != process;
        if (!stale) watcher = active;
      }
      if (stale) {
        active.close();
        return;
      }
      active.run();
    } catch (IOException e) {
      if (epoch == generation && p.isAlive() && !closed) kill(p);
    }
  }

  CompletableFuture<Void> watchedBatchProcessedForTest(
      BiConsumer<List<Map<String, Object>>, List<Map<String, Object>>> listener) {
    watchedBatchProcessed = listener;
    return transport.watchesRegistered.copy();
  }

  private void watchedSiteChanges(List<Map<String, Object>> reported, long epoch) {
    if (epoch != generation || !initialized || closed) return;
    if (reported.isEmpty()) {
      rescanSite(epoch);
      return;
    }
    var changes = reported.stream().filter(change -> !ownWrite(change)).toList();
    if (!changes.isEmpty()
        && !reportWatchedChanges(
            changes, changes.stream().anyMatch(this::designSourceEvent), epoch)) return;
    watchedBatchProcessed.accept(reported, changes);
  }

  private void stderr(Process p, long epoch) {
    try (var in =
        new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
      int c;
      var line = new StringBuilder();
      while ((c = in.read()) != -1) {
        if (c == '\n') {
          // A retired connection's lines are not recorded, but the pipe is read to its end so a
          // process that writes while it shuts down is never held by a full pipe.
          synchronized (errors) {
            if (epoch == generation) {
              if (errors.size() == 100) errors.removeFirst();
              errors.add(line.toString());
            }
          }
          line.setLength(0);
        } else if (line.length() < 1024) line.append((char) c);
      }
    } catch (IOException ignored) {
    }
  }

  private void read(Process p, Transport target) {
    try (var in = new BufferedInputStream(p.getInputStream())) {
      while (!target.terminal) {
        var message = LspFrames.read(in);
        if (!target.terminal) receive(target, message);
      }
    } catch (EOFException e) {
      if (!target.terminal) kill(p);
    } catch (IOException | RuntimeException e) {
      fail(target, "Invalid language server frame: " + e.getMessage());
    }
  }

  private void receive(Transport target, Map<String, Object> message) {
    Object id = message.get("id");
    if (id instanceof Number n && !message.containsKey("method")) {
      if (n.longValue() == SHUTDOWN_ID) {
        if (target.retiring) target.shutdownAnswered.complete(null);
        return;
      }
      var f = target.requests.answer(n.longValue());
      if (f != null) {
        if (message.containsKey("error"))
          f.completeExceptionally(ServeRefusal.of(message.get("error")));
        else f.complete(message.get("result"));
      }
      return;
    }
    if (target != transport || target.retiring) return;
    if (!(message.get("method") instanceof String method)) return;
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
      handler.accept(obj(message.get("params")), target.epoch);
    } catch (RuntimeException malformed) {
      fail(target, "Invalid " + method + ": " + malformed.getMessage());
    }
  }

  private void resync(long epoch) {
    synchronized (this) {
      if (!currentConnection(epoch)) return;
      documents.resync().forEach(this::sendChange);
    }
    refreshElements(epoch, true);
  }

  /// A compile published, so a stop it reported is over and the status says what it found.
  private void statusMessage(Map<String, Object> params, long epoch) {
    if (!publishStatus(readStatus(params), params, epoch)) return;
    changed();
    // A compile can finish without changing any diagnostics. Its status is the publication
    // boundary, so fetch the newly bound elements even when no diagnostics notification arrives.
    refreshElements(epoch, false);
  }

  private static Status readStatus(Map<String, Object> params) {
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
      Status report, Map<String, Object> params, long epoch) {
    // receive checked the transport before parsing. A restart can intervene before publication.
    if (!currentConnection(epoch)) return false;
    if (inputs.accountsForSavedInputs(report.context())
        && statusCoversOpenText(params.get("versions"))) documents.retireFindingsAwaitingStatus();
    compileNotice = null;
    status = report;
    statusVersions = params.get("versions");
    return true;
  }

  private boolean statusCoversOpenText(Object reportedVersions) {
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

  /// A compile that ended early leaves the retained elements stale until a later one publishes.
  ///
  /// The engine answers the queries the stopped process held before it announces the stop, so a
  /// query refused by an announced stop waits here, still counted as a running check, and is
  /// settled only once the announcement says whether the check really ended.
  private void compileStopped(Map<String, Object> params, long epoch) {
    var stop = CompileStop.of(params.get("reason"));
    RefreshStamp refused;
    boolean askAgain;
    synchronized (this) {
      if (!currentConnection(epoch)) return;
      refused = refusedByStop;
      refusedByStop = null;
      announcedThrough = refreshSequence.get();
      if (publishedText(params.get("versions"))) {
        // The process ended between checks. The engine keeps what the last check published and
        // seeds its next process from it, so no check was stopped. A query it refused only
        // missed that check's elements, and is asked once more for each published check, which
        // starts the next process. A process that ends again surfaces as a stop.
        askAgain = refused != null && status.compile() != rereadCompile;
        if (refused != null && !askAgain) recordCompileStop(stop, details(params), epoch);
        if (askAgain) rereadCompile = status.compile();
        StudioDiagnostics.record(
            "engine compile process ended between checks reason=" + params.get("reason"));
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

  private static String details(Map<String, Object> params) {
    return "ae/compile/stopped\n" + Json.encode(params);
  }

  /// Whether `versions`, those of a stopped compile, are the ones the last status published for the
  /// text open now, with the lock held.
  private boolean publishedText(Object versions) {
    return status != null
        && versions != null
        && versions.equals(statusVersions)
        && statusCoversOpenText(versions);
  }

  private void workerStopped(Map<String, Object> params, long epoch) {
    var reason = params.get("reason");
    if (!"cancel_timeout".equals(reason)) {
      workerNotice =
          new Notice(
              ServeRefusal.workerStopped(reason),
              "ae/worker/stopped\n" + Json.encode(params),
              false,
              null,
              List::of);
      changed();
    }
    publish("ae/worker/stopped", params, epoch);
  }

  private void recordCompileStop(CompileStop stop, String details, long epoch) {
    markStale();
    if (state == State.READY) state = State.PAUSED;
    // ae/compile/stopped carries no identity of the inputs it was compiling. One that arrives late,
    // for the inputs chosen before the current ones, cannot be told from one for the current
    // inputs, so it sets this notice again after a change of inputs cleared it. The notice then
    // stays until the next status clears it.
    compileNotice =
        new Notice(stop.sentence(), details, stop.retry(), stop.word(), () -> recentOutput(epoch));
  }

  private static List<String> serveNamespaces(Map<String, Object> capabilities) {
    if (!(capabilities.get("experimental") instanceof Map<?, ?> experimental)
        || !(obj(experimental).get("ae") instanceof Map<?, ?> ae)
        || !(obj(ae).get("serve") instanceof Map<?, ?> serve)
        || !(obj(serve).get("namespaces") instanceof List<?> names)) return List.of();
    return names.stream().map(String::valueOf).toList();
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
    return sendRequest(target, "ae/setContext", params, null)
        .thenApply(LanguageContext::parse)
        .whenComplete((accepted, failure) -> finishSelection(target, request, accepted, failure));
  }

  private void finishSelection(
      Transport target,
      ContextSelection.Request request,
      LanguageContext accepted,
      Throwable failure) {
    boolean publish;
    synchronized (this) {
      if (failure == null) {
        if (target != transport || closed)
          throw new CompletionException(
              new RequestFailure(
                  "The engine restarted before it could use the selected files.",
                  "Engine restarted"));
        inputs.accepted(request, accepted);
        compileNotice = null;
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

  private void diagnosticsMessage(Map<String, Object> params, long epoch) {
    var target = transport;
    try {
      var document = URI.create((String) params.get("uri"));
      var file = path(Path.of(document).toAbsolutePath());
      var raw = params.get("diagnostics");
      var reportedVersion = params.get("version");
      Integer version = null;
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
      if (target.epoch == epoch) fail(target, "Invalid diagnostic: " + malformed.getMessage());
    }
  }

  private synchronized boolean clearDiagnostics(Path file, Integer version, long epoch) {
    return currentConnection(epoch) && documents.clearFindings(file, version);
  }

  private boolean parseAndPublishDiagnostics(
      Path file, Integer version, URI document, Object raw, long epoch) {
    var publication = diagnosticPublication(file, version, epoch);
    if (publication == null) return false;
    var entries = arr(raw);
    var repairText =
        entries.stream().anyMatch(RepairLocation::advertised) ? repairText(publication) : null;
    var path = SitePath.slashed(file);
    var findings = new ArrayList<Diagnostic>();
    for (Object item : entries)
      findings.add(parseDiagnostic(path, publication.open(), document, repairText, obj(item)));
    return publishDiagnostics(epoch, publication, findings);
  }

  private synchronized Publication diagnosticPublication(Path file, Integer version, long epoch) {
    return currentConnection(epoch) ? documents.beginPublication(file, version) : null;
  }

  private String repairText(Publication publication) {
    if (publication.open() != null) return editorRepairText(publication.open().text());
    // A late publication of a closed overlay does not say what is in the saved file.
    return publication.diskBacked() ? readRepairText(site, publication.file()) : null;
  }

  /// Reads a bounded UTF-8 snapshot, preserving the BOM and line endings the editor can address.
  static String readRepairText(Path site, Path file) {
    try {
      var bytes = SitePath.readBytes(site, file, MAX_REPAIR_SOURCE);
      return bytes == null
          ? null
          : editorRepairText(
              StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
    } catch (IOException | IllegalArgumentException unreadable) {
      return null;
    }
  }

  private static String editorRepairText(String text) {
    if (text.length() > MAX_REPAIR_SOURCE) return null;
    // The Engine counts a lone CR as a new line. The source editor's document counts LF.
    for (int cr = text.indexOf('\r'); cr >= 0; cr = text.indexOf('\r', cr + 2))
      if (cr + 1 == text.length() || text.charAt(cr + 1) != '\n') return null;
    return text;
  }

  private static Diagnostic parseDiagnostic(
      String path, Buffer source, URI document, String repairText, Map<String, Object> d) {
    var primary = primaryDiagnosticRange(d.get("range"));
    var data = d.get("data") instanceof Map<?, ?> ? obj(d.get("data")) : Map.<String, Object>of();
    int severity = integer(d.get("severity"));
    if ((severity != 1
            && severity != 2
            && (severity != 3 || !"pending".equals(data.get("standing"))))
        || !(d.get("code") instanceof String)
        || !(d.get("message") instanceof String))
      throw new IllegalArgumentException("Invalid diagnostic");
    boolean positioned =
        data.containsKey("line")
            ? data.get("line") != null
            : primary.line() != 0 || primary.start() != 0 || primary.end() != 0;
    return new Diagnostic(
        path,
        primary.line(),
        primary.start(),
        primary.end(),
        severity,
        str(d.get("code")),
        str(data.get("member")),
        str(data.get("cause")),
        str(d.get("message")),
        FindingCells.parse(data.get("cells"), data.get("cellsOmitted")),
        firstText(data.get("steps"), "text"),
        fixTitle(data.get("fixes")),
        str(data.get("name")),
        positioned,
        str(data.get("standing")),
        diagnosticChoiceSource(source, data, primary),
        positioned ? RepairLocation.checked(document, d, primary, repairText) : null);
  }

  private static Diagnostic.SourceRange primaryDiagnosticRange(Object value) {
    var range = obj(value);
    var start = obj(range.get("start"));
    var end = obj(range.get("end"));
    int line = integer(start.get("line"));
    int column = integer(start.get("character"));
    int endLine = integer(end.get("line"));
    int endColumn = integer(end.get("character"));
    if (line < 0 || column < 0 || endLine != line || endColumn < column)
      throw new IllegalArgumentException("Invalid diagnostic range");
    return new Diagnostic.SourceRange(line, column, endColumn);
  }

  private static Diagnostic.ChoiceSource diagnosticChoiceSource(
      Buffer source, Map<String, Object> data, Diagnostic.SourceRange range) {
    if (source == null || !"unsupported_choice".equals(data.get("cause"))) return null;
    var text = source.text();
    int from = Diagnostic.sourceOffset(text, range.line(), range.start(), range.end());
    int length = range.end() - range.start();
    // The held value is the bare word the finding marks.
    if (from < 0 || length < 1) return null;
    return new Diagnostic.ChoiceSource(text.substring(from, from + length), source.version());
  }

  private synchronized boolean publishDiagnostics(
      long epoch, Publication publication, List<Diagnostic> list) {
    return currentConnection(epoch) && documents.finishPublication(publication, list);
  }

  private static String fixTitle(Object values) {
    if (values instanceof List<?> rows)
      for (var value : rows)
        if (value instanceof Map<?, ?> row
            && Boolean.TRUE.equals(row.get("preferred"))
            && row.get("title") instanceof String title
            && !title.isBlank()) return title;
    return firstText(values, "title");
  }

  private static String firstText(Object values, String key) {
    if (values instanceof List<?> rows
        && !rows.isEmpty()
        && rows.getFirst() instanceof Map<?, ?> row
        && row.get(key) instanceof String text) return text;
    return "";
  }

  private record RefreshStamp(long generation, long sequence, Map<String, Integer> versions) {}

  private void refreshForDesignCheck() {
    refreshElements(generation, true);
  }

  private void refreshElements(long epoch, boolean newCheck) {
    final RefreshStamp stamp;
    final boolean beganChecking;
    final CompletableFuture<Object> query;
    synchronized (this) {
      if (epoch != generation || closed) return;
      // The results of one check can trigger several reads as diagnostics and status arrive.
      if (newCheck) designCheckSequence.incrementAndGet();
      if (!currentConnection(epoch)) return;
      boolean wasChecking = checkingDesign();
      stamp = new RefreshStamp(epoch, refreshSequence.incrementAndGet(), fileVersions());
      beganChecking = !wasChecking && checkingDesign();
      // The outbox replaces unsent queries in enqueue order. Taking the stamp and enqueueing
      // together prevents an older refresh from replacing the only one that can publish.
      query = sendRequest("ae/elements", null, REFRESH);
    }
    query.whenComplete((result, failure) -> completeRefresh(stamp, result, failure));
    if (beganChecking && checkingDesign()) changed();
  }

  private void completeRefresh(RefreshStamp stamp, Object result, Throwable failure) {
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
    if (CompileStop.of(refusal.data().get("reason")) == CompileStop.TIME_LIMIT
        || stamp.sequence() <= announcedThrough
        || !currentRefresh(stamp)) return false;
    refusedByStop = stamp;
    return true;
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
      settledRefresh.accumulateAndGet(stamp.sequence(), Math::max);
      finished = wasWaiting && !checkingDesign();
    }
    if (finished) changed();
  }

  /// Tests ownership under the server lock at the point a report would change observed state.
  private boolean currentConnection(long epoch) {
    return epoch == generation
        && initialized
        && !closed
        && !transport.retiring
        && !transport.terminal;
  }

  private synchronized boolean currentRefresh(RefreshStamp stamp) {
    return currentConnection(stamp.generation())
        && stamp.sequence() == refreshSequence.get()
        && stamp.versions().equals(fileVersions());
  }

  private synchronized void rejectElementView(RefreshStamp stamp, RuntimeException malformed) {
    if (currentRefresh(stamp) && process != null)
      fail("Invalid elements response: " + malformed.getMessage());
  }

  private synchronized boolean publishElementView(RefreshStamp stamp, ElementSnapshot view) {
    if (!currentRefresh(stamp)) return false;
    var retained = view.retainingBindingFrom(elementView);
    if (retained.binding() != elementView.binding()) cachedCells.clear();
    elementView = retained;
    elementGeneration = stamp.generation();
    state = view.stale() ? State.PAUSED : State.READY;
    if (!view.stale()) compileNotice = null;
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
    return sendRequest("ae/elementCells", cellArguments(read.key()))
        .thenApply(value -> receiveElementCells(read, value));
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
      var response = ElementSnapshot.CellResponse.decode(read.key(), value);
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
      ElementKey key;
      synchronized (LiveLanguageServer.this) {
        if (!current()) return CompletableFuture.failedFuture(ServeRefusal.superseded());
        key = view.uniqueKey(name);
        if (key == null || !view.lowered(key))
          return CompletableFuture.completedFuture(Optional.empty());
        var cached = cachedCells.get(key);
        if (cached != null) return CompletableFuture.completedFuture(Optional.of(cached));
        wire = sendRequest(transport, "ae/elementCells", cellArguments(key), null, true);
      }
      // Whole-site reads belong to their consumer. Caching every reply here would notify every
      // language listener and refresh the entire workspace for each element.
      var reply = wire.thenApply(value -> decode(key, value));
      reply.whenComplete((cells, failure) -> {
        if (reply.isCancelled()) wire.cancel(false);
      });
      return reply;
    }

    private Optional<ElementCells> decode(ElementKey key, Object value) {
      try {
        var cells = view.cells(ElementSnapshot.CellResponse.decode(key, value));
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
    if (!old.text().equals(text)) designSourceRevision.incrementAndGet();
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
    reportWatchedChanges(
        List.of(
            Map.of("uri", uri(Path.of("ae.lock")), "type", 2),
            Map.of("uri", uri(Path.of("site.ae")), "type", 2)),
        false,
        epoch);
  }

  @Override
  public void watchedFileChanged(Path file, FileEvent event) {
    reportWatchedChanges(
        List.of(Map.of("uri", uri(path(file)), "type", event.wire)), false, generation);
  }

  private boolean designSourceEvent(Map<String, Object> change) {
    var file = Path.of(URI.create((String) change.get("uri")));
    String name = file.getFileName().toString();
    if (!name.endsWith(".ae")) return name.equals("ae.lock") || name.endsWith(".jar");
    Buffer open;
    synchronized (this) {
      open = documents.buffer(site.relativize(file));
    }
    // Studio saving an already checked open buffer is not a second source edit.
    if (open == null
        || !java.nio.file.Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS))
      return true;
    try {
      return !open.text().equals(java.nio.file.Files.readString(file));
    } catch (IOException unreadable) {
      return true;
    }
  }

  private boolean reportWatchedChanges(
      List<Map<String, Object>> changes, boolean sourceChanged, long epoch) {
    synchronized (this) {
      // Disk classification can finish after the connection that observed it was replaced.
      if (!currentConnection(epoch)) return false;
      if (sourceChanged) designSourceRevision.incrementAndGet();
      markStale();
      notifyMessage("workspace/didChangeWatchedFiles", Map.of("changes", changes));
    }
    refreshElements(epoch, true);
    if (sourceChanged && epoch == generation) sourceListeners.forEach(Runnable::run);
    return true;
  }

  @Override
  public synchronized void saveDocument(Path file, String savedText) {
    written.remember(site.resolve(path(file)), savedText);
    publishDocumentSave(file, savedText);
  }

  @Override
  public SavedDocumentWrites savedDocumentWrites() {
    return written;
  }

  @Override
  public synchronized void publishDocumentSave(Path file, String text) {
    Path p = path(file);
    markStale();
    if (initialized && documents.buffer(p) != null)
      queueDocument(
          p,
          false,
          () ->
              encode(
                  notification(
                      "textDocument/didSave", Map.of("textDocument", Map.of("uri", uri(p))))));
    refreshForDesignCheck();
  }

  private boolean ownWrite(Map<String, Object> change) {
    var file = Path.of(URI.create((String) change.get("uri"))).toAbsolutePath().normalize();
    return written.isEcho(site, file, Objects.equals(change.get("type"), FileEvent.DELETED.wire));
  }

  @Override
  public synchronized void closeDocument(Path file) {
    Path p = path(file);
    markStale();
    var before = documents.findingView();
    if (documents.close(p) && initialized)
      queueDocument(
          p,
          false,
          () ->
              encode(
                  notification(
                      "textDocument/didClose", Map.of("textDocument", Map.of("uri", uri(p))))));
    refreshForDesignCheck();
    if (documents.findingView() != before) changed();
  }

  private void sendOpen(Path p, Buffer d) {
    queueDocument(
        p,
        false,
        () ->
            validText(d.text())
                ? encode(
                    notification(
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
                                d.text()))))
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
                ? encode(
                    notification(
                        "textDocument/didChange",
                        Map.of(
                            "textDocument",
                            Map.of("uri", uri(p), "version", d.version()),
                            "contentChanges",
                            List.of(Map.of("text", d.text())))))
                : null);
  }

  private void queueDocument(Path p, boolean replaceable, Supplier<byte[]> body) {
    var target = transport;
    if (target == null || target.process == null) return;
    enqueue(target, p, replaceable, new Out(false, body, () -> true, () -> {}));
  }

  /// The number of messages waiting for the writer thread.
  int unsent() {
    return transport.outbox.size();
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
  public CompletableFuture<Object> request(String method, Map<String, Object> params) {
    return request(transport, method, params, false);
  }

  @Override
  public CompletableFuture<Object> backgroundRequest(String method, Map<String, Object> params) {
    return request(transport, method, params, true);
  }

  @Override
  public CompletableFuture<Object> request(
      String method, Map<String, Object> params, long expectedGeneration) {
    var target = transport;
    if (target == null || target.epoch != expectedGeneration)
      return CompletableFuture.failedFuture(new EngineRestartedException());
    return request(target, method, params, false);
  }

  private CompletableFuture<Object> request(
      Transport target, String method, Map<String, Object> params, boolean background) {
    if (closed)
      return CompletableFuture.failedFuture(RequestFailure.ended(ConnectionEnding.CLOSED));
    if (!initialized || state == State.RELOADING)
      return CompletableFuture.failedFuture(
          new RequestFailure("The engine isn’t ready.", "Server not ready"));
    var stopped = workerNotice;
    var result = sendRequest(target, method, params, null, background);
    if (stopped != null && (method.startsWith("ae/tool/") || method.startsWith("ae/job/"))) {
      result.thenRun(() -> {
        synchronized (this) {
          if (transport != target || stopped != workerNotice) return;
          workerNotice = null;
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
    if (target == null || target.epoch != expectedGeneration) return false;
    return notify(target, method, params, coalesceKey);
  }

  private boolean notify(
      Transport target, String method, Map<String, Object> params, Object coalesceKey) {
    if (!initialized || closed || state == State.RELOADING) return false;
    return send(target, notification(method, params), coalesceKey, () -> true, () -> {});
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
    Objects.requireNonNull(listener);
    return subscribeWithGeneration(method, (params, epoch) -> listener.accept(params));
  }

  @Override
  public Runnable subscribeWithGeneration(
      String method, ObjLongConsumer<Map<String, Object>> listener) {
    requireSubscribable(method);
    var list = subscribers.computeIfAbsent(method, m -> new CopyOnWriteArrayList<>());
    list.add(listener);
    return () -> list.remove(listener);
  }

  static void requireSubscribable(String method) {
    if (!SUBSCRIBABLE.contains(method))
      throw new IllegalArgumentException("Not a notification to listen for: " + method);
  }

  /// Hands a notification to its listeners on the reader thread, with the generation `receive`
  /// checked it against. Each gets the same read-only parameters, and a listener that fails does
  /// not stop the others or end the connection.
  private void publish(String method, Map<String, Object> params, long epoch) {
    var list = subscribers.get(method);
    if (list == null) return;
    var shared = Collections.unmodifiableMap(params);
    for (var listener : list) {
      try {
        listener.accept(shared, epoch);
      } catch (RuntimeException failed) {
        // A listener's fault is the listener's. Ending the connection for it would stop every
        // other part of Studio that talks to the service.
      }
    }
  }

  private CompletableFuture<Object> sendRequest(String method, Object params) {
    return sendRequest(method, params, null);
  }

  /// Sends a request. With a `key`, an unsent request of the same key is replaced and fails.
  private CompletableFuture<Object> sendRequest(String method, Object params, Object key) {
    return sendRequest(transport, method, params, key);
  }

  private CompletableFuture<Object> sendRequest(
      Transport target, String method, Object params, Object key) {
    return sendRequest(target, method, params, key, false);
  }

  private CompletableFuture<Object> sendRequest(
      Transport target, String method, Object params, Object key, boolean background) {
    long id = ids.incrementAndGet();
    var requests = target.requests;
    CompletableFuture<Object> f;
    switch (requests.admit(id, background)) {
      case PendingRequests.Admission.Admitted(var reply) -> f = reply;
      case PendingRequests.Admission.Refused(var failure) -> {
        return CompletableFuture.failedFuture(failure);
      }
    }
    var activity =
        StudioDiagnostics.activity(
            method.matches("[a-zA-Z0-9_/$-]{1,80}") ? "rpc " + method : "rpc");
    f.whenComplete((value, failure) -> activity.close());
    try {
      if (!send(
          target,
          request(id, method, params),
          key,
          () -> requests.waiting(id, f),
          () -> {
            if (requests.withdraw(id, f))
              f.completeExceptionally(new IOException("Superseded by a newer request"));
          })) {
        if (requests.withdraw(id, f))
          f.completeExceptionally(
              new RequestFailure(
                  "Studio couldn’t reach the engine.", "Unable to send language server request"));
        return f;
      }
    } catch (RuntimeException e) {
      if (requests.withdraw(id, f)) f.completeExceptionally(e);
      return f;
    }
    // Initialize waits for the live process or a user stop, either of which ends it.
    if (!method.equals("initialize")) armRequestTimeout(target, method, id, f);
    return f;
  }

  private void armRequestTimeout(
      Transport target, String method, long id, CompletableFuture<Object> f) {
    var requests = target.requests;
    final Runnable timeout;
    try {
      timeout =
          timer.schedule(
              () -> {
                if (requests.withdraw(id, f)) {
                  Thread.ofVirtual()
                      .start(() -> {
                        f.completeExceptionally(new RequestTimeout(method));
                        send(
                            target,
                            notification("$/cancelRequest", Map.of("id", id)),
                            null,
                            () -> true,
                            () -> {});
                      });
                }
              },
              Duration.ofSeconds(COMPILE_REQUEST_TIMEOUT_SECONDS));
    } catch (RejectedExecutionException e) {
      if (requests.withdraw(id, f)) f.completeExceptionally(e);
      return;
    }
    f.whenComplete((v, e) -> {
      timeout.run();
      if (f.isCancelled() && requests.withdraw(id, f))
        send(target, notification("$/cancelRequest", Map.of("id", id)), null, () -> true, () -> {});
    });
  }

  private static Map<String, Object> request(long id, String method, Object params) {
    var m = new LinkedHashMap<String, Object>();
    m.put("jsonrpc", "2.0");
    m.put("id", id);
    m.put("method", method);
    if (params != null) m.put("params", params);
    return m;
  }

  private static Map<String, Object> notification(String method, Object params) {
    var m = new LinkedHashMap<String, Object>();
    m.put("jsonrpc", "2.0");
    m.put("method", method);
    if (params != null) m.put("params", params);
    return m;
  }

  private void notifyMessage(String method, Object params) {
    send(notification(method, params));
  }

  private boolean send(Map<String, Object> message) {
    return send(message, null, () -> true, () -> {});
  }

  private boolean send(
      Map<String, Object> message, Object key, BooleanSupplier live, Runnable dropped) {
    return send(transport, message, key, live, dropped);
  }

  private boolean send(
      Transport target,
      Map<String, Object> message,
      Object key,
      BooleanSupplier live,
      Runnable dropped) {
    if (target == null || target.process == null || target.terminal) return false;
    var method = message.get("method");
    boolean shutdown = "shutdown".equals(method) || "exit".equals(method);
    if (target.retiring && !shutdown) return false;
    byte[] body;
    try {
      body = encode(message);
    } catch (IllegalArgumentException failure) {
      fail(target, failure.getMessage());
      return false;
    }
    return enqueue(target, key, key != null, new Out(shutdown, () -> body, live, dropped));
  }

  private static byte[] encode(Map<String, Object> message) {
    byte[] body = Json.encode(message).getBytes(StandardCharsets.UTF_8);
    if (body.length > MAX_BODY)
      throw new IllegalArgumentException("Language server message exceeds the 8 MiB limit");
    return body;
  }

  private boolean enqueue(Transport target, Object key, boolean replaceable, Out out) {
    if (target.terminal || target.retiring && !out.shutdown()) return false;
    var offered = target.outbox.offer(key, replaceable, out);
    if (offered.displaced() != null) Thread.ofVirtual().start(offered.displaced().dropped());
    if (!offered.accepted()) {
      fail(target, "Language server output queue is full");
      return false;
    }
    if (offered.wake()) {
      try {
        target.writer.execute(() -> drain(target));
      } catch (RejectedExecutionException rejected) {
        fail(target, "The engine writer is no longer available");
        return false;
      }
    }
    return true;
  }

  private void drain(Transport target) {
    Optional<Out> next;
    while (!target.terminal && (next = target.outbox.poll()).isPresent()) {
      try {
        write(target, next.get());
      } catch (RuntimeException e) {
        fail(target, "Unable to write to the language server: " + e.getMessage());
        return;
      }
    }
  }

  private void write(Transport target, Out out) {
    Process p = target.process;
    if (!p.isAlive() || target.retiring && !out.shutdown() || !out.live().getAsBoolean()) return;
    byte[] body = out.body().get();
    if (target.terminal || target.retiring && !out.shutdown()) return;
    try {
      var stream = p.getOutputStream();
      stream.write(
          ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      stream.write(body);
      stream.flush();
      if (out.written() != null) out.written().complete(null);
    } catch (IOException e) {
      kill(p);
    }
  }

  private static void kill(Process p) {
    ChildProcesses.shared().killAsync(p);
  }

  private void fail(String message) {
    fail(transport, message);
  }

  private void fail(Transport target, String message) {
    if (target == null || target.terminal || target.retiring) return;
    Thread.ofVirtual()
        .start(() -> {
          Process p;
          synchronized (this) {
            if (target != transport || target.terminal || target.retiring) return;
            synchronized (errors) {
              if (errors.size() == 100) errors.removeFirst();
              errors.add(message);
            }
            target.retiring = true;
            p = target.process;
          }
          if (p != null) kill(p);
          else startupFailed(target, START_FAILURE, null);
        });
  }

  private static Map<String, Object> obj(Object o) {
    return Json.object(o);
  }

  private static List<Object> arr(Object o) {
    return Json.array(o);
  }

  private static String str(Object o) {
    return o == null ? null : o.toString();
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
    return initialized && elementView.stale() && settledRefresh.get() < refreshSequence.get();
  }

  @Override
  public long elementsRevision() {
    return refreshSequence.get();
  }

  @Override
  public long designCheckRevision() {
    return designCheckSequence.get();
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
    retire(active, initialized, ConnectionEnding.CLOSED);
    initialized = false;
    releaseWatcher();
    if (active.process == null) state = State.STOPPED;
    timer.shutdown();
  }

  /// Captures everything owed to the next connection after this one stops accepting replies.
  synchronized LanguageContext closeAndRetainSelection() {
    close();
    return inputs.forReconnect();
  }
}
