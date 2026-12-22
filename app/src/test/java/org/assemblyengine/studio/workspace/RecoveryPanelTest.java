package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.LateProcess;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RecoveryInspection;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.RecoveryPanel;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

public class RecoveryPanelTest {
  @org.junit.jupiter.api.BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void completedRollbackWithoutAFollowUpDoesNotPointToResults(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(plan, 10, 10, 7);
    fixture.prepareReversal(plan, false);
    fixture.reply(
        """
        {"event":"started","command":"rollback","server":"sandbox","receipt_id":"r-000000000003"}
        {"event":"finished","receipt_id":"r-000000000004","rolls_back":"r-000000000003","path":"receipts/r-000000000004","cells":7}
        """);
    var review =
        MutationReview.capture(
            MutationReview.Mode.ROLLBACK,
            fixture.engines.current().orElseThrow(),
            fixture.site,
            fixture.config,
            StagedOperationFixture.SERVER,
            StagedOperationFixture.THIRD);
    var runs = new MutationRuns();
    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    var panel =
        onEdt(() ->
            WorldChangeTestHooks.recoveryPanel(fixture.site, runs, RecoveryInspection::inspect));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var text = runDetails(panel).getText();
        assertTrue(text.contains("The engine reported 7 cells requested for reversal."), text);
        assertFalse(text.contains("Results"), text);
        assertFalse(text.contains("reviewed world read"), text);
        assertFalse(text.contains("snapshot from before"));
        assertFalse(text.contains("Choose a completed Apply"));
      });
      ReviewScreenshotTest.shootEveryTheme(
          "recovery-rollback-without-follow-up", panel, onEdt(panel::getPreferredSize));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void savedStagedRollbackKeepsItsStageNumbersAndOrder(@TempDir Path temporary) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(3, 2, 1);
    fixture.saveApplied(plan, 2, 1);
    var review =
        MutationReview.capture(
            MutationReview.Mode.ROLLBACK_STAGED,
            fixture.engines.current().orElseThrow(),
            fixture.site,
            fixture.config,
            StagedOperationFixture.SERVER,
            StagedOperationFixture.SECOND);
    var output =
        Files.readString(
            Path.of("src/test/resources/cli/mutation/rollback-rolled-back-stages-json.jsonl"));
    var state = fixture.root.resolve("settings");
    var runs =
        MutationTestRuns.withRecovery(
            state,
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Completed(
                        output, "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofSeconds(10));
    var result = runs.submit(review).completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
    assertEquals(output, ((ProcessRunner.Completed) result.process()).stdout());
    MutationRuns.flushRecoveryWrites().get(5, TimeUnit.SECONDS);
    var reopenedRuns = new MutationRuns(new SiteCommandOwnership(), state);
    var reopened =
        onEdt(() ->
            WorldChangeTestHooks.recoveryPanel(
                fixture.site, reopenedRuns, RecoveryInspection::inspect));
    try {
      var saved = onEdt(() -> (JTextArea) named(reopened, "recoverySavedCommands"));
      awaitText(
          saved, text -> text.contains("Reported stage 1"), () -> {}, "saved rollback stages");
      assertEquals(
          List.of(
              "Reported stage 2: record r-000000000003, rolls back r-000000000002, 1 cell requested for reversal",
              "Reported stage 1: record r-000000000004, rolls back r-000000000001, 2 cells requested for reversal"),
          reportedStages(onEdt(saved::getText)));
    } finally {
      SwingUtilities.invokeAndWait(reopened::close);
    }
  }

  private static List<String> reportedStages(String text) {
    return text.lines().filter(line -> line.startsWith("Reported stage ")).toList();
  }

  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container c) {
        var found = named(c, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void inspectionIsExplicitAndOffEdtWithoutHistory(@TempDir Path site) throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var rendered = new CountDownLatch(1);
    var offEdt = new AtomicBoolean();
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          WorldChangeTestHooks.recoveryPanel(
              site,
              new MutationRuns(),
              path -> {
                offEdt.set(!SwingUtilities.isEventDispatchThread());
                started.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                return RecoveryInspection.inspect(path);
              });
      var details = (JTextArea) named(panel[0], "recoveryRecords");
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("Inspection started:")) rendered.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
      assertTrue(
          ((JTextArea) named(panel[0], "recoveryRunDetails"))
              .getText()
              .contains("No commands are listed in this Studio session."));
      assertEquals(1, started.getCount());
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    assertTrue(offEdt.get());
    release.countDown();
    assertTrue(rendered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      String text = ((JTextArea) named(panel[0], "recoveryRecords")).getText();
      assertTrue(text.contains("Saved records:"));
      assertTrue(text.contains("sampled separately"));
      panel[0].close();
    });
  }

  @Test
  void closeRejectsLateInspection(@TempDir Path site) throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          WorldChangeTestHooks.recoveryPanel(
              site,
              new MutationRuns(),
              path -> {
                started.countDown();
                while (true) {
                  try {
                    release.await();
                    break;
                  } catch (InterruptedException ignored) {
                  }
                }
                try {
                  return RecoveryInspection.inspect(path);
                } finally {
                  finished.countDown();
                }
              });
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(panel[0]::close);
    release.countDown();
    assertTrue(finished.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(
          ((JTextArea) named(panel[0], "recoveryRecords"))
              .getText()
              .contains("Inspection started:"));
      assertFalse(((JButton) named(panel[0], "recoveryInspect")).isEnabled());
    });
  }

  @Test
  void pendingMarkerCanBeInspectedWithoutHistory(@TempDir Path temporary) throws Exception {
    Path site = temporary.toRealPath();
    Files.createDirectories(site.resolve(".ae/index"));
    Files.writeString(site.resolve(".ae/index/pending.json"), "{}");
    var rendered = new CountDownLatch(1);
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          WorldChangeTestHooks.recoveryPanel(site, new MutationRuns(), RecoveryInspection::inspect);
      var details = (JTextArea) named(panel[0], "recoveryRecords");
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("Inspection started:")) rendered.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(rendered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          ((JTextArea) named(panel[0], "recoveryRecords"))
              .getText()
              .contains("Pending index marker: Recorded"));
      panel[0].close();
    });
  }

  @Test
  void lateExitUpdatesOpenRecoveryAndFindsReceiptsAfterTheFirstScan(@TempDir Path temporary)
      throws Exception {
    var review = applyReview(temporary.toRealPath());
    var site = review.site();
    try (var process = new LateProcess(false)) {
      var runs = MutationTestRuns.create(() -> observe(process.runner()), Duration.ofSeconds(10));
      var standIns = new StandIns();
      var view =
          workspaceWithoutWatcher(site, null, runs, standIns.prompts(), standIns.deliveries());
      var catalogs = new LinkedBlockingQueue<Runnable>();
      var handoffs = new LinkedBlockingQueue<Runnable>();
      var delivered = new LinkedBlockingQueue<MutationRuns.Run>();
      var completed = new LinkedBlockingQueue<MutationRuns.Run>();
      var unsubscribe = runs.onCompletion(site, completed::add);
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        SwingUtilities.invokeAndWait(() -> standIns.catalog.set(catalogs::add));
        var run = runs.submit(review, handoffs::add, delivered::add);
        var original = run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
        var evidence = run.evidence().orElseThrow();
        var handoff = handoffs.poll(5, TimeUnit.SECONDS);
        assertNotNull(handoff);
        publishCatalog(catalogs);
        assertSame(run, completed.poll(5, TimeUnit.SECONDS));
        assertTrue(onEdt(() -> view.planFreshness().catalog().receipts().isEmpty()));

        var panel =
            onEdt(
                () -> WorldChangeTestHooks.recoveryPanel(site, runs, RecoveryInspection::inspect));
        try {
          var details = onEdt(() -> runDetails(panel));
          assertTrue(onEdt(details::getText).contains("Status: May still be running"));
          process.exitFirst();
          assertTrue(process.awaitFirstExitObservation());
          assertTrue(runs.active(site));
          String receipt = saveLateReceipt(site);
          awaitText(
              details,
              value -> value.contains("Status: Stopped, outcome unknown"),
              process::exitLast,
              "confirmed exit and an unknown outcome in the open Recovery details");
          publishCatalog(catalogs);
          SwingUtilities.invokeAndWait(() -> {
            assertEquals(receipt, view.planFreshness().catalog().receipts().getFirst().id());
            assertSame(run, ((JList<?>) named(panel, "recoveryHistory")).getSelectedValue());
            assertFalse(details.getText().contains("before trying again"));
          });
          assertFalse(runs.active(site));
          assertTrue(runs.awaitingHandoff(site));
          assertNull(delivered.poll());
          assertNull(completed.poll(), "Late exit must not replay the completion notification");
          assertSame(original, run.observation().orElseThrow());
          assertSame(evidence, run.evidence().orElseThrow());
          assertTrue(run.terminationWasUnconfirmed());
          SwingUtilities.invokeAndWait(handoff);
          assertSame(run, delivered.remove());
          assertFalse(runs.awaitingHandoff(site));
        } finally {
          SwingUtilities.invokeAndWait(panel::close);
        }
      } finally {
        unsubscribe.run();
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static MutationRuns.Command observe(ProcessRunner runner) {
    return new MutationRuns.Command() {
      public ProcessRunner.Result run(Invocation invocation) {
        return runner.run(invocation);
      }

      public void cancel() {
        runner.cancel();
      }
    };
  }

  private static WorkspaceView workspaceWithoutWatcher(Path site, MutationRuns runs)
      throws Exception {
    return workspaceWithoutWatcher(site, null, runs);
  }

  private static WorkspaceView workspaceWithoutWatcher(
      Path site, StudioPreferences preferences, MutationRuns runs) throws Exception {
    return workspaceWithoutWatcher(
        site, preferences, runs, WorkspacePrompts.DIALOGS, WorkspaceDeliveries.IMMEDIATE);
  }

  private static WorkspaceView workspaceWithoutWatcher(
      Path site,
      StudioPreferences preferences,
      MutationRuns runs,
      WorkspacePrompts prompts,
      WorkspaceDeliveries deliveries)
      throws Exception {
    var local = DemoSite.openLocal(site);
    return onEdt(() -> {
      var workspace =
          WorkspaceView.of(local)
              .changeTheme(ignored -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .engine(WorkspaceEngine.none())
              .prompts(prompts)
              .deliveries(deliveries)
              .build();
      workspace.stopWatchingSiteForTest();
      return workspace;
    });
  }

  @ParameterizedTest
  @CsvSource({"0, 1", "1, 2"})
  void stageFaultSurvivesCloseAndRelaunchWithAnUnreadableReceipt(
      int index, int stageNumber, @TempDir Path temporary) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(27, 10, 10, 7);
    if (index > 0) fixture.saveApplied(plan, 10);
    var preferences = new StudioPreferences(fixture.root.resolve("settings/preferences"));
    var command = new StageFault(plan.id(), index);
    var expectedStage =
        "Reported stage " + stageNumber + ": record " + command.receipt + ", cells 10";
    var runs =
        MutationTestRuns.withRecovery(
            preferences.directory(), () -> command, Duration.ofSeconds(10));
    var view = workspaceWithoutWatcher(fixture.site, preferences, runs);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      runToStageFault(fixture, preferences, runs, command, stageNumber);
      var recovery =
          onEdt(() ->
              WorldChangeTestHooks.recoveryPanel(fixture.site, runs, RecoveryInspection::inspect));
      try {
        var details = onEdt(() -> runDetails(recovery).getText());
        assertEquals(List.of(expectedStage), reportedStages(details));
        assertTrue(details.contains("Status: Reported fault"), details);
      } finally {
        SwingUtilities.invokeAndWait(recovery::close);
      }
      var closed = new CompletableFuture<Void>();
      SwingUtilities.invokeAndWait(() ->
          view.requestClose(
              () -> {
                view.dispose();
                WorkspaceFrame.closeWrites(preferences.flushWrites())
                    .completion()
                    .whenComplete((ignored, failure) -> {
                      if (failure == null) closed.complete(null);
                      else closed.completeExceptionally(failure);
                    });
              },
              () -> closed.completeExceptionally(new AssertionError("Close was vetoed"))));
      closed.get(5, TimeUnit.SECONDS);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    assertEquals(1, command.invocations.get());
    var journal = preferences.directory().resolve("mutation-recovery.json");
    var saved = Files.readString(journal);
    var lastWrite = Files.getLastModifiedTime(journal);
    assertFalse(saved.contains("fixture-only"));
    assertFalse(saved.contains(fixture.site.toString()));
    assertFalse(saved.contains(fixture.config.toString()));
    assertTrue(saved.contains("[" + index + ",\"" + command.receipt + "\""), saved);
    assertRestoredFault(fixture, preferences, expectedStage, command);
    assertEquals(saved, Files.readString(journal));
    assertEquals(lastWrite, Files.getLastModifiedTime(journal));
  }

  private static void runToStageFault(
      StagedOperationFixture fixture,
      StudioPreferences preferences,
      MutationRuns runs,
      StageFault command,
      int stageNumber)
      throws Exception {
    var completed = new LinkedBlockingQueue<MutationRuns.Run>();
    var unsubscribe = runs.onCompletion(fixture.site, completed::add);
    var panel =
        onEdt(() -> {
          var review =
              new MutationPanel(
                  fixture.site,
                  runs,
                  MutationReview.Mode.APPLY,
                  fixture.engines,
                  MutationReview::capture);
          ((JTextField) named(review, "mutationConfiguration")).setText(fixture.config.toString());
          ((JTextField) named(review, "mutationServer")).setText(StagedOperationFixture.SERVER);
          ((JTextField) named(review, "mutationArtifact")).setText(command.plan);
          ((JButton) named(review, "mutationReview")).doClick();
          return review;
        });
    try {
      var acknowledge = onEdt(() -> (JCheckBox) named(panel, "mutationAcknowledgement"));
      SwingTestSignals.awaitEnabled(acknowledge);
      SwingUtilities.invokeAndWait(() -> {
        acknowledge.doClick();
        ((JButton) named(panel, "mutationSubmit")).doClick();
      });
      var run = completed.poll(5, TimeUnit.SECONDS);
      assertNotNull(run, "The confirmed Apply did not finish");
      SwingTestSignals.awaitState(() -> !runs.awaitingHandoff(fixture.site), "result delivery");
      assertTrue(run.evidence().orElseThrow().store().acceptedReceipts().isEmpty());
      assertEquals(stageNumber, run.lastReportedStage());
      var summary = onEdt(() -> (JTextArea) named(panel, "mutationSummary"));
      awaitText(
          summary, text -> text.contains("Engine output: fixture-only"), () -> {}, "the fault");
      var finished =
          onEdt(summary::getText)
              .lines()
              .filter(line -> line.startsWith("Finished stages: "))
              .toList();
      assertEquals(List.of("Finished stages: " + stageNumber), finished);
    } finally {
      unsubscribe.run();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static void assertRestoredFault(
      StagedOperationFixture fixture,
      StudioPreferences preferences,
      String stage,
      StageFault command)
      throws Exception {
    var relaunched =
        MutationTestRuns.withRecovery(
            preferences.directory(), () -> command, Duration.ofSeconds(10));
    var view =
        workspaceWithoutWatcher(
            fixture.site,
            new StudioPreferences(preferences.directory().resolve("preferences")),
            relaunched);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var panel =
          onEdt(() ->
              WorldChangeTestHooks.recoveryPanel(
                  fixture.site, relaunched, RecoveryInspection::inspect));
      try {
        var savedCommands = onEdt(() -> (JTextArea) named(panel, "recoverySavedCommands"));
        awaitText(savedCommands, value -> value.contains(stage), () -> {}, "the saved stage");
        SwingUtilities.invokeAndWait(() -> {
          var saved = savedCommands.getText();
          assertEquals(List.of(stage), reportedStages(saved));
          assertTrue(saved.contains("Outcome unknown"), saved);
          assertTrue(saved.contains("The engine reported a fault"), saved);
          assertFalse(saved.contains("may still be running"), saved);
          assertFalse(saved.contains("fixture-only"), saved);
          assertEquals(0, ((JList<?>) named(panel, "recoveryHistory")).getModel().getSize());
          assertNotNull(view.unavailableReason("operation.verify"));
        });
        if (command.index == 0)
          ReviewScreenshotTest.shootEveryTheme(
              "recovery-saved-stage-fault", panel, onEdt(panel::getPreferredSize));
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    assertEquals(1, command.invocations.get(), "Relaunch and Recovery must not run a command");
  }

  private static final class StageFault implements MutationRuns.Command {
    private final AtomicInteger invocations = new AtomicInteger();
    private final String plan;
    private final int index;
    private final String receipt;

    private StageFault(String plan, int index) {
      this.plan = plan;
      this.index = index;
      receipt = List.of(StagedOperationFixture.FIRST, StagedOperationFixture.SECOND).get(index);
    }

    @Override
    public ProcessRunner.Nonzero run(Invocation invocation, Consumer<byte[]> output) {
      var result = run(invocation);
      output.accept(result.stdout().getBytes(StandardCharsets.UTF_8));
      return result;
    }

    @Override
    public ProcessRunner.Nonzero run(Invocation invocation) {
      invocations.incrementAndGet();
      try {
        var receipt =
            Files.createDirectories(
                invocation.directory().resolve("receipts").resolve(this.receipt));
        Files.writeString(receipt.resolve("receipt.json"), "{");
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
      var events =
          """
          {"event":"started","command":"apply","server":"sandbox","plan_id":"%1$s"}
          {"event":"stage_finished","stage":%3$d,"receipt_id":"%2$s","path":"receipts/%2$s","plan_id":"%1$s","cells":10}
          {"event":"failed","fault":{"kind":"engine","invariant":"fixture-only","message":"fixture-only"}}
          """
              .formatted(plan, receipt, index);
      return new ProcessRunner.Nonzero(
          3, events, "fixture-only", ProcessLifecycleFixtures.exited());
    }

    @Override
    public void cancel() {}
  }

  private static void publishCatalog(LinkedBlockingQueue<Runnable> catalogs) throws Exception {
    var publish = catalogs.poll(5, TimeUnit.SECONDS);
    assertNotNull(publish, "The command did not trigger an artifact scan");
    SwingUtilities.invokeAndWait(publish);
  }

  private static String saveLateReceipt(Path site) throws Exception {
    String id = "r-000000000001";
    Path source = Path.of("src/test/resources/contracts/receipt-store/applied/receipts", id);
    Path receipt = Files.createDirectories(site.resolve("receipts").resolve(id));
    Files.copy(source.resolve("request.json"), receipt.resolve("request.json"));
    Files.copy(source.resolve("receipt.json"), receipt.resolve("receipt.json"));
    return id;
  }

  @Test
  void reopeningObservesActiveRunWithoutCancellingIt(@TempDir Path temporary) throws Exception {
    var review = applyReview(temporary.toRealPath());
    Path site = review.site();
    var command = new StagedRefusal();
    var runs = MutationTestRuns.create(() -> command, Duration.ofMinutes(1));
    var run = runs.submit(review);
    try {
      assertTrue(command.started.await(5, TimeUnit.SECONDS), "Apply did not start");
      var panel =
          onEdt(() -> {
            StudioTheme.install(Theme.DARK);
            WorldChangeTestHooks.recoveryPanel(site, runs, RecoveryInspection::inspect).close();
            return WorldChangeTestHooks.recoveryPanel(site, runs, RecoveryInspection::inspect);
          });
      try {
        var details = onEdt(() -> runDetails(panel));
        assertTrue(onEdt(details::getText).contains("Running"));
        assertFalse(command.cancelled.get());
        changingSelectionRejectsInspection(site, runs);
        awaitText(
            details,
            value -> value.contains("Saved local results read at"),
            command.release::countDown,
            "saved results from the observed Apply");
        run.completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(() -> assertRefusalDetails(runDetails(panel).getText()));
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
      SwingUtilities.invokeAndWait(() -> assertReopenedRefusal(site, runs));
      assertFalse(command.cancelled.get());
    } finally {
      command.release.countDown();
    }
  }

  private static MutationReview applyReview(Path temporary) throws Exception {
    Path site = Files.createDirectory(temporary.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(".ae").resolve(source.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path executable = temporary.resolve("exe");
    Path config = temporary.resolve("config");
    Files.writeString(executable, "fake");
    assertTrue(executable.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"private\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return MutationReview.capture(
        MutationReview.Mode.APPLY, executable, site, config, "sandbox", "p-49bcd844612d72ac");
  }

  private static final class StagedRefusal implements MutationRuns.Command {
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicBoolean cancelled = new AtomicBoolean();

    public ProcessRunner.Result run(Invocation invocation) {
      started.countDown();
      try {
        release.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new ProcessRunner.Nonzero(
          1, stagedRefusal(), "private credential", ProcessLifecycleFixtures.exited());
    }

    public void cancel() {
      cancelled.set(true);
    }
  }

  private static void changingSelectionRejectsInspection(Path site, MutationRuns runs)
      throws Exception {
    var inspectionStarted = new CountDownLatch(1);
    var inspectionRelease = new CountDownLatch(1);
    var inspectionFinished = new CountDownLatch(1);
    var panel =
        onEdt(() ->
            WorldChangeTestHooks.recoveryPanel(
                site,
                runs,
                path -> {
                  inspectionStarted.countDown();
                  // Simulate a read that returns even after the selection cancels it.
                  while (inspectionRelease.getCount() != 0) {
                    try {
                      inspectionRelease.await();
                    } catch (InterruptedException ignored) {
                    }
                  }
                  try {
                    return RecoveryInspection.inspect(path);
                  } finally {
                    inspectionFinished.countDown();
                  }
                }));
    try {
      SwingUtilities.invokeAndWait(() -> ((JButton) named(panel, "recoveryInspect")).doClick());
      assertTrue(inspectionStarted.await(5, TimeUnit.SECONDS), "Inspection did not start");
      SwingUtilities.invokeAndWait(
          () -> ((JList<?>) named(panel, "recoveryHistory")).clearSelection());
      inspectionRelease.countDown();
      assertTrue(inspectionFinished.await(5, TimeUnit.SECONDS), "Inspection did not finish");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(
            ((JTextArea) named(panel, "recoveryRecords")).getText().contains("selection changed"));
        assertTrue(Buttons.acts((JButton) named(panel, "recoveryInspect")));
      });
    } finally {
      inspectionRelease.countDown();
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static JTextArea runDetails(RecoveryPanel panel) {
    return (JTextArea) named(panel, "recoveryRunDetails");
  }

  private static void assertRefusalDetails(String text) {
    assertTrue(text.contains("Saved local results read at"));
    assertTrue(text.contains("Reported stage 2: record r-000000000001"));
    assertTrue(text.contains("Finding code: AE6007"));
    assertFalse(text.contains("private credential"));
    assertFalse(text.contains("record null"));
    assertFalse(text.contains("applied change null"));
  }

  private static void assertReopenedRefusal(Path site, MutationRuns runs) {
    var reopened = WorldChangeTestHooks.recoveryPanel(site, runs, RecoveryInspection::inspect);
    try {
      assertTrue(runDetails(reopened).getText().contains("Finding code: AE6007"));
      assertRetainedRefusalRow((JList<?>) named(reopened, "recoveryHistory"));
    } finally {
      reopened.close();
    }
  }

  private static <E> void assertRetainedRefusalRow(JList<E> history) {
    var row =
        history
            .getCellRenderer()
            .getListCellRendererComponent(
                history, history.getModel().getElementAt(0), 0, false, false);
    assertEquals(
        "Apply p-49bcd844612d72ac | Reported refusal",
        WorkspaceTestSupport.component(row, JLabel.class).getText());
  }

  @Test
  void historyLabelsPreserveUnknownOutcomeAndTerminationBoundaries() {
    assertEquals(
        "Interrupted; outcome unknown",
        WorldChangeTestHooks.historyStatus(MutationOutcome.Status.INTERRUPTED));
    assertEquals(
        "May still be running",
        WorldChangeTestHooks.historyStatus(MutationOutcome.Status.TERMINATION_UNCONFIRMED));
    assertEquals(
        "Not launched (review refused)",
        WorldChangeTestHooks.historyStatus(MutationOutcome.Status.REVIEW_REFUSED));
    assertEquals(
        "Reported completion",
        WorldChangeTestHooks.historyStatus(MutationOutcome.Status.REPORTED_SUCCESS));
    assertEquals(
        "Reported refusal",
        WorldChangeTestHooks.historyStatus(MutationOutcome.Status.REPORTED_REFUSAL));
    assertEquals(
        "Reported fault",
        WorldChangeTestHooks.historyStatus(MutationOutcome.Status.REPORTED_FAULT));
    assertEquals(
        "Outcome unknown", WorldChangeTestHooks.historyStatus(MutationOutcome.Status.UNKNOWN));
  }

  public static String stagedRefusal() {
    return "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\"p-49bcd844612d72ac\"}\n"
        + "{\"event\":\"stage_finished\",\"stage\":1,\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\",\"plan_id\":\"p-49bcd844612d72ac\",\"cells\":2}\n"
        + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6007\",\"cause\":\"test\",\"message\":\"private credential\"}]}\n";
  }

  @Test
  void screenshotsInEveryThemeAtBothSizes() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var image = new java.util.concurrent.atomic.AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel =
            WorldChangeTestHooks.recoveryPanel(
                Path.of("/site"), new MutationRuns(), RecoveryInspection::inspect);
        assertEquals(StudioTheme.px("dialog-width-wide"), panel.getPreferredSize().width);
        var size = panel.getPreferredSize();
        panel.setSize(size);
        layout(panel);
        image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel.printAll(graphics);
        graphics.dispose();
        panel.close();
      });
      javax.imageio.ImageIO.write(
          image.get(),
          "png",
          output
              .resolve("recovery-panel-" + theme.name().toLowerCase(java.util.Locale.ROOT) + ".png")
              .toFile());
    }
  }

  @Test
  void populatedScreenshotsInEveryThemeAtBothSizes(@TempDir Path temporary) throws Exception {
    Path root = temporary.toRealPath();
    Path pending = Files.createDirectory(root.resolve("pending"));
    Files.createDirectories(pending.resolve(".ae/index"));
    Files.writeString(pending.resolve(".ae/index/pending.json"), "{}");
    Path malformed = Files.createDirectory(root.resolve("malformed"));
    Files.createDirectories(malformed.resolve("receipts/invalid"));
    captureInspectedScreenshots(pending, "pending", "Pending index marker: Recorded");
    captureInspectedScreenshots(
        malformed, "malformed", "Records needing repair: Unknown; store inspection incomplete");
  }

  private static void captureInspectedScreenshots(Path site, String state, String expected)
      throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    var ready = new CountDownLatch(1);
    var panel = new RecoveryPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          WorldChangeTestHooks.recoveryPanel(site, new MutationRuns(), RecoveryInspection::inspect);
      var details = (JTextArea) named(panel[0], "recoveryRecords");
      details
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  if (details.getText().contains("Inspection started:")) ready.countDown();
                }

                public void removeUpdate(DocumentEvent e) {}

                public void changedUpdate(DocumentEvent e) {}
              });
      ((JButton) named(panel[0], "recoveryInspect")).doClick();
    });
    assertTrue(ready.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() ->
        assertTrue(((JTextArea) named(panel[0], "recoveryRecords")).getText().contains(expected)));
    for (var theme : Theme.values()) {
      var image = new java.util.concurrent.atomic.AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        StudioTheme.refreshTree(panel[0]);
        var form =
            WorkspaceTestSupport.component(
                panel[0], org.assemblyengine.studio.ui.FormLayout.Form.class);
        assertEquals(StudioTheme.color("text-secondary"), form.labelAt(3, 0).getForeground());
        var size = panel[0].getPreferredSize();
        panel[0].setSize(size);
        layout(panel[0]);
        image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel[0].printAll(graphics);
        graphics.dispose();
      });
      javax.imageio.ImageIO.write(
          image.get(),
          "png",
          output
              .resolve(
                  "recovery-panel-"
                      + state
                      + "-"
                      + theme.name().toLowerCase(java.util.Locale.ROOT)
                      + ".png")
              .toFile());
    }
    SwingUtilities.invokeAndWait(panel[0]::close);
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (Component child : parent.getComponents()) if (child instanceof Container c) layout(c);
  }
}
