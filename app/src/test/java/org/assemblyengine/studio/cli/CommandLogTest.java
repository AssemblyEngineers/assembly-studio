package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandLogTest {
  private static final String SERVER = "private-server.example";

  @TempDir Path site;

  @Test
  void aCommandThatDidNotStartIsLoggedWithTheSystemsReasonAndNoArguments() throws Exception {
    var log = new CapturedLog();
    var missing = site.resolve("no-such-program");
    var invocation =
        new Invocation(
            missing,
            site,
            List.of("--json", "apply", "--servers", site.toString(), "--server", SERVER));

    var result = new ProcessRunner(1024).run(invocation);

    assertInstanceOf(ProcessRunner.StartupFailure.class, result);
    var entry = only(log);
    assertTrue(entry.contains(" WARN "), entry);
    assertTrue(entry.contains("ae apply ended with StartupFailure: Cannot run"), entry);
    assertTrue(entry.contains("no-such-program"), entry);
    assertTrue(entry.contains("error=2") || entry.contains("error: 2"), entry);
    assertFalse(entry.contains(SERVER), entry);
    assertFalse(entry.contains("--servers"), entry);
  }

  /// The runner's own refusals are I/O failures too, and their words are not the system's.
  @Test
  void aCommandTheRunnerRefusesIsLoggedWithoutThatRefusalsMessage() throws Exception {
    var log = new CapturedLog();
    var invocation = new Invocation(site.resolve("ae"), site, List.of("--json", "world", "settle"));

    new ProcessRunner(1024).run(invocation);

    var entry = only(log);
    assertTrue(entry.contains("ae world settle ended with StartupFailure"), entry);
    assertFalse(entry.contains("Review the world command"), entry);
  }

  @Test
  void theResultDecidesTheLevel() throws Exception {
    var log = new CapturedLog();
    var invocation = new Invocation(site.resolve("ae"), site, List.of("--json", "plan", SERVER));
    var lifecycle = ProcessRunner.Lifecycle.notLaunched();

    CommandLog.note(invocation, new ProcessRunner.Completed("output", "errors", lifecycle));
    CommandLog.note(invocation, new ProcessRunner.Nonzero(1, SERVER, SERVER, lifecycle));
    CommandLog.note(invocation, new ProcessRunner.Nonzero(2, SERVER, SERVER, lifecycle));

    var entries = log.from(CommandLog.class);
    assertEquals(2, entries.size(), entries::toString);
    assertTrue(entries.get(0).contains(" INFO "), entries::toString);
    assertTrue(
        entries.get(0).endsWith("ae plan ended with Nonzero, exit code 1"), entries::toString);
    assertTrue(entries.get(1).contains(" WARN "), entries::toString);
    assertTrue(
        entries.get(1).endsWith("ae plan ended with Nonzero, exit code 2"), entries::toString);
    assertFalse(log.text().contains(SERVER), log.text());
  }

  @Test
  void aCommandStoppedBeforeItStartedIsInformation() throws Exception {
    var log = new CapturedLog();
    var runner = new ProcessRunner(1024);
    runner.cancel();

    runner.run(new Invocation(site.resolve("ae"), site, List.of("--json", "fmt", "--check")));

    var entry = only(log);
    assertTrue(entry.contains(" INFO "), entry);
    assertTrue(entry.contains("ae fmt ended with Cancelled"), entry);
  }

  @Test
  void aCommandRefusedBeforeTheRunnerStartsItIsLogged() throws Exception {
    var log = new CapturedLog();
    var invocation = new Invocation(site.resolve("ae"), site, List.of("--json", "fmt", SERVER));

    new ProcessRunner(1024).plan(invocation, null);
    new StreamingRunner(1024).staleSolve(invocation, event -> {});

    var entries = log.from(CommandLog.class);
    assertEquals(2, entries.size(), entries::toString);
    // Studio's own reason is an IOException too, but not one the system threw for the start.
    assertFalse(entries.get(0).contains("Expected a scoped"), entries::toString);
    for (var entry : entries) {
      assertTrue(entry.contains("ae fmt ended with StartupFailure"), entry);
      assertFalse(entry.contains(SERVER), entry);
    }
    assertTrue(entries.get(1).contains(": not the solve of the open assembly"), entries::toString);
  }

  @Test
  void onlyListedWordsAreTakenFromTheArguments() {
    assertEquals("world convert", words("world", "convert", "--assembly", SERVER));
    assertEquals("world", words("world", SERVER));
    assertEquals("check", words("--json", "check", "receipt-name", "--snapshot", "s"));
    assertEquals("apply", words("--json", "apply", "--stage", "plan-name"));
    assertEquals("--version", words("--version"));
    assertEquals("(unrecognized command)", words("--json", SERVER));
    assertEquals("(unrecognized command)", words("--servers", "world"));
    assertEquals("(unrecognized command)", words());
  }

  private static String words(String... arguments) {
    return CommandLog.words(List.of(arguments));
  }

  private static String only(CapturedLog log) throws InterruptedException {
    var entries = log.from(CommandLog.class);
    assertEquals(1, entries.size(), entries::toString);
    return entries.getFirst();
  }
}
