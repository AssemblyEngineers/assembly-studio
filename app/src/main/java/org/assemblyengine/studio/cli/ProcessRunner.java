package org.assemblyengine.studio.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Future.State;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.jspecify.annotations.Nullable;

/**
 * Owns one invocation. Run on a background thread; cancellation may come from another thread.
 * Captures bytes available through the owned process exit, not later descendant output.
 */
public final class ProcessRunner {
  public enum Launch {
    NOT_LAUNCHED,
    LAUNCHED
  }

  public enum DirectTermination {
    NOT_APPLICABLE,
    EXIT_OBSERVED,
    UNKNOWN
  }

  public enum Descendants {
    NOT_APPLICABLE,
    NONE_OBSERVED,
    OBSERVED_EXITED,
    OBSERVED_ALIVE_OR_UNKNOWN
  }

  /**
   * Records what was known when the runner returned. Termination confirmation can settle ownership
   * later without changing this observation or establishing a command outcome.
   */
  public record Lifecycle(
      Launch launch,
      DirectTermination direct,
      Descendants descendants,
      boolean unobservedDescendantsPossible,
      Optional<CompletionStage<Void>> terminationConfirmation) {
    public Lifecycle {
      Objects.requireNonNull(launch);
      Objects.requireNonNull(direct);
      Objects.requireNonNull(descendants);
      Objects.requireNonNull(terminationConfirmation);
      boolean notLaunched = launch == Launch.NOT_LAUNCHED;
      if (notLaunched != (direct == DirectTermination.NOT_APPLICABLE)
          || notLaunched != (descendants == Descendants.NOT_APPLICABLE)
          || unobservedDescendantsPossible == notLaunched)
        throw new IllegalArgumentException("Inconsistent process result");
      if (terminationConfirmation.isPresent()
          && direct != DirectTermination.UNKNOWN
          && descendants != Descendants.OBSERVED_ALIVE_OR_UNKNOWN)
        throw new IllegalArgumentException("Termination is already established");
    }

    public Lifecycle(
        Launch launch,
        DirectTermination direct,
        Descendants descendants,
        boolean unobservedDescendantsPossible) {
      this(launch, direct, descendants, unobservedDescendantsPossible, Optional.empty());
    }

    public static Lifecycle notLaunched() {
      return new Lifecycle(
          Launch.NOT_LAUNCHED, DirectTermination.NOT_APPLICABLE, Descendants.NOT_APPLICABLE, false);
    }

    public static Lifecycle unknown() {
      return new Lifecycle(
          Launch.LAUNCHED, DirectTermination.UNKNOWN, Descendants.OBSERVED_ALIVE_OR_UNKNOWN, true);
    }

    /** Whether termination of the direct process or an observed descendant was unconfirmed. */
    public boolean releaseBlocked() {
      return direct == DirectTermination.UNKNOWN
          || descendants == Descendants.OBSERVED_ALIVE_OR_UNKNOWN;
    }

    /// Whether Studio has confirmed that the direct process and tracked descendants stopped.
    public boolean terminationConfirmed() {
      return !releaseBlocked()
          || terminationConfirmation.stream()
              .anyMatch(stage -> stage.toCompletableFuture().state() == State.SUCCESS);
    }
  }

  public sealed interface Result
      permits Completed,
          Nonzero,
          StartupFailure,
          IoFailure,
          LimitExceeded,
          InvalidUtf8,
          Cancelled,
          DrainTimeout,
          TooManyProcesses {
    Lifecycle lifecycle();
  }

  public record Completed(String stdout, String stderr, Lifecycle lifecycle) implements Result {
    public Completed {
      Objects.requireNonNull(lifecycle);
    }
  }

  public record Nonzero(int exitCode, String stdout, String stderr, Lifecycle lifecycle)
      implements Result {
    public Nonzero {
      Objects.requireNonNull(lifecycle);
    }
  }

  public record StartupFailure(IOException cause, Lifecycle lifecycle) implements Result {
    public StartupFailure {
      Objects.requireNonNull(lifecycle);
      if (lifecycle.launch() != Launch.NOT_LAUNCHED)
        throw new IllegalArgumentException("Already launched");
    }
  }

  public record IoFailure(Exception cause, Evidence evidence, Lifecycle lifecycle)
      implements Result {
    public IoFailure {
      Objects.requireNonNull(lifecycle);
    }
  }

  public record LimitExceeded(Evidence evidence, Lifecycle lifecycle) implements Result {
    public LimitExceeded {
      Objects.requireNonNull(lifecycle);
    }
  }

  public record InvalidUtf8(CharacterCodingException cause, Evidence evidence, Lifecycle lifecycle)
      implements Result {
    public InvalidUtf8 {
      Objects.requireNonNull(lifecycle);
    }
  }

  public record Cancelled(Evidence evidence, Lifecycle lifecycle) implements Result {
    public Cancelled {
      Objects.requireNonNull(lifecycle);
    }
  }

  public record DrainTimeout(Evidence evidence, Lifecycle lifecycle) implements Result {
    public DrainTimeout {
      Objects.requireNonNull(lifecycle);
    }
  }

  /// Studio stopped the command because it started more than `limit` processes. Its exit code is
  /// the signal Studio sent, so it is kept only as evidence; the lifecycle says whether anything
  /// may still be running.
  public record TooManyProcesses(int limit, Evidence evidence, Lifecycle lifecycle)
      implements Result {
    public TooManyProcesses {
      Objects.requireNonNull(evidence);
      Objects.requireNonNull(lifecycle);
    }
  }

  /** Bounded raw bytes retain even invalid UTF-8 for diagnosis. */
  public record Evidence(OptionalInt exitCode, byte[] stdout, byte[] stderr) {
    public Evidence {
      stdout = stdout.clone();
      stderr = stderr.clone();
    }

    @Override
    public byte[] stdout() {
      return stdout.clone();
    }

    @Override
    public byte[] stderr() {
      return stderr.clone();
    }
  }

  private record Capture(@Nullable IOException error, boolean exceeded) {}

  private record CapturedStreams(Capture out, Capture err) {}

  static final int DESCENDANT_LIMIT = 256;

  /// The limit for a command whose events grow with the design, since each element can add a
  /// finding. Studio stops a command that passes it. A higher limit would not help yet: the list of
  /// finished runs counts an output several times and drops a run that is too long for it, so the
  /// command would succeed and its result would never be shown.
  static final int EVENTS_LIMIT = 4 * 1024 * 1024;

  private static final long EXIT_POLL_MILLIS = 25;
  private static final long DRAIN_SECONDS = 2;
  private static final long CLEANUP_SECONDS = 3;
  private final int limit;
  private final Bytes stdout = new Bytes();
  private final Bytes stderr = new Bytes();
  private @Nullable Process process;
  private @Nullable IOException unstartable;
  private ChildProcesses.@Nullable CommandTracking tracking;
  private boolean cancelled;
  private boolean started;
  private volatile boolean directObservationFailed;
  private boolean readerStop;
  private boolean tooManyProcesses;
  private final Launcher launcher;
  private final Decoder decoder;
  private final long cleanupNanos;
  private final ChildProcesses children;

  @FunctionalInterface
  interface Launcher {
    Process start(ProcessBuilder builder) throws IOException;
  }

  @FunctionalInterface
  interface Decoder {
    String decode(byte[] bytes) throws CharacterCodingException;
  }

  public ProcessRunner(int limit) {
    this(
        limit,
        ProcessBuilder::start,
        TimeUnit.SECONDS.toNanos(CLEANUP_SECONDS),
        ChildProcesses.shared());
  }

  /// Test seam with a private registry, so a fake process that never exits cannot linger in the
  /// shared one and make every later quit wait on it.
  ProcessRunner(int limit, Launcher launcher, long cleanupNanos) {
    this(limit, launcher, cleanupNanos, new ChildProcesses(ChildProcesses.Waits.DEFAULT));
  }

  ProcessRunner(int limit, Launcher launcher, long cleanupNanos, ChildProcesses children) {
    this(limit, launcher, cleanupNanos, children, ProcessRunner::decode);
  }

  /// Test seam that can also make the decoding of the output fail.
  ProcessRunner(
      int limit, Launcher launcher, long cleanupNanos, ChildProcesses children, Decoder decoder) {
    if (limit < 1 || cleanupNanos < 1)
      throw new IllegalArgumentException("limits must be positive");
    this.limit = limit;
    this.launcher = Objects.requireNonNull(launcher);
    this.decoder = Objects.requireNonNull(decoder);
    this.cleanupNanos = cleanupNanos;
    this.children = Objects.requireNonNull(children);
  }

  /** Requests termination; completion is reported only by the result of run. */
  public void cancel() {
    synchronized (this) {
      cancelled = true;
    }
    terminate();
  }

  private synchronized void observeDescendants() {
    if (tracking != null && tracking.refreshDescendants()) {
      readerStop = true;
      tooManyProcesses = true;
    }
  }

  private void terminate() {
    ChildProcesses.@Nullable CommandTracking current;
    synchronized (this) {
      observeDescendants();
      current = tracking;
    }
    if (current != null) current.killDescendantsFirst();
  }

  private synchronized Lifecycle lifecycle(boolean includeConfirmation) {
    if (process == null) return Lifecycle.notLaunched();
    var tracked = Objects.requireNonNull(tracking);
    var tree = tracked.liveness();
    boolean directUnknown = directObservationFailed || tree.directUnknown();
    boolean descendantUnknown = tree.descendantsUnknown();
    boolean canConfirm =
        includeConfirmation
            && !directUnknown
            && !descendantUnknown
            && (tree.directAlive() || tree.descendantsAlive());
    return new Lifecycle(
        Launch.LAUNCHED,
        tree.directAlive() || directUnknown
            ? DirectTermination.UNKNOWN
            : DirectTermination.EXIT_OBSERVED,
        tree.descendantsAlive() || descendantUnknown
            ? Descendants.OBSERVED_ALIVE_OR_UNKNOWN
            : tree.trackedDescendants() ? Descendants.OBSERVED_EXITED : Descendants.NONE_OBSERVED,
        true,
        canConfirm ? Optional.of(tracked.termination()) : Optional.empty());
  }

  /** Runs once, draining both streams concurrently with a separate byte limit for each. */
  public Result run(Invocation invocation) {
    return run(invocation, null);
  }

  /**
   * As {@link #run(Invocation)}, and hands each chunk of standard output to the tap as it is read,
   * on the drain thread. The tap must not block or throw, and sees only bytes kept within the
   * limit, so what it has seen is a prefix of the captured stdout.
   */
  Result run(Invocation invocation, @Nullable Consumer<byte[]> stdoutTap) {
    return run(invocation, stdoutTap, null, null, null);
  }

  /// Sends a complete request and EOF while both output pipes drain. A command that exits before
  /// consuming its input cannot authorize a write.
  Result runWithInput(Invocation invocation, byte[] input) {
    return runWithInput(invocation, input, null);
  }

  /// Only the read-only check for an inspected assembly can run on the new layout.
  Result runWithInput(Invocation invocation, byte[] input, @Nullable WorldFormat world) {
    return run(invocation, null, Objects.requireNonNull(input), world, null);
  }

  private record Inspection(
      @Nullable Map<String, String> environment,
      WorldConversion.@Nullable Command conversion,
      WorldInspection.@Nullable World world,
      boolean probe) {
    boolean canInspect(Path root) throws IOException {
      return probe ? WorldInspect.empty(root) : WorldInspect.isRoot(root);
    }
  }

  /// Construct the entire argument list here so the read permission cannot carry over to another
  /// invocation.
  Result inspect(
      Path executable, Path root, @Nullable Map<String, String> environment, boolean probe) {
    var invocation = new Invocation(executable, root, List.of("world", "inspect", "--json"));
    return run(invocation, null, null, null, new Inspection(environment, null, null, probe));
  }

  /// Only a confirmed creation can use the empty-folder permission for a write.
  Result create(WorldCreate command) {
    var invocation = command.invocation();
    return run(invocation, null, null, null, new Inspection(Engine.ENVIRONMENT, null, null, true));
  }

  /// Only a reviewed conversion can supply the command. Ordinary invocations still require the
  /// original layout, including when their arguments resemble a conversion.
  Result conversion(WorldConversion.Command command) {
    var invocation = command.invocation();
    return run(
        invocation,
        null,
        null,
        null,
        new Inspection(command.engine().environment(), command, null, false));
  }

  /// Permission to compile one inspected assembly cannot authorize another local command.
  Result plan(Invocation invocation, WorldInspection.World world) {
    var engine = invocation.engine();
    if (engine == null || !PlanGeneration.matches(invocation, world.format(), 8))
      return CommandLog.note(
          invocation,
          new StartupFailure(
              new IOException("Expected a scoped plan command."), Lifecycle.notLaunched()));
    return scoped(invocation, world, null);
  }

  /// Called only by the fixed command adapters, after validating their full arguments and the
  /// current world's identity. A plain invocation, even one carrying a world, grants no permission.
  Result scoped(
      Invocation invocation, WorldInspection.World world, @Nullable Consumer<byte[]> output) {
    var engine = invocation.engine();
    if (engine == null || !world.format().root().equals(invocation.directory()))
      return CommandLog.note(
          invocation,
          new StartupFailure(
              new IOException("World command scope mismatch."), Lifecycle.notLaunched()));
    return run(
        invocation, output, null, null, new Inspection(engine.environment(), null, world, false));
  }

  private static void verifyLayout(
      Invocation invocation, @Nullable WorldFormat world, @Nullable Inspection inspection)
      throws IOException {
    var root = invocation.directory();
    if (inspection != null) {
      if (inspection.conversion() != null) {
        inspection.conversion().checkRoot();
      } else if (inspection.world() != null) {
        verifyWorld(invocation, inspection.world());
      } else if (!inspection.canInspect(root))
        throw new IOException("The world folder changed: " + root);
      return;
    }
    var arguments = invocation.arguments();
    if (world == null) {
      // A displayed invocation is data. It must never grant the reviewed command's permission.
      var words = arguments.stream().filter(arg -> !arg.startsWith("-")).limit(2).toList();
      if (words.size() == 2
          && words.getFirst().equals("world")
          && List.of("create", "convert", "undo-conversion", "recover", "settle")
              .contains(words.getLast()))
        throw new IOException("Review the world command before running it.");
      NewerWorld.requireOlderForm(root);
      return;
    }
    if (invocation.engine() == null
        || arguments.size() < 2
        || !arguments.subList(0, 2).equals(List.of("--json", "check-solve")))
      throw new NewerWorld.Refused();
    new SiteWriteLock(root, world).checkLayout();
  }

  private static void verifyWorld(Invocation invocation, WorldInspection.World world)
      throws IOException {
    var arguments = invocation.arguments();
    var command = arguments.size() > 1 ? arguments.get(1) : "";
    if (world.pending() != null && !command.equals("check") && !command.equals("world"))
      throw new IOException("Settle the world before continuing.");
    world.checkCurrent();
    new SiteWriteLock(invocation.directory(), world.format()).checkLayout();
    if (command.equals("solve")) world.checkSolveLayout();
  }

  private Result run(
      Invocation invocation,
      @Nullable Consumer<byte[]> stdoutTap,
      byte @Nullable [] input,
      @Nullable WorldFormat world,
      @Nullable Inspection inspection) {
    var result = execute(invocation, stdoutTap, input, world, inspection);
    var refused = unstartable;
    // Only the system's refusal to start the process is known to hold no more than the program, the
    // folder and the reason.
    var why =
        refused != null && result instanceof StartupFailure failure && failure.cause() == refused
            ? refused.getMessage()
            : null;
    return CommandLog.note(invocation, result, why);
  }

  private Result execute(
      Invocation invocation,
      @Nullable Consumer<byte[]> stdoutTap,
      byte @Nullable [] input,
      @Nullable WorldFormat world,
      @Nullable Inspection inspection) {
    if (!claimRun()) return new Cancelled(evidence(OptionalInt.empty()), Lifecycle.notLaunched());
    var engine = invocation.engine();
    IOException setupFailure;
    // Registration precedes cancellation. A request writer must never block closing the runner.
    synchronized (this) {
      if (cancelled) return new Cancelled(evidence(OptionalInt.empty()), Lifecycle.notLaunched());
      // A command run in a converted world could write the old files back.
      try {
        verifyLayout(invocation, world, inspection);
        var environment = engine == null ? null : engine.environment();
        startProcess(invocation, inspection == null ? environment : inspection.environment());
      } catch (IOException e) {
        return new StartupFailure(e, Lifecycle.notLaunched());
      }
      setupFailure = input == null ? closeStdin() : null;
    }
    var threads =
        Executors.newFixedThreadPool(
            input == null ? 2 : 3,
            task -> {
              var thread = new Thread(task, "studio-process-drain");
              thread.setDaemon(true);
              return thread;
            });
    var launched = process();
    Future<Capture> out = threads.submit(() -> read(launched.getInputStream(), stdout, stdoutTap));
    Future<Capture> err = threads.submit(() -> read(launched.getErrorStream(), stderr, null));
    var writer = input == null ? null : threads.<@Nullable IOException>submit(() -> send(input));
    var wait = new ProcessWait(input != null);
    try {
      var result = observeProcess(setupFailure, out, err, wait);
      if (writer != null && (result instanceof Completed || result instanceof Nonzero))
        return afterInput(writer, result, wait);
      return result;
    } finally {
      if (writer != null) writer.cancel(true);
      out.cancel(true);
      err.cancel(true);
      threads.shutdownNow();
      wait.restoreInterrupt();
    }
  }

  private @Nullable IOException send(byte[] input) {
    try (var stream = process().getOutputStream()) {
      stream.write(input);
      return null;
    } catch (IOException failure) {
      terminate();
      return failure;
    }
  }

  private Result afterInput(Future<@Nullable IOException> writer, Result result, ProcessWait wait) {
    try {
      var failure = writer.get(DRAIN_SECONDS, TimeUnit.SECONDS);
      if (failure == null) return result;
      return new IoFailure(failure, evidence(observedExit()), result.lifecycle());
    } catch (InterruptedException e) {
      wait.cancelOnInterrupt();
      return new Cancelled(evidence(observedExit()), result.lifecycle());
    } catch (ExecutionException | TimeoutException e) {
      return new IoFailure(e, evidence(observedExit()), result.lifecycle());
    }
  }

  private synchronized boolean claimRun() {
    if (started) throw new IllegalStateException("runner already used");
    started = true;
    return !cancelled;
  }

  private void startProcess(Invocation invocation, @Nullable Map<String, String> environment)
      throws IOException {
    var command = new ArrayList<String>();
    command.add(invocation.executable().toString());
    command.addAll(invocation.arguments());
    var builder = new ProcessBuilder(command).directory(invocation.directory().toFile());
    if (environment != null) {
      builder.environment().clear();
      builder.environment().putAll(environment);
    }
    try {
      process = launcher.start(builder);
    } catch (IOException e) {
      unstartable = e;
      throw e;
    }
    tracking =
        children.trackCommand(
            String.valueOf(invocation.executable().getFileName()), process, DESCENDANT_LIMIT);
  }

  /// The process of this run, which exists from the moment the launcher returned it.
  private Process process() {
    return Objects.requireNonNull(process);
  }

  private @Nullable IOException closeStdin() {
    try {
      process().getOutputStream().close();
      return null;
    } catch (IOException e) {
      return e;
    }
  }

  private Result observeProcess(
      @Nullable IOException setupFailure,
      Future<Capture> out,
      Future<Capture> err,
      ProcessWait wait) {
    Exception failure = setupFailure;
    if (setupFailure == null) failure = wait.awaitExit();
    else terminate();
    if (stopping() || failure != null) wait.awaitTermination();
    observeDescendants();
    var exit = observedExit();
    @Nullable CapturedStreams captures = null;
    boolean drainTimeout = false;
    try {
      captures = awaitDrains(out, err);
    } catch (InterruptedException e) {
      wait.cancelOnInterrupt();
      wait.awaitTermination();
    } catch (TimeoutException e) {
      drainTimeout = true;
    } catch (ExecutionException e) {
      failure = e;
    }
    var exitAfterDrain = observedExit();
    return capturedResult(
        exitAfterDrain.isPresent() ? exitAfterDrain : exit, failure, drainTimeout, captures);
  }

  private synchronized boolean stopping() {
    return cancelled || readerStop;
  }

  private OptionalInt observedExit() {
    try {
      var launched = process();
      if (!launched.isAlive()) return OptionalInt.of(launched.exitValue());
    } catch (RuntimeException e) {
      directObservationFailed = true;
    }
    return OptionalInt.empty();
  }

  private static CapturedStreams awaitDrains(Future<Capture> out, Future<Capture> err)
      throws InterruptedException, ExecutionException, TimeoutException {
    // Both drains share one deadline, even if waiting for stdout uses the entire allowance.
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(DRAIN_SECONDS);
    return new CapturedStreams(
        out.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS),
        err.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
  }

  private Result capturedResult(
      OptionalInt exit,
      @Nullable Exception failure,
      boolean drainTimeout,
      @Nullable CapturedStreams captures) {
    observeDescendants();
    Lifecycle lifecycle = lifecycle(true);
    try {
      return capturedResult(exit, lifecycle, failure, drainTimeout, captures);
    } catch (Throwable e) {
      // Copying and decoding the output can run out of memory. How the process ended is known by
      // now, and a result without it would keep the site until Studio restarts.
      var none = new Evidence(exit, new byte[0], new byte[0]);
      return new IoFailure(
          new IOException("Studio couldn’t read the command output", e), none, lifecycle);
    }
  }

  private Result capturedResult(
      OptionalInt exit,
      Lifecycle lifecycle,
      @Nullable Exception failure,
      boolean drainTimeout,
      @Nullable CapturedStreams captures) {
    Evidence evidence = evidence(exit);
    // Interruption can leave either drain unobserved. Cancellation wins before using its result.
    synchronized (this) {
      if (cancelled) return new Cancelled(evidence, lifecycle);
      // Studio's stop explains the exit code and any read failure it caused.
      if (tooManyProcesses) return new TooManyProcesses(DESCENDANT_LIMIT, evidence, lifecycle);
    }
    if (failure != null) return new IoFailure(failure, evidence, lifecycle);
    if (drainTimeout) return new DrainTimeout(evidence, lifecycle);
    // Each way of leaving the drains unread has been answered above.
    var streams = Objects.requireNonNull(captures);
    if (streams.out().exceeded() || streams.err().exceeded())
      return new LimitExceeded(evidence, lifecycle);
    var outFailure = streams.out().error();
    if (outFailure != null) return new IoFailure(outFailure, evidence, lifecycle);
    var errFailure = streams.err().error();
    if (errFailure != null) return new IoFailure(errFailure, evidence, lifecycle);
    try {
      String textOut = decoder.decode(evidence.stdout());
      String textErr = decoder.decode(evidence.stderr());
      return exit.getAsInt() == 0
          ? new Completed(textOut, textErr, lifecycle)
          : new Nonzero(exit.getAsInt(), textOut, textErr, lifecycle);
    } catch (CharacterCodingException e) {
      return new InvalidUtf8(e, evidence, lifecycle);
    }
  }

  // Defer restoring interrupt status until cleanup and evidence capture have had their chance.
  private final class ProcessWait {
    private boolean interrupted;
    private final boolean checking;
    private final long startedAt = System.nanoTime();

    private ProcessWait(boolean checking) {
      this.checking = checking;
    }

    private @Nullable RuntimeException awaitExit() {
      while (!stopping()) {
        // A hung read-only check must release the editor reservation, even if the engine
        // never reads the request. Ordinary commands have their own cancellation policy.
        if (checking && System.nanoTime() - startedAt >= TimeUnit.SECONDS.toNanos(120)) {
          synchronized (ProcessRunner.this) {
            cancelled = true;
          }
          break;
        }
        observeDescendants();
        if (stopping()) break;
        try {
          if (process().waitFor(EXIT_POLL_MILLIS, TimeUnit.MILLISECONDS)) break;
        } catch (RuntimeException e) {
          directObservationFailed = true;
          return e;
        } catch (InterruptedException e) {
          cancelOnInterrupt();
          break;
        }
      }
      return null;
    }

    private void awaitTermination() {
      long deadline = System.nanoTime() + cleanupNanos;
      do {
        terminate();
        try {
          process().waitFor(EXIT_POLL_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
          interrupted = true;
        } catch (RuntimeException e) {
          directObservationFailed = true;
        }
        if (!lifecycle(false).releaseBlocked()) return;
      } while (System.nanoTime() < deadline);
    }

    private void cancelOnInterrupt() {
      interrupted = true;
      synchronized (ProcessRunner.this) {
        cancelled = true;
      }
    }

    private void restoreInterrupt() {
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  private Capture read(InputStream input, Bytes bytes, @Nullable Consumer<byte[]> tap) {
    try (input) {
      byte[] buffer = new byte[8192];
      while (!Thread.currentThread().isInterrupted()) {
        int available = input.available();
        if (available > 0) {
          int count = input.read(buffer, 0, Math.min(buffer.length, available));
          if (count < 0) break;
          if (!bytes.append(buffer, count, limit)) {
            synchronized (this) {
              readerStop = true;
            }
            terminate();
            return new Capture(null, true);
          }
          if (tap != null) tap.accept(Arrays.copyOf(buffer, count));
        } else if (!process().isAlive()) {
          // Recheck after observing exit: the process may have written since the first check.
          if (input.available() == 0) break;
        } else {
          LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
      }
      return new Capture(null, false);
    } catch (IOException | RuntimeException e) {
      synchronized (this) {
        readerStop = true;
      }
      terminate();
      return new Capture(e instanceof IOException io ? io : new IOException(e), false);
    }
  }

  private static final class Bytes {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    synchronized boolean append(byte[] buffer, int count, int limit) {
      int available = limit - bytes.size();
      bytes.write(buffer, 0, Math.min(count, available));
      return count <= available;
    }

    synchronized byte[] snapshot() {
      return bytes.toByteArray();
    }
  }

  private Evidence evidence(OptionalInt exit) {
    return new Evidence(exit, stdout.snapshot(), stderr.snapshot());
  }

  private static String decode(byte[] bytes) throws CharacterCodingException {
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString();
  }
}
