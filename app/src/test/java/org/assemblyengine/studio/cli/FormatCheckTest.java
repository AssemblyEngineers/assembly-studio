package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FormatCheckTest {
  @TempDir Path temp;

  @Test
  void createsFixedCheckInvocation() {
    Path executable = Path.of("/usr/bin/ae");
    Path site = Path.of("/tmp/a site; $(touch nope)");
    Invocation invocation = FormatCheck.invocation(executable, site);
    assertEquals(executable, invocation.executable());
    assertEquals(site, invocation.directory());
    assertEquals(List.of("--json", "fmt", "--check"), invocation.arguments());
  }

  @Test
  void bindsTheCheckToTheChosenEngineWithoutChangingItsArgumentsOrDirectory() {
    var engine = new Engine(Path.of("/tmp/chosen engine/ae"));
    var site = Path.of("/tmp/a site; $(touch nope)");

    var invocation = FormatCheck.invocation(Path.of("/tmp/previous/ae"), site).with(engine);

    assertEquals(engine.executable(), invocation.executable());
    assertEquals(site, invocation.directory());
    assertEquals(List.of("--json", "fmt", "--check"), invocation.arguments());
    assertSame(engine, invocation.engine());
    assertTrue(
        FormatCheck.preview(invocation)
            .contains("Environment: " + new TreeMap<>(engine.environment())));
  }

  @Test
  void previewQuotesLocationsAndEachArgumentAsData() {
    Invocation invocation =
        new Invocation(
            Path.of("/tmp/ae 'quoted'"),
            Path.of("/tmp/site; $(do-not-run)"),
            List.of("--json", "fmt\n--rewrite", "say \"hi\"\\"));
    String preview = FormatCheck.preview(invocation);
    assertTrue(preview.contains("Executable: \"/tmp/ae 'quoted'\""));
    assertTrue(preview.contains("Working directory: \"/tmp/site; $(do-not-run)\""));
    assertTrue(
        preview.endsWith("Arguments:\n\"--json\"\n\"fmt\\n--rewrite\"\n\"say \\\"hi\\\"\\\\\""));
    assertEquals(3, preview.lines().count() - 3);
  }

  @Test
  void reportsFinishedOnlyWhenEventsAgreeWithExit() {
    String stream =
        "{\"command\":\"fmt\",\"event\":\"started\",\"mode\":\"check\"}\n"
            + "{\"event\":\"finished\",\"files\":2,\"rewritten\":[]}\n";
    CommandReport success =
        FormatCheck.report(
            new ProcessRunner.Completed(stream, "diagnostic", ProcessLifecycleFixtures.exited()));
    // A finished check is the answer that nothing needs formatting, and says so.
    assertTrue(
        success.summary().startsWith("No formatting problems in 2 saved files."),
        success.summary());
    assertEquals(stream, success.stdout());
    assertEquals("diagnostic", success.stderr());

    CommandReport contradictory =
        FormatCheck.report(
            new ProcessRunner.Nonzero(
                1, stream, "exit mismatch", ProcessLifecycleFixtures.exited()));
    assertTrue(contradictory.summary().contains("The engine returned an unreadable result"));
    assertEquals("exit mismatch", contradictory.stderr());
  }

  @Test
  void filesTheFormatterWouldChangeAreReportedAsFormattingProblems() {
    String stream =
        "{\"command\":\"fmt\",\"event\":\"started\",\"mode\":\"check\"}\n"
            + "{\"event\":\"refused\",\"findings\":["
            + "{\"code\":\"AE1002\",\"cause\":\"not_canonical\",\"message\":\"Not canonical\",\"path\":\"a.ae\"},"
            + "{\"code\":\"AE1002\",\"cause\":\"not_canonical\",\"message\":\"Not canonical\",\"path\":\"b.ae\"}]}\n";
    CommandReport report =
        FormatCheck.report(
            new ProcessRunner.Nonzero(1, stream, "", ProcessLifecycleFixtures.exited()));
    assertTrue(
        report.summary().startsWith("Formatting problems in 2 saved files: 2 findings."),
        report.summary());
    assertTrue(report.summary().contains("a.ae"));
    // The headline names the files, which were only under Details.
    assertEquals("a.ae and b.ae need formatting. Format site… rewrites them.", report.headline());
  }

  @Test
  void theHeadlineNamesOneFileAndCountsWhatItCannotName() {
    assertEquals(
        "platform.ae needs formatting. Format site… rewrites it.",
        headline("platform.ae", "platform.ae"));
    assertEquals(
        "a.ae, b.ae and c.ae need formatting. Format site… rewrites them.",
        headline("a.ae", "b.ae", "c.ae"));
    assertEquals(
        "a.ae, b.ae and 2 more files need formatting. Format site… rewrites them.",
        headline("a.ae", "b.ae", "c.ae", "d.ae"));
  }

  private static String headline(String... paths) {
    var findings = new StringBuilder();
    for (var path : paths)
      findings
          .append(findings.isEmpty() ? "" : ",")
          .append("{\"code\":\"AE1002\",\"cause\":\"not_canonical\",\"message\":\"Not")
          .append(" canonical\",\"path\":\"")
          .append(path)
          .append("\"}");
    String stream =
        "{\"command\":\"fmt\",\"event\":\"started\",\"mode\":\"check\"}\n"
            + "{\"event\":\"refused\",\"findings\":["
            + findings
            + "]}\n";
    return FormatCheck.report(
            new ProcessRunner.Nonzero(1, stream, "", ProcessLifecycleFixtures.exited()))
        .headline();
  }

  @Test
  void reportsRefusalWithAllFindingDetails() {
    String stream =
        "{\"command\":\"fmt\",\"event\":\"started\",\"mode\":\"check\"}\n"
            + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE1000\",\"cause\":\"syntax\",\"message\":\"Unexpected token\",\"path\":\"src/a.ae\",\"line\":3,\"column\":4,\"name\":\"node\"}]}\n";
    CommandReport report =
        FormatCheck.report(
            new ProcessRunner.Nonzero(1, stream, "stderr kept", ProcessLifecycleFixtures.exited()));
    assertTrue(report.summary().contains("AE1000"));
    assertTrue(report.summary().contains("syntax"));
    assertTrue(report.summary().contains("Unexpected token"));
    assertTrue(report.summary().contains("src/a.ae:3:4"));
    assertTrue(report.summary().contains("[node]"));
    assertEquals("stderr kept", report.stderr());
  }

  @Test
  void reportsMalformedEventsAndEngineAndIoFaults() {
    CommandReport malformed =
        FormatCheck.report(
            new ProcessRunner.Completed(
                "not-json\n", "bad stream", ProcessLifecycleFixtures.exited()));
    assertTrue(malformed.summary().contains("The engine returned an unreadable result"));
    assertTrue(malformed.summary().contains("exit 0"));
    assertEquals("bad stream", malformed.stderr());

    String start = "{\"command\":\"fmt\",\"event\":\"started\",\"mode\":\"check\"}\n";
    String engineStream =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"message\":\"broken\",\"invariant\":\"state\"}}\n";
    CommandReport engine =
        FormatCheck.report(
            new ProcessRunner.Nonzero(
                3, engineStream, "engine stderr", ProcessLifecycleFixtures.exited()));
    assertTrue(engine.summary().contains("Engine error (state): broken"));
    assertTrue(engine.summary().contains("exit 3"));
    assertEquals("engine stderr", engine.stderr());

    String ioStream =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"denied\",\"path\":\"site.ae\"}}\n";
    CommandReport io =
        FormatCheck.report(
            new ProcessRunner.Nonzero(4, ioStream, "io stderr", ProcessLifecycleFixtures.exited()));
    assertTrue(io.summary().contains("File error at site.ae: denied"));
    assertEquals("The formatting check could not read a design or kit file.", io.headline());
    assertTrue(io.summary().contains("exit 4"));
    assertEquals("io stderr", io.stderr());
  }

  @Test
  void preservesRawEvidenceForInvalidUtf8AndDistinguishesFailures() {
    byte[] raw = {(byte) 0xc3, 0x28};
    var evidence = new ProcessRunner.Evidence(OptionalInt.of(3), raw, new byte[] {'e'});
    CommandReport invalidUtf8 =
        FormatCheck.report(
            new ProcessRunner.InvalidUtf8(
                new java.nio.charset.MalformedInputException(1),
                evidence,
                ProcessLifecycleFixtures.exited()));
    assertTrue(invalidUtf8.summary().contains("Invalid UTF-8"));
    assertTrue(invalidUtf8.stdout().contains("�"));
    assertTrue(invalidUtf8.summary().contains("raw stdout base64=wyg="));
    assertTrue(invalidUtf8.summary().contains("exit 3"));
    assertEquals("e", invalidUtf8.stderr());

    assertTrue(
        FormatCheck.report(
                new ProcessRunner.StartupFailure(
                    new IOException("missing"), ProcessLifecycleFixtures.notLaunched()))
            .summary()
            .contains("Startup failure"));
    assertTrue(
        FormatCheck.report(new ProcessRunner.Cancelled(evidence, ProcessLifecycleFixtures.exited()))
            .summary()
            .contains("Cancelled"));
    assertTrue(
        FormatCheck.report(
                new ProcessRunner.LimitExceeded(evidence, ProcessLifecycleFixtures.exited()))
            .summary()
            .contains("Output limit"));
    assertTrue(
        FormatCheck.report(
                new ProcessRunner.DrainTimeout(evidence, ProcessLifecycleFixtures.exited()))
            .summary()
            .contains("drain timed out"));
  }

  @Test
  void rejectsInvalidInputsWithoutStartingProcess() throws Exception {
    Path executable = temp.resolve("executable");
    Files.writeString(executable, "not run");
    executable.toFile().setExecutable(true);
    Invocation changed = new Invocation(executable, temp, List.of("--json", "fmt", "--rewrite"));
    CommandReport badArguments = new FormatCheck().run(changed);
    assertTrue(badArguments.summary().contains("Invalid: arguments"));

    Invocation missingExecutable = FormatCheck.invocation(temp.resolve("missing"), temp);
    assertTrue(new FormatCheck().run(missingExecutable).summary().contains("Invalid: executable"));

    Invocation missingDirectory = FormatCheck.invocation(executable, temp.resolve("missing-dir"));
    assertTrue(
        new FormatCheck().run(missingDirectory).summary().contains("Invalid: working directory"));
  }

  @Test
  void cancellationBeforeRunDoesNotStartProcess() throws Exception {
    Path executable = temp.resolve("executable");
    Files.writeString(executable, "not run");
    executable.toFile().setExecutable(true);
    FormatCheck check = new FormatCheck();
    check.cancel();
    CommandReport report = check.run(FormatCheck.invocation(executable, temp));
    assertTrue(report.summary().contains("Cancelled"));
  }
}
