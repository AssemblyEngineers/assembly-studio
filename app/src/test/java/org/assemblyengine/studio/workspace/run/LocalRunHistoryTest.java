package org.assemblyengine.studio.workspace.run;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FormatCheck;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalRunHistoryTest {
  private Path site;

  @BeforeEach
  void openSite(@TempDir Path directory) throws IOException {
    site = directory.toRealPath();
  }

  @Test
  void onlyDetachedWorkCanBeOpenedWhileActive() throws Exception {
    var owner = new LocalCommandRuns();
    var checking = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var launches = new AtomicInteger();
    var entry =
        owner.submitChecked(
            "planGeneration",
            plan(site),
            () -> {
              launches.incrementAndGet();
              throw new AssertionError("Cancelled before launch");
            },
            20_000,
            () -> {
              checking.countDown();
              await(release);
              return null;
            });
    var log = new RunLog();
    try {
      await(checking);
      onEdt(() -> {
        log.refreshLocalRuns(owner.runHistoryForCanonical(site));
        log.selectLocal(entry);
        assertTrue(log.runs().isEmpty(), "The foreground dialog owns the running command.");
        assertTrue(CommandTestHooks.background(entry));
        assertEquals(List.of(entry), owner.runHistoryForCanonical(site));
        assertTrue(owner.runHistoryForCanonical(site.resolve("other")).isEmpty());
        log.refreshLocalRuns(owner.runHistoryForCanonical(site));
        assertTrue(RunLog.summary(log.selected()).startsWith("Waiting to start"));
        assertTrue(log.cancellable());
        log.clearFinished();
        assertSame(entry, log.selected().localEntry());
        log.cancelSelected();
        assertFalse(log.cancellable());
        assertEquals(RunLog.State.RUNNING, log.selected().state());
        return null;
      });
    } finally {
      release.countDown();
    }
    awaitCompletion(entry);
    onEdt(() -> {
      var selected = log.selected();
      log.refreshLocalRuns(owner.runHistoryForCanonical(site));
      assertSame(selected, log.selected());
      assertEquals(RunLog.State.CANCELLED, selected.state());
      return null;
    });
    assertEquals(0, launches.get());
  }

  @Test
  void anOlderResultArrivingLateKeepsItsPlaceAndTheCurrentSelection() throws Exception {
    var owner = new LocalCommandRuns();
    var older = finishedPlan(owner);
    var newer = finishedPlan(owner);
    var log = new RunLog();
    onEdt(() -> {
      log.refreshLocalRuns(List.of(newer));
      var selected = log.selected();
      var changed = new AtomicInteger();
      log.onChange(changed::incrementAndGet);
      log.refreshLocalRuns(owner.runHistoryForCanonical(site));
      assertEquals(List.of(newer, older), log.runs().stream().map(RunLog.Run::localEntry).toList());
      assertSame(selected, log.selected());
      var earlier = log.runs().getLast();
      log.refreshLocalRuns(owner.runHistoryForCanonical(site));
      assertSame(earlier, log.runs().getLast());
      assertEquals(1, changed.get(), "An unchanged history leaves the Run pane alone.");
      return null;
    });
  }

  @Test
  void aResultOpenedFromFindingsBeforeTheHistoryRefreshStaysCleared() throws Exception {
    var owner = new LocalCommandRuns();
    var entry = finishedPlan(owner);
    var log = new RunLog();
    onEdt(() -> {
      log.selectLocal(entry);
      assertSame(entry, log.selected().localEntry());
      log.clearFinished();
      log.refreshLocalRuns(owner.runHistoryForCanonical(site));
      assertTrue(log.runs().isEmpty());
      assertEquals(List.of(entry), owner.runHistoryForCanonical(site));

      log.selectLocal(entry);
      var selected = log.selected();
      log.refreshLocalRuns(owner.runHistoryForCanonical(site));
      assertEquals(List.of(selected), log.runs());
      assertSame(entry, selected.localEntry());
      return null;
    });
  }

  @Test
  void localRowsFollowOwnerRetentionAndLeaveOtherOriginsInTheLog() throws Exception {
    var owner = CommandTestHooks.runs(RunLog.MAX_RUNS + 1, CommandTestHooks.TEXT_LIMIT);
    var first = finishedPlan(owner);
    for (int i = 0; i < RunLog.MAX_RUNS; i++) finishedPlan(owner);
    var log = new RunLog();
    var recorded =
        onEdt(() -> {
          var replay = log.record("Recorded fetch", "command", List.of());
          log.refreshLocalRuns(owner.runHistoryForCanonical(site));
          assertEquals(RunLog.MAX_RUNS + 2, log.runs().size());
          assertTrue(replay.recorded());
          log.selectLocal(first);
          return replay;
        });
    var newer = finishedPlan(owner);
    awaitState(() -> !first.retained(), "the owner's oldest result to be evicted");
    onEdt(() -> {
      log.refreshLocalRuns(owner.runHistoryForCanonical(site));
      assertEquals(RunLog.MAX_RUNS + 2, log.runs().size());
      assertTrue(log.runs().stream().noneMatch(run -> run.localEntry() == first));
      assertTrue(log.runs().contains(recorded));
      assertSame(newer, log.selected().localEntry());
      return null;
    });
  }

  @Test
  void aReceiptCheckKeepsItsReviewedReceiptAndAReportOnlyResultKeepsItsSummary() throws Exception {
    var owner = new LocalCommandRuns();
    var invocation =
        CheckEvidence.invocation(site.resolve("ae"), site, "r-000000000001", "a".repeat(64));
    var observedExit =
        new ProcessRunner.Lifecycle(
            ProcessRunner.Launch.LAUNCHED,
            ProcessRunner.DirectTermination.EXIT_OBSERVED,
            ProcessRunner.Descendants.NONE_OBSERVED,
            true);
    var checked =
        new CommandReport(
            "Receipt matches world snapshot.",
            "",
            "",
            observedExit,
            new CommandReport.Check(new CheckEvents.Landed("p-0123456789abcdef", null, null)));
    var check = finish(owner, "checkEvidence", invocation, checked);
    var formatting = new CommandReport("One saved file needs formatting.", "", "", observedExit);
    var format =
        finish(owner, "formatCheck", FormatCheck.invocation(site.resolve("ae"), site), formatting);
    var log = new RunLog();
    onEdt(() -> {
      log.refreshLocalRuns(owner.runHistoryForCanonical(site));
      assertSame(format, log.selected().localEntry());
      assertEquals("Check formatting", log.selected().title());
      assertEquals(RunLog.State.FINISHED, log.selected().state());
      assertTrue(RunLog.summary(log.selected()).startsWith("Result available"));
      assertTrue(format.resultText().startsWith(formatting.summary()));

      log.selectLocal(check);
      assertEquals("Check applied change", log.selected().title());
      assertEquals(RunLog.State.FINISHED, log.selected().state());
      assertEquals(invocation.preview(), log.selected().command());
      assertNull(check.resultActionLabel(), "Inspection in Run cannot start a second command.");
      return null;
    });
  }

  private LocalCommandRuns.Entry finishedPlan(LocalCommandRuns owner) throws InterruptedException {
    var outcome =
        new PlanEvents.Finished("p-0123456789abcdef", ".ae/plans/p-0123456789abcdef", List.of());
    var report =
        new CommandReport(
            "Plan created.",
            "",
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            new CommandReport.Plan(outcome));
    return finish(owner, "planGeneration", plan(site), report);
  }

  private static LocalCommandRuns.Entry finish(
      LocalCommandRuns owner, String operation, Invocation command, CommandReport report)
      throws InterruptedException {
    var entry =
        owner.submit(
            operation,
            command,
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation invocation) {
                return report;
              }

              public void cancel() {}
            },
            20_000);
    awaitCompletion(entry);
    return entry;
  }

  private static Invocation plan(Path site) {
    return new Invocation(site.resolve("ae"), site, List.of("--json", "plan"));
  }

  private static void await(CountDownLatch gate) {
    try {
      assertTrue(gate.await(10, TimeUnit.SECONDS));
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new AssertionError(failure);
    }
  }
}
