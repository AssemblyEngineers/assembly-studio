package org.assemblyengine.studio.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import org.assemblyengine.studio.lifecycle.ChildProcesses;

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
   * Observations cover the direct process and descendants seen by Studio, not reparented children.
   */
  public record Lifecycle(
      Launch launch,
      DirectTermination direct,
      Descendants descendants,
      boolean unobservedDescendantsPossible) {
    public Lifecycle {
      Objects.requireNonNull(launch);
      Objects.requireNonNull(direct);
      Objects.requireNonNull(descendants);
      boolean notLaunched = launch == Launch.NOT_LAUNCHED;
      if (notLaunched != (direct == DirectTermination.NOT_APPLICABLE)
          || notLaunched != (descendants == Descendants.NOT_APPLICABLE)
          || unobservedDescendantsPossible == notLaunched)
        throw new IllegalArgumentException("Inconsistent process result");
    }

    public static Lifecycle notLaunched() {
      return new Lifecycle(
          Launch.NOT_LAUNCHED, DirectTermination.NOT_APPLICABLE, Descendants.NOT_APPLICABLE, false);
    }

    public static Lifecycle unknown() {
      return new Lifecycle(
          Launch.LAUNCHED, DirectTermination.UNKNOWN, Descendants.OBSERVED_ALIVE_OR_UNKNOWN, true);
    }

    /** Whether the direct process or an observed descendant has not been confirmed stopped. */
    public boolean releaseBlocked() {
      return direct == DirectTermination.UNKNOWN
          || descendants == Descendants.OBSERVED_ALIVE_OR_UNKNOWN;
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
          DrainTimeout {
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

  private record Capture(IOException error, boolean exceeded) {}

  private record CapturedStreams(Capture out, Capture err) {}

  static final int DESCENDANT_LIMIT = 256;
  private static final long EXIT_POLL_MILLIS = 25;
  private static final long DRAIN_SECONDS = 2;
  private static final long CLEANUP_SECONDS = 3;
  private final int limit;
  private final Bytes stdout = new Bytes();
  private final Bytes stderr = new Bytes();
  private final Set<ProcessHandle> descendants = new HashSet<>();
  private Process process;
  private boolean cancelled;
  private boolean started;
  private boolean descendantObservationFailed;
  private volatile boolean directObservationFailed;
  private boolean readerStop;
  private final Launcher launcher;
  private final long cleanupNanos;
  private final ChildProcesses children;

  @FunctionalInterface
  interface Launcher {
    Process start(ProcessBuilder builder) throws IOException;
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
    if (limit < 1 || cleanupNanos < 1)
      throw new IllegalArgumentException("limits must be positive");
    this.limit = limit;
    this.launcher = Objects.requireNonNull(launcher);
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
    if (process == null) return;
    try {
      try (var handles = process.descendants()) {
        var iterator = handles.iterator();
        int scanned = 0;
        while (iterator.hasNext()) {
          if (scanned++ == DESCENDANT_LIMIT) {
            descendantObservationFailed = true;
            readerStop = true;
            break;
          }
          ProcessHandle handle = iterator.next();
          if (!descendants.contains(handle) && descendants.size() == DESCENDANT_LIMIT) {
            descendantObservationFailed = true;
            readerStop = true;
            break;
          }
          descendants.add(handle);
        }
      }
    } catch (RuntimeException e) {
      descendantObservationFailed = true;
    }
  }

  private void terminate() {
    observeDescendants();
    Process current;
    List<ProcessHandle> children;
    synchronized (this) {
      current = process;
      children = List.copyOf(descendants);
    }
    for (var child : children) {
      try {
        if (child.isAlive()) child.destroyForcibly();
      } catch (RuntimeException e) {
        synchronized (this) {
          descendantObservationFailed = true;
        }
      }
    }
    if (current != null) {
      try {
        if (current.isAlive()) current.destroyForcibly();
      } catch (RuntimeException e) {
        synchronized (this) {
          directObservationFailed = true;
        }
      }
    }
  }

  private synchronized Lifecycle lifecycle() {
    if (process == null) return Lifecycle.notLaunched();
    boolean alive = descendantObservationFailed;
    for (var child : descendants) {
      try {
        alive |= child.isAlive();
      } catch (RuntimeException e) {
        alive = true;
      }
    }
    boolean directAlive;
    try {
      directAlive = process.isAlive();
    } catch (RuntimeException e) {
      directAlive = true;
    }
    return new Lifecycle(
        Launch.LAUNCHED,
        directAlive || directObservationFailed
            ? DirectTermination.UNKNOWN
            : DirectTermination.EXIT_OBSERVED,
        alive
            ? Descendants.OBSERVED_ALIVE_OR_UNKNOWN
            : descendants.isEmpty() ? Descendants.NONE_OBSERVED : Descendants.OBSERVED_EXITED,
        true);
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
  Result run(Invocation invocation, Consumer<byte[]> stdoutTap) {
    if (!claimRun()) return new Cancelled(evidence(OptionalInt.empty()), lifecycle());
    var engine = invocation.engine();
    IOException setupFailure;
    // Once launch starts, cancellation waits for registration and the stdin close attempt.
    synchronized (this) {
      if (cancelled) return new Cancelled(evidence(OptionalInt.empty()), lifecycle());
      try {
        startProcess(invocation, engine);
      } catch (IOException e) {
        return new StartupFailure(e, lifecycle());
      }
      setupFailure = closeStdin();
    }
    var threads =
        Executors.newFixedThreadPool(
            2,
            task -> {
              var thread = new Thread(task, "studio-process-drain");
              thread.setDaemon(true);
              return thread;
            });
    Future<Capture> out = threads.submit(() -> read(process.getInputStream(), stdout, stdoutTap));
    Future<Capture> err = threads.submit(() -> read(process.getErrorStream(), stderr, null));
    var wait = new ProcessWait();
    try {
      return observeProcess(setupFailure, out, err, wait);
    } finally {
      out.cancel(true);
      err.cancel(true);
      threads.shutdownNow();
      wait.restoreInterrupt();
    }
  }

  private synchronized boolean claimRun() {
    if (started) throw new IllegalStateException("runner already used");
    started = true;
    return !cancelled;
  }

  private void startProcess(Invocation invocation, Engine engine) throws IOException {
    var command = new ArrayList<String>();
    command.add(invocation.executable().toString());
    command.addAll(invocation.arguments());
    var builder = new ProcessBuilder(command).directory(invocation.directory().toFile());
    if (engine != null) {
      builder.environment().clear();
      builder.environment().putAll(engine.environment());
    }
    process = launcher.start(builder);
    // The registry owns deregistration on exit. If exit remains unconfirmed, quit can still
    // try to stop the process.
    children.register(
        String.valueOf(invocation.executable().getFileName()),
        process,
        ChildProcesses.StopStrategy.closeInput());
  }

  private IOException closeStdin() {
    try {
      process.getOutputStream().close();
      return null;
    } catch (IOException e) {
      return e;
    }
  }

  private Result observeProcess(
      IOException setupFailure, Future<Capture> out, Future<Capture> err, ProcessWait wait) {
    Exception failure = setupFailure;
    if (setupFailure == null) failure = wait.awaitExit();
    else terminate();
    if (stopping() || failure != null) wait.awaitTermination();
    observeDescendants();
    var exit = observedExit();
    CapturedStreams captures = null;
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
      if (!process.isAlive()) return OptionalInt.of(process.exitValue());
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
      OptionalInt exit, Exception failure, boolean drainTimeout, CapturedStreams captures) {
    Evidence evidence = evidence(exit);
    Lifecycle lifecycle = lifecycle();
    // Interruption can leave either drain unobserved. Cancellation wins before using its result.
    synchronized (this) {
      if (cancelled) return new Cancelled(evidence, lifecycle);
    }
    if (failure != null) return new IoFailure(failure, evidence, lifecycle);
    if (drainTimeout) return new DrainTimeout(evidence, lifecycle);
    if (captures.out().exceeded() || captures.err().exceeded())
      return new LimitExceeded(evidence, lifecycle);
    if (captures.out().error() != null)
      return new IoFailure(captures.out().error(), evidence, lifecycle);
    if (captures.err().error() != null)
      return new IoFailure(captures.err().error(), evidence, lifecycle);
    try {
      String textOut = decode(evidence.stdout());
      String textErr = decode(evidence.stderr());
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

    private RuntimeException awaitExit() {
      while (!stopping()) {
        observeDescendants();
        if (stopping()) break;
        try {
          if (process.waitFor(EXIT_POLL_MILLIS, TimeUnit.MILLISECONDS)) break;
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
          process.waitFor(EXIT_POLL_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
          interrupted = true;
        } catch (RuntimeException e) {
          directObservationFailed = true;
        }
        if (!lifecycle().releaseBlocked()) return;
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

  private Capture read(InputStream input, Bytes bytes, Consumer<byte[]> tap) {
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
        } else if (!process.isAlive()) {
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
