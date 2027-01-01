package org.assemblyengine.studio.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.lifecycle.QuitCoordinator.PreparedClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QuitCoordinatorTest {
  @Test
  void waitsForEachWindowAndStopsOnCancellation() {
    var coordinator = coordinator();
    var events = new ArrayList<String>();
    var first = new AtomicReference<Consumer<PreparedClose>>();
    coordinator.register(reply -> {
      events.add("first");
      first.set(reply);
    });
    coordinator.register(reply -> {
      events.add("second");
      reply.accept(null);
    });
    coordinator.register(reply -> {
      events.add("third");
      reply.accept(new PreparedClose(() -> true, () -> {}));
    });
    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    assertEquals(List.of("first"), events);
    first.get().accept(new PreparedClose(() -> true, () -> {}));
    assertEquals(List.of("first", "second", "cancel"), events);
    first.get().accept(new PreparedClose(() -> true, () -> {}));
    assertEquals(List.of("first", "second", "cancel"), events);
  }

  @Test
  void includesNewWindowsAndRejectsConcurrentRequests() {
    var coordinator = coordinator();
    var events = new ArrayList<String>();
    var pending = new AtomicReference<Consumer<PreparedClose>>();
    var unregister = coordinator.register(pending::set);
    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    coordinator.requestQuit(() -> events.add("unexpected"), () -> events.add("busy"));
    coordinator.register(reply -> {
      events.add("new");
      reply.accept(new PreparedClose(() -> true, () -> {}));
    });
    unregister.run();
    assertEquals(List.of("busy", "new", "complete"), events);
    pending.get().accept(new PreparedClose(() -> true, () -> {}));
    assertEquals(List.of("busy", "new", "complete"), events);
  }

  @Test
  void permitsRetryAfterCancellation() {
    var coordinator = coordinator();
    var events = new ArrayList<String>();
    var unregister = coordinator.register(reply -> reply.accept(null));
    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    unregister.run();
    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    assertEquals(List.of("cancel", "complete"), events);
  }

  @Test
  void commitsOnlyAfterEveryWindowHasPrepared() {
    var coordinator = coordinator();
    var events = new ArrayList<String>();
    coordinator.register(reply -> {
      events.add("first prepared");
      reply.accept(new PreparedClose(() -> true, () -> events.add("first closed")));
    });
    coordinator.register(reply -> {
      events.add("second prepared");
      reply.accept(new PreparedClose(() -> true, () -> events.add("second closed")));
    });
    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    assertEquals(
        List.of("first prepared", "second prepared", "first closed", "second closed", "complete"),
        events);
  }

  @Test
  void validatesAllBeforeAnyCommit() {
    var coordinator = coordinator();
    var events = new ArrayList<String>();
    coordinator.register(
        reply -> reply.accept(new PreparedClose(() -> true, () -> events.add("first closed"))));
    coordinator.register(
        reply -> reply.accept(new PreparedClose(() -> false, () -> events.add("second closed"))));
    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    assertEquals(List.of("cancel"), events);
  }

  @Test
  void stopsRegisteredChildrenAfterCommitAndBeforeCompleting(@TempDir Path directory)
      throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var process = ChildProcessFixtures.startReady(directory, "wait");
    children.register("wait", process, ChildProcesses.StopStrategy.closeInput());
    var events = new ArrayList<String>();
    // Direct executors keep the test on one thread; the production defaults move the stop off the
    // event thread and back.
    var coordinator = new QuitCoordinator(children, Runnable::run, Runnable::run);
    coordinator.register(
        reply -> reply.accept(new PreparedClose(() -> true, () -> events.add("closed"))));

    coordinator.requestQuit(
        () -> events.add(process.isAlive() ? "complete with child alive" : "complete"),
        () -> events.add("cancel"));

    assertEquals(List.of("closed", "complete"), events);
  }

  @Test
  void leavesChildrenRunningWhenQuitIsCancelled(@TempDir Path directory) throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var process = ChildProcessFixtures.startReady(directory, "wait");
    try {
      children.register("wait", process, ChildProcesses.StopStrategy.closeInput());
      var events = new ArrayList<String>();
      var coordinator = new QuitCoordinator(children, Runnable::run, Runnable::run);
      coordinator.register(reply -> reply.accept(new PreparedClose(() -> false, () -> {})));

      coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));

      assertEquals(List.of("cancel"), events);
      assertTrue(process.isAlive());
    } finally {
      process.destroyForcibly();
    }
  }

  @Test
  void holdsQuitClaimedWhileChildrenStop(@TempDir Path directory) throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var process = ChildProcessFixtures.startReady(directory, "wait");
    children.register("wait", process, ChildProcesses.StopStrategy.closeInput());
    var stop = new AtomicReference<Runnable>();
    var coordinator = new QuitCoordinator(children, stop::set, Runnable::run);
    var events = new ArrayList<String>();
    coordinator.register(reply -> reply.accept(new PreparedClose(() -> true, () -> {})));

    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    coordinator.requestQuit(() -> events.add("unexpected"), () -> events.add("busy"));

    assertEquals(List.of("busy"), events);
    assertTrue(process.isAlive());
    stop.get().run();
    assertFalse(process.isAlive());
    assertEquals(List.of("busy", "complete"), events);
  }

  @Test
  void attemptsEveryConfirmedCloseDespiteDisposalFailure(@TempDir Path directory) throws Exception {
    var children = new ChildProcesses(ChildProcesses.Waits.DEFAULT);
    var process = ChildProcessFixtures.startReady(directory, "wait");
    try {
      children.register("wait", process, ChildProcesses.StopStrategy.closeInput());
      var events = new ArrayList<String>();
      var coordinator = new QuitCoordinator(children, Runnable::run, Runnable::run);
      var unregisterSecond = new AtomicReference<Runnable>();
      coordinator.register(done ->
          done.accept(
              new PreparedClose(
                  () -> true,
                  () -> {
                    events.add("first closed");
                    unregisterSecond.get().run();
                    throw new IllegalStateException("agent UI disposal failed");
                  })));
      unregisterSecond.set(
          coordinator.register(done ->
              done.accept(new PreparedClose(() -> true, () -> events.add("second closed")))));

      coordinator.requestQuit(
          () -> events.add(process.isAlive() ? "child still alive" : "complete"),
          () -> events.add("cancel"));

      assertEquals(List.of("first closed", "second closed", "complete"), events);
    } finally {
      process.destroyForcibly();
    }
  }

  @Test
  void deadlineDoesNotStartUntilEveryApprovalAndValidationSucceeds() {
    var deadline = new AtomicReference<Runnable>();
    var reply = new AtomicReference<Consumer<PreparedClose>>();
    var events = new ArrayList<String>();
    var coordinator =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            Runnable::run,
            Runnable::run,
            expired -> {
              deadline.set(expired);
              return () -> {};
            });
    coordinator.register(reply::set);
    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));

    assertNull(deadline.get());
    reply.get().accept(new PreparedClose(() -> false, () -> events.add("closed")));

    assertNull(deadline.get());
    assertEquals(List.of("cancel"), events);
  }

  @Test
  void deadlineCompletesOnceEvenIfChildShutdownHasNotReturned() {
    var deadline = new AtomicReference<Runnable>();
    var stop = new AtomicReference<Runnable>();
    var events = new ArrayList<String>();
    var coordinator =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            stop::set,
            Runnable::run,
            expired -> {
              deadline.set(expired);
              return () -> events.add("deadline cancelled");
            });
    coordinator.register(
        done -> done.accept(new PreparedClose(() -> true, () -> events.add("closed"))));

    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"));
    assertEquals(List.of("closed"), events);
    deadline.get().run();
    deadline.get().run();
    stop.get().run();
    coordinator.requestQuit(() -> events.add("duplicate"), () -> events.add("busy"));

    assertEquals(List.of("closed", "deadline cancelled", "complete", "busy"), events);
  }

  @Test
  void deadlineAlsoCoversFinalCleanupAndIgnoresItsLateCompletion() {
    var deadline = new AtomicReference<Runnable>();
    var cleanup = new AtomicReference<Runnable>();
    var events = new ArrayList<String>();
    var coordinator =
        new QuitCoordinator(
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            Runnable::run,
            Runnable::run,
            expired -> {
              deadline.set(expired);
              return () -> {};
            });

    coordinator.requestQuit(() -> events.add("complete"), () -> events.add("cancel"), cleanup::set);
    assertTrue(events.isEmpty());
    deadline.get().run();
    cleanup.get().run();
    cleanup.get().run();

    assertEquals(List.of("complete"), events);
  }

  @Test
  void finalCleanupFailureStillCompletesExactlyOnce() {
    var events = new ArrayList<String>();
    var coordinator = coordinator();
    coordinator.requestQuit(
        () -> events.add("complete"),
        () -> events.add("cancel"),
        done -> {
          throw new IllegalStateException("preference executor rejected cleanup");
        });

    coordinator.requestQuit(() -> events.add("duplicate"), () -> events.add("busy"));
    assertEquals(List.of("complete", "busy"), events);
  }

  @Test
  void aFailedFinalCleanupIsLoggedWithoutItsMessage() throws Exception {
    var log = new CapturedLog();

    coordinator()
        .requestQuit(
            () -> {},
            () -> {},
            done -> {
              throw new IllegalStateException("private detail of the cleanup");
            });

    log.await("Final quit cleanup failed; continuing exit");
    var entry = log.from(QuitCoordinator.class).getFirst();
    assertTrue(entry.contains(" ERROR "), entry);
    assertTrue(entry.contains("java.lang.IllegalStateException"), entry);
    assertFalse(entry.contains("private detail"), entry);
  }

  private static QuitCoordinator coordinator() {
    return new QuitCoordinator(
        new ChildProcesses(ChildProcesses.Waits.DEFAULT), Runnable::run, Runnable::run);
  }
}
