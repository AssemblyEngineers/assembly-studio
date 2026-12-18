package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// What the Run pane says happened, for each way a run can be in or end.
class RunSentenceTest {
  private final AtomicLong now = new AtomicLong();
  private RunLog log;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    log = RunTestHooks.log(now::get);
  }

  private static ProcessRunner.Evidence evidence() {
    return new ProcessRunner.Evidence(OptionalInt.empty(), new byte[0], new byte[0]);
  }

  @Test
  void eachStateHasItsOwnPlainSentence() {
    assertEquals("Finished in 1.2 s.", RunTestHooks.sentence("Finished", "1.2 s"));
    assertEquals(
        "Failed after 3.0 s. The output says why.", RunTestHooks.sentence("Failed", "3.0 s"));
    assertEquals("Cancelled after 0.5 s.", RunTestHooks.sentence("Cancelled", "0.5 s"));
    assertEquals("Running.", RunTestHooks.sentence("Running", "9.0 s"));
    assertTrue(RunTestHooks.sentence("Needs solve", "1 s").contains("needs a solve first"));
  }

  @Test
  void anUncertainEndKeepsItsUncertainty() {
    var running = RunTestHooks.sentence("May still be running", "4.0 s");
    assertTrue(running.startsWith("May still be running."), running);
    assertTrue(running.contains("Check and stop it"), running);
    var unknown = RunTestHooks.sentence("Outcome unknown", "4.0 s");
    assertTrue(unknown.contains("couldn’t confirm how this ended"), unknown);
    for (var words : new String[] {running, unknown}) {
      assertFalse(words.startsWith("Failed"), words);
      assertFalse(words.startsWith("Finished"), words);
      assertFalse(words.startsWith("Cancelled"), words);
    }
  }

  @Test
  void aRunHeldForTerminationThenEndedWithoutAnOutcomeIsStillUncertain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var run = log.start("Fetch", "command", () -> {});
      run.holdForTermination();
      assertTrue(
          RunTestHooks.sentence(run).startsWith("May still be running."),
          RunTestHooks.sentence(run));
      run.finishWithUnknownOutcome();
      assertTrue(RunTestHooks.sentence(run).contains("couldn’t confirm how this ended"));
    });
  }

  @Test
  void aCommandThatFailedOrWasCancelledSaysSo() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var failed = log.start("Plan", "command", null);
      failed.finished(new ProcessRunner.Nonzero(1, "", "", ProcessRunner.Lifecycle.unknown()));
      assertTrue(
          RunTestHooks.sentence(failed).startsWith("Failed after"), RunTestHooks.sentence(failed));
      var cancelled = log.start("Plan", "command", null);
      cancelled.finished(
          new ProcessRunner.Cancelled(evidence(), ProcessRunner.Lifecycle.unknown()));
      assertTrue(RunTestHooks.sentence(cancelled).startsWith("Cancelled after"));
    });
  }

  @Test
  void thePaneSaysWhatHappenedToTheSelectedRun() throws Exception {
    var seen = new String[3];
    SwingUtilities.invokeAndWait(() -> {
      var pane = new RunPane(log);
      try {
        var done = log.start("Plan", "command", null);
        done.finished(new ProcessRunner.Completed("", "", ProcessRunner.Lifecycle.unknown()));
        var unknown = log.start("Apply", "command", () -> {});
        unknown.holdForTermination();
        RunTestHooks.flush(pane);
        seen[0] = outcome(pane).getText();
        unknown.finishWithUnknownOutcome();
        RunTestHooks.flush(pane);
        seen[1] = outcome(pane).getText();
        log.select(done);
        RunTestHooks.flush(pane);
        seen[2] = outcome(pane).getText();
        assertTrue(
            outcome(pane).getAccessibleContext().getAccessibleName().startsWith("Outcome: "));
      } finally {
        pane.close();
      }
    });
    assertTrue(seen[0].startsWith("May still be running."), seen[0]);
    assertTrue(seen[1].contains("couldn’t confirm how this ended"), seen[1]);
    assertTrue(seen[2].startsWith("Finished in"), seen[2]);
  }

  private static JLabel outcome(RunPane pane) {
    return (JLabel) ExtensionUiFixture.named(pane, "runOutcome");
  }

  @Test
  void screenshotsInEveryTheme() throws Exception {
    var panes = new AtomicReference<RunPane>();
    SwingUtilities.invokeAndWait(() -> {
      var pane = new RunPane(log);
      var ok = log.start("Fetch snapshot", "ae --json fetch snapshot", null);
      ok.finished(new ProcessRunner.Completed("", "", ProcessRunner.Lifecycle.unknown()));
      var failed = log.start("Create plan", "ae --json plan", null);
      failed.finished(new ProcessRunner.Nonzero(1, "", "", ProcessRunner.Lifecycle.unknown()));
      var unknown = log.start("Apply plan", "ae --json apply", () -> {});
      unknown.holdForTermination();
      unknown.finishWithUnknownOutcome();
      RunTestHooks.flush(pane);
      panes.set(pane);
    });
    try {
      ReviewScreenshotTest.shootEveryTheme("run-history", panes.get(), new Dimension(900, 220));
    } finally {
      SwingUtilities.invokeAndWait(panes.get()::close);
    }
  }
}
