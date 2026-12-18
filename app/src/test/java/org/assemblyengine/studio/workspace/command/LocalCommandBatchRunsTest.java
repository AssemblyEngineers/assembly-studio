package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.LateProcess;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.junit.jupiter.api.Test;

class LocalCommandBatchRunsTest {
  private static final Path SITE = Path.of("/site");
  private static final List<Invocation> INPUTS =
      List.of(
          RenderGeneration.invocation(
              Path.of("/ae"), SITE, "p-5160af9d302b9546", "assets.zip", "iso", "change"),
          RenderGeneration.invocation(
              Path.of("/ae"), SITE, "p-5160af9d302b9546", "assets.zip", "top", "change"));

  private static LocalCommandRuns owner(SiteCommandOwnership ownership) {
    return new LocalCommandRuns(ownership);
  }

  private static SiteCommandOwnership ownership() {
    return new SiteCommandOwnership(p -> p.toAbsolutePath().normalize());
  }

  private static RenderBatch.Result result(ProcessRunner.Lifecycle lifecycle, String text) {
    return new RenderBatch.Result(
        List.of(
            new RenderBatch.Child(
                INPUTS.get(0),
                RenderBatch.Status.STOPPED,
                new CommandReport("summary", text, "err", lifecycle)),
            new RenderBatch.Child(INPUTS.get(1), RenderBatch.Status.NOT_STARTED, null)),
        false,
        false);
  }

  private static LocalCommandRuns.BatchRun run(
      java.util.function.Supplier<RenderBatch.Result> execute, Runnable cancel) {
    return new LocalCommandRuns.BatchRun() {
      public List<Invocation> invocations() {
        return INPUTS;
      }

      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
        return execute.get();
      }

      public void cancel() {
        cancel.run();
      }
    };
  }

  private static ProcessRunner.Lifecycle exited() {
    return new ProcessRunner.Lifecycle(
        ProcessRunner.Launch.LAUNCHED,
        ProcessRunner.DirectTermination.EXIT_OBSERVED,
        ProcessRunner.Descendants.NONE_OBSERVED,
        true);
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("timed out");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  private static void done(LocalCommandRuns.Entry entry) throws Exception {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (entry.running() && System.nanoTime() < until) Thread.sleep(5);
    assertFalse(entry.running());
  }

  @Test
  void preflightOwnsSiteAndCancellationPreventsLaunch() throws Exception {
    var ownership = ownership();
    var owner = owner(ownership);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var ran = new AtomicBoolean();
    var entry =
        owner.submitBatch(
            "batch",
            INPUTS,
            run(
                () -> {
                  ran.set(true);
                  return result(exited(), "x");
                },
                () -> {}),
            10000,
            () -> {
              entered.countDown();
              await(release);
              return null;
            });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTrue(ownership.blocked(SITE));
      assertFalse(owner.prepareQuit());
      assertNull(ownership.acquire(SITE));
      entry.cancel(false);
    } finally {
      release.countDown();
    }
    done(entry);
    assertFalse(ran.get());
    assertEquals(ProcessRunner.Launch.NOT_LAUNCHED, entry.report().lifecycle().launch());
    assertEquals(2, entry.batchReport().children().size());
    assertTrue(
        entry.batchReport().children().stream()
            .allMatch(c -> c.status() == RenderBatch.Status.NOT_STARTED));
  }

  @Test
  void leaseSpansBatchAndHistoryRetainsStructuredEvidence() throws Exception {
    var ownership = ownership();
    var owner = owner(ownership);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var entry =
        owner.submitBatch(
            "batch",
            INPUTS,
            run(
                () -> {
                  entered.countDown();
                  await(release);
                  return result(exited(), "child output");
                },
                () -> {}),
            10000,
            () -> null);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTrue(ownership.blocked(SITE));
      assertNull(ownership.acquire(SITE));
      assertThrows(
          IllegalStateException.class,
          () ->
              owner.submit(
                  "single",
                  INPUTS.get(0),
                  new LocalCommandPanel.Run() {
                    public CommandReport run(Invocation i) {
                      return new CommandReport("", "", "");
                    }

                    public void cancel() {}
                  },
                  10000));
    } finally {
      release.countDown();
    }
    done(entry);
    assertNull(entry.report());
    assertEquals(INPUTS, entry.invocations);
    assertEquals(
        INPUTS,
        entry.batchReport().children().stream().map(RenderBatch.Child::invocation).toList());
    assertTrue(entry.preview().contains(INPUTS.get(1).preview()));
    assertTrue(entry.resultText().contains("child output"));
    assertEquals(List.of(entry), owner.history(SITE, "batch"));
    assertFalse(ownership.blocked(SITE));
  }

  @Test
  void unknownAndMismatchedResultKeepOwnership() throws Exception {
    var ownership = ownership();
    var owner = owner(ownership);
    var entry =
        owner.submitBatch(
            "batch",
            INPUTS,
            run(() -> result(ProcessRunner.Lifecycle.unknown(), "evidence"), () -> {}),
            10000,
            () -> null);
    done(entry);
    assertTrue(entry.releaseBlocked());
    assertTrue(ownership.blocked(SITE));
    assertFalse(owner.prepareQuit());
    var other = owner(ownership());
    var bad =
        other.submitBatch(
            "batch",
            INPUTS,
            run(() -> new RenderBatch.Result(List.of(), false, false), () -> {}),
            10000,
            () -> null);
    done(bad);
    assertTrue(bad.releaseBlocked());
    assertTrue(bad.report().summary().contains("uncertain"));
    assertNull(bad.batchReport());
    assertTrue(bad.preview().contains(INPUTS.get(1).preview()));
    assertFalse(bad.resultText().contains("Not started"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            other.submitBatch(
                "batch", List.of(INPUTS.get(0)), run(() -> null, () -> {}), 10000, () -> null));
    assertThrows(
        IllegalArgumentException.class,
        () -> other.submitBatch("batch", List.of(), run(() -> null, () -> {}), 10000, () -> null));
  }

  @Test
  void releaseWaitsForEveryUnsettledBatchProcess() throws Exception {
    var owner = owner(ownership());
    try (var first = new LateProcess(false);
        var last = new LateProcess(false)) {
      var entry =
          owner.submitBatch(
              "batch",
              INPUTS,
              run(
                  () ->
                      new RenderBatch.Result(
                          List.of(
                              lateChild(INPUTS.getFirst(), first),
                              lateChild(INPUTS.getLast(), last)),
                          false,
                          false),
                  () -> {}),
              10000,
              () -> null);
      CommandRunTestSignals.awaitCompletion(entry);
      var report = entry.batchReport();
      first.exitFirst();
      first.exitLast();
      report
          .children()
          .getFirst()
          .report()
          .lifecycle()
          .terminationConfirmation()
          .orElseThrow()
          .toCompletableFuture()
          .get(5, TimeUnit.SECONDS);
      assertFalse(owner.prepareQuit());
      last.exitFirst();
      CommandRunTestSignals.awaitHistoryChange(
          owner, () -> !owner.active(), last::exitLast, "the last batch process exit");
      assertTrue(owner.prepareQuit());
      assertTrue(report.releaseBlocked());
      assertFalse(entry.succeeded());
    }
  }

  private static RenderBatch.Child lateChild(Invocation invocation, LateProcess process) {
    var lifecycle = process.runner().run(invocation).lifecycle();
    return new RenderBatch.Child(
        invocation,
        RenderBatch.Status.STOPPED,
        new CommandReport("Outcome unknown", "", "", lifecycle));
  }

  @Test
  void deadlineCancelsBatchAndPreflightRefusalRetainsNotStarted() throws Exception {
    var owner = owner(ownership());
    var entered = new CountDownLatch(1);
    var cancelled = new CountDownLatch(1);
    var entry =
        owner.submitBatch(
            "batch",
            INPUTS,
            run(
                () -> {
                  entered.countDown();
                  await(cancelled);
                  return result(exited(), "");
                },
                cancelled::countDown),
            50,
            () -> null);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTrue(cancelled.await(5, TimeUnit.SECONDS));
      done(entry);
      assertTrue(entry.deadlineReached());
    } finally {
      cancelled.countDown();
    }
    var refused =
        owner.submitBatch(
            "batch",
            INPUTS,
            run(() -> fail("should not run"), () -> {}),
            10000,
            () -> "Plan changed");
    done(refused);
    assertTrue(refused.report().summary().contains("Plan changed"));
    assertEquals(RenderBatch.Status.NOT_STARTED, refused.batchReport().children().get(0).status());
  }

  @Test
  void evictsCompletedBatchByCountAndText() throws Exception {
    var owner = new LocalCommandRuns(ownership(), 1, 100000);
    var first =
        owner.submitBatch(
            "batch", INPUTS, run(() -> result(exited(), "one"), () -> {}), 10000, () -> null);
    done(first);
    var second =
        owner.submitBatch(
            "batch", INPUTS, run(() -> result(exited(), "two"), () -> {}), 10000, () -> null);
    done(second);
    assertEquals(List.of(second), owner.history(SITE, "batch"));
    var small = new LocalCommandRuns(ownership(), 100, 1);
    var large =
        small.submitBatch(
            "batch", INPUTS, run(() -> result(exited(), "text"), () -> {}), 10000, () -> null);
    done(large);
    assertTrue(small.history(SITE, "batch").isEmpty());
  }
}
