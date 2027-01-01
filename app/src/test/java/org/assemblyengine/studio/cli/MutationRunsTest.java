package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.LocalCommandTestBridge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MutationRunsTest {
  @TempDir Path temp;

  private MutationReview review() throws Exception {
    var site = reviewedSite();
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    return capture(site, MutationReview.Mode.ROLLBACK, "r-000000000001");
  }

  private Path reviewedSite() throws IOException {
    Path root = temp.toRealPath();
    Path site = Files.createDirectories(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Path exe = root.resolve("executable");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Path config = root.resolve("config");
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"synthetic\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return site;
  }

  private static MutationReview capture(Path site, MutationReview.Mode mode, String artifact)
      throws MutationReview.ReviewException {
    var root = site.getParent();
    return MutationReview.capture(
        mode, root.resolve("executable"), site, root.resolve("config"), "sandbox", artifact);
  }

  private static void copyTree(Path source, Path destination) throws IOException {
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = destination.resolve(source.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  @Test
  void mutationEvidenceBlocksLocalAliasAndReleaseNotifiesLocalOwner() throws Exception {
    var review = review();
    var owner = new SiteCommandOwnership();
    var local = new LocalCommandRuns(owner);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var notified = new AtomicInteger();
    LocalCommandTestBridge.subscribe(local, notified::incrementAndGet);
    var runs =
        new MutationRuns(
            owner,
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(20),
            (prepared, outcome) -> {
              entered.countDown();
              try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException e) {
                throw new AssertionError(e);
              }
              return MutationEvidence.unavailable();
            });
    var scoped = new LinkedBlockingQueue<MutationRuns.Run>();
    var foreign = new AtomicInteger();
    var legacy = new CountDownLatch(1);
    var unrelated = Files.createDirectories(temp.toRealPath().resolve("other/site"));
    var stopScoped =
        runs.onCompletion(
            review.site(),
            completed -> {
              assertTrue(completed.completion().toCompletableFuture().isDone());
              assertFalse(runs.active(review.site()));
              scoped.add(completed);
            });
    var stopForeign = runs.onCompletion(unrelated, completed -> foreign.incrementAndGet());
    var stopLegacy = runs.onCompletion(legacy::countDown);
    var run = runs.submit(review);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertNull(scoped.poll(), "Evidence is still being collected");
      Path alias = Files.createSymbolicLink(temp.resolve("site-alias"), review.site());
      assertEquals(java.util.List.of(run), runs.historyForCanonical(owner.resolve(alias)));
      var invoked = new AtomicBoolean();
      var report =
          LocalCommandTestBridge.submit(local, alias, () -> invoked.set(true))
              .get(5, TimeUnit.SECONDS);
      assertFalse(invoked.get());
      assertTrue(report.summary().contains("Another command is using this site"));
      int beforeRelease = notified.get();
      release.countDown();
      run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
      assertSame(run, scoped.poll(5, TimeUnit.SECONDS));
      assertTrue(run.savedFilesMayHaveChanged());
      assertTrue(legacy.await(5, TimeUnit.SECONDS));
      assertEquals(0, foreign.get());
      assertTrue(notified.get() > beforeRelease);
      LocalCommandTestBridge.submit(local, alias, () -> invoked.set(true)).get(5, TimeUnit.SECONDS);
      assertTrue(invoked.get());
    } finally {
      release.countDown();
      stopScoped.run();
      stopForeign.run();
      stopLegacy.run();
    }
  }

  @Test
  void localOwnershipBlocksMutationAndUnknownMutationBlocksLocal() throws Exception {
    var review = review();
    var owner = new SiteCommandOwnership();
    var local = new LocalCommandRuns(owner);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var localRun =
        LocalCommandTestBridge.submit(
            local,
            review.site(),
            () -> {
              entered.countDown();
              try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException e) {
                throw new AssertionError(e);
              }
            });
    var inspections = new AtomicInteger();
    var runs =
        new MutationRuns(
            owner,
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    throw new IllegalStateException("unknown");
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(20),
            (prepared, outcome) -> {
              inspections.incrementAndGet();
              return MutationEvidence.unavailable();
            });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      var refused = runs.submit(review).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
      assertEquals(MutationReview.Failure.UNAVAILABLE, refused.reviewFailure());
      assertEquals(0, inspections.get());
      release.countDown();
      localRun.get(5, TimeUnit.SECONDS);
      var unknown = runs.submit(review).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
      assertTrue(unknown.unexpectedFailure());
      var invoked = new AtomicBoolean();
      var report =
          LocalCommandTestBridge.submit(local, review.site(), () -> invoked.set(true))
              .get(5, TimeUnit.SECONDS);
      assertFalse(invoked.get());
      assertTrue(report.summary().contains("Another command is using this site"));
      assertFalse(owner.prepareQuit());
    } finally {
      release.countDown();
    }
  }

  @Test
  void resolutionFailureDoesNotInspectWithoutOwnership() throws Exception {
    var review = review();
    var inspections = new AtomicInteger();
    var owner =
        new SiteCommandOwnership(path -> {
          throw new java.io.IOException("unavailable");
        });
    var log = new CapturedLog();
    var runs =
        new MutationRuns(
            owner,
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    throw new AssertionError("launched");
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(20),
            (prepared, outcome) -> {
              inspections.incrementAndGet();
              return MutationEvidence.unavailable();
            });
    var observation =
        runs.submit(review).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertEquals(MutationReview.Failure.UNAVAILABLE, observation.reviewFailure());
    assertEquals(0, inspections.get());
    assertFalse(runs.active());
    log.await("A world command could not be started");
    var entry = log.from(MutationRuns.class).getFirst();
    assertTrue(entry.contains(" ERROR "), entry);
    assertTrue(entry.contains("IOException"), entry);
    assertFalse(entry.contains("unavailable"), entry);
  }

  /// A rollback lists each cell it left, so its report grows with the change.
  @Test
  void aWorldCommandPrintingPastOneMegabyteIsReadToItsEnd() throws Exception {
    var site = reviewedSite();
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    Files.writeString(site.resolveSibling("executable"), "#!/bin/sh\nhead -c 3000000 /dev/zero\n");
    var review = capture(site, MutationReview.Mode.ROLLBACK, "r-000000000001");
    var runs = new MutationRuns(new SiteCommandOwnership(), temp.resolve("settings"));
    var submitted = new AtomicReference<MutationRuns.Run>();
    SwingUtilities.invokeAndWait(() -> submitted.set(runs.submit(review)));

    var result = submitted.get().completion().toCompletableFuture().get(30, TimeUnit.SECONDS);
    var process = assertInstanceOf(ProcessRunner.Completed.class, result.process());
    // Read to its end, then held only in part.
    assertEquals(KeptOutput.LIMIT, process.stdout().length());
    assertTrue(submitted.get().outputCut());
  }

  @Test
  void retainsEventualObservationAndPreventsConcurrentSiteRuns() throws Exception {
    var review = review();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var captured = new AtomicReference<Invocation>();
    var onEdt = new AtomicBoolean(true);
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    captured.set(invocation);
                    onEdt.set(SwingUtilities.isEventDispatchThread());
                    entered.countDown();
                    try {
                      assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                      throw new AssertionError(e);
                    }
                    return new ProcessRunner.Nonzero(
                        1, "partial evidence", "stderr", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {
                    fail("Detaching a view must not cancel a run.");
                  }
                },
            Duration.ofSeconds(20));
    var ref = new AtomicReference<MutationRuns.Run>();
    SwingUtilities.invokeAndWait(() -> ref.set(runs.submit(review)));
    var run = ref.get();
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertFalse(onEdt.get());
      assertTrue(runs.active(review.site()));
      assertThrows(IllegalStateException.class, () -> runs.submit(review));
      assertTrue(run.observation().isEmpty());
      assertEquals(review.arguments(), captured.get().arguments());
    } finally {
      release.countDown();
    }
    var result = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertInstanceOf(ProcessRunner.Nonzero.class, result.process());
    assertEquals("partial evidence", ((ProcessRunner.Nonzero) result.process()).stdout());
    assertFalse(result.cancellationRequested());
    assertFalse(runs.active());
    assertEquals(java.util.List.of(run), runs.history(review.site()));
    assertEquals(result, run.observation().orElseThrow());
    assertThrows(UnsupportedOperationException.class, () -> runs.history(review.site()).clear());
  }

  @Test
  void unconfirmedTerminationBlocksRetryAndDoesNotInspectChangingEvidence() throws Exception {
    var review = review();
    var inspected = new AtomicBoolean();
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation ignored) {
                    return new ProcessRunner.Completed(
                        "untrusted terminal", "", ProcessLifecycleFixtures.unknown());
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(5),
            (ignored, outcome) -> {
              inspected.set(true);
              return MutationEvidence.unavailable();
            });
    var handoff = new LinkedBlockingQueue<Runnable>();
    var run = runs.submit(review, handoff::add, ignored -> {});
    var observation = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(takeDelivery(handoff));
    assertFalse(inspected.get());
    assertFalse(run.running());
    assertTrue(run.ownershipUnresolved());
    assertFalse(runs.awaitingHandoff(review.site()));
    assertTrue(runs.active(review.site()));
    assertTrue(runs.ownership().blocked(review.site()));
    assertThrows(IllegalStateException.class, () -> runs.submit(review));
    assertEquals(
        MutationOutcome.Status.TERMINATION_UNCONFIRMED,
        MutationOutcome.interpret(
                observation, review.mode(), review.artifact(), review.server().name())
            .status());
  }

  @Test
  void lateTreeExitReleasesTheLeaseAndStillRequiresResultHandoff() throws Exception {
    var review = review();
    var preferences = temp.resolve("settings");
    try (var process = new LateProcess(false)) {
      var runner = process.runner();
      var ownership = new SiteCommandOwnership();
      var runs =
          new MutationRuns(
              ownership,
              () -> command(runner),
              Duration.ofSeconds(5),
              (ignored, outcome) -> MutationEvidence.unavailable(),
              preferences);
      var local = new LocalCommandRuns(ownership);
      var view = openWorkspace(review.site(), runs);
      var exits = new LinkedBlockingQueue<MutationRuns.Run>();
      var unsubscribe = runs.onLateExit(review.site(), exits::add);
      try {
        var delivery = new LinkedBlockingQueue<Runnable>();
        var run = runs.submit(review, delivery::add, ignored -> {});
        var observation = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertInstanceOf(ProcessRunner.IoFailure.class, observation.process());
        var handoff = takeDelivery(delivery);
        process.exitFirst();
        assertTrue(process.awaitFirstExitObservation());
        SwingUtilities.invokeAndWait(
            () -> view.requestClose(() -> fail("Close accepted while a child lives"), () -> {}));
        assertNull(prepareQuit(view));
        assertFalse(local.prepareQuit());
        assertTrue(run.ownershipUnresolved());
        assertNull(exits.poll());
        var saved = new MutationRecoveryStore(preferences);
        assertEquals(List.of(), saved.readForSite(review.site()).get(5, TimeUnit.SECONDS));

        process.exitLast();
        assertSame(run, exits.poll(5, TimeUnit.SECONDS));
        assertFalse(runs.active(review.site()));
        assertFalse(run.ownershipUnresolved());
        var restored = saved.readForSite(review.site()).get(5, TimeUnit.SECONDS);
        assertEquals(1, restored.size());
        assertEquals(
            MutationOutcome.Status.TERMINATION_UNCONFIRMED, restored.getFirst().capturedStatus());
        assertTrue(local.prepareQuit());
        assertNull(prepareQuit(view));
        SwingUtilities.invokeAndWait(handoff);
        assertNotNull(prepareQuit(view));
        SwingUtilities.invokeAndWait(
            () -> view.requestClose(view::dispose, () -> fail("Close stayed blocked after exit")));
        assertSame(observation, run.observation().orElseThrow());
        assertEquals(
            MutationOutcome.Status.TERMINATION_UNCONFIRMED,
            MutationOutcome.interpret(
                    observation, review.mode(), review.artifact(), review.server().name())
                .status());
      } finally {
        unsubscribe.run();
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static MutationRuns.Command command(ProcessRunner runner) {
    return new MutationRuns.Command() {
      public ProcessRunner.Result run(Invocation invocation) {
        return runner.run(invocation);
      }

      public void cancel() {
        runner.cancel();
      }
    };
  }

  @Test
  void changedReviewRetainsNotLaunchedFailure() throws Exception {
    var review = review();
    Files.writeString(review.config(), "changed");
    var created = new AtomicInteger();
    var runs =
        new MutationRuns(
            () -> {
              created.incrementAndGet();
              throw new AssertionError();
            },
            Duration.ofSeconds(5));
    var log = new CapturedLog();
    var run = runs.submit(review);
    var result = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertEquals(MutationReview.Failure.CHANGED, result.reviewFailure());
    var entries = log.from(CommandLog.class);
    assertEquals(1, entries.size(), entries::toString);
    assertTrue(
        entries.getFirst().endsWith("ae rollback was refused by Studio: CHANGED"),
        entries::toString);
    assertNull(result.process());
    assertFalse(run.savedFilesMayHaveChanged());
    assertEquals(0, created.get());
    assertTrue(run.evidence().isPresent());
    assertFalse(runs.active());
    assertEquals(java.util.List.of(run), runs.history(review.site()));
  }

  @Test
  void cancellationRemainsARequestAndStillObservesCompletion() throws Exception {
    var review = review();
    var entered = new CountDownLatch(1);
    var cancelled = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancelOnEdt = new AtomicBoolean(true);
    var calls = new AtomicInteger();
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    entered.countDown();
                    try {
                      assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                      throw new AssertionError(e);
                    }
                    return new ProcessRunner.Completed(
                        "terminal raced cancellation", "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {
                    calls.incrementAndGet();
                    cancelOnEdt.set(SwingUtilities.isEventDispatchThread());
                    cancelled.countDown();
                  }
                },
            Duration.ofSeconds(20));
    var run = runs.submit(review);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        run.cancel();
        run.cancel();
      });
      assertTrue(cancelled.await(5, TimeUnit.SECONDS));
      assertTrue(run.running());
      assertTrue(runs.active());
      assertFalse(cancelOnEdt.get());
    } finally {
      release.countDown();
    }
    var result = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertTrue(result.cancellationRequested());
    assertInstanceOf(ProcessRunner.Completed.class, result.process());
    assertEquals(1, calls.get());
  }

  @Test
  void cancellationBeforeLaunchBoundaryDoesNotRunCommand() throws Exception {
    var review = review();
    var creating = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var launched = new AtomicInteger();
    var runs =
        new MutationRuns(
            () -> {
              creating.countDown();
              try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException e) {
                throw new AssertionError(e);
              }
              return new MutationRuns.Command() {
                public ProcessRunner.Result run(Invocation invocation) {
                  launched.incrementAndGet();
                  return new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited());
                }

                public void cancel() {}
              };
            },
            Duration.ofSeconds(20));
    var run = runs.submit(review);
    assertTrue(creating.await(5, TimeUnit.SECONDS));
    run.cancel();
    release.countDown();
    var observation = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertTrue(observation.cancellationRequested());
    assertEquals(0, launched.get());
    assertNull(observation.process());
    assertFalse(runs.active());
    // It reached no server, so it does not count as a run that was let through.
    assertTrue(run.validated().toCompletableFuture().isCompletedExceptionally());
  }

  @Test
  void deadlineRequestsCancellationAndExecutorFailureRetainsUnknownObservation() throws Exception {
    var review = review();
    var cancelled = new CountDownLatch(1);
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    try {
                      assertTrue(cancelled.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                      throw new AssertionError(e);
                    }
                    throw new IllegalStateException("executor detail is not a product diagnostic");
                  }

                  public void cancel() {
                    cancelled.countDown();
                  }
                },
            Duration.ofMillis(20));
    var run = runs.submit(review);
    var result = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertTrue(result.deadlineReached());
    assertTrue(result.cancellationRequested());
    assertTrue(result.unexpectedFailure());
    assertNull(result.process());
    assertTrue(runs.active());
    assertTrue(run.ownershipUnresolved());
    assertThrows(IllegalStateException.class, () -> runs.submit(review));
  }

  @Test
  void executorErrorRetainsSiteUntilTerminationCanBeEstablished() throws Exception {
    var review = review();
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    throw new AssertionError("Executor failed after a possible launch");
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(20));
    var log = new CapturedLog();
    var run = runs.submit(review);
    var observation = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertTrue(observation.unexpectedFailure());
    assertNull(observation.process());
    assertTrue(run.ownershipUnresolved());
    assertTrue(runs.active());
    log.await("The command runner failed, so its outcome is unknown");
    var entry = log.from(MutationRuns.class).getFirst();
    assertTrue(entry.contains(" ERROR "), entry);
    assertTrue(entry.contains("AssertionError"), entry);
    assertFalse(entry.contains("possible launch"), entry);
    assertThrows(IllegalStateException.class, () -> runs.submit(review));
  }

  @Test
  void workspaceCloseVetoesWhileAppOwnerRetainsRunningCommand() throws Exception {
    var review = review();
    var preferences = temp.resolve("settings");
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var runs =
        new MutationRuns(
            new SiteCommandOwnership(),
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    entered.countDown();
                    try {
                      assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                      throw new AssertionError(e);
                    }
                    return new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {
                    fail("Closing must not silently cancel a world command.");
                  }
                },
            Duration.ofSeconds(20),
            MutationEvidence::inspect,
            preferences);
    var site = org.assemblyengine.studio.demo.DemoSite.openLocal(review.site());
    var ref = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      org.assemblyengine.studio.theme.StudioTheme.install(
          org.assemblyengine.studio.theme.Theme.DARK);
      ref.set(WorkspaceView.of(site).changeTheme(theme -> {}).mutationRuns(runs).build());
    });
    var view = ref.get();
    var closed = new AtomicInteger();
    var vetoed = new AtomicInteger();
    var run = runs.submit(review);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertTrue(run.observation().isEmpty());
      assertEquals(List.of(), runs.readRecovery(review.site()).get(5, TimeUnit.SECONDS));
      assertFalse(Files.exists(preferences));
      org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(
          () -> view.requestClose(closed::incrementAndGet, vetoed::incrementAndGet));
      assertEquals(0, closed.get());
      assertEquals(1, vetoed.get());
      assertTrue(run.running());
      SwingUtilities.invokeAndWait(view::dispose);
      assertTrue(runs.active());
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(view::dispose);
    }
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertFalse(runs.active());
    assertEquals(1, runs.history(review.site()).size());
  }

  @Test
  void closeAndQuitWaitAfterLeaseReleaseUntilTheResultReachesTheWorkspace() throws Exception {
    var review = review();
    var runs = completedCommands();
    var view = openWorkspace(review.site(), runs);
    var foreign = Files.createDirectory(temp.resolve("other"));
    Files.writeString(foreign.resolve("site.ae"), "site = {}\n");
    var other = openWorkspace(foreign, runs);
    try {
      var prepared = prepareQuit(view);
      assertNotNull(prepared);
      var eventThread = new LinkedBlockingQueue<Runnable>();
      var delivered = new AtomicBoolean();
      runs.submit(review, eventThread::add, run -> delivered.set(true));
      var delivery = takeDelivery(eventThread);
      assertFalse(runs.active(review.site()));
      assertFalse(runs.ownership().blocked(review.site()));
      assertFalse(delivered.get());

      SwingUtilities.invokeAndWait(() -> {
        view.requestClose(() -> fail("Close accepted before delivery"), () -> {});
        assertFalse(prepared.valid().getAsBoolean());
        var quitAnswer = new CompletableFuture<QuitCoordinator.PreparedClose>();
        view.prepareQuit(quitAnswer::complete, () -> fail("Quit accepted before delivery"));
        assertTrue(quitAnswer.isDone());
        assertNull(quitAnswer.join());
        other.requestClose(other::dispose, () -> fail("Unrelated close was vetoed"));
        assertEquals("This site is closed.", other.unavailableReason("operation.verify"));
        delivery.run();
        assertTrue(delivered.get());
        assertTrue(prepared.valid().getAsBoolean());
        view.requestClose(view::dispose, () -> fail("Close stayed blocked after delivery"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
      SwingUtilities.invokeAndWait(other::dispose);
    }
  }

  @Test
  void laterRunCanSettleAndDeliverBeforeAnOlderHandoff() throws Exception {
    var site = reviewedSite();
    copyTree(
        Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    var apply = capture(site, MutationReview.Mode.APPLY, "p-49bcd844612d72ac");
    var runs = new MutationRuns(MutationRunsTest::applyThenRollback, Duration.ofSeconds(5));
    var eventThread = new LinkedBlockingQueue<Runnable>();
    var received = new LinkedBlockingQueue<MutationRuns.Run>();
    var older = runs.submit(apply, ReadChoice.LATER, eventThread::add, received::add);
    var delayed = takeDelivery(eventThread);
    assertSuccessfulWrite(older, "r-000000000001");
    var rollback = capture(site, MutationReview.Mode.ROLLBACK, "r-000000000001");
    var newer = runs.submit(rollback, eventThread::add, received::add);
    var ahead = takeDelivery(eventThread);
    assertSuccessfulWrite(newer, "r-000000000002");

    assertTrue(older.settlementOrder() < newer.settlementOrder());
    assertEquals(List.of(older, newer), runs.history(site));
    SwingUtilities.invokeAndWait(ahead);
    var firstDelivered = received.remove();
    assertSame(newer, firstDelivered);
    assertEquals(ReadChoice.UNRECORDED, firstDelivered.readChoice());
    assertTrue(runs.awaitingHandoff(site));
    SwingUtilities.invokeAndWait(delayed);
    var lastDelivered = received.remove();
    assertSame(older, lastDelivered);
    assertEquals(ReadChoice.LATER, lastDelivered.readChoice());
    assertFalse(runs.awaitingHandoff(site));
  }

  private static MutationRuns.Command applyThenRollback() {
    return new MutationRuns.Command() {
      public ProcessRunner.Result run(Invocation invocation) {
        try {
          var site = invocation.directory();
          var fixtures = Path.of("src/test/resources/ownership-index");
          String events =
              switch (invocation.arguments().get(1)) {
                case "apply" -> {
                  copyTree(fixtures.resolve("unknown-file"), site);
                  Files.delete(site.resolve("index/notes.txt"));
                  yield """
                  {"event":"started","command":"apply","server":"sandbox","plan_id":"p-49bcd844612d72ac"}
                  {"event":"finished","plan_id":"p-49bcd844612d72ac","receipt_id":"r-000000000001","path":"receipts/r-000000000001","cells":256}
                  """;
                }
                case "rollback" -> {
                  Files.delete(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"));
                  copyTree(fixtures.resolve("unmerged"), site);
                  yield """
                  {"event":"started","command":"rollback","server":"sandbox","receipt_id":"r-000000000001"}
                  {"event":"finished","receipt_id":"r-000000000002","rolls_back":"r-000000000001","path":"receipts/r-000000000002","cells":256}
                  """;
                }
                default -> throw new AssertionError(invocation.arguments());
              };
          return new ProcessRunner.Completed(events, "", ProcessLifecycleFixtures.exited());
        } catch (IOException failure) {
          throw new UncheckedIOException(failure);
        }
      }

      public void cancel() {}
    };
  }

  private static void assertSuccessfulWrite(MutationRuns.Run run, String receipt) {
    var review = run.review();
    var outcome =
        MutationOutcome.interpret(
            run.observation().orElseThrow(),
            review.mode(),
            review.artifact(),
            review.server().name());
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, outcome.status());
    var evidence = run.evidence().orElseThrow();
    assertEquals(MutationEvidence.Status.CONSISTENT, evidence.status(), evidence.reason());
    assertEquals(List.of(receipt), evidence.newReceipts());
  }

  private static Runnable takeDelivery(LinkedBlockingQueue<Runnable> eventThread)
      throws InterruptedException {
    var delivery = eventThread.poll(5, TimeUnit.SECONDS);
    assertNotNull(delivery);
    return delivery;
  }

  private static MutationRuns completedCommands() {
    return new MutationRuns(
        () ->
            new MutationRuns.Command() {
              @Override
              public ProcessRunner.Result run(Invocation invocation) {
                return new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited());
              }

              @Override
              public void cancel() {
                fail("Closing should never stop a world command.");
              }
            },
        Duration.ofSeconds(5),
        (review, outcome) -> MutationEvidence.unavailable());
  }

  private static WorkspaceView openWorkspace(Path path, MutationRuns runs) throws Exception {
    var site = DemoSite.openLocal(path);
    var opened = new CompletableFuture<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      opened.complete(WorkspaceView.of(site).changeTheme(ignored -> {}).mutationRuns(runs).build());
    });
    var view = opened.join();
    WorkspaceTestSupport.awaitLoaded(view);
    return view;
  }

  private static QuitCoordinator.PreparedClose prepareQuit(WorkspaceView view) throws Exception {
    var prepared = new CompletableFuture<QuitCoordinator.PreparedClose>();
    SwingUtilities.invokeAndWait(() -> view.prepareQuit(prepared::complete, view::dispose));
    return prepared.get(5, TimeUnit.SECONDS);
  }

  @Test
  void keepsSiteActiveAndRetainsEvidenceAfterProcessExitAndCancellation() throws Exception {
    var review = review();
    var inspecting = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var cancelled = new AtomicInteger();
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {
                    cancelled.incrementAndGet();
                  }
                },
            Duration.ofSeconds(20),
            (prepared, outcome) -> {
              assertFalse(SwingUtilities.isEventDispatchThread());
              inspecting.countDown();
              try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
              } catch (InterruptedException e) {
                throw new AssertionError(e);
              }
              return MutationEvidence.unavailable();
            });
    var run = runs.submit(review);
    try {
      assertTrue(inspecting.await(5, TimeUnit.SECONDS));
      assertTrue(run.running());
      assertTrue(run.collectingEvidence());
      assertTrue(runs.active(review.site()));
      assertTrue(run.observation().isEmpty());
      assertFalse(run.completion().toCompletableFuture().isDone());
      assertThrows(IllegalStateException.class, () -> runs.submit(review));
      run.cancel();
      assertTrue(run.cancellationRequested());
      assertEquals(0, cancelled.get());
      assertTrue(runs.active(review.site()));
    } finally {
      release.countDown();
    }
    var observation = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertInstanceOf(ProcessRunner.Completed.class, observation.process());
    assertTrue(observation.cancellationRequested());
    assertFalse(run.collectingEvidence());
    assertFalse(run.running());
    assertFalse(runs.active());
    var evidence = run.evidence().orElseThrow();
    assertEquals(MutationEvidence.Status.UNKNOWN, evidence.status());
    Files.writeString(review.site().resolve("later"), "changed after observation");
    assertSame(evidence, run.evidence().orElseThrow());
  }

  @Test
  void inspectionFailureReleasesSiteAndPreservesProcessObservation() throws Exception {
    var review = review();
    var inspected = new AtomicInteger();
    var runs =
        new MutationRuns(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Nonzero(
                        1, "retained", "private detail", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {
                    fail("Finished process should not be cancelled");
                  }
                },
            Duration.ofSeconds(20),
            (prepared, outcome) -> {
              inspected.incrementAndGet();
              throw new IllegalStateException("private collector detail");
            });
    var run = runs.submit(review);
    var observation = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertEquals(1, inspected.get());
    assertEquals("retained", ((ProcessRunner.Nonzero) observation.process()).stdout());
    assertFalse(runs.active());
    assertEquals(MutationEvidence.Status.UNKNOWN, run.evidence().orElseThrow().status());
    assertFalse(run.evidence().orElseThrow().reason().contains("private"));
  }

  private static final String ROLLBACK_STARTED =
      "{\"command\":\"rollback\",\"event\":\"started\",\"receipt_id\":\"r-000000000001\","
          + "\"server\":\"sandbox\"}\n";

  /// A rollback that reports the cells it was given as left, and finishes.
  private static String rolledBack(String left) {
    return ROLLBACK_STARTED
        + "{\"cells\":0,\"event\":\"finished\",\"path\":\"receipts/r-000000000003\","
        + "\"receipt_id\":\"r-000000000003\",\"rolls_back\":\"r-000000000001\""
        + left
        + "}\n";
  }

  private static MutationRuns.Command printing(String output) {
    return new MutationRuns.Command() {
      public ProcessRunner.Result run(Invocation invocation) {
        return new ProcessRunner.Completed(output, "", ProcessLifecycleFixtures.exited());
      }

      public void cancel() {}
    };
  }

  @Test
  void anErrorWhileAReportIsReadSettlesTheRunAsUncertainAndFreesTheSite() throws Exception {
    var review = review();
    var preferences = temp.resolve("settings");
    var runs =
        new MutationRuns(
            new SiteCommandOwnership(),
            () -> printing(rolledBack("")),
            Duration.ofSeconds(20),
            (prepared, outcome) -> {
              throw new OutOfMemoryError("synthetic");
            },
            preferences);

    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    MutationRuns.flushRecoveryWrites().get(5, TimeUnit.SECONDS);

    assertFalse(run.running());
    assertFalse(run.collectingEvidence());
    assertEquals(MutationOutcome.Status.UNKNOWN, run.outcome().status());
    assertEquals(MutationEvidence.Status.UNKNOWN, run.evidence().orElseThrow().status());
    assertFalse(runs.active(review.site()));
    assertTrue(
        Files.readString(preferences.resolve("mutation-recovery.json")).contains("\"UNKNOWN\""));
  }

  @Test
  void outputThatCannotBeDecodedSettlesTheRunAndFreesTheSite() throws Exception {
    var review = review();
    var preferences = temp.resolve("settings");
    var runner =
        new ProcessRunner(
            1000,
            builder -> new ProcessBuilder("/bin/echo", "report").start(),
            TimeUnit.SECONDS.toNanos(3),
            new ChildProcesses(ChildProcesses.Waits.DEFAULT),
            bytes -> {
              throw new OutOfMemoryError("synthetic");
            });
    var runs =
        new MutationRuns(
            new SiteCommandOwnership(),
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return runner.run(invocation);
                  }

                  public void cancel() {
                    runner.cancel();
                  }
                },
            Duration.ofSeconds(20),
            MutationEvidence::inspect,
            preferences);

    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    MutationRuns.flushRecoveryWrites().get(5, TimeUnit.SECONDS);

    assertEquals(MutationOutcome.Status.IO_FAILURE, run.outcome().status());
    assertFalse(run.terminationWasUnconfirmed());
    assertFalse(runs.active(review.site()));
    assertTrue(run.outputTooLarge());
    assertTrue(
        Files.readString(preferences.resolve("mutation-recovery.json")).contains("\"IO_FAILURE\""));
  }

  @Test
  void aReportThatRunsOutOfMemoryWhileItIsReadWasTooLargeToRead() throws Exception {
    var review = review();
    var runs = new MutationRuns(() -> printing(rolledBack("")), Duration.ofSeconds(20));
    MutationTestRuns.failReading(runs, new OutOfMemoryError("synthetic"));

    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);

    assertFalse(run.reportRead());
    assertTrue(run.outputTooLarge());
    assertEquals(MutationOutcome.Status.UNKNOWN, run.outcome().status());
    assertFalse(runs.active(review.site()));
  }

  @Test
  void aReportThatFailsForAnotherReasonIsNotCalledTooLarge() throws Exception {
    var runs = new MutationRuns(() -> printing(rolledBack("")), Duration.ofSeconds(20));
    MutationTestRuns.failReading(runs, new StackOverflowError("synthetic"));

    var run = runs.submit(review());
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);

    assertFalse(run.reportRead());
    assertFalse(run.outputTooLarge());
  }

  @Test
  void aReportThatCannotBeReadSaysWhetherTheCommandMayStillRun() {
    var stopped = new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited());
    var running = new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.unknown());

    assertEquals(MutationOutcome.Status.UNKNOWN, unread(stopped, false));
    assertEquals(MutationOutcome.Status.TERMINATION_UNCONFIRMED, unread(running, false));
    assertEquals(MutationOutcome.Status.TERMINATION_UNCONFIRMED, unread(null, true));
  }

  private static MutationOutcome.Status unread(ProcessRunner.Result process, boolean unexpected) {
    var observation = new MutationRuns.Observation(process, null, false, false, unexpected);
    return MutationOutcome.unread(observation).status();
  }

  @Test
  void aSettledRunKeepsCountsAndAFewOfTheCellsARollbackLeft() throws Exception {
    var review = review();
    var cells = new StringBuilder(",\"left\":[");
    for (int x = 0; x < 3_000; x++)
      cells
          .append(x == 0 ? "" : ",")
          .append("{\"at\":[")
          .append(x)
          .append(",0,0],\"cause\":\"")
          .append(x < 2_995 ? "changed" : "support")
          .append("\"}");
    var compared = new AtomicInteger();
    var runs =
        new MutationRuns(
            () -> printing(rolledBack(cells + "]")),
            Duration.ofSeconds(20),
            (prepared, outcome) -> {
              // The saved records are compared with every cell.
              compared.set(outcome.reportedEvents().reportedTerminal().left().cells().size());
              return MutationEvidence.unavailable();
            });

    var run = runs.submit(review);
    var observation = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);

    assertEquals(3_000, compared.get());
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, run.outcome().status());
    var left = run.outcome().reportedEvents().reportedTerminal().left();
    assertEquals(3_000, left.total());
    assertEquals(2_995, left.counts().get(RollbackLeft.Cause.CHANGED));
    assertEquals(5, left.counts().get(RollbackLeft.Cause.SUPPORT));
    assertEquals(
        List.of(0L, 1L, 2_995L, 2_996L), left.cells().stream().map(RollbackLeft.Cell::x).toList());
    assertTrue(run.outputCut());
    assertEquals(
        KeptOutput.LIMIT, ((ProcessRunner.Completed) observation.process()).stdout().length());
  }

  @Test
  void aSettledRunKeepsSoManyFindingsAndOneThatIsNotAboutCellsLeft() {
    var findings = new StringBuilder();
    for (int i = 0; i < 205; i++)
      findings
          .append("{\"code\":\"AE6019\",\"cause\":\"not_put_back\",\"message\":\"left ")
          .append(i)
          .append("\"},");
    findings.append("{\"code\":\"AE6001\",\"cause\":\"refused\",\"message\":\"other\"}");
    var parsed =
        MutationOutcome.interpret(
            new MutationRuns.Observation(
                new ProcessRunner.Nonzero(
                    1,
                    ROLLBACK_STARTED + "{\"event\":\"refused\",\"findings\":[" + findings + "]}\n",
                    "",
                    ProcessLifecycleFixtures.exited()),
                null,
                false,
                false,
                false),
            MutationReview.Mode.ROLLBACK,
            "r-000000000001",
            "sandbox");

    var kept = parsed.kept().reportedEvents();

    assertEquals(MutationEvents.KEPT_FINDINGS, kept.reportedTerminal().findings().size());
    assertEquals(6, kept.omittedFindings());
    assertEquals("other", kept.reportedTerminal().findings().getLast().message());
    assertFalse(kept.onlyEarlierCellsLeft());
  }
}
