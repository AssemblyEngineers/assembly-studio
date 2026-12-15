package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.ProcessAssertions.assertCompletedLifecycle;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class StreamingRunnerTest {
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

  /// Delivers on the drain thread, so these tests need no event thread.
  private static StreamingRunner runner() {
    return new StreamingRunner(
        new ProcessRunner(
            1000,
            ProcessBuilder::start,
            TimeUnit.SECONDS.toNanos(3),
            new org.assemblyengine.studio.lifecycle.ChildProcesses(
                org.assemblyengine.studio.lifecycle.ChildProcesses.Waits.DEFAULT)),
        Runnable::run);
  }

  private static final class Recorder implements StreamingRunner.Listener {
    final List<StreamingRunner.Event> events = new CopyOnWriteArrayList<>();
    final CountDownLatch first = new CountDownLatch(1);
    final CountDownLatch finished = new CountDownLatch(1);

    @Override
    public void event(StreamingRunner.Event event) {
      events.add(event);
      first.countDown();
    }

    @Override
    public void finished(ProcessRunner.Result result) {
      finished.countDown();
    }
  }

  @Test
  void eventsArriveBeforeTheProcessExitsAndAMalformedLineStaysRaw() throws Exception {
    Path gate = directory.resolve("gate");
    var runner = runner();
    var recorder = new Recorder();
    try (var threads = Executors.newSingleThreadExecutor()) {
      var result = threads.submit(() -> runner.run(fixture("lines", gate.toString()), recorder));
      assertTrue(recorder.first.await(10, TimeUnit.SECONDS));
      assertFalse(result.isDone(), "the process is still waiting for the gate");
      assertEquals("started", recorder.events.getFirst().name());

      Files.writeString(gate, "open");
      assertInstanceOf(ProcessRunner.Completed.class, result.get(10, TimeUnit.SECONDS));
      assertTrue(recorder.finished.await(10, TimeUnit.SECONDS));
    }
    var events = recorder.events;
    assertEquals(4, events.size());
    assertTrue(events.get(1).malformed());
    assertEquals("not json", events.get(1).line());
    assertEquals("progress", events.get(2).name());
    assertEquals(1L, events.get(2).fields().get("done"));
    // The last line has no line feed, and is still a line.
    assertEquals("finished", events.get(3).name());
  }

  @Test
  void aHeldReadCannotDeliverProgressAfterDrainTimeout() throws Exception {
    var process = new HeldReadProcess();
    var runner =
        new StreamingRunner(
            new ProcessRunner(1000, ignored -> process, 1), SwingUtilities::invokeLater);
    var recorder = new Recorder();
    try {
      assertInstanceOf(ProcessRunner.DrainTimeout.class, runner.run(fixture("fast"), recorder));
      // Let terminal dispatch return before the held read can post another event.
      SwingUtilities.invokeAndWait(
          () -> assertEquals(0, recorder.finished.getCount(), "terminal callback was delivered"));
    } finally {
      process.release.countDown();
    }
    assertTrue(process.closed.await(5, TimeUnit.SECONDS), "stdout drain passed the tap and closed");
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of(), recorder.events));
  }

  /// The process exits with a read in flight. Interrupts cannot release the read.
  private static final class HeldReadProcess extends Process {
    private final CountDownLatch reading = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch closed = new CountDownLatch(1);
    private final InputStream stdout =
        new ByteArrayInputStream("x\n".getBytes(StandardCharsets.UTF_8)) {
          @Override
          public synchronized int read(byte[] bytes, int offset, int length) {
            reading.countDown();
            boolean interrupted = false;
            for (; ; ) {
              try {
                release.await();
                break;
              } catch (InterruptedException ignored) {
                interrupted = true;
              }
            }
            if (interrupted) Thread.currentThread().interrupt();
            return super.read(bytes, offset, length);
          }

          @Override
          public void close() {
            closed.countDown();
          }
        };

    @Override
    public OutputStream getOutputStream() {
      return OutputStream.nullOutputStream();
    }

    @Override
    public InputStream getInputStream() {
      return stdout;
    }

    @Override
    public InputStream getErrorStream() {
      return InputStream.nullInputStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      reading.await();
      return 0;
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
      return reading.await(timeout, unit);
    }

    @Override
    public int exitValue() {
      if (reading.getCount() != 0) throw new IllegalThreadStateException();
      return 0;
    }

    @Override
    public Stream<ProcessHandle> descendants() {
      return Stream.empty();
    }

    @Override
    public void destroy() {
      release.countDown();
    }
  }

  @Test
  void cancelEndsTheProcessTree() throws Exception {
    Path pid = directory.resolve("child");
    var runner = runner();
    var recorder = new Recorder();
    try (var threads = Executors.newSingleThreadExecutor()) {
      var result =
          threads.submit(
              () -> runner.run(fixture("parent-wait", pid.toString(), fixturePath()), recorder));
      long childPid = -1;
      try {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(pid) && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(Files.exists(pid));
        childPid = Long.parseLong(Files.readString(pid));
        runner.cancel();
        assertInstanceOf(ProcessRunner.Cancelled.class, result.get(10, TimeUnit.SECONDS));
        assertTrue(recorder.finished.await(10, TimeUnit.SECONDS));
        assertFalse(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false));
      } finally {
        runner.cancel();
        if (childPid > 0) ProcessHandle.of(childPid).ifPresent(ProcessHandle::destroyForcibly);
      }
    }
  }

  @Test
  void theResultAndTheFinalParseEqualWhatProcessRunnerProduces() {
    String stdout =
        "{\"command\":\"fetch snapshot\",\"event\":\"started\",\"server\":\"main\"}\n"
            + "{\"event\":\"finished\",\"path\":\".ae/snapshots/"
            + "a".repeat(64)
            + ".json\"}\n";
    var plain =
        assertInstanceOf(
            ProcessRunner.Completed.class, new ProcessRunner(10_000).run(fixture("args", stdout)));
    var recorder = new Recorder();
    var streamed =
        assertInstanceOf(
            ProcessRunner.Completed.class, runner().run(fixture("args", stdout), recorder));
    assertEquals(plain.stdout(), streamed.stdout());
    assertEquals(plain.stderr(), streamed.stderr());
    assertCompletedLifecycle(plain.lifecycle());
    assertCompletedLifecycle(streamed.lifecycle());
    assertEquals(
        FetchSnapshotEvents.parse(plain.stdout(), 0, "main"),
        FetchSnapshotEvents.parse(streamed.stdout(), 0, "main"));
    assertInstanceOf(
        FetchSnapshotEvents.Stored.class, FetchSnapshotEvents.parse(streamed.stdout(), 0, "main"));
    assertEquals(2, recorder.events.size());
  }

  @Test
  void aNullListenerRunsExactlyAsProcessRunnerDoes() {
    var result = runner().run(fixture("args", "plain"), null);
    assertEquals("plain", assertInstanceOf(ProcessRunner.Completed.class, result).stdout());
  }
}
