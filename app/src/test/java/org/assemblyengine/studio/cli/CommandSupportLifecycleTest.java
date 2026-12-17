package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class CommandSupportLifecycleTest {
  @Test
  void unknownTerminationSuppressesSuccessInterpretationAndRetainsOutput() {
    var lifecycle = ProcessLifecycleFixtures.unknown();
    var interpretedEvents = new AtomicBoolean();

    var report =
        CommandSupport.report(
            new ProcessRunner.Completed("terminal event", "diagnostic", lifecycle),
            (stdout, exit) -> {
              interpretedEvents.set(true);
              return new CommandReport("reported success", stdout, "diagnostic");
            });

    assertFalse(interpretedEvents.get());
    assertNull(report.observation());
    assertFalse(report.summary().contains("reported success"));
    assertTrue(report.summary().contains("The command may still be running"));
    assertTrue(report.summary().contains("does not prove what changed in the world"));
    assertEquals("terminal event", report.stdout());
    assertEquals("diagnostic", report.stderr());
    assertEquals(lifecycle, report.lifecycle());
  }

  @Test
  void reportWrappersPreserveLifecycle() {
    var lifecycle = ProcessLifecycleFixtures.unknown();
    var observation = new CommandReport.Plan(new PlanEvents.Refused(List.of(), false));
    var report = new CommandReport("summary", "stdout", "stderr", lifecycle, observation);

    var withStderr = CommandSupport.withStderr(report, "replacement stderr");
    var uncertain = CommandSupport.uncertainWrites(report, "Inspect before retrying.");

    assertSame(observation, withStderr.observation());
    assertSame(observation, uncertain.observation());
    assertEquals(lifecycle, withStderr.lifecycle());
    assertEquals("replacement stderr", withStderr.stderr());
    assertEquals(lifecycle, uncertain.lifecycle());
    assertTrue(uncertain.summary().contains("Inspect before retrying."));
    assertEquals(report.headline(), withStderr.headline());
    assertEquals(report.headline(), uncertain.headline());
  }

  @Test
  void aStartupExceptionIsRetainedAsDetailNotAsTheHeadline() {
    var report =
        CommandSupport.report(
            new ProcessRunner.StartupFailure(
                new IOException("Example exception with a private local path."),
                ProcessRunner.Lifecycle.notLaunched()),
            (stdout, exit) -> fail("No process started"));
    assertEquals("The command could not start.", report.headline());
    assertTrue(report.summary().contains("Example exception"));
  }

  @Test
  void aCleanFinishIsToldPlainlyAndAnUnsureOneKeepsItsWarning() {
    var clean =
        CommandSupport.report(
            new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.exited()),
            (stdout, exit) -> new CommandReport("Checked.", stdout, ""));
    assertTrue(clean.summary().endsWith(CommandSupport.FINISHED), clean.summary());
    assertFalse(clean.summary().contains("child processes"), clean.summary());

    var unsure =
        CommandSupport.report(
            new ProcessRunner.Completed("", "", ProcessLifecycleFixtures.unknown()),
            (stdout, exit) -> new CommandReport("Checked.", stdout, ""));
    assertTrue(
        unsure.summary().contains("may still be running outside Studio’s tracking"),
        unsure.summary());
  }

  /// Studio's own stop is told as Studio's, not as the command failing with a signal's exit code.
  @Test
  void aCommandStudioStoppedForTooManyProcessesSaysSoAndClaimsNoOutcome() {
    var interpretedEvents = new AtomicBoolean();
    var stdout = "{\"event\":\"finished\"}\n";
    var result =
        new ProcessRunner.TooManyProcesses(
            ProcessRunner.DESCENDANT_LIMIT,
            new ProcessRunner.Evidence(
                java.util.OptionalInt.of(137),
                stdout.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                new byte[0]),
            ProcessLifecycleFixtures.exited());

    var report =
        CommandSupport.report(
            result,
            (out, exit) -> {
              interpretedEvents.set(true);
              return new CommandReport("reported success", out, "");
            });

    assertFalse(interpretedEvents.get());
    assertEquals("Studio stopped the command: it started too many processes.", report.headline());
    assertTrue(
        report
            .summary()
            .startsWith(
                "Studio stopped the command because it started more than 256 processes."
                    + " Captured output may be incomplete."),
        report.summary());
    assertFalse(report.summary().contains("137"), report.summary());
    assertEquals(stdout, report.stdout());
  }
}
