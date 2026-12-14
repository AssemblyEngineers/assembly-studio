package org.assemblyengine.studio.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.assemblyengine.studio.lifecycle.ChildProcesses.StopStrategy;
import org.assemblyengine.studio.lifecycle.ChildProcesses.Waits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class ChildProcessesTest {
  /// Waits are only upper bounds: a process that exits returns at once, so a long wait costs
  /// nothing and a short one makes escalation prompt.
  private static final Waits PROMPT =
      new Waits(Duration.ofMillis(100), Duration.ofMillis(100), Duration.ofSeconds(10));

  private static final Waits PATIENT =
      new Waits(Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(10));

  @TempDir Path directory;

  @Test
  void closesInputFirstSoAWellBehavedChildExitsCleanly() throws Exception {
    var children = new ChildProcesses(PATIENT);
    var process = ChildProcessFixtures.startReady(directory, "eof");
    children.register("eof", process, StopStrategy.closeInput());

    children.stopAll();

    // Exit status 0 means it left on its own when input closed, not from a signal.
    assertEquals(0, process.exitValue());
    assertTrue(children.running().isEmpty());
  }

  @Test
  void destroysAChildThatIgnoresStandardInputAfterTheWait() throws Exception {
    var children = new ChildProcesses(PROMPT);
    var process = ChildProcessFixtures.startReady(directory, "wait");
    children.register("wait", process, StopStrategy.closeInput());

    children.stopAll();

    assertFalse(process.isAlive());
    assertTrue(children.running().isEmpty());
  }

  @Test
  void killsAChildThatSurvivesTheTerminationSignal() throws Exception {
    var children = new ChildProcesses(PROMPT);
    var process = ChildProcessFixtures.startReady(directory, "stubborn");
    children.register("stubborn", process, StopStrategy.closeInput());

    children.stopAll();

    assertFalse(process.isAlive());
  }

  @Test
  void runsACustomStepBeforeAnySignal() throws Exception {
    var children = new ChildProcesses(PATIENT);
    var process = ChildProcessFixtures.startReady(directory, "eof");
    var steps = new CountDownLatch(1);
    children.register(
        "custom",
        process,
        p -> {
          steps.countDown();
          p.getOutputStream().close();
        });

    children.stopAll();

    assertTrue(steps.await(5, TimeUnit.SECONDS));
    assertEquals(0, process.exitValue());
  }

  @Test
  void killsGrandchildrenWithTheirParent() throws Exception {
    var children = new ChildProcesses(PROMPT);
    var pidFile = directory.resolve("grandchild-pid");
    // The fixture takes the classpath as a third argument for the JVM it launches.
    var parent =
        ChildProcessFixtures.start(
            "parent-wait", pidFile.toString(), ChildProcessFixtures.classPath());
    ChildProcessFixtures.awaitFile(pidFile);
    var grandchild = ProcessHandle.of(Long.parseLong(Files.readString(pidFile))).orElseThrow();
    assertTrue(grandchild.isAlive());
    children.register("parent", parent, StopStrategy.closeInput());

    children.stopAll();

    assertFalse(parent.isAlive());
    grandchild.onExit().get(10, TimeUnit.SECONDS);
    assertFalse(grandchild.isAlive());
  }

  @Test
  void deregistersAProcessThatExitsOnItsOwn() throws Exception {
    var children = new ChildProcesses(PATIENT);
    var running = ChildProcessFixtures.startReady(directory, "wait");
    children.register("long", running, StopStrategy.closeInput());
    var fast = ChildProcessFixtures.start("fast");
    children.register("short", fast, StopStrategy.closeInput());
    fast.waitFor();

    var listed = children.running();

    assertEquals(List.of("long"), listed.stream().map(ChildProcesses.Running::label).toList());
    assertEquals(running.pid(), listed.get(0).pid());
    running.destroyForcibly().waitFor();
    assertTrue(children.running().isEmpty());
    assertTrue(children.isEmpty());
  }

  @Test
  void deregistersOnRequest() throws Exception {
    var children = new ChildProcesses(PATIENT);
    var process = ChildProcessFixtures.startReady(directory, "wait");
    try {
      var deregister = children.register("wait", process, StopStrategy.closeInput());
      deregister.run();
      children.stopAll();
      assertTrue(process.isAlive(), "a deregistered process is no longer the registry's to stop");
    } finally {
      process.destroyForcibly();
    }
  }

  @Test
  void stoppingTwiceAndFromTwoThreadsIsSafe() throws Exception {
    var children = new ChildProcesses(PATIENT);
    var process = ChildProcessFixtures.startReady(directory, "eof");
    var steps = new AtomicInteger();
    children.register(
        "twice",
        process,
        p -> {
          steps.incrementAndGet();
          p.getOutputStream().close();
        });
    var barrier = new CyclicBarrier(2);
    var failures = new ConcurrentLinkedQueue<Throwable>();
    var threads =
        IntStream.range(0, 2)
            .mapToObj(i ->
                Thread.ofPlatform()
                    .start(() -> {
                      try {
                        barrier.await();
                        children.stopAll();
                      } catch (Throwable t) {
                        failures.add(t);
                      }
                    }))
            .toList();
    for (var thread : threads) thread.join();

    children.stopAll();

    assertTrue(failures.isEmpty(), failures.toString());
    assertFalse(process.isAlive());
    assertEquals(1, steps.get());
  }

  @Test
  void killAllEndsChildrenWithoutWaitingAndKillsLateRegistrations() throws Exception {
    var children = new ChildProcesses(PATIENT);
    var first = ChildProcessFixtures.startReady(directory, "stubborn");
    children.register("first", first, StopStrategy.closeInput());

    children.killAll();
    assertTrue(first.waitFor(10, TimeUnit.SECONDS));

    var late = ChildProcessFixtures.startReady(directory, "wait");
    children.register("late", late, StopStrategy.closeInput());
    assertTrue(late.waitFor(10, TimeUnit.SECONDS));
    assertTrue(children.running().isEmpty());
  }
}
