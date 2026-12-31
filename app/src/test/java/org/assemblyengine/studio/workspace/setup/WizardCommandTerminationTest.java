package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.nio.file.Path;
import java.util.List;
import javax.swing.AbstractButton;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.cli.HeldSnapshotLauncher;
import org.assemblyengine.studio.cli.LateProcess;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WizardCommandTerminationTest {
  @TempDir Path temp;
  private StartHarness harness;

  @AfterEach
  void closeWizard() throws Exception {
    if (harness != null) harness.close();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void creationKeepsItsLeaseUntilTheLastChildExits(boolean dismiss) throws Exception {
    try (var process = new LateProcess("{\"assembly\":\"main\",\"world\":\"harbor\"}\n")) {
      harness = new StartHarness(temp, true);
      harness.goTo(5);
      StartHarness.onEdt(() -> harness.journey.creationRunner = process.runner());
      harness.click("startNext");
      harness.await(
          "the writer to report its children",
          () -> mayStillBeRunning(harness.journey.log.runs().getFirst()));
      var held = StartHarness.onEdt(() -> harness.journey.log.runs().getFirst());
      var quit = new LocalCommandRuns(harness.journey.ownership);
      assertEquals("Creating the world", held.title());
      harness.click(dismiss ? "startCancel" : "startFetchCancel");
      process.exitFirst();
      assertTrue(process.awaitFirstExitObservation());
      assertTrue(harness.journey.ownership.blocked(harness.site()));
      assertFalse(quit.prepareQuit());
      assertNull(harness.journey.world);
      assertTrue(harness.calls().stream().noneMatch(call -> call.contains("fetch")));
      process.exitLast();
      harness.await("the writer's last child", () -> !harness.journey.running());
      assertUnknown(held);
      assertTrue(quit.prepareQuit());
      quit.resumeAfterQuit();
      assertNull(harness.journey.world);
      assertTrue(harness.opened.isEmpty());
      if (!dismiss) {
        assertEquals("Retry fetch", harness.wizardNextLabel());
        StartHarness.onEdt(() -> harness.journey.creationRunner = null);
        harness.click("startNext");
        harness.await("the explicit retry", () -> !harness.journey.running());
        assertEquals("Open the world", harness.wizardNextLabel());
        assertUnknown(held);
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void lateExitRequiresAnExplicitSnapshotRetry(boolean cancelDuringHold) throws Exception {
    try (var process = new LateProcess(HeldSnapshotLauncher.OUTPUT)) {
      var launcher = new HeldSnapshotLauncher(process);
      var held = holdSnapshot(launcher);
      var quit = new LocalCommandRuns(harness.journey.ownership);
      if (cancelDuringHold) {
        harness.click("startFetchCancel");
        assertTrue(StartHarness.onEdt(held::cancelRequested));
      }

      process.exitFirst();
      assertTrue(process.awaitFirstExitObservation());
      assertBlocked(launcher, quit);
      StartHarness.onEdt(() -> {
        fireDelayedAction("startBack");
        fireDelayedAction("startNext");
      });
      assertEquals(5, harness.step());
      assertEquals(List.of("snapshot"), launcher.commands());

      process.exitLast();
      harness.await("late termination to release the wizard", () -> !harness.journey.running());
      assertUnknown(held);
      assertEquals(List.of("snapshot"), launcher.commands());
      assertNull(harness.journey.fetchedSnapshot);
      assertNull(harness.journey.registry);
      assertTrue(quit.prepareQuit());
      quit.resumeAfterQuit();
      assertEquals("Retry fetch", harness.wizardNextLabel());
      assertFalse(harness.enabled("startBack"));

      harness.click("startNext");
      harness.await("the explicit retry", () -> !harness.journey.running());
      assertEquals(List.of("snapshot", "snapshot", "registry"), launcher.commands());
      assertEquals(FakeAe.MANIFEST, harness.journey.fetchedSnapshot.digest());
      assertEquals(FakeAe.REGISTRY, harness.journey.registry);
      assertEquals("Open the world", harness.wizardNextLabel());
      assertUnknown(held);
    }
  }

  @Test
  void closingTheWizardKeepsTheLeaseUntilTheLastChildExits() throws Exception {
    try (var process = new LateProcess(HeldSnapshotLauncher.OUTPUT)) {
      var launcher = new HeldSnapshotLauncher(process);
      var held = holdSnapshot(launcher);
      var quit = new LocalCommandRuns(harness.journey.ownership);

      harness.click("startCancel");
      assertTrue(harness.closed);
      assertTrue(StartHarness.onEdt(held::cancelRequested));
      process.exitFirst();
      assertTrue(process.awaitFirstExitObservation());
      assertBlocked(launcher, quit);

      process.exitLast();
      harness.await("the dismissed command to release its lease", () -> !harness.journey.running());
      assertUnknown(held);
      assertTrue(quit.prepareQuit());
      assertEquals(List.of("snapshot"), launcher.commands());
      assertNull(harness.journey.fetchedSnapshot);
      assertNull(harness.journey.registry);
      assertTrue(harness.opened.isEmpty());
    }
  }

  private RunLog.Run holdSnapshot(HeldSnapshotLauncher launcher) throws Exception {
    harness = new StartHarness(temp, true);
    harness.goTo(4);
    harness.click("startNext");
    StartHarness.onEdt(() -> harness.journey.tileFetch = launcher::fetchTiles);
    harness.click("startNext");
    harness.await(
        "the snapshot to start",
        () ->
            harness.journey.log.runs().stream()
                .anyMatch(entry -> entry.title().equals("Fetch world snapshot")));
    var run =
        StartHarness.onEdt(() ->
            harness.journey.log.runs().stream()
                .filter(entry -> entry.title().equals("Fetch world snapshot"))
                .findFirst()
                .orElseThrow());
    harness.await(
        "the snapshot's process report",
        () -> run.state() != RunLog.State.RUNNING || mayStillBeRunning(run));
    StartHarness.onEdt(() -> {
      assertTrue(run.lines().stream().anyMatch(line -> "finished".equals(line.name())));
      assertTrue(mayStillBeRunning(run));
    });
    return run;
  }

  private void assertBlocked(HeldSnapshotLauncher launcher, LocalCommandRuns quit)
      throws Exception {
    assertTrue(StartHarness.onEdt(harness.journey::running));
    assertFalse(harness.enabled("startBack"));
    assertFalse(harness.enabled("startNext"));
    assertEquals(List.of("snapshot"), launcher.commands());
    assertTrue(harness.journey.ownership.blocked(harness.site()));
    assertFalse(quit.prepareQuit());
  }

  private void fireDelayedAction(String name) {
    var button = harness.find(AbstractButton.class, name);
    var event = new ActionEvent(button, ActionEvent.ACTION_PERFORMED, button.getActionCommand());
    button.getActionListeners()[0].actionPerformed(event);
  }

  private static void assertUnknown(RunLog.Run run) throws Exception {
    StartHarness.onEdt(() -> {
      assertEquals(RunLog.State.FAILED, run.state());
      assertFalse(run.cancelRequested());
      assertTrue(RunTestHooks.summary(run).startsWith("Outcome unknown"));
    });
  }

  private static boolean mayStillBeRunning(RunLog.Run run) {
    return RunTestHooks.summary(run).startsWith("May still be running");
  }
}
