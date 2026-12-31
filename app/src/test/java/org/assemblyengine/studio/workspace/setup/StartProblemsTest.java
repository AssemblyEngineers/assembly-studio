package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.assemblyengine.studio.cli.EngineOutcome;
import org.junit.jupiter.api.Test;

/// What New world from a server says of a command that did not finish.
class StartProblemsTest {
  @Test
  void aCommandThatStoppedBeforeItBeganShowsItsExitCodeAndStandardError() {
    var stopped = new EngineOutcome.Stopped<String>(1, "bin/ae: line 4: HOME: unbound variable\n");
    assertEquals(
        "The engine stopped with an error before it started the command. Open Details for its"
            + " exit code and error output.",
        StartProblems.describe(stopped));
    assertEquals(
        "Exit code 1\nbin/ae: line 4: HOME: unbound variable", StartProblems.details(stopped));
    // A launcher that writes nothing at all still says how it exited.
    assertEquals(
        "Exit code 127", StartProblems.details(new EngineOutcome.Stopped<String>(127, "")));
  }

  @Test
  void unreadableOutputSaysSoAndKeepsWhatTheCommandWroteInDetails() {
    var invalid = new EngineOutcome.Invalid<String>("the command printed nothing", "warning");
    assertEquals(
        "Studio couldn’t read what the command printed, so it can’t tell how it went.",
        StartProblems.describe(invalid));
    assertEquals("the command printed nothing\nwarning", StartProblems.details(invalid));
    assertEquals(
        "missing LF-terminated stream",
        StartProblems.details(new EngineOutcome.Invalid<String>("missing LF-terminated stream")));
  }
}
