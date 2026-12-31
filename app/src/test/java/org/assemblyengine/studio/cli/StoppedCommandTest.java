package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A command that exits with an error having printed nothing failed before it began, like an engine
/// launcher that cannot find `HOME`. Every way Studio runs an engine command says so, with the exit
/// code and standard error, rather than calling its output unreadable.
class StoppedCommandTest {
  private static final String HOME = "bin/ae: line 4: HOME: unbound variable";

  @TempDir Path temp;

  private Path site() throws Exception {
    return Files.createDirectories(temp.resolve("site")).toRealPath();
  }

  /// A stand-in `ae` that prints `stdout`, writes `stderr` and exits with `exit`.
  private Path ae(String stdout, String stderr, int exit) throws Exception {
    var script = temp.resolve("ae");
    Files.writeString(
        script,
        "#!/bin/sh\nprintf '%s' '"
            + stdout
            + "'\nprintf '%s\\n' '"
            + stderr
            + "' >&2\nexit "
            + exit
            + "\n");
    assertTrue(script.toFile().setExecutable(true));
    return script;
  }

  private EngineOutcome<ServerInfo.Info> info(Path ae) throws Exception {
    return new ServerInfo()
        .run(ServerInfo.invocation(ae, site(), temp.resolve("servers.json"), "main"), null);
  }

  @Test
  void aStreamedCommandThatExitsWithAnErrorAndPrintsNothingStopped() throws Exception {
    var outcome = info(ae("", HOME, 1));
    var stopped = assertInstanceOf(EngineOutcome.Stopped.class, outcome);
    assertEquals(1, stopped.exitCode());
    assertEquals("Exit code 1\n" + HOME, stopped.details());
    assertEquals(CommandReport.Stopped.HEADLINE, stopped.problem());
  }

  @Test
  void aStreamedCommandThatExitsCleanlyAndPrintsNothingIsUnreadable() throws Exception {
    var outcome = info(ae("", HOME, 0));
    var invalid = assertInstanceOf(EngineOutcome.Invalid.class, outcome);
    assertEquals("the command printed nothing", invalid.reason());
    assertEquals(HOME, invalid.details());
  }

  @Test
  void unreadableOutputKeepsTheExitCodeAndStandardError() throws Exception {
    var outcome = info(ae("not json\n", HOME, 1));
    var invalid = assertInstanceOf(EngineOutcome.Invalid.class, outcome);
    assertEquals("Exit code 1\n" + HOME, invalid.details());
  }

  @Test
  void aReportedCommandThatExitsWithAnErrorAndPrintsNothingStopped() {
    var stderr = HOME + "\n";
    var nonzero = new ProcessRunner.Nonzero(1, "", stderr, ProcessLifecycleFixtures.exited());
    for (var report :
        new CommandReport[] {
          PlanGeneration.report(nonzero, "abc", "def"),
          CheckEvidence.report(nonzero, "r-012345678901", "abc")
        }) {
      assertEquals(CommandSupport.STOPPED, report.headline());
      assertTrue(report.summary().startsWith(CommandSupport.STOPPED + "\nExit code 1.\n"));
      assertEquals(new CommandReport.Stopped(1), report.observation());
      assertFalse(report.summary().contains("unreadable"), report.summary());
      assertEquals(stderr, report.stderr());
    }
    // A clean exit with nothing printed breaks the contract, so it is still unreadable.
    var empty = new ProcessRunner.Completed("", stderr, ProcessLifecycleFixtures.exited());
    var report = PlanGeneration.report(empty, "abc", "def");
    assertTrue(report.summary().contains("The engine returned an unreadable result"));
    assertTrue(report.summary().contains("the command printed nothing"));
  }

  @Test
  void aSolveThatExitsWithAnErrorAndPrintsNothingFailed() throws Exception {
    var outcome =
        new StaleSolve().run(StaleSolve.invocation(ae("", HOME, 1), site(), null, null, null));
    var failed = assertInstanceOf(StaleSolveEvents.Failed.class, outcome);
    assertEquals(CommandSupport.STOPPED_FACT + "\nExit code 1\n" + HOME, failed.message());
  }

  @Test
  void aParserSaysWhenTheCommandPrintedNothing() {
    assertEquals(
        new PlanEvents.Invalid("the command printed nothing"),
        PlanEvents.parse("", 1, "abc", "def"));
    assertEquals(
        new CheckEvents.Invalid("the command printed nothing"),
        CheckEvents.parse("", 1, "r-012345678901", "abc"));
    assertEquals(
        new PlanEvents.Invalid("missing LF-terminated stream"),
        PlanEvents.parse("{}", 1, "abc", "def"));
  }
}
