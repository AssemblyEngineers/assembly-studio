package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class MutationAuthorizationTest {
  private static final String PLAN = "p-49bcd844612d72ac";
  private static final String RECEIPT = "r-000000000001";
  private static final String REGION_CHANGED =
      "The saved world region changed. Review the command and follow-up reads again.";
  private static final SiteState.Region REGION =
      new SiteState.Region("minecraft:overworld", 0, 0, 1, 1);
  private static final SiteState.Region OTHER_REGION =
      new SiteState.Region("minecraft:overworld", 1, 0, 1, 1);

  @TempDir Path directory;
  private Path site;
  private Path config;
  private WorkspaceEngine engines;
  private SiteMemory memory;
  private MutationRuns runs;
  private MutationPanel panel;

  @BeforeEach
  void fixture() throws Exception {
    var root = directory.toRealPath();
    site = Files.createDirectory(root.resolve("site"));
    copyFixture(
        Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    config = root.resolve("servers.json");
    // Only a server that is not a sandbox asks for the acknowledgement, which most of these need.
    writeServer(false);
    var executable = Files.writeString(root.resolve("ae"), "#!/bin/sh\nexit 1\n");
    assertTrue(executable.toFile().setExecutable(true));
    engines = WorkspaceEngine.fixed(new Engine(executable));
    runs =
        MutationTestRuns.create(
            () -> {
              throw new AssertionError("A refused write must never have a runner");
            },
            Duration.ofSeconds(5));
    var saved = SiteMemory.prepare(root.resolve("settings"), site);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      memory = SiteMemory.open(saved, 1000, (failure, retry) -> {});
      memory.update(state -> state.withRegion(REGION));
    });
  }

  private void writeServer(boolean sandbox) throws Exception {
    Files.writeString(
        config,
        """
        {"sandbox":{"key":"fixture-only","port":1,"sandbox":%s,"sites":["/site"]}}
        """
            .formatted(sandbox));
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (panel != null) panel.close();
      if (memory != null) memory.close();
    });
  }

  @Test
  void aQueuedPreparationStillValidatesTheCurrentFields() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      open(MutationReview::capture);
      var review = button("mutationReview");
      var path = named(panel, "mutationConfiguration", JTextField.class);
      assertTrue(review.isEnabled());
      path.setText("relative.json");
      assertFalse(review.isEnabled());
      var reason = review.getToolTipText();
      assertEquals("Choose an absolute path to a servers file.", reason);
      dispatch(review);
      assertEquals(reason, review.getToolTipText());
      path.setText(config.toString());
      assertTrue(review.isEnabled());
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"mutationDryRun", "mutationSubmit"})
  void applyActionsRefuseChangedSiteInputsBeforeTheNoticeArrives(String action) throws Exception {
    var used = new AtomicReference<>(new CommandFlow.Inputs("a".repeat(64), "b".repeat(64)));
    SwingUtilities.invokeAndWait(() -> {
      open(MutationReview::capture);
      panel.siteUses(used::get);
      button("mutationReview").doClick();
    });
    awaitReview();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(button("mutationDryRun").isEnabled());
      assertFalse(button("mutationSubmit").isEnabled());
      acknowledgement().doClick();
      assertTrue(button("mutationSubmit").isEnabled());
      used.set(new CommandFlow.Inputs("a".repeat(64), "c".repeat(64)));
      dispatch(button(action));
      assertEnded(WorldChangeTestHooks.INPUTS_MOVED);
    });
  }

  @Test
  void aSavedRegionChangeJustBeforeCaptureReturnsEndsTheReview() throws Exception {
    var captured = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try {
      SwingUtilities.invokeAndWait(() -> {
        open(pauseAfterCapture(captured, release));
        button("mutationReview").doClick();
      });
      assertTrue(captured.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> memory.update(state -> state.withRegion(OTHER_REGION)));
      release.countDown();
      SwingTestSignals.awaitState(
          () -> button("mutationReview").isEnabled() || acknowledgement().isEnabled(),
          "preparation to finish");
      SwingUtilities.invokeAndWait(() -> assertEnded(REGION_CHANGED));
    } finally {
      release.countDown();
    }
  }

  @Test
  void applyDescribesTheSiteInputsInUseWhenTheReviewIsShown() throws Exception {
    var used = new AtomicReference<>(CommandFlow.Inputs.UNKNOWN);
    var captured = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try {
      SwingUtilities.invokeAndWait(() -> {
        open(pauseAfterCapture(captured, release));
        panel.siteUses(used::get);
        button("mutationReview").doClick();
      });
      assertTrue(captured.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(
          () -> used.set(new CommandFlow.Inputs("a".repeat(64), "b".repeat(64))));
      release.countDown();
      awaitReview();
      SwingUtilities.invokeAndWait(() -> {
        panel.siteInputsMayHaveChanged();
        assertTrue(button("mutationDryRun").isEnabled());
        acknowledgement().doClick();
        assertTrue(button("mutationSubmit").isEnabled());
        assertNoSubmission();
      });
    } finally {
      release.countDown();
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = MutationReview.Mode.class,
      names = {"APPLY", "ROLLBACK"})
  void aSavedRegionChangeJustBeforeAWriteRequiresAnotherReview(MutationReview.Mode mode)
      throws Exception {
    if (mode == MutationReview.Mode.ROLLBACK) {
      copyFixture(Path.of("src/test/resources/ownership-index/merged-claim"), site);
      // A roll back is reviewed only for a sandbox.
      writeServer(true);
    }
    SwingUtilities.invokeAndWait(() -> {
      open(mode, MutationReview::capture);
      button("mutationReview").doClick();
    });
    awaitReview();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(mode == MutationReview.Mode.APPLY, button("mutationDryRun").isEnabled());
      if (mode == MutationReview.Mode.APPLY) acknowledgement().doClick();
      else assertFalse(acknowledgement().isVisible());
      assertTrue(button("mutationSubmit").isEnabled());
      memory.update(state -> state.withRegion(OTHER_REGION));
      dispatch(button("mutationSubmit"));
      assertEnded(REGION_CHANGED);
    });
  }

  @Test
  void replacingTheEngineBeforeItsListenerRunsCannotAuthorizeTheOldCommand() throws Exception {
    prepare();
    SwingUtilities.invokeAndWait(() -> {
      acknowledgement().doClick();
      assertTrue(button("mutationSubmit").isEnabled());
      engines.use(new Engine(site.resolveSibling("other-ae")));
      dispatch(button("mutationSubmit"));
      assertEnded(WorldChangeTestHooks.OUTSIDE_CHANGED);
    });
  }

  @Test
  void anEngineNoticeKeepsAPreparationThatAlreadyUsesTheNewEngine() throws Exception {
    var replacement =
        Files.writeString(site.resolveSibling("replacement-ae"), "#!/bin/sh\nexit 1\n");
    assertTrue(replacement.toFile().setExecutable(true));
    var captured = new AtomicReference<Path>();
    SwingUtilities.invokeAndWait(() -> {
      open((mode, engine, folder, servers, name, id) -> {
        captured.set(engine.executable());
        return MutationReview.capture(mode, engine, folder, servers, name, id);
      });
      engines.use(new Engine(replacement));
      dispatch(button("mutationReview"));
    });
    awaitReview();
    assertEquals(replacement, captured.get());
  }

  @Test
  void aSuccessfulCheckEndsAnExpiredReviewBeforeRetryingAQueuedRead() throws Exception {
    prepare();
    var checking = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var checks = new AtomicInteger();
    try {
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              checks.incrementAndGet();
              checking.countDown();
              await(finish);
              return null;
            });
        panel.siteFilesMayHaveChanged(null);
      });
      assertTrue(checking.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        panel.siteFilesMayHaveChanged(null);
        memory.update(state -> state.withRegion(OTHER_REGION));
      });
    } finally {
      finish.countDown();
    }
    SwingTestSignals.awaitState(
        () -> button("mutationReview").isEnabled(), "the expired review to return to the inputs");
    assertEquals(1, checks.get());
    SwingUtilities.invokeAndWait(() -> assertEnded(REGION_CHANGED));
  }

  @Test
  void aLateSiteOwnerBlocksBothActionsUntilItReleasesTheSite() throws Exception {
    prepare();
    SwingUtilities.invokeAndWait(() -> {
      var dryRun = button("mutationDryRun");
      var write = button("mutationSubmit");
      acknowledgement().doClick();
      assertTrue(dryRun.isEnabled());
      assertTrue(write.isEnabled());
      var lease = runs.ownership().acquire(site);
      assertTrue(runs.active(site), "the lease represents another command holding the site");
      try {
        dispatch(dryRun);
        dispatch(write);
        assertFalse(dryRun.isEnabled());
        assertFalse(write.isEnabled());
        assertEquals("Wait for the running command to finish.", dryRun.getToolTipText());
        assertEquals("Check the earlier command before trying again.", write.getToolTipText());
        assertNoSubmission();
      } finally {
        lease.release();
      }
      panel.siteFilesMayHaveChanged(null);
    });
    SwingTestSignals.awaitState(
        () -> button("mutationDryRun").isEnabled() && button("mutationSubmit").isEnabled(),
        "both actions to return after the owner releases the site and the files are checked");
  }

  @Test
  void onlyOwnershipOfTheReviewedSiteInterruptsAnAcknowledgedReview() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var other = Files.createDirectories(directory.toRealPath().resolve("other/site"));
    var opened = DemoSite.openLocal(site);
    var commands = new LocalCommandRuns(runs.ownership());
    var view =
        SwingTestSignals.onEdt(() -> {
          var workspace =
              WorkspaceView.of(opened)
                  .changeTheme(theme -> {})
                  .mutationRuns(runs)
                  .commandRuns(commands)
                  .build();
          workspace.stopWatchingSiteForTest();
          open(MutationReview::capture);
          workspace.mutationFormForTest(panel);
          button("mutationReview").doClick();
          return workspace;
        });
    try {
      awaitReview();
      SwingUtilities.invokeAndWait(() -> assertAcknowledgementFollowsSiteOwner(other));
      SwingTestSignals.awaitState(
          () -> button("mutationSubmit").isEnabled(), "the acknowledged review after release");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(acknowledgement().isSelected());
        assertNoSubmission();
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private void assertAcknowledgementFollowsSiteOwner(Path other) {
    acknowledgement().doClick();
    var write = button("mutationSubmit");
    assertTrue(write.isEnabled());
    var unrelated = runs.ownership().acquire(other);
    assertNotNull(unrelated);
    try {
      assertTrue(acknowledgement().isEnabled());
      assertTrue(write.isEnabled());
      var reviewed = runs.ownership().acquire(site);
      assertNotNull(reviewed);
      try {
        assertTrue(acknowledgement().isSelected());
        assertFalse(write.isEnabled());
      } finally {
        reviewed.release();
      }
    } finally {
      unrelated.release();
    }
  }

  @Test
  void outstandingInputChecksBlockBothActionsEvenIfAcknowledgementWasAlreadyGiven()
      throws Exception {
    prepare();
    var checking = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    try {
      SwingUtilities.invokeAndWait(() -> {
        acknowledgement().doClick();
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              checking.countDown();
              await(finish);
              return frozen.changed();
            });
        panel.siteFilesMayHaveChanged(null);
      });
      assertTrue(checking.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        var dryRun = button("mutationDryRun");
        var write = button("mutationSubmit");
        assertFalse(acknowledgement().isEnabled());
        assertTrue(acknowledgement().isSelected());
        assertFalse(dryRun.isEnabled());
        assertFalse(write.isEnabled());
        assertEquals("Studio is checking the reviewed files…", dryRun.getToolTipText());
        assertEquals(dryRun.getToolTipText(), write.getToolTipText());
        dispatch(dryRun);
        dispatch(write);
        assertNoSubmission();
      });
    } finally {
      finish.countDown();
    }
    SwingTestSignals.awaitState(
        () -> button("mutationDryRun").isEnabled() && button("mutationSubmit").isEnabled(),
        "both actions to return after a successful check");
  }

  @Test
  void acknowledgementAttemptedDuringACheckDoesNotAuthorizeTheWriteAfterIt() throws Exception {
    prepare();
    var checking = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    try {
      SwingUtilities.invokeAndWait(() -> {
        WorldChangeTestHooks.inputCheckForTest(
            panel,
            frozen -> {
              checking.countDown();
              await(finish);
              return null;
            });
        panel.siteFilesMayHaveChanged(null);
      });
      assertTrue(checking.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(acknowledgement().isEnabled());
        acknowledgement().setSelected(true);
        dispatch(acknowledgement());
      });
    } finally {
      finish.countDown();
    }
    awaitReview();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(acknowledgement().isSelected());
      assertFalse(button("mutationSubmit").isEnabled());
      dispatch(button("mutationSubmit"));
      assertNoSubmission();
      acknowledgement().doClick();
      assertTrue(button("mutationSubmit").isEnabled());
    });
  }

  @Test
  void twoQueuedWritesConsumeTheConfirmationOnlyOnce() throws Exception {
    var launched = new CompletableFuture<Invocation>();
    var release = new CountDownLatch(1);
    var attempts = new AtomicInteger();
    runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  @Override
                  public ProcessRunner.Result run(Invocation invocation) {
                    attempts.incrementAndGet();
                    launched.complete(invocation);
                    await(release);
                    return new ProcessRunner.Nonzero(1, "", "", ProcessLifecycleFixtures.exited());
                  }

                  @Override
                  public void cancel() {}
                },
            Duration.ofSeconds(10));
    try {
      prepare();
      SwingUtilities.invokeAndWait(() -> {
        var write = button("mutationSubmit");
        acknowledgement().doClick();
        dispatch(write);
        dispatch(write);
        assertFalse(write.isEnabled());
        assertFalse(acknowledgement().isSelected());
        assertEquals(1, runs.history(site).size());
      });
      var invocation = launched.get(5, TimeUnit.SECONDS);
      assertEquals(
          List.of("--json", "apply", PLAN, "--servers", config.toString(), "--server", "sandbox"),
          invocation.arguments());
    } finally {
      release.countDown();
    }
    runs.history(site).getFirst().completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertEquals(1, attempts.get());
  }

  @Test
  void aSecondDryRunWaitsForTheFirstResultToReachTheReview() throws Exception {
    prepare();
    var dry = SwingTestSignals.onEdt(() -> button("mutationDryRun"));
    SwingUtilities.invokeAndWait(() -> {
      var commands = WorldChangeTestHooks.commandRunsForTest(panel);
      dispatch(dry);
      var entry = commands.history(site, "applyDryRun").getFirst();
      awaitDryWorker(entry);
      dispatch(dry);
      assertEquals(1, commands.history(site, "applyDryRun").size());
      assertFalse(dry.isEnabled());
    });
    SwingTestSignals.awaitEnabled(dry);
    SwingUtilities.invokeAndWait(() -> {
      dispatch(dry);
      assertEquals(
          2, WorldChangeTestHooks.commandRunsForTest(panel).history(site, "applyDryRun").size());
    });
    SwingTestSignals.awaitEnabled(dry);
  }

  @Test
  void aDryRunThatAnswersAfterItsReviewEndedShowsNothingAndReleasesTheForm() throws Exception {
    var gate = useEngineThatWaitsFor("gate-ended");
    prepare();
    var dry = SwingTestSignals.onEdt(() -> button("mutationDryRun"));
    SwingUtilities.invokeAndWait(() -> {
      dispatch(dry);
      assertTrue(panel.busyDialog(), "a running dry run keeps the form open");
      panel.siteFilesWritten(List.of(site.resolve("site.ae")));
      assertTrue(named(panel, "mutationInputFields", JComponent.class).isVisible());
    });
    Files.writeString(gate, "");
    var entry =
        SwingTestSignals.onEdt(() ->
            WorldChangeTestHooks.commandRunsForTest(panel).history(site, "applyDryRun").getFirst());
    awaitDryWorker(entry);
    awaitOnEdt(() -> !panel.busyDialog());
    SwingUtilities.invokeAndWait(() -> {
      var result = named(panel, "mutationDryResult", Prose.class);
      assertEquals("", result.getText(), "the result belonged to the review that ended");
      assertFalse(result.isVisible());
      assertFalse(dryRunProgress().isVisible());
    });
  }

  @Test
  void aDryRunThatAnswersAfterTheFormClosedDoesNotRefreshIt() throws Exception {
    var gate = useEngineThatWaitsFor("gate-closed");
    prepare();
    var dry = SwingTestSignals.onEdt(() -> button("mutationDryRun"));
    var entry = new AtomicReference<LocalCommandRuns.Entry>();
    SwingUtilities.invokeAndWait(() -> {
      dispatch(dry);
      entry.set(
          WorldChangeTestHooks.commandRunsForTest(panel).history(site, "applyDryRun").getFirst());
      panel.close();
      // Closing refreshes the form once, while the dry run is still running.
      assertTrue(dryRunProgress().isVisible());
    });
    Files.writeString(gate, "");
    awaitDryWorker(entry.get());
    // The entry tells its listeners in the order they subscribed, so the form's answer was queued
    // on
    // the event thread before awaitDryWorker returned. This runs after it.
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(dryRunProgress().isVisible(), "a closed form is not refreshed again");
      assertEquals(
          "Dry run: asking the server…", named(panel, "mutationDryResult", Prose.class).getText());
    });
  }

  /// Gives the form an engine whose every command waits until the returned file exists.
  private Path useEngineThatWaitsFor(String name) throws Exception {
    var root = directory.toRealPath();
    var gate = root.resolve(name);
    var executable =
        Files.writeString(
            root.resolve("ae-" + name),
            "#!/bin/sh\nwhile [ ! -e '" + gate + "' ]; do sleep 0.02; done\nexit 1\n");
    assertTrue(executable.toFile().setExecutable(true));
    engines = WorkspaceEngine.fixed(new Engine(executable));
    return gate;
  }

  /// The dry run's progress strip, found by the activity it names.
  private Component dryRunProgress() {
    var pending = new ArrayList<Component>(List.of(panel));
    while (!pending.isEmpty()) {
      var next = pending.removeLast();
      if (next instanceof Progress progress) {
        for (var child : progress.getComponents())
          if ("Apply dry run".equals(child.getAccessibleContext().getAccessibleName()))
            return progress;
      }
      if (next instanceof Container nested) pending.addAll(List.of(nested.getComponents()));
    }
    throw new AssertionError("no dry run progress");
  }

  private static void awaitOnEdt(BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var met = new AtomicBoolean();
    while (System.nanoTime() < end) {
      SwingUtilities.invokeAndWait(() -> met.set(condition.getAsBoolean()));
      if (met.get()) return;
      Thread.sleep(10);
    }
    throw new AssertionError("timed out");
  }

  private static void awaitDryWorker(LocalCommandRuns.Entry entry) {
    // The worker can finish here, but its Swing callback waits until this event returns.
    var finished = new CountDownLatch(1);
    Runnable signal =
        () -> {
          if (!entry.running()) finished.countDown();
        };
    entry.subscribe(signal);
    try {
      signal.run();
      await(finished);
    } finally {
      entry.unsubscribe(signal);
    }
  }

  @Test
  void changingTheFollowUpChoiceRequiresAnotherAcknowledgementForTheWrite() throws Exception {
    prepare();
    SwingUtilities.invokeAndWait(() -> {
      var write = button("mutationSubmit");
      var followUp = named(panel, "mutationFollowUp", JCheckBox.class);
      assertTrue(followUp.isVisible() && followUp.isSelected());
      assertEquals("Apply and check", write.getText());
      acknowledgement().doClick();
      assertTrue(write.isEnabled());
      followUp.setSelected(false);
      assertFalse(acknowledgement().isSelected());
      assertEquals("Apply", write.getText());
      assertFalse(write.isEnabled());
      assertTrue(button("mutationDryRun").isEnabled());
      dispatch(write);
      assertNoSubmission();
      acknowledgement().doClick();
      assertTrue(write.isEnabled());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void onlyALiveServerAsksForAcknowledgementBeforeTheWrite(boolean sandbox) throws Exception {
    writeServer(sandbox);
    prepare();
    SwingUtilities.invokeAndWait(() -> {
      var write = button("mutationSubmit");
      assertEquals(!sandbox, acknowledgement().isVisible());
      assertEquals(sandbox, write.isEnabled());
      if (!sandbox) {
        acknowledgement().doClick();
        assertTrue(write.isEnabled());
      }
      assertNoSubmission();
    });
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(5, TimeUnit.SECONDS));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }
  }

  private void assertEnded(String reason) {
    assertNoSubmission();
    assertFalse(acknowledgement().isEnabled());
    assertTrue(button("mutationReview").isEnabled());
    assertEquals(reason, named(panel, "mutationSummary", Prose.class).getText());
  }

  private void assertNoSubmission() {
    assertTrue(runs.history(site).isEmpty());
    assertFalse(named(panel, "mutationDryResult", Prose.class).isVisible());
  }

  private void open(MutationPanel.Capture capture) {
    open(MutationReview.Mode.APPLY, capture);
  }

  private void open(MutationReview.Mode mode, MutationPanel.Capture capture) {
    panel = new MutationPanel(site, runs, mode, engines, capture);
    panel.serverInputs().rememberIn(memory);
    panel.refreshDefaults(
        new CommandFixture(site)
            .plans(List.of(PLAN), PLAN)
            .receipts(List.of(RECEIPT), RECEIPT)
            .rollback(List.of(RECEIPT))
            .servers(config, List.of("sandbox"), "sandbox")
            .regions(REGION, Map.of())
            .build());
  }

  private static MutationPanel.Capture pauseAfterCapture(
      CountDownLatch captured, CountDownLatch release) {
    return (mode, engine, folder, servers, name, id) -> {
      var frozen = MutationReview.capture(mode, engine, folder, servers, name, id);
      captured.countDown();
      await(release);
      return frozen;
    };
  }

  private static void copyFixture(Path source, Path destination) throws Exception {
    try (var paths = Files.walk(source)) {
      for (var path : paths.toList()) {
        var target = destination.resolve(source.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
  }

  private void prepare() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      open(MutationReview::capture);
      button("mutationReview").doClick();
    });
    awaitReview();
  }

  private void awaitReview() throws Exception {
    SwingTestSignals.awaitState(
        () ->
            acknowledgement().isVisible() && acknowledgement().isEnabled()
                || button("mutationSubmit").isEnabled(),
        "the review to be ready");
  }

  private JButton button(String name) {
    var primary = WorldChangeTestHooks.button(panel, name);
    return primary != null ? primary : named(panel, name, JButton.class);
  }

  private JCheckBox acknowledgement() {
    return named(panel, "mutationAcknowledgement", JCheckBox.class);
  }

  private static void dispatch(AbstractButton button) {
    var event = new ActionEvent(button, ActionEvent.ACTION_PERFORMED, button.getActionCommand());
    for (var listener : button.getActionListeners()) listener.actionPerformed(event);
  }

  private static <T extends Component> T named(Container root, String name, Class<T> type) {
    for (var component : root.getComponents()) {
      if (name.equals(component.getName())) return type.cast(component);
      if (component instanceof Container child) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
