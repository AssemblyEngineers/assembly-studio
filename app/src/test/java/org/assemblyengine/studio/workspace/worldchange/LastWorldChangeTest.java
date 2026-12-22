package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.run.CommandRunFollowing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The result the Plan pane is handed, from real runs of a controlled command.
class LastWorldChangeTest {
  private static final String PLAN = "\"plan_id\":\"%s\"";

  /// These commands ask for no follow-up, so reaching the server again is a mistake.
  private static final OperationFollowThrough.Runner NO_READS =
      new OperationFollowThrough.Runner() {
        public void read(
            List<Invocation> reads,
            String staged,
            Consumer<OperationFollowThrough.ReadResult> done) {
          throw new AssertionError("No read was chosen");
        }

        public void check(Invocation check, Consumer<CheckEvents.Result> done) {
          throw new AssertionError("No check was chosen");
        }
      };

  private static ProcessRunner.Result finished(String plan) {
    var id = PLAN.formatted(plan);
    return new ProcessRunner.Completed(
        "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\","
            + id
            + "}\n{\"event\":\"finished\","
            + id
            + ",\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\","
            + "\"cells\":2}\n",
        "",
        ProcessLifecycleFixtures.exited());
  }

  private static MutationEvidence.Result recorded() {
    return new MutationEvidence.Result(
        Instant.parse("2026-07-03T18:10:00Z"),
        MutationEvidence.Status.CONSISTENT,
        "reason",
        null,
        null,
        List.of(),
        List.of(),
        List.of());
  }

  private static void await(String what, BooleanSupplier ready) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (true) {
      var seen = new boolean[1];
      SwingUtilities.invokeAndWait(() -> seen[0] = ready.getAsBoolean());
      if (seen[0]) return;
      assertTrue(System.nanoTime() < end, what);
      Thread.sleep(10);
    }
  }

  private static CommandRunFollowing.Updates into(LastWorldChange last) {
    return new CommandRunFollowing.Updates() {
      public void planRuns(List<LocalCommandRuns.Entry> runs) {}

      public void runsChanged(
          List<LocalCommandRuns.Entry> history, LocalCommandRuns.Entry rendering) {}

      public void resultsChanged() {}

      public void fetched(RenderBatch.Result report) {}

      public void plansFinished(List<LocalCommandRuns.Entry> runs) {}

      public void savedFilesMayHaveChanged() {}

      public void worldCommandRunning() {
        last.running();
      }

      public void worldCommandFinished(MutationRuns.Run run) {
        last.finished(run);
      }

      public void ownershipChanged(boolean worldCommandActive) {}
    };
  }

  @Test
  void aResultGoesAwayWhileTheNextCommandRunsAndIsReplacedWhenItEnds(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var second = new CountDownLatch(1);
    var started = new AtomicInteger();
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    if (started.incrementAndGet() == 2)
                      try {
                        second.await();
                      } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                      }
                    return finished(plan.id());
                  }

                  public void cancel() {}
                },
            Duration.ofMinutes(1),
            (review, outcome) -> recorded());
    var root = fixture.site.toRealPath();
    var verification =
        new SiteOperationVerification(root, NO_READS, null, state -> {}, ignored -> {}, () -> {});
    var shown = new AtomicReference<WorldChangeResult>();
    var last =
        new LastWorldChange(
            new OperationVerificationCommand(verification, true, text -> false), shown::set);
    var following = new CommandRunFollowing(root, new LocalCommandRuns(), runs, into(last));
    var stop = new Runnable[1];
    SwingUtilities.invokeAndWait(() -> stop[0] = following.watch());
    try {
      submit(runs, fixture, plan.id());
      await("the first result", () -> shown.get() != null);
      assertEquals("Applied, not checked yet", shown.get().headline());
      assertEquals(plan.id(), shown.get().plan());

      submit(runs, fixture, plan.id());
      await("the running command to clear it", () -> started.get() == 2 && shown.get() == null);
      SwingUtilities.invokeAndWait(() -> last.checked(null));
      assertNull(shown.get(), "a check of the earlier command says nothing while another runs");

      second.countDown();
      await("the second result", () -> shown.get() != null);
      assertEquals("Applied, not checked yet", shown.get().headline());
    } finally {
      second.countDown();
      SwingUtilities.invokeAndWait(stop[0]);
    }
  }

  private static void submit(MutationRuns runs, StagedOperationFixture fixture, String plan)
      throws Exception {
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY,
            fixture.engines.current().orElseThrow(),
            fixture.site,
            fixture.config,
            "sandbox",
            plan);
    runs.submit(review, ReadChoice.NONE, Runnable::run, settled -> {});
  }
}
