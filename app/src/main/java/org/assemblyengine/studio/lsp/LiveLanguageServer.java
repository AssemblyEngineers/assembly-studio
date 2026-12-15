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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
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
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;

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
    final Map<Long, CompletableFuture<Object>> pending = new ConcurrentHashMap<>();
    // The ids in `pending` of background requests.
    final Set<Long> background = ConcurrentHashMap.newKeySet();
    final CompletableFuture<Void> exitWritten = new CompletableFuture<>();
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
  private final Map<Path, Doc> docs = new LinkedHashMap<>();
  // The SHA-256 of what Studio last saved to each open design file, by absolute path.
  private final Map<Path, byte[]> written = new ConcurrentHashMap<>();
  private final Map<String, List<Diagnostic>> findings = new LinkedHashMap<>();
  // The open document each file's findings were made from, where the engine said which version.
  private final Map<String, FindingsSource> findingsSources = new HashMap<>();

  private record FindingsSource(Path file, Doc doc) {}

  // The files whose findings an earlier process published and this one has yet to say anything of.
  // A process sends an empty list only for a file it published itself, so a file the
  // earlier process found an error in and this one finds clean is never mentioned again: kept, an
  // error typed over before a restart stayed held back and Create plan waited for good.
  private final Set<String> inherited = new HashSet<>();

  // The last text of each design file closed, until the engine publishes the file's findings from
  // after the close. Its check of that text may still come back once the file is closed, and is
  // then its last word on the file until a check finds something: dropped, an error
  // typed over before the close stayed held back and Create plan waited for good.
  private final Map<Path, Doc> closing = new HashMap<>();

  // The recent edits of each open design file, oldest first, so a finding is held back only where
  // the builder typed, not across the text between two edits.
  private final Map<Path, java.util.ArrayDeque<Edit>> edits = new HashMap<>();
  private static final int KEPT_EDITS = 512;

  /// One change of a document, from version `from` to `to`: the text from `start` to `end` of the
  /// older text was replaced by `length` characters.
  record Edit(int from, int to, int start, int end, int length) {
    static Edit between(int from, String before, int to, String after) {
      int shorter = Math.min(before.length(), after.length());
      int prefix = 0;
      while (prefix < shorter && before.charAt(prefix) == after.charAt(prefix)) prefix++;
      int suffix = 0;
      while (suffix < shorter - prefix
          && before.charAt(before.length() - 1 - suffix)
              == after.charAt(after.length() - 1 - suffix)) suffix++;
      return new Edit(from, to, prefix, before.length() - suffix, after.length() - suffix - prefix);
    }
  }

  private record DiagnosticLists(List<Diagnostic> findings, List<Diagnostic> outcomes) {}

  private volatile DiagnosticLists diagnostics = new DiagnosticLists(List.of(), List.of());
  private final List<String> errors = new ArrayList<>();
  private volatile Process process;
  private volatile SiteWatcher watcher;
  private volatile State state = State.RELOADING;
  private volatile Exit exit;
  private volatile LanguageContext context;
  private volatile LanguageContext reselect;
  private volatile List<String> namespaces = List.of();
  private volatile Status status;
  private volatile Notice compileNotice;
  private volatile Notice workerNotice;
  private volatile String startupNotice;
  private volatile boolean slowStart;
  private volatile Throwable savedInputFailure;
  private long contextRequest;
  private boolean retryingSavedInputs;

  /// One reported stop. The same report remains current until it is cleared or replaced. The retry
  /// flag describes the report. Availability also depends on the running service.
  public record Notice(String headline, String details, boolean retry, String reason) {}

  /// Keeps transport diagnostics separate from the explanation that belongs in the interface.
  public static final class RequestFailure extends IOException {
    private final String detail;

    RequestFailure(String headline, String detail) {
      super(headline);
      this.detail = detail;
    }

    public String details() {
      return detail;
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
          "ae/resync", (params, epoch) -> resync(params),
          "ae/status", this::statusMessage,
          "ae/compile/stopped", (params, epoch) -> compileStopped(params),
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

  private record Doc(String text, int version) {}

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
    this(argv, cwd, environment, inherited, Clock.systemUTC(), ProcessBuilder::start, null, timer);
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
        argv, cwd, environment, inherited, clock, starter, launchDeadline, EngineTimer.wallClock());
  }

  private LiveLanguageServer(
      List<String> argv,
      Path cwd,
      Map<String, String> environment,
      LanguageContext inherited,
      Clock clock,
      ProcessStarter starter,
      LaunchDeadline launchDeadline,
      EngineTimer timer) {
    this.timer = timer;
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
    this.reselect = inherited == null || inherited.empty() ? null : inherited;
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
  public Optional<LanguageContext> context() {
    return Optional.ofNullable(context);
  }

  @Override
  public boolean checkedWithChosenInputs() {
    var latest = status;
    var chosen = context;
    return latest == null || chosen == null || latest.context() == chosen.generation();
  }

  @Override
  public Optional<LanguageContext> chosenContext() {
    var accepted = context;
    return Optional.ofNullable(accepted != null ? accepted : reselect);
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
  public Optional<Throwable> savedInputFailure() {
    return Optional.ofNullable(savedInputFailure);
  }

  @Override
  public synchronized boolean selectingSavedInputs() {
    return retryingSavedInputs;
  }

  synchronized boolean canRetrySavedInputs() {
    return initialized
        && !closed
        && reselect != null
        && savedInputFailure != null
        && !retryingSavedInputs;
  }

  synchronized void retrySavedInputs() {
    if (canRetrySavedInputs()) selectAgain(generation);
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
    if (previous != null) retire(previous, initialized);
    releaseWatcher();
    process = null;
    state = State.RELOADING;
    initialized = false;
    var next = new Transport(++generation);
    transport = next;
    var earlier = enter(next);
    inherited.addAll(findings.keySet());
    elementView = elementView.asStale();
    cachedCells.clear();
    if (context != null) reselect = keptOver(context, reselect);
    context = null;
    status = null;
    compileNotice = null;
    workerNotice = null;
    startupNotice = null;
    slowStart = false;
    savedInputFailure = null;
    retryingSavedInputs = false;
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
      finishTransport(target);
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

  private void retire(Transport target, boolean polite) {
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
      finishTransport(target);
      if (p != null) kill(p);
      return;
    }
    target.outbox.removeIf(out -> true);
    failPending(target);
    sendRequest(target, "shutdown", null, null)
        .thenRun(() -> {
          // Seen while ae serve is still their parent, so a process it leaves behind on exit,
          // such as one still writing scene tiles, is killed when it exits.
          ChildProcesses.shared().remember(p);
          byte[] exit = encode(notification("exit", null));
          enqueue(
              target,
              null,
              false,
              new Out(true, () -> exit, () -> true, () -> {}, target.exitWritten));
        });
    timer.schedule(
        () ->
            Thread.ofVirtual()
                .start(() -> {
                  if (!target.terminal) {
                    if (!target.exitWritten.isDone() || !ChildProcesses.shared().exiting()) kill(p);
                    finishTransport(target);
                  }
                }),
        Duration.ofSeconds(2));
  }

  private void failPending(Transport target) {
    if (target.pending.isEmpty()) return;
    target.pending.forEach((id, future) -> {
      if (target.pending.remove(id, future))
        Thread.ofVirtual()
            .start(() -> {
              // Waits out whoever holds the lock, so the state and generation that end
              // this transport, and any replacement for it, are in place before a caller
              // hears that its request failed. A caller that then sees the old generation
              // as ready would keep the dead engine's worker session ids.
              synchronized (this) {
              }
              future.completeExceptionally(
                  new RequestFailure(
                      "The engine disconnected before it could finish.",
                      "Language server disconnected"));
            });
    });
  }

  private void finishTransport(Transport target) {
    target.terminal = true;
    target.cancelDeadline.run();
    target.startup.close();
    target.outbox.removeIf(out -> true);
    target.writer.shutdown();
    failPending(target);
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
                retire(target, initialized && target == transport);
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
    Thread.ofVirtual().start(() -> watchSite(p, epoch));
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
        if (reselect != null) selectAgain(target.epoch);
        docs.forEach((file, doc) -> sendOpen(file, doc));
        state = State.READY;
      }
      StudioDiagnostics.record("engine ready generation=" + target.epoch + " pid=" + p.pid());
      changed();
      refreshForDesignCheck();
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
      finishTransport(target);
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

  private void watchSite(Process p, long epoch) {
    try {
      var active =
          new SiteWatcher(
              site,
              reported -> watchedSiteChanges(reported, epoch),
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

  private void watchedSiteChanges(List<Map<String, Object>> reported, long epoch) {
    if (epoch != generation || !initialized || closed) return;
    if (reported.isEmpty()) {
      watchedFilesChanged();
      return;
    }
    // Studio's own save arrives from the watcher later; the engine was told at save.
    var changes = reported.stream().filter(change -> !ownWrite(change)).toList();
    if (changes.isEmpty()) return;
    boolean sourceChanged = changes.stream().anyMatch(this::designSourceEvent);
    if (sourceChanged) designSourceRevision.incrementAndGet();
    reportWatchedChanges(changes);
    if (sourceChanged) sourceListeners.forEach(Runnable::run);
  }

  private void stderr(Process p, long epoch) {
    try (var in =
        new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
      int c;
      var line = new StringBuilder();
      while ((c = in.read()) != -1) {
        if (c == '\n') {
          synchronized (errors) {
            if (epoch != generation) return;
            if (errors.size() == 100) errors.removeFirst();
            errors.add(line.toString());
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
      var f = target.pending.remove(n.longValue());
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

  private void resync(Map<String, Object> ignored) {
    synchronized (this) {
      docs.replaceAll((path, doc) -> {
        var next = new Doc(doc.text(), Math.addExact(doc.version(), 1));
        sendChange(path, next);
        return next;
      });
    }
    refreshForDesignCheck();
  }

  /// A compile published, so a stop it reported is over and the status says what it found.
  private void statusMessage(Map<String, Object> params, long epoch) {
    var checks = new LinkedHashMap<String, String>();
    for (Object item : arr(params.get("checks"))) {
      var check = obj(item);
      checks.put(String.valueOf(check.get("name")), String.valueOf(check.get("state")));
    }
    var counts = params.get("counts") instanceof Map<?, ?> map ? map : Map.of();
    var pending = counts.get("pendingSolves");
    status =
        new Status(
            integer(params.get("compile")),
            integer(params.get("context")),
            checks,
            pending instanceof Number n && n.longValue() >= 0 && n.longValue() <= Integer.MAX_VALUE
                ? java.util.OptionalInt.of(n.intValue())
                : java.util.OptionalInt.empty());
    compileNotice = null;
    synchronized (this) {
      // A status follows all of its compile's diagnostics, so a file this process has
      // not published by its first status is one its compile found nothing in. Until then the
      // earlier process's findings stay as they were, so none is shown as current that this
      // process has yet to check, nor dropped before it says so.
      if (epoch == generation && !inherited.isEmpty() && fullWord(params)) {
        for (var path : inherited) {
          findings.remove(path);
          findingsSources.remove(path);
        }
        // A file closed before the restart, which this process's first check did not mention, is
        // one it found nothing in.
        for (var closed : List.copyOf(closing.keySet()))
          if (inherited.contains(SitePath.slashed(closed))) {
            closing.remove(closed);
            edits.remove(closed);
          }
        inherited.clear();
        publishFindings();
      }
    }
    changed();
    // A compile can finish without changing any diagnostics. Its status is the publication
    // boundary, so fetch the newly bound elements even when no diagnostics notification arrives.
    refreshElements();
  }

  /// Whether a status of this process is of a compile of the text Studio holds, with the stored
  /// files it chose again: only then is its silence on a file its word that the file is clean. A
  /// first compile can run before the files are chosen again or on text Studio has since changed,
  /// and its silence then says nothing of the files as they are.
  private boolean fullWord(Map<String, Object> params) {
    if (!(params.get("versions") instanceof Map<?, ?> given)) return false;
    var versions = new LinkedHashMap<String, Integer>();
    for (var entry : given.entrySet())
      if (entry.getValue() instanceof Number n)
        versions.put(String.valueOf(entry.getKey()), n.intValue());
      else return false;
    if (!versions.equals(fileVersions())) return false;
    var chosen = context;
    if (chosen != null)
      return integer(params.get("context")) == chosen.generation() && choosesEverySaved(chosen);
    // Files still to be chosen again: this compile ran with none.
    return reselect == null;
  }

  /// A compile can replace inherited findings only after each saved input is chosen again.
  private boolean choosesEverySaved(LanguageContext chosen) {
    return unchosen(chosen) == null;
  }

  private SavedInput unchosen(LanguageContext chosen) {
    var saved = reselect;
    if (saved == null) return null;
    if (saved.snapshot() != null && chosen.snapshot() == null) return SavedInput.SNAPSHOT;
    if (saved.registry() != null && chosen.registry() == null) return SavedInput.BLOCK_LIST;
    return null;
  }

  @Override
  public Optional<SavedInput> unchosenSavedInput() {
    var chosen = context;
    return chosen == null ? Optional.empty() : Optional.ofNullable(unchosen(chosen));
  }

  /// Carry both accepted inputs and choices still pending into the next process. An input
  /// explicitly cleared has already been removed from the pending choices.
  private static LanguageContext keptOver(LanguageContext accepted, LanguageContext waiting) {
    var kept =
        new LanguageContext(
            accepted.generation(),
            accepted.snapshot() != null || waiting == null
                ? accepted.snapshot()
                : waiting.snapshot(),
            accepted.registry() != null || waiting == null
                ? accepted.registry()
                : waiting.registry());
    return kept.empty() ? null : kept;
  }

  /// An explicit clear removes that input from the pending choices, so future checks can publish.
  private static LanguageContext withoutCleared(
      LanguageContext saved, LanguageContext.Change snapshot, LanguageContext.Change registry) {
    if (saved == null) return null;
    var kept =
        new LanguageContext(
            saved.generation(),
            LanguageContext.Change.CLEAR.equals(snapshot) ? null : saved.snapshot(),
            LanguageContext.Change.CLEAR.equals(registry) ? null : saved.registry());
    return kept.empty() ? null : kept;
  }

  @Override
  public java.util.OptionalInt pendingSolveCount() {
    var current = status;
    return current == null ? java.util.OptionalInt.empty() : current.pendingSolves();
  }

  /// A compile that ended early leaves the retained elements stale until a later one publishes.
  private void compileStopped(Map<String, Object> params) {
    var reason = params.get("reason");
    reportCompileStop(reason, "ae/compile/stopped\n" + Json.encode(params));
  }

  private void workerStopped(Map<String, Object> params, long epoch) {
    var reason = params.get("reason");
    if (!"cancel_timeout".equals(reason)) {
      workerNotice =
          new Notice(
              ServeRefusal.workerStopped(reason),
              "ae/worker/stopped\n" + Json.encode(params),
              false,
              null);
      changed();
    }
    publish("ae/worker/stopped", params, epoch);
  }

  private void reportCompileStop(Object reason, String details) {
    synchronized (this) {
      markStale();
      if (state == State.READY) state = State.PAUSED;
    }
    // ae/compile/stopped carries no identity of the inputs it was compiling. One that arrives late,
    // for the inputs chosen before the current ones, cannot be told from one for the current
    // inputs, so it sets this notice again after a change of inputs cleared it. The notice then
    // stays until the next status clears it.
    compileNotice =
        new Notice(
            ServeRefusal.compileStopped(reason, null),
            details,
            "exited".equals(reason),
            reason instanceof String named ? named : null);
    changed();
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
  private void selectAgain(long epoch) {
    retryingSavedInputs = true;
    var changes = reselect.reselect();
    var result = setContext(changes.get(0), changes.get(1));
    long request = contextRequest;
    result.whenComplete((accepted, failure) -> {
      synchronized (this) {
        if (epoch != generation || closed) return;
        retryingSavedInputs = false;
        if (request != contextRequest) return;
        savedInputFailure = failure;
      }
      changed();
    });
    changed();
  }

  @Override
  public synchronized CompletableFuture<LanguageContext> setContext(
      LanguageContext.Change snapshot, LanguageContext.Change registry) {
    if (!initialized || closed)
      return CompletableFuture.failedFuture(
          new RequestFailure(
              "The engine isn’t ready to use the selected files.", "Server not ready"));
    long epoch = generation;
    long request = ++contextRequest;
    return sendRequest("ae/setContext", LanguageContext.params(snapshot, registry))
        .thenApply(value -> {
          var accepted = LanguageContext.parse(value);
          synchronized (this) {
            if (epoch != generation || closed)
              throw new CompletionException(
                  new RequestFailure(
                      "The engine restarted before it could use the selected files.",
                      "Engine restarted"));
            context = accepted;
            reselect = withoutCleared(reselect, snapshot, registry);
            if (request == contextRequest) savedInputFailure = null;
            // A stop reported before now was of a check of other inputs. The check started
            // below reports its own if it stops too.
            compileNotice = null;
            markStale();
            // The check starts before anyone hears of the new inputs, so no listener sees them
            // beside the old compile's findings with nothing checking.
            refreshForDesignCheck();
          }
          changed();
          return accepted;
        });
  }

  private record DiagnosticPublication(Path file, Object version, Doc source, Doc compiled) {
    String path() {
      return SitePath.slashed(file);
    }

    boolean matchesCompiledVersion() {
      return compiled != null
          && version instanceof Number number
          && number.intValue() == compiled.version();
    }
  }

  private void diagnosticsMessage(Map<String, Object> params, long epoch) {
    var target = transport;
    try {
      var document = URI.create((String) params.get("uri"));
      var file = path(Path.of(document).toAbsolutePath());
      var raw = params.get("diagnostics");
      var publication = diagnosticPublication(file, params.get("version"), raw, epoch);
      if (publication == null) return;
      var entries = arr(raw);
      var repairText =
          entries.stream().anyMatch(RepairLocation::advertised) ? repairText(publication) : null;
      var path = publication.path();
      var list = new ArrayList<Diagnostic>();
      for (Object item : entries)
        list.add(parseDiagnostic(path, publication.source(), document, repairText, obj(item)));
      if (!publishDiagnostics(target, epoch, publication, list)) return;
      changed();
      refreshElements();
    } catch (RuntimeException malformed) {
      fail("Invalid diagnostic: " + malformed.getMessage());
    }
  }

  private synchronized DiagnosticPublication diagnosticPublication(
      Path file, Object version, Object diagnostics, long epoch) {
    if (epoch != generation) return null;
    var source = docs.get(file);
    // A versioned publication can still describe the last text of a file just closed.
    var compiled = source != null || version == null ? source : closing.get(file);
    var publication = new DiagnosticPublication(file, version, source, compiled);
    if (acceptsDiagnosticVersion(publication, diagnostics)) return publication;
    // Even a dropped list means this process now owes an empty list when the file comes clean.
    // Its first status cannot use silence to clear the earlier process's findings for this file.
    inherited.remove(publication.path());
    return null;
  }

  private static boolean acceptsDiagnosticVersion(
      DiagnosticPublication publication, Object diagnostics) {
    var compiled = publication.compiled();
    var version = publication.version();
    if (compiled == null) return version == null;
    if (!(version instanceof Number number) || number.intValue() > compiled.version()) return false;
    // A late empty list still clears the previous findings. The engine only sends that list once.
    return number.intValue() == compiled.version() || arr(diagnostics).isEmpty();
  }

  private String repairText(DiagnosticPublication publication) {
    if (publication.source() != null) return editorRepairText(publication.source().text());
    // A late publication of a closed overlay does not say what is in the saved file.
    return publication.version() == null ? readRepairText(site, publication.file()) : null;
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
      String path, Doc source, URI document, String repairText, Map<String, Object> d) {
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
      Doc source, Map<String, Object> data, Diagnostic.SourceRange range) {
    if (source == null || !"unsupported_choice".equals(data.get("cause"))) return null;
    var text = source.text();
    int from = Diagnostic.sourceOffset(text, range.line(), range.start(), range.end());
    int length = range.end() - range.start();
    // The held value is the bare word the finding marks.
    if (from < 0 || length < 1) return null;
    return new Diagnostic.ChoiceSource(text.substring(from, from + length), source.version());
  }

  private synchronized boolean publishDiagnostics(
      Transport target, long epoch, DiagnosticPublication publication, List<Diagnostic> list) {
    var file = publication.file();
    var source = publication.source();
    var version = publication.version();
    var compiled = publication.compiled();
    // Parsing runs outside this lock. A document opened, edited or closed meanwhile can make
    // these positions invalid even when the engine generation still matches.
    if (target != transport
        || epoch != generation
        || target.terminal
        || docs.get(file) != source
        || source == null && version != null && closing.get(file) != compiled) return false;
    var path = publication.path();
    findings.put(path, List.copyOf(list));
    inherited.remove(path);
    boolean current = publication.matchesCompiledVersion();
    if (current) findingsSources.put(path, new FindingsSource(file, compiled));
    else findingsSources.remove(path);
    // A closed file now has findings for either its last open text or its saved text.
    if (source == null && (current || version == null) && closing.remove(file) != null)
      edits.remove(file);
    publishFindings();
    return true;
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
    // The results of one check can trigger several element reads as diagnostics and status arrive.
    designCheckSequence.incrementAndGet();
    refreshElements();
  }

  private void refreshElements() {
    final RefreshStamp stamp;
    final boolean beganChecking;
    final CompletableFuture<Object> query;
    synchronized (this) {
      if (!initialized || closed) return;
      boolean wasChecking = checkingDesign();
      stamp = new RefreshStamp(generation, refreshSequence.incrementAndGet(), fileVersions());
      beganChecking = !wasChecking && checkingDesign();
      // The outbox replaces unsent queries in enqueue order. Taking the stamp and enqueueing
      // together prevents an older refresh from replacing the only one that can publish.
      query = sendRequest("ae/elements", null, REFRESH);
    }
    query.whenComplete((result, failure) -> completeRefresh(stamp, result, failure));
    if (beganChecking && checkingDesign()) changed();
  }

  private void completeRefresh(RefreshStamp stamp, Object result, Throwable failure) {
    try {
      if (failure != null) {
        if (failure instanceof ServeRefusal refusal
            && refusal.compileStopped()
            && stamp.generation() == generation
            && stamp.sequence() == refreshSequence.get()) {
          // A blocked input is refused without compiling again, so only the reply reports why
          // the retained elements stay stale.
          reportCompileStop(refusal.data().get("reason"), refusal.details());
        }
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
      boolean wasWaiting = checkingDesign();
      settledRefresh.accumulateAndGet(stamp.sequence(), Math::max);
      if (wasWaiting && !checkingDesign()) changed();
    }
  }

  private boolean currentRefresh(RefreshStamp stamp) {
    return stamp.generation() == generation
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
    if (docs.containsKey(p)) throw new IllegalStateException("Already open");
    // Versions start again at 1, so a late check of the closed text would pass for this one's.
    closing.remove(p);
    edits.remove(p);
    var d = new Doc(text, 1);
    docs.put(p, d);
    markStale();
    if (initialized) sendOpen(p, d);
    refreshForDesignCheck();
  }

  @Override
  public synchronized void changeDocument(Path file, String text) {
    Path p = path(file);
    var old = Objects.requireNonNull(docs.get(p), "Document not open");
    if (!old.text().equals(text)) designSourceRevision.incrementAndGet();
    // The version is counted here for every change, though a burst sends only the newest, so a
    // version the process sees only ever goes up, including across a restart.
    var d = new Doc(text, Math.addExact(old.version(), 1));
    var history = edits.computeIfAbsent(p, ignored -> new java.util.ArrayDeque<>());
    history.addLast(Edit.between(old.version(), old.text(), d.version(), text));
    while (history.size() > KEPT_EDITS) history.removeFirst();
    docs.put(p, d);
    markStale();
    if (initialized) sendChange(p, d);
    var before = diagnostics;
    publishFindings();
    refreshForDesignCheck();
    if (diagnostics != before) changed();
  }

  /// Until the next compile, keep findings outside edited text and hold back those whose source
  /// text was overwritten. A fresh publication determines which findings still apply.
  private void publishFindings() {
    var current = new ArrayList<Diagnostic>();
    var outcomes = new ArrayList<Diagnostic>();
    boolean heldBack = false;
    for (var entry : findings.entrySet()) {
      var made = findingsSources.get(entry.getKey());
      var now = made == null ? null : docs.getOrDefault(made.file(), closing.get(made.file()));
      boolean edited = now != null && now.version() != made.doc().version();
      var touched =
          edited ? touched(edits.get(made.file()), made.doc().version(), now.version()) : null;
      for (var finding : entry.getValue()) {
        if (finding.outcome()) outcomes.add(finding);
        else if (!edited) current.add(finding);
        else if (touched != null
            ? !typedOver(finding, made.doc().text(), touched)
            : !typedOver(finding, made.doc().text(), now.text())) current.add(finding);
        else heldBack |= finding.error();
      }
    }
    var next = new DiagnosticLists(List.copyOf(current), List.copyOf(outcomes));
    if (!next.equals(diagnostics)) diagnostics = next;
    heldBackErrors = heldBack;
  }

  // Whether the last findings published left out an error whose place was typed over.
  private volatile boolean heldBackErrors;

  @Override
  public boolean holdingBackErrors() {
    return heldBackErrors;
  }

  /// Maps each edit to its own range in the original text. Unchanged text between edits stays
  /// outside those ranges. Returns null if the retained edits cannot connect the two versions.
  static List<int[]> touched(java.util.Collection<Edit> history, int from, int to) {
    if (history == null) return null;
    // The parts of the current text still as they were in `before`: start in the current text,
    // start in `before`, and length.
    var kept = new ArrayList<int[]>();
    var places = new ArrayList<int[]>();
    int version = from;
    boolean started = false;
    for (var edit : history) {
      if (edit.to() <= from) continue;
      if (edit.from() != version) return null;
      if (!started) {
        // The text of version `from` is whole until the first edit after it.
        kept.add(new int[] {0, 0, Integer.MAX_VALUE / 2});
        started = true;
      }
      int a = toBefore(kept, edit.start()), b = toBefore(kept, edit.end());
      places.add(new int[] {Math.min(a, b), Math.max(a, b)});
      int shift = edit.length() - (edit.end() - edit.start());
      var next = new ArrayList<int[]>();
      for (var part : kept) {
        int start = part[0], end = part[0] + part[2];
        if (start < edit.start()) {
          int length = Math.min(end, edit.start()) - start;
          if (length > 0) next.add(new int[] {start, part[1], length});
        }
        if (end > edit.end()) {
          int cut = Math.max(start, edit.end());
          next.add(new int[] {cut + shift, part[1] + (cut - start), end - cut});
        }
      }
      kept = next;
      version = edit.to();
      if (version == to) return places;
    }
    return version == to ? places : null;
  }

  /// Where a place of the current text was in the older text: itself where it is kept, or the start
  /// of the next part kept after text that was typed since.
  private static int toBefore(List<int[]> kept, int place) {
    for (var part : kept) {
      if (place >= part[0] && place <= part[0] + part[2]) return part[1] + (place - part[0]);
      if (part[0] > place) return part[1];
    }
    return kept.isEmpty() ? 0 : kept.getLast()[1] + kept.getLast()[2];
  }

  /// Whether the text a finding marks in `before`, or the place right beside it, is one `touched`
  /// names as changed.
  static boolean typedOver(Diagnostic finding, String before, List<int[]> touched) {
    if (!finding.positioned()) return false;
    int from = Diagnostic.sourceOffset(before, finding.line(), finding.start(), finding.end());
    if (from < 0) return false;
    int to = from + finding.end() - finding.start();
    for (var place : touched) if (from <= place[1] && to >= place[0]) return true;
    return false;
  }

  /// Whether the text a finding marks in `before`, or the place right beside it, changed on the way
  /// to `after`. A finding whose place is no longer in `before` is kept: nothing says it is gone.
  static boolean typedOver(Diagnostic finding, String before, String after) {
    if (!finding.positioned()) return false;
    int from = Diagnostic.sourceOffset(before, finding.line(), finding.start(), finding.end());
    if (from < 0) return false;
    int to = from + finding.end() - finding.start();
    int shorter = Math.min(before.length(), after.length());
    int prefix = 0;
    while (prefix < shorter && before.charAt(prefix) == after.charAt(prefix)) prefix++;
    int suffix = 0;
    while (suffix < shorter - prefix
        && before.charAt(before.length() - 1 - suffix) == after.charAt(after.length() - 1 - suffix))
      suffix++;
    // The part of `before` the edits replaced, which is empty where text was only inserted.
    int changedFrom = prefix, changedTo = before.length() - suffix;
    return from <= changedTo && to >= changedFrom;
  }

  @Override
  public void watchedFilesChanged() {
    reportWatchedChanges(
        List.of(
            Map.of("uri", uri(Path.of("ae.lock")), "type", 2),
            Map.of("uri", uri(Path.of("site.ae")), "type", 2)));
  }

  @Override
  public void watchedFileChanged(Path file, FileEvent event) {
    reportWatchedChanges(List.of(Map.of("uri", uri(path(file)), "type", event.wire)));
  }

  private boolean designSourceEvent(Map<String, Object> change) {
    var file = Path.of(URI.create((String) change.get("uri")));
    String name = file.getFileName().toString();
    if (!name.endsWith(".ae")) return name.equals("ae.lock") || name.endsWith(".jar");
    Doc open;
    synchronized (this) {
      open = docs.get(site.relativize(file));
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

  private void reportWatchedChanges(List<Map<String, Object>> changes) {
    if (!initialized || closed) return;
    markStale();
    notifyMessage("workspace/didChangeWatchedFiles", Map.of("changes", changes));
    refreshForDesignCheck();
  }

  @Override
  public synchronized void saveDocument(Path file, String savedText) {
    Path p = path(file);
    written.put(site.resolve(p).normalize(), sha256(savedText));
    markStale();
    if (initialized && docs.containsKey(p))
      queueDocument(
          p,
          false,
          () ->
              encode(
                  notification(
                      "textDocument/didSave", Map.of("textDocument", Map.of("uri", uri(p))))));
    refreshForDesignCheck();
  }

  /// Whether a watcher report is only Studio's own save arriving late: the file holds exactly the
  /// bytes Studio last wrote there. Any other content ends that record, so a later outside change,
  /// even back to the saved text, is reported.
  private boolean ownWrite(Map<String, Object> change) {
    if (Objects.equals(change.get("type"), FileEvent.DELETED.wire)) return false;
    var file = Path.of(URI.create((String) change.get("uri"))).toAbsolutePath().normalize();
    var saved = written.get(file);
    if (saved == null) return false;
    try {
      if (java.security.MessageDigest.isEqual(
          saved, sha256(java.nio.file.Files.readAllBytes(file)))) return true;
    } catch (IOException unreadable) {
      // Whatever is there now is not what Studio wrote.
    }
    written.remove(file, saved);
    return false;
  }

  private static byte[] sha256(String text) {
    return sha256(text.getBytes(StandardCharsets.UTF_8));
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (java.security.NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }

  @Override
  public synchronized void closeDocument(Path file) {
    Path p = path(file);
    markStale();
    var last = docs.remove(p);
    if (last != null) {
      // Its edits stay with its last text, so a finding typed over stays held back, not shown as
      // current, until the engine says what it makes of the file. A file with no findings of an
      // open version has none to hold.
      if (findingsSources.containsKey(SitePath.slashed(p))) closing.put(p, last);
      else edits.remove(p);
      if (initialized)
        queueDocument(
            p,
            false,
            () ->
                encode(
                    notification(
                        "textDocument/didClose", Map.of("textDocument", Map.of("uri", uri(p))))));
    }
    var before = diagnostics;
    publishFindings();
    refreshForDesignCheck();
    if (diagnostics != before) changed();
  }

  private void sendOpen(Path p, Doc d) {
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
  private void sendChange(Path p, Doc d) {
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
    if (!initialized || closed || state == State.RELOADING)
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
    var pending = target.pending;
    if (pending.size() >= MAX_PENDING
        || background
            && (pending.size() >= MAX_PENDING - RESERVED
                || target.background.size() >= MAX_BACKGROUND))
      return CompletableFuture.failedFuture(
          new RequestFailure("The engine is busy.", "Too many pending requests"));
    long id = ids.incrementAndGet();
    var f = new CompletableFuture<Object>();
    var activity =
        StudioDiagnostics.activity(
            method.matches("[a-zA-Z0-9_/$-]{1,80}") ? "rpc " + method : "rpc");
    f.whenComplete((value, failure) -> activity.close());
    pending.put(id, f);
    if (background) {
      target.background.add(id);
      f.whenComplete((value, failure) -> target.background.remove(id));
    }
    var msg = new LinkedHashMap<String, Object>();
    msg.put("jsonrpc", "2.0");
    msg.put("id", id);
    msg.put("method", method);
    if (params != null) msg.put("params", params);
    try {
      if (!send(
          target,
          msg,
          key,
          () -> pending.get(id) == f,
          () -> {
            if (pending.remove(id, f))
              f.completeExceptionally(new IOException("Superseded by a newer request"));
          })) {
        pending.remove(id, f);
        f.completeExceptionally(
            new RequestFailure(
                "Studio couldn’t reach the engine.", "Unable to send language server request"));
        return f;
      }
    } catch (RuntimeException e) {
      pending.remove(id, f);
      f.completeExceptionally(e);
      return f;
    }
    // Initialize waits for the live process or a user stop; retirement bounds shutdown.
    if (!method.equals("initialize") && !method.equals("shutdown"))
      armRequestTimeout(target, method, id, f);
    return f;
  }

  private void armRequestTimeout(
      Transport target, String method, long id, CompletableFuture<Object> f) {
    var pending = target.pending;
    final Runnable timeout;
    try {
      timeout =
          timer.schedule(
              () -> {
                if (pending.remove(id, f)) {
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
      pending.remove(id, f);
      f.completeExceptionally(e);
      return;
    }
    f.whenComplete((v, e) -> {
      timeout.run();
      if (f.isCancelled() && pending.remove(id, f))
        send(target, notification("$/cancelRequest", Map.of("id", id)), null, () -> true, () -> {});
    });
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
    return diagnostics.findings();
  }

  @Override
  public List<Diagnostic> outcomes() {
    return diagnostics.outcomes();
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
    var d = docs.get(path(p));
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
    var m = new LinkedHashMap<String, Integer>();
    docs.forEach((p, d) -> m.put(SitePath.slashed(p), d.version()));
    return Map.copyOf(m);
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
    retire(active, initialized);
    initialized = false;
    releaseWatcher();
    if (active.process == null) state = State.STOPPED;
    timer.shutdown();
  }
}
