package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(15)
class ProcessRunnerTest {
  @TempDir Path directory;

  private Invocation fixture(String... arguments) {
    var args = new ArrayList<String>();
    args.add("-cp");
    args.add(fixturePath());
    args.add(ProcessFixture.class.getName());
    args.addAll(List.of(arguments));
    return new Invocation(Path.of(System.getProperty("java.home"), "bin", "java"), directory, args);
  }

  private static String fixturePath() {
    return Path.of(
            java.net.URI.create(
                ProcessFixture.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toExternalForm()))
        .toString();
  }

  @Test
  void noCommandStartsInAConvertedFolder() throws Exception {
    ConvertedWorld.convert(directory);

    var result = new ProcessRunner(1000).run(fixture("args", "apply"));

    var refused = assertInstanceOf(ProcessRunner.StartupFailure.class, result);
    assertInstanceOf(NewerWorld.Refused.class, refused.cause());
    var report =
        CommandSupport.report(result, (stdout, code) -> new CommandReport("ran", stdout, ""));
    assertTrue(report.summary().startsWith(NewerWorld.TEXT), report.summary());
  }

  @Test
  void preservesArgumentsAndCopiesThem() {
    var invocation = fixture("args", "space ; $(nothing)");
    var result =
        assertInstanceOf(ProcessRunner.Completed.class, new ProcessRunner(1000).run(invocation));
    assertEquals("space ; $(nothing)", result.stdout());
    assertEquals(ProcessRunner.DirectTermination.EXIT_OBSERVED, result.lifecycle().direct());
    assertTrue(result.lifecycle().unobservedDescendantsPossible());
    var args = new ArrayList<>(List.of("one"));
    var copy =
        new Invocation(Path.of(System.getProperty("java.home"), "bin", "java"), directory, args);
    args.add("two");
    assertEquals(List.of("one"), copy.arguments());
  }

  @Test
  void preservesSpecialCharactersInWorkingDirectoryAndPathArgument() throws Exception {
    Path workingDirectory = Files.createDirectory(directory.resolve("site ; $(literal) 'quoted'"));
    String argument = workingDirectory.resolve("asset ; $(literal) 'quoted'.zip").toString();
    var original = fixture("args", argument);
    var invocation = new Invocation(original.executable(), workingDirectory, original.arguments());
    var result =
        assertInstanceOf(ProcessRunner.Completed.class, new ProcessRunner(1000).run(invocation));
    assertEquals(argument, result.stdout());
  }

  /// The process has ended by the time its output is decoded, and what is known of that has to
  /// outlive a decoding that runs out of memory.
  @Test
  void outputThatCannotBeDecodedKeepsHowTheProcessEnded() {
    var error = new OutOfMemoryError("synthetic");
    var runner =
        new ProcessRunner(
            1000,
            ProcessBuilder::start,
            TimeUnit.SECONDS.toNanos(3),
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            bytes -> {
              throw error;
            });

    ProcessRunner.Result ran;
    try {
      ran = runner.run(fixture("args", "report"));
    } catch (OutOfMemoryError escaped) {
      // Left to JUnit, this would end the test process and name no test.
      throw new AssertionError("The error of the decoding left the runner", escaped);
    }

    var result = assertInstanceOf(ProcessRunner.IoFailure.class, ran);
    assertFalse(result.lifecycle().releaseBlocked());
    assertEquals(ProcessRunner.DirectTermination.EXIT_OBSERVED, result.lifecycle().direct());
    assertEquals(0, result.evidence().exitCode().orElseThrow());
    assertEquals(0, result.evidence().stdout().length);
    assertSame(error, result.cause().getCause());
  }

  @Test
  void drainsBothStreamsAndBoundsEach() {
    var result =
        assertInstanceOf(
            ProcessRunner.Completed.class, new ProcessRunner(100_000).run(fixture("streams")));
    assertEquals(100_000, result.stdout().length());
    assertEquals(100_000, result.stderr().length());
    var limited =
        assertInstanceOf(
            ProcessRunner.LimitExceeded.class, new ProcessRunner(100).run(fixture("streams")));
    assertTrue(limited.evidence().stdout().length <= 100);
    assertTrue(limited.evidence().stderr().length <= 100);
    assertTrue(limited.evidence().exitCode().isPresent());
  }

  private static final class TrackedProcess extends Process {
    final Process delegate;
    final java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(2);
    final java.io.InputStream stdout;
    final java.io.InputStream stderr;

    TrackedProcess(Process delegate) {
      this.delegate = delegate;
      stdout = tracked(delegate.getInputStream());
      stderr = tracked(delegate.getErrorStream());
    }

    private java.io.InputStream tracked(java.io.InputStream input) {
      return new java.io.FilterInputStream(input) {
        private final java.util.concurrent.atomic.AtomicBoolean counted =
            new java.util.concurrent.atomic.AtomicBoolean();

        @Override
        public void close() throws java.io.IOException {
          try {
            super.close();
          } finally {
            if (counted.compareAndSet(false, true)) closed.countDown();
          }
        }
      };
    }

    @Override
    public java.io.OutputStream getOutputStream() {
      return delegate.getOutputStream();
    }

    @Override
    public java.io.InputStream getInputStream() {
      return stdout;
    }

    @Override
    public java.io.InputStream getErrorStream() {
      return stderr;
    }

    @Override
    public int waitFor() throws InterruptedException {
      return delegate.waitFor();
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
      return delegate.waitFor(timeout, unit);
    }

    @Override
    public int exitValue() {
      return delegate.exitValue();
    }

    @Override
    public void destroy() {
      delegate.destroy();
    }

    @Override
    public Process destroyForcibly() {
      delegate.destroyForcibly();
      return this;
    }

    @Override
    public boolean isAlive() {
      return delegate.isAlive();
    }

    @Override
    public java.util.stream.Stream<ProcessHandle> descendants() {
      return delegate.descendants();
    }
  }

  @Test
  void closesBothOwnedStreamsAfterNormalAbruptLimitAndCancellation() throws Exception {
    for (String mode : List.of("fast", "abrupt", "streams", "wait")) {
      var captured = new java.util.concurrent.atomic.AtomicReference<TrackedProcess>();
      var launched = new java.util.concurrent.CountDownLatch(1);
      var runner =
          new ProcessRunner(
              100,
              builder -> {
                var process = new TrackedProcess(builder.start());
                captured.set(process);
                launched.countDown();
                return process;
              },
              TimeUnit.SECONDS.toNanos(3));
      try (var threads = Executors.newSingleThreadExecutor()) {
        var invocation =
            mode.equals("wait")
                ? fixture(mode, directory.resolve("ready").toString())
                : fixture(mode);
        var future = threads.submit(() -> runner.run(invocation));
        assertTrue(launched.await(5, TimeUnit.SECONDS));
        if (mode.equals("wait")) runner.cancel();
        var result = future.get(10, TimeUnit.SECONDS);
        switch (mode) {
          case "fast" -> assertInstanceOf(ProcessRunner.Completed.class, result);
          case "abrupt" -> assertInstanceOf(ProcessRunner.Nonzero.class, result);
          case "streams" -> assertInstanceOf(ProcessRunner.LimitExceeded.class, result);
          case "wait" -> assertInstanceOf(ProcessRunner.Cancelled.class, result);
          default -> fail("Unexpected fixture");
        }
        assertTrue(
            captured.get().closed.await(5, TimeUnit.SECONDS), mode + " streams did not close");
      } finally {
        runner.cancel();
        if (captured.get() != null && captured.get().isAlive()) captured.get().destroyForcibly();
      }
    }
  }

  @Test
  void distinguishesFailures() {
    assertInstanceOf(
        ProcessRunner.StartupFailure.class,
        new ProcessRunner(10)
            .run(new Invocation(directory.resolve("missing"), directory, List.of())));
    var invalid =
        assertInstanceOf(
            ProcessRunner.InvalidUtf8.class, new ProcessRunner(10).run(fixture("invalid")));
    assertArrayEquals(new byte[] {(byte) 255}, invalid.evidence().stdout());
    assertEquals(
        7,
        assertInstanceOf(ProcessRunner.Nonzero.class, new ProcessRunner(10).run(fixture("exit")))
            .exitCode());
    assertEquals(
        9,
        assertInstanceOf(ProcessRunner.Nonzero.class, new ProcessRunner(10).run(fixture("abrupt")))
            .exitCode());
  }

  @Test
  void boundsInheritedPipeDrain() throws Exception {
    Path pid = directory.resolve("child-pid");
    try {
      var result =
          assertInstanceOf(
              ProcessRunner.Completed.class,
              new ProcessRunner(1000).run(fixture("inherit", pid.toString(), fixturePath())));
      assertEquals("parent exited", result.stdout());
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (Thread.getAllStackTraces().keySet().stream()
              .anyMatch(t -> t.getName().equals("studio-process-drain"))
          && System.nanoTime() < deadline) Thread.yield();
      assertFalse(
          Thread.getAllStackTraces().keySet().stream()
              .anyMatch(t -> t.getName().equals("studio-process-drain")));
    } finally {
      if (Files.exists(pid))
        ProcessHandle.of(Long.parseLong(Files.readString(pid)))
            .ifPresent(ProcessHandle::destroyForcibly);
    }
  }

  @Test
  void lifecycleRejectsInconsistentObservationsAndBlocksUnconfirmedProcesses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ProcessRunner.Lifecycle(
                ProcessRunner.Launch.NOT_LAUNCHED,
                ProcessRunner.DirectTermination.UNKNOWN,
                ProcessRunner.Descendants.NOT_APPLICABLE,
                false));
    var unknown =
        new ProcessRunner.Lifecycle(
            ProcessRunner.Launch.LAUNCHED,
            ProcessRunner.DirectTermination.UNKNOWN,
            ProcessRunner.Descendants.NONE_OBSERVED,
            true);
    assertTrue(unknown.releaseBlocked());
    var child =
        new ProcessRunner.Lifecycle(
            ProcessRunner.Launch.LAUNCHED,
            ProcessRunner.DirectTermination.EXIT_OBSERVED,
            ProcessRunner.Descendants.OBSERVED_ALIVE_OR_UNKNOWN,
            true);
    assertTrue(child.releaseBlocked());
  }

  @Test
  void cancellationStopsAnObservedChild() throws Exception {
    Path pid = directory.resolve("observed-child");
    var runner = new ProcessRunner(1000);
    try (var threads = Executors.newSingleThreadExecutor()) {
      var result =
          threads.submit(() -> runner.run(fixture("parent-wait", pid.toString(), fixturePath())));
      long childPid = -1;
      try {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!Files.exists(pid) && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(Files.exists(pid));
        childPid = Long.parseLong(Files.readString(pid));
        runner.cancel();
        var cancelled =
            assertInstanceOf(ProcessRunner.Cancelled.class, result.get(10, TimeUnit.SECONDS));
        assertEquals(ProcessRunner.DirectTermination.EXIT_OBSERVED, cancelled.lifecycle().direct());
        assertEquals(
            ProcessRunner.Descendants.OBSERVED_EXITED, cancelled.lifecycle().descendants());
        assertFalse(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false));
      } finally {
        runner.cancel();
        if (childPid > 0) ProcessHandle.of(childPid).ifPresent(ProcessHandle::destroyForcibly);
      }
    }
  }

  private static class UnstoppableProcess extends Process {
    private final boolean failStdin;

    UnstoppableProcess(boolean failStdin) {
      this.failStdin = failStdin;
    }

    @Override
    public java.io.OutputStream getOutputStream() {
      return new java.io.OutputStream() {
        @Override
        public void write(int value) {}

        @Override
        public void close() throws java.io.IOException {
          if (failStdin) throw new java.io.IOException("stdin close failed");
        }
      };
    }

    @Override
    public java.io.InputStream getInputStream() {
      return java.io.InputStream.nullInputStream();
    }

    @Override
    public java.io.InputStream getErrorStream() {
      return java.io.InputStream.nullInputStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      new java.util.concurrent.CountDownLatch(1).await();
      return 0;
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
      Thread.sleep(Math.min(5, Math.max(1, unit.toMillis(timeout))));
      return false;
    }

    @Override
    public int exitValue() {
      throw new IllegalThreadStateException();
    }

    @Override
    public void destroy() {
      throw new IllegalStateException("cannot destroy");
    }

    @Override
    public Process destroyForcibly() {
      throw new IllegalStateException("cannot destroy");
    }

    @Override
    public boolean isAlive() {
      return true;
    }

    @Override
    public java.util.stream.Stream<ProcessHandle> descendants() {
      return java.util.stream.Stream.empty();
    }
  }

  @Test
  void interruptionOfUnstoppableProcessReturnsUncertainAndRestoresInterrupt() throws Exception {
    var launched = new java.util.concurrent.CountDownLatch(1);
    var runner =
        new ProcessRunner(
            1000,
            builder -> {
              launched.countDown();
              return new UnstoppableProcess(false);
            },
            TimeUnit.MILLISECONDS.toNanos(100));
    var result = new java.util.concurrent.atomic.AtomicReference<ProcessRunner.Result>();
    var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
    var thread =
        new Thread(() -> {
          result.set(runner.run(fixture("exit")));
          interrupted.set(Thread.currentThread().isInterrupted());
        });
    thread.start();
    assertTrue(launched.await(2, TimeUnit.SECONDS));
    thread.interrupt();
    thread.join(4000);
    assertFalse(thread.isAlive());
    assertInstanceOf(ProcessRunner.Cancelled.class, result.get());
    assertTrue(result.get().lifecycle().releaseBlocked());
    assertEquals(ProcessRunner.DirectTermination.UNKNOWN, result.get().lifecycle().direct());
    assertTrue(interrupted.get());
  }

  @Test
  void descendantLimitStopsRunAndRetainsUncertainty() {
    var maxConsumed = new java.util.concurrent.atomic.AtomicInteger();
    ProcessHandle handle =
        (ProcessHandle)
            java.lang.reflect.Proxy.newProxyInstance(
                ProcessHandle.class.getClassLoader(),
                new Class<?>[] {ProcessHandle.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "isAlive", "destroyForcibly", "destroy" -> false;
                      case "hashCode" -> 1;
                      case "equals" -> proxy == args[0];
                      default -> throw new UnsupportedOperationException(method.getName());
                    });
    var process =
        new UnstoppableProcess(false) {
          @Override
          public java.util.stream.Stream<ProcessHandle> descendants() {
            var consumed = new java.util.concurrent.atomic.AtomicInteger();
            return java.util.stream.Stream.generate(
                    () -> {
                      maxConsumed.accumulateAndGet(consumed.incrementAndGet(), Math::max);
                      return handle;
                    })
                .limit(ProcessRunner.DESCENDANT_LIMIT + 100L);
          }
        };
    var runner = new ProcessRunner(1000, builder -> process, TimeUnit.MILLISECONDS.toNanos(100));
    var result =
        assertInstanceOf(ProcessRunner.TooManyProcesses.class, runner.run(fixture("exit")));
    assertEquals(ProcessRunner.DESCENDANT_LIMIT, result.limit());
    assertTrue(result.lifecycle().releaseBlocked());
    assertEquals(
        ProcessRunner.Descendants.OBSERVED_ALIVE_OR_UNKNOWN, result.lifecycle().descendants());
    assertTrue(maxConsumed.get() <= ProcessRunner.DESCENDANT_LIMIT + 1);
    var report =
        CommandSupport.report(
            result, (stdout, exit) -> new CommandReport("reported success", stdout, ""));
    assertTrue(report.summary().contains("Studio stopped the command"), report.summary());
    assertTrue(report.summary().contains("The command may still be running"), report.summary());
    assertFalse(report.summary().contains("reported success"));
    assertFalse(report.summary().contains("exit 137"), report.summary());
  }

  @Test
  void postLaunchStdinFailureRetainsUncertainTermination() {
    var runner =
        new ProcessRunner(
            1000, builder -> new UnstoppableProcess(true), TimeUnit.MILLISECONDS.toNanos(100));
    var result = assertInstanceOf(ProcessRunner.IoFailure.class, runner.run(fixture("exit")));
    assertEquals(ProcessRunner.Launch.LAUNCHED, result.lifecycle().launch());
    assertTrue(result.lifecycle().releaseBlocked());
    assertTrue(result.evidence().exitCode().isEmpty());
  }

  @Test
  void theLauncherCanExitAfterCleanupWithoutChangingTheResult() throws Exception {
    var alive = new AtomicBoolean(true);
    var process =
        new UnstoppableProcess(true) {
          @Override
          public boolean isAlive() {
            return alive.get();
          }
        };
    var runner = new ProcessRunner(1000, ignored -> process, 1);
    try {
      var result = assertInstanceOf(ProcessRunner.IoFailure.class, runner.run(fixture("exit")));
      var lifecycle = result.lifecycle();
      var confirmation = lifecycle.terminationConfirmation().orElseThrow().toCompletableFuture();
      assertEquals(ProcessRunner.DirectTermination.UNKNOWN, lifecycle.direct());
      assertFalse(confirmation.isDone());
      alive.set(false);
      confirmation.get(5, TimeUnit.SECONDS);
      assertTrue(lifecycle.terminationConfirmed());
      assertTrue(lifecycle.releaseBlocked());
      assertTrue(result.evidence().exitCode().isEmpty());
    } finally {
      alive.set(false);
    }
  }

  @Test
  void validatesInvocationAndSingleUse() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new Invocation(Path.of("java"), directory, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Invocation(Path.of("/java"), directory, List.of("bad\0argument")));
    var runner = new ProcessRunner(10);
    runner.cancel();
    assertInstanceOf(ProcessRunner.Cancelled.class, runner.run(fixture("exit")));
    assertThrows(IllegalStateException.class, () -> runner.run(fixture("exit")));
  }

  @Test
  void interruptionReturnsCancellation() throws Exception {
    Path ready = directory.resolve("interrupt-ready");
    var result = new java.util.concurrent.atomic.AtomicReference<ProcessRunner.Result>();
    var done = new java.util.concurrent.CountDownLatch(1);
    try (var watch = directory.getFileSystem().newWatchService()) {
      directory.register(watch, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
      var thread =
          new Thread(() -> {
            result.set(new ProcessRunner(1000).run(fixture("wait", ready.toString())));
            done.countDown();
          });
      thread.start();
      while (!Files.exists(ready)) {
        var key = watch.poll(10, TimeUnit.SECONDS);
        assertNotNull(key);
        key.reset();
      }
      thread.interrupt();
      assertTrue(done.await(5, TimeUnit.SECONDS));
      var cancelled = assertInstanceOf(ProcessRunner.Cancelled.class, result.get());
      assertEquals(ProcessRunner.DirectTermination.EXIT_OBSERVED, cancelled.lifecycle().direct());
      assertTrue(thread.isInterrupted());
    }
  }

  @Test
  void cancellationTerminatesOwnedProcess() throws Exception {
    Path ready = directory.resolve("ready");
    var runner = new ProcessRunner(1000);
    try (var threads = Executors.newSingleThreadExecutor();
        var watch = directory.getFileSystem().newWatchService()) {
      directory.register(watch, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
      var result = threads.submit(() -> runner.run(fixture("wait", ready.toString())));
      while (!Files.exists(ready)) {
        var key = watch.poll(10, TimeUnit.SECONDS);
        assertNotNull(key);
        key.reset();
      }
      runner.cancel();
      var cancelled =
          assertInstanceOf(ProcessRunner.Cancelled.class, result.get(10, TimeUnit.SECONDS));
      assertEquals(ProcessRunner.DirectTermination.EXIT_OBSERVED, cancelled.lifecycle().direct());
      assertFalse(cancelled.lifecycle().releaseBlocked());
    }
  }

  @Test
  void registersItsProcessForItsLifetimeSoQuitCanStopIt() throws Exception {
    var children =
        new org.assemblyengine.studio.lifecycle.ChildProcesses(
            new org.assemblyengine.studio.lifecycle.ChildProcesses.Waits(
                java.time.Duration.ofMillis(100),
                java.time.Duration.ofSeconds(5),
                java.time.Duration.ofSeconds(5)));
    var ready = directory.resolve("ready");
    var runner =
        new ProcessRunner(1000, ProcessBuilder::start, TimeUnit.SECONDS.toNanos(3), children);
    try (var threads = Executors.newSingleThreadExecutor()) {
      var result = threads.submit(() -> runner.run(fixture("wait", ready.toString())));
      while (!Files.exists(ready)) Thread.sleep(10);

      var listed = children.running();
      assertEquals(1, listed.size());
      assertEquals("java", listed.get(0).label());

      children.stopAll();

      // Killing from outside the runner can surface as a nonzero exit or a stream failure; what
      // matters here is that the run ended with the process confirmed gone.
      var lifecycle = result.get(10, TimeUnit.SECONDS).lifecycle();
      assertEquals(ProcessRunner.DirectTermination.EXIT_OBSERVED, lifecycle.direct());
      assertTrue(children.running().isEmpty());
    }
  }

  @Test
  void aProcessThatExitsNormallyLeavesNothingRegistered() throws Exception {
    var children =
        new org.assemblyengine.studio.lifecycle.ChildProcesses(
            org.assemblyengine.studio.lifecycle.ChildProcesses.Waits.DEFAULT);
    var runner =
        new ProcessRunner(1000, ProcessBuilder::start, TimeUnit.SECONDS.toNanos(3), children);

    assertInstanceOf(ProcessRunner.Completed.class, runner.run(fixture("fast")));

    assertTrue(children.running().isEmpty());
  }
}
