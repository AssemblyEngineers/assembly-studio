package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.BoxPlan;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.LateProcess;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandRunTestSignals;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LocalCommandRunsTest {
  private static Invocation invocation(String site) {
    return new Invocation(Path.of("/ae"), Path.of(site), List.of("--json", "fmt", "--check"));
  }

  @Test
  void cancellingDuringAFileCheckNeverStartsTheAdapter(@TempDir Path site) throws Exception {
    var owner = new LocalCommandRuns();
    var verifying = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    var constructed = new java.util.concurrent.atomic.AtomicBoolean();
    var command =
        new Invocation(site.resolve("ae"), site, List.of("--json", "check", "r-000000000001"));
    var entry =
        owner.submitChecked(
            "checkEvidence",
            command,
            () -> {
              constructed.set(true);
              throw new AssertionError("Cancelled while reading the receipt");
            },
            10000,
            () -> {
              verifying.countDown();
              try {
                assertTrue(resume.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException failure) {
                throw new AssertionError(failure);
              }
              return null;
            });
    try {
      assertTrue(verifying.await(5, TimeUnit.SECONDS));
      assertFalse(entry.launched());
      entry.cancel(false);
    } finally {
      resume.countDown();
    }
    awaitDone(entry);
    assertFalse(constructed.get());
    assertFalse(entry.launched());
    assertTrue(entry.cancellationRequested());
    assertFalse(entry.releaseBlocked());
  }

  @Test
  void refusedPlanOffersSolveWithoutMarkingRunFailed(@TempDir Path site) throws Exception {
    var owner = new LocalCommandRuns();
    java.nio.file.Files.writeString(site.resolve("site.ae"), "site example {}\n");
    var refusal =
        new PlanEvents.Refused(
            List.of(
                new EngineFinding("AE3005", "stale", "Needs solve", "grade.ae", 1L, 1L, "grade")),
            true);
    var run =
        owner.submit(
            "planGeneration",
            new Invocation(site.resolve("ae"), site, List.of("--json", "plan")),
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation ignored) {
                return new CommandReport(
                    refusal.solveNextStep(),
                    "",
                    "",
                    ProcessRunner.Lifecycle.notLaunched(),
                    new CommandReport.Plan(refusal));
              }

              public void cancel() {}
            },
            10000);
    awaitDone(run);
    assertEquals("Solve", run.resultActionLabel(), () -> run.report().summary());
    var log = new RunLog();
    RunTestHooks.selectLocal(log, run);
    assertEquals(RunLog.State.NEEDS_SOLVE, log.runs().getFirst().state());
  }

  /// A plan too large to list has no cells in its list, and that must not read as none to change.
  @Test
  void onlyAPlanThatCountsNoCellsIsAlreadyInPlace(@TempDir Path temporary) throws Exception {
    Path site = temporary.toRealPath();
    java.nio.file.Files.writeString(site.resolve("site.ae"), "site example {}\n");
    var nothing = BoxPlan.of(0, 0, 0).write(site);
    var unlisted = BoxPlan.of(320, 1, 320).write(site);

    assertNotNull(finishedPlanRun(site, nothing).inPlaceManifest());
    var large = finishedPlanRun(site, unlisted);
    assertNotNull(large.planConfirmation());
    assertNull(large.inPlaceManifest());
  }

  /// A plan command that wrote `id` and reported its one element as already in the world.
  private static LocalCommandRuns.Entry finishedPlanRun(Path site, String id) throws Exception {
    var inPlace =
        new EngineFinding(
            "AE5007", "nothing_written", "Already in the world", "grade.ae", 1L, 1L, "floor");
    var finished = new PlanEvents.Finished(id, ".ae/plans/" + id, List.of(inPlace));
    // The inputs the built plan records.
    var snapshot = "sha256:" + "0".repeat(64);
    var registry =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(
                        java.nio.file.Files.readAllBytes(
                            site.resolve(".ae/plans/" + id + "/registry.json"))));
    var run =
        new LocalCommandRuns()
            .submit(
                "planGeneration",
                new Invocation(
                    site.resolve("ae"),
                    site,
                    List.of("--json", "plan", "--snapshot", snapshot, "--registry", registry)),
                new LocalCommandPanel.Run() {
                  public CommandReport run(Invocation ignored) {
                    return new CommandReport(
                        "Planned",
                        "",
                        "",
                        ProcessRunner.Lifecycle.notLaunched(),
                        new CommandReport.Plan(finished));
                  }

                  public void cancel() {}
                },
                30_000);
    awaitDone(run);
    return run;
  }

  @Test
  void retainsCompletionAfterCancellationAndIsolatesSitesAndOperations() throws Exception {
    var owner =
        new LocalCommandRuns(new SiteCommandOwnership(path -> path.toAbsolutePath().normalize()));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancelled = new CountDownLatch(1);
    var run =
        owner.submit(
            "format",
            invocation("/site"),
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation invocation) {
                entered.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  throw new AssertionError(e);
                }
                return new CommandReport("finished", "out", "err");
              }

              public void cancel() {
                cancelled.countDown();
              }
            },
            10000);
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    assertThrows(
        IllegalStateException.class,
        () -> owner.submit("plan", invocation("/site"), command(""), 10000));
    run.cancel(false);
    assertTrue(cancelled.await(5, TimeUnit.SECONDS));
    assertTrue(run.running());
    var deadlineObserved = new CountDownLatch(1);
    run.subscribe(() -> {
      if (CommandTestHooks.deadlineReached(run)) deadlineObserved.countDown();
    });
    run.cancel(true);
    assertTrue(deadlineObserved.await(5, TimeUnit.SECONDS));
    release.countDown();
    awaitDone(run);
    assertTrue(run.cancellationRequested());
    assertEquals("out", run.report().stdout());
    assertEquals(List.of(run), owner.history(Path.of("/site"), "format"));
    assertTrue(owner.history(Path.of("/other"), "format").isEmpty());
    assertTrue(owner.history(Path.of("/site"), "plan").isEmpty());
  }

  @Test
  void boundsFinishedHistoryByCountAndTextAndRetainsExceptions() throws Exception {
    var owner =
        CommandTestHooks.runs(
            new SiteCommandOwnership(path -> path.toAbsolutePath().normalize()), 2, 100);
    var first = owner.submit("format", invocation("/a"), command("1234"), 10000);
    awaitDone(first);
    var second = owner.submit("format", invocation("/a"), command("5678"), 10000);
    awaitDone(second);
    var third = owner.submit("format", invocation("/a"), command("9"), 10000);
    awaitDone(third);
    awaitHistory(owner, 2);
    assertEquals(List.of(second, third), owner.history(Path.of("/a"), "format"));
    var budgetOwner =
        CommandTestHooks.runs(
            new SiteCommandOwnership(path -> path.toAbsolutePath().normalize()), 100, 8);
    var budgetFirst = budgetOwner.submit("format", invocation("/a"), command("1234"), 10000);
    awaitDone(budgetFirst);
    var budgetSecond = budgetOwner.submit("format", invocation("/a"), command("5678"), 10000);
    awaitDone(budgetSecond);
    var budgetThird = budgetOwner.submit("format", invocation("/a"), command("9"), 10000);
    awaitDone(budgetThird);
    awaitHistory(budgetOwner, 2);
    assertEquals(List.of(budgetSecond, budgetThird), budgetOwner.history(Path.of("/a"), "format"));
    var failing =
        owner.submit(
            "format",
            invocation("/b"),
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation invocation) {
                throw new IllegalStateException("broken");
              }

              public void cancel() {}
            },
            10000);
    awaitDone(failing);
    assertTrue(failing.report().summary().contains("uncertain"));
    assertTrue(failing.releaseBlocked());
    assertThrows(
        IllegalStateException.class,
        () -> owner.submit("plan", invocation("/b"), command(""), 10000));
  }

  @Test
  void limitsActiveSitesAndRequestsDeadlineCancellation() throws Exception {
    var owner =
        new LocalCommandRuns(new SiteCommandOwnership(path -> path.toAbsolutePath().normalize()));
    var release = new CountDownLatch(1);
    var cancellation = new CountDownLatch(1);
    var entered = new CountDownLatch(1);
    LocalCommandPanel.Run command =
        new LocalCommandPanel.Run() {
          public CommandReport run(Invocation invocation) {
            entered.countDown();
            try {
              release.await();
            } catch (InterruptedException e) {
              throw new AssertionError(e);
            }
            return new CommandReport("finished", "", "");
          }

          public void cancel() {
            cancellation.countDown();
          }
        };
    var first = owner.submit("format", invocation("/site0"), command, 10000);
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    try {
      for (int i = 1; i < CommandTestHooks.ACTIVE_LIMIT; i++)
        owner.submit("format", invocation("/site" + i), command, 10000);
      assertThrows(
          IllegalStateException.class,
          () -> owner.submit("format", invocation("/overflow"), command, 10000));
      first.cancel(true);
      assertTrue(cancellation.await(5, TimeUnit.SECONDS));
      assertTrue(CommandTestHooks.deadlineReached(first));
      assertTrue(first.running());
    } finally {
      release.countDown();
    }
    awaitDone(first);
    assertEquals("finished", first.report().summary());
    assertTrue(first.cancellationRequested());
  }

  @Test
  void quitBarrierRejectsNewRunsUntilResumed() throws Exception {
    var owner =
        new LocalCommandRuns(new SiteCommandOwnership(path -> path.toAbsolutePath().normalize()));
    assertTrue(owner.prepareQuit());
    assertThrows(
        IllegalStateException.class,
        () -> owner.submit("format", invocation("/site"), command(""), 10000));
    owner.resumeAfterQuit();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var run =
        owner.submit(
            "format",
            invocation("/site"),
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation invocation) {
                entered.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  throw new AssertionError(e);
                }
                return new CommandReport("finished", "", "");
              }

              public void cancel() {}
            },
            10000);
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    assertFalse(owner.prepareQuit());
    release.countDown();
    awaitDone(run);
    assertTrue(owner.prepareQuit());
    owner.resumeAfterQuit();
  }

  @Test
  void unconfirmedTerminationRetainsAdmissionQuitBarrierAndHistory() throws Exception {
    var owner =
        CommandTestHooks.runs(
            new SiteCommandOwnership(path -> path.toAbsolutePath().normalize()), 1, 1);
    var uncertain =
        owner.submit(
            "format",
            invocation("/uncertain"),
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation ignored) {
                return new CommandReport(
                    "termination unconfirmed",
                    "retained",
                    "",
                    org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.unknown());
              }

              public void cancel() {}
            },
            10000);
    awaitDone(uncertain);
    assertTrue(uncertain.releaseBlocked());
    assertFalse(owner.prepareQuit());
    assertThrows(
        IllegalStateException.class,
        () -> owner.submit("plan", invocation("/uncertain"), command(""), 10000));
    var other = owner.submit("format", invocation("/other"), command("finished"), 10000);
    awaitDone(other);
    assertEquals(List.of(uncertain), owner.history(Path.of("/uncertain"), "format"));
    assertTrue(owner.active());
  }

  @Test
  void closeOpensTheVerificationHoldingTheLeaseAndQuitRecoversAfterItsChildrenExit(
      @TempDir Path directory) throws Exception {
    var site = directory.toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var ownership = new SiteCommandOwnership();
    var local = new LocalCommandRuns(ownership);
    var view = openWorkspace(site, new MutationRuns(ownership), local);
    try (var process = new LateProcess(false)) {
      var run = local.submit("checkEvidence", invocation(site.toString()), command(process), 10000);
      CommandRunTestSignals.awaitCompletion(run);
      var report = run.report();
      process.exitFirst();
      assertTrue(process.awaitFirstExitObservation());
      var displayed = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        view.requestClose(() -> fail("Close accepted while verification owns the site"), () -> {});
        assertNull(view.statusBar().actionLabel("server.recovery"));
        assertEquals("Open run", view.statusBar().actionLabel("view.runs"));
        view.statusBar().runAction("view.runs");
        assertSame(run, RunTestHooks.localEntry(view.runLog().selected()));
        view.runLog()
            .onChange(() -> {
              if (RunTestHooks.summary(view.runLog().selected()).startsWith("Outcome unknown"))
                displayed.countDown();
            });
      });
      assertFalse(local.prepareQuit());
      CommandRunTestSignals.awaitHistoryChange(
          local, () -> !local.blocked(site), process::exitLast, "the released verification lease");
      assertTrue(local.prepareQuit());
      assertSame(report, run.report());
      assertTrue(report.lifecycle().releaseBlocked());
      assertFalse(run.succeeded());
      assertTrue(displayed.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() ->
          view.requestClose(view::dispose, () -> fail("Close stayed blocked after verification")));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void anUnreadableProcessTableRetainsOwnershipAfterExit(@TempDir Path directory) throws Exception {
    var site = directory.toRealPath();
    var local = new LocalCommandRuns();
    try (var process = new LateProcess(true)) {
      var run = local.submit("checkEvidence", invocation(site.toString()), command(process), 10000);
      CommandRunTestSignals.awaitCompletion(run);
      process.exitFirst();
      process.exitLast();
      assertFalse(process.isAlive());
      assertTrue(run.report().lifecycle().terminationConfirmation().isEmpty());
      assertTrue(run.releaseBlocked());
      assertTrue(local.blocked(site));
      assertFalse(local.prepareQuit());
    }
  }

  @ParameterizedTest
  @CsvSource({"receiptNote, POSSIBLE_WRITE", "checkEvidence, RESULTS"})
  void lastChildExitRefreshesSiteHistoryWithTheOriginalWriteRisk(
      String operation, LocalCommandRuns.HistoryChange expected, @TempDir Path directory)
      throws Exception {
    var site = directory.toRealPath();
    var local = new LocalCommandRuns();
    var changes = new LinkedBlockingQueue<LocalCommandRuns.HistoryChange>();
    var unsubscribe =
        local.onHistoryChange(
            site,
            change -> {
              if (change != LocalCommandRuns.HistoryChange.ACTIVITY) changes.add(change);
            });
    try (var process = new LateProcess(false)) {
      var run = local.submit(operation, invocation(site.toString()), command(process), 10000);
      assertEquals(expected, changes.poll(5, TimeUnit.SECONDS));
      var report = run.report();
      process.exitFirst();
      assertTrue(process.awaitFirstExitObservation());
      assertTrue(local.blocked(site));
      assertNull(changes.poll());

      process.exitLast();
      assertEquals(expected, changes.poll(5, TimeUnit.SECONDS));
      assertFalse(local.blocked(site));
      assertFalse(run.processTerminationUnconfirmed());
      assertTrue(run.terminationWasUnconfirmed());
      assertSame(report, run.report());
      assertFalse(run.succeeded());
    } finally {
      unsubscribe.run();
    }
  }

  @Test
  void losingLivenessAfterLeavingCleanupKeepsTheLease(@TempDir Path directory) throws Exception {
    var site = directory.toRealPath();
    var local = new LocalCommandRuns();
    try (var process = new LateProcess(false)) {
      var run = local.submit("checkEvidence", invocation(site.toString()), command(process), 10000);
      CommandRunTestSignals.awaitCompletion(run);
      var confirmation = run.report().lifecycle().terminationConfirmation().orElseThrow();
      process.loseLastObservation();
      assertThrows(
          ExecutionException.class,
          () -> confirmation.toCompletableFuture().get(5, TimeUnit.SECONDS));
      process.exitLast();
      assertTrue(run.releaseBlocked());
      assertTrue(local.blocked(site));
      assertFalse(local.prepareQuit());
    }
  }

  @Test
  void lateExitRetainsTheTransferredLeaseUntilEditorsAreReconciled(@TempDir Path directory)
      throws Exception {
    var site = directory.toRealPath();
    var ownership = new SiteCommandOwnership();
    var local = new LocalCommandRuns(ownership);
    var operations = new SessionOperations();
    var admission = new CompletableFuture<FormatSession.Admission>();
    SwingUtilities.invokeAndWait(
        () -> operations.formatSession(ownership).reserve(site, admission::complete));
    var reservation = admission.get(5, TimeUnit.SECONDS).reservation();
    var lease = reservation.lease();
    var reconciled = new CompletableFuture<CommandReport>();
    var editorUpdate = new CompletableFuture<CommandReport>();
    try (var process = new LateProcess(false)) {
      var run =
          CommandTestHooks.submitReserved(
              local,
              "formatRewrite",
              invocation(site.toString()),
              command(process),
              10000,
              site,
              lease,
              observed -> {
                editorUpdate.complete(observed);
                return reconciled.thenCompose(reservation::reconcile);
              });
      CommandRunTestSignals.awaitCompletion(run);
      assertFalse(editorUpdate.isDone());
      process.exitFirst();
      process.exitLast();
      var observed = editorUpdate.get(5, TimeUnit.SECONDS);
      assertSame(run.report(), observed);
      assertTrue(observed.lifecycle().terminationConfirmed());
      assertTrue(ownership.owns(lease, site));
      assertFalse(local.prepareQuit());
      SwingUtilities.invokeAndWait(() -> assertTrue(operations.formatLocked()));
      CommandRunTestSignals.awaitHistoryChange(
          local,
          () -> !local.blocked(site),
          () -> reconciled.complete(observed),
          "the reconciled lease release");
      assertTrue(local.prepareQuit());
      SwingUtilities.invokeAndWait(() -> assertFalse(operations.formatLocked()));
    } finally {
      reconciled.completeExceptionally(new IllegalStateException("Test finished"));
    }
  }

  private static WorkspaceView openWorkspace(
      Path site, MutationRuns mutation, LocalCommandRuns local) throws Exception {
    var demo = DemoSite.openLocal(site);
    var opened = new CompletableFuture<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      opened.complete(
          WorkspaceView.of(demo)
              .changeTheme(ignored -> {})
              .mutationRuns(mutation)
              .commandRuns(local)
              .build());
    });
    var view = opened.join();
    WorkspaceTestSupport.awaitLoaded(view);
    return view;
  }

  private static LocalCommandPanel.Run command(LateProcess process) {
    var runner = process.runner();
    return new LocalCommandPanel.Run() {
      public CommandReport run(Invocation invocation) {
        return new CommandReport(
            "The command outcome is unknown.", "", "", runner.run(invocation).lifecycle());
      }

      public void cancel() {
        runner.cancel();
      }
    };
  }

  @Test
  void evictionNotifiesOutsideOwnerLockAndUnsubscribeStopsNotifications() throws Exception {
    var owner =
        CommandTestHooks.runs(
            new SiteCommandOwnership(path -> path.toAbsolutePath().normalize()), 1, 100);
    var notified = new CountDownLatch(1);
    var callbackFinished = new CountDownLatch(1);
    var outsideLock = new java.util.concurrent.atomic.AtomicBoolean();
    Runnable listener =
        () -> {
          var otherThread =
              new Thread(() -> {
                owner.history(Path.of("/a"), "format");
                notified.countDown();
              });
          otherThread.start();
          try {
            outsideLock.set(notified.await(2, TimeUnit.SECONDS));
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          } finally {
            callbackFinished.countDown();
          }
        };
    awaitDone(owner.submit("format", invocation("/a"), command("first"), 10000));
    CommandTestHooks.subscribeHistory(owner, listener);
    awaitDone(owner.submit("format", invocation("/b"), command("second"), 10000));
    assertTrue(callbackFinished.await(5, TimeUnit.SECONDS));
    assertTrue(outsideLock.get());
    CommandTestHooks.unsubscribeHistory(owner, listener);
    var later = new CountDownLatch(1);
    Runnable removed = later::countDown;
    CommandTestHooks.subscribeHistory(owner, removed);
    CommandTestHooks.unsubscribeHistory(owner, removed);
    awaitDone(owner.submit("format", invocation("/c"), command("third"), 10000));
    assertFalse(later.await(100, TimeUnit.MILLISECONDS));
  }

  @Test
  void retainedLeaseSpansReconciliationWithoutReacquisition() throws Exception {
    var ownership = new SiteCommandOwnership(path -> path.toAbsolutePath().normalize());
    var owner = new LocalCommandRuns(ownership);
    var site = Path.of("/site");
    var lease = ownership.acquire(site);
    var entered = new CountDownLatch(1);
    var reconciled = new java.util.concurrent.CompletableFuture<CommandReport>();
    var run =
        CommandTestHooks.submitReserved(
            owner,
            "rewrite",
            invocation("/site"),
            command("original"),
            10000,
            site,
            lease,
            report -> {
              entered.countDown();
              assertEquals("original", report.stdout());
              return reconciled;
            });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    assertTrue(run.running());
    assertTrue(CommandTestHooks.reconciling(run));
    assertTrue(ownership.owns(lease, site));
    assertNull(ownership.acquire(site));
    assertFalse(owner.prepareQuit());
    assertThrows(
        IllegalStateException.class,
        () -> owner.submit("check", invocation("/site"), command(""), 10000));
    lease.release();
    assertTrue(ownership.owns(lease, site));
    assertNull(ownership.acquire(site));
    reconciled.complete(new CommandReport("Editors reconciled", "original", ""));
    awaitDone(run);
    assertFalse(CommandTestHooks.reconciling(run));
    assertEquals("Editors reconciled", run.report().summary());
    assertFalse(run.releaseBlocked());
    assertFalse(ownership.owns(lease, site));
    assertTrue(owner.prepareQuit());
  }

  @Test
  void reconciliationFailureRetainsReservationAndRawEvidence() throws Exception {
    var ownership = new SiteCommandOwnership(path -> path.toAbsolutePath().normalize());
    var owner = new LocalCommandRuns(ownership);
    var site = Path.of("/site");
    var lease = ownership.acquire(site);
    var run =
        CommandTestHooks.submitReserved(
            owner,
            "rewrite",
            invocation("/site"),
            command("original"),
            10000,
            site,
            lease,
            report -> {
              lease.release();
              return java.util.concurrent.CompletableFuture.failedFuture(
                  new java.io.IOException("cannot reconcile"));
            });
    awaitDone(run);
    assertTrue(run.releaseBlocked());
    assertTrue(run.report().summary().contains("editors could not be updated"));
    assertTrue(CommandTestHooks.reconciliationBlocked(run));
    assertEquals(
        org.assemblyengine.studio.cli.ProcessRunner.Lifecycle.notLaunched(),
        run.report().lifecycle());
    assertEquals("original", run.report().stdout());
    assertTrue(ownership.owns(lease, site));
    assertFalse(owner.prepareQuit());
    lease.release();
  }

  @Test
  void oneReservationCannotLaunchThroughTwoAliases() throws Exception {
    var site = Path.of("/canonical");
    var ownership = new SiteCommandOwnership(path -> site);
    var owner = new LocalCommandRuns(ownership);
    var lease = ownership.acquire(site);
    var entered = new CountDownLatch(1);
    var completed = new java.util.concurrent.CompletableFuture<CommandReport>();
    var first =
        CommandTestHooks.submitReserved(
            owner,
            "rewrite",
            invocation("/alias-one"),
            command("original"),
            10000,
            site,
            lease,
            report -> {
              entered.countDown();
              return completed;
            });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CommandTestHooks.submitReserved(
                owner,
                "rewrite",
                invocation("/alias-two"),
                command("second"),
                10000,
                site,
                lease,
                java.util.concurrent.CompletableFuture::completedFuture));
    completed.complete(new CommandReport("done", "original", ""));
    awaitDone(first);
    assertFalse(ownership.owns(lease, site));
    assertTrue(owner.prepareQuit());
  }

  @Test
  void reconciliationCannotReplaceRawProcessEvidence() throws Exception {
    var site = Path.of("/site");
    var ownership = new SiteCommandOwnership(path -> site);
    var owner = new LocalCommandRuns(ownership);
    var lease = ownership.acquire(site);
    var run =
        CommandTestHooks.submitReserved(
            owner,
            "rewrite",
            invocation("/site"),
            command("original"),
            10000,
            site,
            lease,
            report ->
                java.util.concurrent.CompletableFuture.completedFuture(
                    new CommandReport("done", "replacement", "")));
    awaitDone(run);
    assertTrue(run.releaseBlocked());
    assertEquals("original", run.report().stdout());
    assertTrue(ownership.owns(lease, site));
  }

  @Test
  void rejectsForeignAndReleasedReservationsBeforeSubmission() {
    var ownership = new SiteCommandOwnership(path -> path.toAbsolutePath().normalize());
    var owner = new LocalCommandRuns(ownership);
    var site = Path.of("/site");
    var other = new SiteCommandOwnership();
    var foreign = other.acquire(site);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CommandTestHooks.submitReserved(
                owner,
                "rewrite",
                invocation("/site"),
                command(""),
                10000,
                site,
                foreign,
                java.util.concurrent.CompletableFuture::completedFuture));
    var released = ownership.acquire(site);
    released.release();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CommandTestHooks.submitReserved(
                owner,
                "rewrite",
                invocation("/site"),
                command(""),
                10000,
                site,
                released,
                java.util.concurrent.CompletableFuture::completedFuture));
    assertFalse(owner.active());
    foreign.release();
  }

  private static LocalCommandPanel.Run command(String output) {
    return new LocalCommandPanel.Run() {
      public CommandReport run(Invocation invocation) {
        return new CommandReport("", output, "");
      }

      public void cancel() {}
    };
  }

  private static void awaitDone(LocalCommandRuns.Entry run) throws Exception {
    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (run.running() && System.nanoTime() < limit) Thread.sleep(5);
    assertFalse(run.running());
  }

  private static void awaitHistory(LocalCommandRuns owner, int count) throws Exception {
    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (owner.history(Path.of("/a"), "format").size() != count && System.nanoTime() < limit)
      Thread.sleep(5);
    assertEquals(count, owner.history(Path.of("/a"), "format").size());
  }
}
