package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;

class ProposalWorkTest {
  @Test
  void anExclusiveStepRetiresAnAlreadyQueuedRefreshAndReleasesBeforePublication()
      throws InterruptedException {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var published = new ArrayList<String>();
    try (var work = new ProposalWork(events::add)) {
      work.refresh(() -> "old review", (value, failure) -> published.add(value));
      var old = next(events);
      work.step(
          () -> "checkpoint saved",
          () -> assertTrue(work.busy()),
          (value, failure) -> {
            assertNull(failure);
            assertFalse(work.busy());
            published.add(value);
          });

      old.run();
      next(events).run();
      assertEquals(List.of("checkpoint saved"), published);
    }
  }

  @Test
  void onlyTheLatestRefreshPublishesAndCloseRetiresAnAlreadyQueuedAnswer()
      throws InterruptedException {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var published = new ArrayList<String>();
    Runnable afterClose;
    try (var work = new ProposalWork(events::add)) {
      work.refresh(() -> "old", (value, failure) -> published.add(value));
      var old = next(events);
      work.refresh(() -> "current", (value, failure) -> published.add(value));
      old.run();
      next(events).run();

      work.refresh(() -> "closed", (value, failure) -> published.add(value));
      afterClose = next(events);
    }
    afterClose.run();
    assertEquals(List.of("current"), published);
  }

  @Test
  void aBurstOfRefreshesReadsOnlyTheActiveAndLatestRevisions() throws Exception {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var reads = new ArrayList<Integer>();
    var answers = new ArrayList<Integer>();
    var started = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    try (var work = new ProposalWork(events::add)) {
      work.refresh(
          () -> {
            reads.add(1);
            started.complete(null);
            release.join();
            return 1;
          },
          (value, problem) -> answers.add(value));
      started.get(5, TimeUnit.SECONDS);
      for (int revision = 2; revision <= 100; revision++) {
        int captured = revision;
        work.refresh(
            () -> {
              reads.add(captured);
              return captured;
            },
            (value, problem) -> answers.add(value));
      }
      release.complete(null);
      next(events).run();
      next(events).run();
      assertEquals(List.of(100), answers);
      assertEquals(List.of(1, 100), reads);
    } finally {
      release.complete(null);
    }
  }

  @Test
  void aDecisionRetiresThePendingReadBeforeItTouchesDisk() throws Exception {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var reads = new ArrayList<String>();
    try (var work = new ProposalWork(events::add)) {
      work.refresh(() -> "first", (value, problem) -> {});
      var active = next(events);
      work.refresh(() -> reads.add("retired"), (value, problem) -> {});
      work.step(() -> reads.add("decision"), () -> {}, (value, problem) -> {});
      active.run();
      next(events).run();
      assertEquals(List.of("decision"), reads);
    }
  }

  @Test
  void aRefreshSupersededWhileWaitingForAdmissionNeverWrites() throws Exception {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var admission = new AtomicReference<Consumer<SessionOperations.Token>>();
    var attempts = new ArrayList<String>();
    try (var work = new ProposalWork(events::add)) {
      work.refresh(
          () -> "old",
          value ->
              Optional.of(() -> {
                attempts.add("write " + value);
                return value;
              }),
          admission::set,
          (value, failure) -> attempts.add("publish " + value));
      next(events).run();
      work.refresh(() -> "current", (value, failure) -> attempts.add("publish " + value));
      admission.get().accept(null);
      next(events).run();

      assertEquals(List.of("publish current"), attempts);
    }
  }

  @Test
  void closingBeforeTheReadIsPublishedNeverReservesOrWritesACheckpoint() throws Exception {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var attempts = new ArrayList<String>();
    Runnable deliver;
    try (var work = new ProposalWork(events::add)) {
      work.prepareWrite(
          () -> () -> attempts.add("write"),
          admitted -> attempts.add("reserve"),
          () -> assertTrue(work.busy()),
          (value, failure) -> attempts.add("publish"));
      deliver = next(events);
      assertTrue(work.busy());
    }
    deliver.run();
    assertTrue(attempts.isEmpty());
  }

  @Test
  void anAdmittedWriteFinishesEvenAfterDisposal() throws Exception {
    BlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    var writing = new CompletableFuture<Void>();
    var release = new java.util.concurrent.CountDownLatch(1);
    var committed = new CompletableFuture<Boolean>();
    try (var work = new ProposalWork(events::add)) {
      work.prepareWrite(
          () ->
              () -> {
                writing.complete(null);
                try {
                  return committed.complete(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                  committed.completeExceptionally(interrupted);
                  throw interrupted;
                }
              },
          admitted -> admitted.accept(null),
          () -> {},
          (value, failure) -> {
            throw new AssertionError("The window is closed.");
          });
      next(events).run();
      writing.get(5, TimeUnit.SECONDS);
      assertTrue(work.busy());
    } finally {
      release.countDown();
    }
    assertTrue(committed.get(5, TimeUnit.SECONDS));
    next(events).run();
  }

  private static Runnable next(BlockingQueue<Runnable> events) throws InterruptedException {
    var event = events.poll(5, TimeUnit.SECONDS);
    assertNotNull(event, "the worker posts a completion");
    return event;
  }
}
