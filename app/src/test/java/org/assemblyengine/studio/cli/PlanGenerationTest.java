package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.StringJoiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanGenerationTest {
  @TempDir Path temp;

  @Test
  void buildsAndValidatesFixedArguments() {
    var invocation =
        PlanGeneration.invocation(Path.of("/ae"), temp, "sha256:abc", "def", "2000000");
    assertEquals(
        List.of(
            "--json",
            "plan",
            "--snapshot",
            "sha256:abc",
            "--registry",
            "def",
            "--stage",
            "2000000"),
        invocation.arguments());
    assertEquals(
        6, PlanGeneration.invocation(Path.of("/ae"), temp, "a", "b", " ").arguments().size());
    for (String value : List.of("", "A", "0x1", "a".repeat(65), "<snapshot>"))
      assertThrows(
          IllegalArgumentException.class,
          () -> PlanGeneration.invocation(Path.of("/ae"), temp, value, "b", ""));
    for (String value : List.of("0", "01", "-1", "2000001", "1 "))
      assertThrows(
          IllegalArgumentException.class,
          () -> PlanGeneration.invocation(Path.of("/ae"), temp, "a", "b", value));
  }

  @Test
  void rejectsForgedArgumentsAndPathsBeforeStarting() throws Exception {
    Path executable = temp.resolve("ae");
    Files.writeString(executable, "not executable code");
    executable.toFile().setExecutable(true);
    var plan = new PlanGeneration();
    assertTrue(
        plan.run(
                new Invocation(
                    executable,
                    temp,
                    List.of("--json", "plan", "--snapshot", "<snapshot>", "--registry", "b")))
            .summary()
            .contains("Invalid"));
    assertTrue(
        plan.run(
                new Invocation(
                    executable,
                    temp,
                    List.of("--json", "plan", "--snapshot", "a", "--registry", "b", "--stage", "")))
            .summary()
            .contains("Invalid"));
    assertTrue(
        plan.run(PlanGeneration.invocation(temp.resolve("missing"), temp, "a", "b", ""))
            .summary()
            .contains("executable"));
    assertTrue(
        plan.run(PlanGeneration.invocation(executable, temp.resolve("missing"), "a", "b", ""))
            .summary()
            .contains("working directory"));
  }

  /// Each finished element adds a finding, so a large design says more than 1 MB.
  @Test
  void readsAPlanThatSaysMoreThanAMegabyte() throws Exception {
    String id = "p-0123456789abcdef";
    int count = 2_000;
    var findings = new StringJoiner(",");
    for (int i = 0; i < count; i++)
      findings.add(
          "{\"cause\":\"nothing_written\",\"code\":\"AE5007\",\"message\":\""
              + "every cell is in place ".repeat(40)
              + "\",\"name\":\"box-"
              + i
              + "\"}");
    var output = temp.resolve("output");
    Files.writeString(
        output,
        "{\"event\":\"started\",\"command\":\"plan\",\"snapshot\":\"abc\",\"registry\":\"def\"}\n"
            + "{\"event\":\"finished\",\"plan_id\":\""
            + id
            + "\",\"path\":\".ae/plans/"
            + id
            + "\",\"findings\":["
            + findings
            + "]}\n");
    assertTrue(Files.size(output) > 1024 * 1024);
    var executable = temp.resolve("ae");
    Files.writeString(executable, "#!/bin/sh\ncat '" + output + "'\n");
    assertTrue(executable.toFile().setExecutable(true));

    var report =
        new PlanGeneration().run(PlanGeneration.invocation(executable, temp, "abc", "def", ""));

    var observation = assertInstanceOf(CommandReport.Plan.class, report.observation());
    var finished = assertInstanceOf(PlanEvents.Finished.class, observation.result());
    assertEquals(id, finished.planId());
    assertEquals(count, finished.findings().size());
    assertEquals(Files.readString(output), report.stdout());
  }

  /// The plan's manifest says whether it releases an element. Without a release, an element whose
  /// cells are all in place is a result; with one, as a rename makes, it stays a finding and the
  /// summary says what the rename does to those cells.
  @Test
  void theManifestDecidesWhetherCellsInPlaceAreAResult() throws Exception {
    String id = "p-0123456789abcdef";
    String stream =
        "{\"event\":\"started\",\"command\":\"plan\",\"snapshot\":\"abc\",\"registry\":\"def\"}\n"
            + "{\"event\":\"finished\",\"plan_id\":\""
            + id
            + "\",\"path\":\".ae/plans/"
            + id
            + "\",\"findings\":[{\"cause\":\"nothing_written\",\"code\":\"AE5007\",\"message\":\"a wrote nothing\",\"name\":\"a\"}]}\n";
    var plan = Files.createDirectories(temp.resolve(".ae/plans").resolve(id));
    for (var releases : List.of(false, true)) {
      Files.writeString(
          plan.resolve("manifest.json"),
          releases ? "{\"elements\":[\"a\"],\"releases\":[\"old\"]}" : "{\"elements\":[\"a\"]}");
      var report =
          PlanGeneration.report(
              new ProcessRunner.Completed(stream, "", ProcessLifecycleFixtures.exited()),
              "abc",
              "def",
              temp);
      var finished = (PlanEvents.Finished) ((CommandReport.Plan) report.observation()).result();
      assertEquals(releases, finished.releases());
      assertEquals(releases ? 1 : 0, finished.problems().size());
      assertTrue(
          report
              .summary()
              .contains(releases ? PlanEvents.RENAMED : "1 element is already in the world."),
          report.summary());
    }
  }

  @Test
  void preservesFindingsAndRejectsContradictoryExit() {
    String start =
        "{\"event\":\"started\",\"command\":\"plan\",\"snapshot\":\"abc\",\"registry\":\"def\"}\n";
    String stream =
        start
            + "{\"event\":\"finished\",\"plan_id\":\"p-0123456789abcdef\",\"path\":\".ae/plans/p-0123456789abcdef\",\"findings\":[{\"code\":\"AE1000\",\"cause\":\"blocked\",\"message\":\"problem\"}]}\n";
    var report =
        PlanGeneration.report(
            new ProcessRunner.Completed(stream, "diagnostic", ProcessLifecycleFixtures.exited()),
            "sha256:abc",
            "def");
    assertTrue(report.observation() instanceof CommandReport.Plan);
    var observation = (CommandReport.Plan) report.observation();
    assertTrue(observation.result() instanceof PlanEvents.Finished);
    assertEquals(
        "AE1000", ((PlanEvents.Finished) observation.result()).findings().getFirst().code());
    assertTrue(report.summary().contains("AE1000"));
    assertTrue(report.summary().startsWith("Plan p-0123456789abcdef created. 1 finding."));
    assertFalse(report.summary().contains("partially changed"));
    assertEquals("diagnostic", report.stderr());
    assertTrue(
        PlanGeneration.report(
                new ProcessRunner.Nonzero(1, stream, "", ProcessLifecycleFixtures.exited()),
                "abc",
                "def")
            .summary()
            .contains("The engine returned an unreadable result"));
    assertTrue(
        PlanGeneration.report(
                new ProcessRunner.Completed(stream, "", ProcessLifecycleFixtures.exited()),
                "a",
                "def")
            .summary()
            .contains("The engine returned an unreadable result"));
  }

  @Test
  void validEmptyAndInvalidStreamsRemainDistinct() {
    String start =
        "{\"event\":\"started\",\"command\":\"plan\",\"snapshot\":\"abc\",\"registry\":\"def\"}\n";
    String empty =
        start
            + "{\"event\":\"finished\",\"plan_id\":\"p-0123456789abcdef\",\"path\":\".ae/plans/p-0123456789abcdef\",\"findings\":[]}\n";
    var valid =
        PlanGeneration.report(
            new ProcessRunner.Completed(empty, "", ProcessLifecycleFixtures.exited()),
            "abc",
            "def");
    var finished =
        assertInstanceOf(
            PlanEvents.Finished.class, ((CommandReport.Plan) valid.observation()).result());
    assertTrue(finished.findings().isEmpty());
    assertTrue(valid.summary().startsWith("Plan p-0123456789abcdef created. No findings."));
    var invalid =
        PlanGeneration.report(
            new ProcessRunner.Completed(
                empty.substring(0, empty.length() - 1), "", ProcessLifecycleFixtures.exited()),
            "abc",
            "def");
    assertInstanceOf(
        PlanEvents.Invalid.class, ((CommandReport.Plan) invalid.observation()).result());
  }

  @Test
  void preservesAdverseProcessEvidence() {
    var evidence =
        new ProcessRunner.Evidence(OptionalInt.empty(), new byte[] {'o'}, new byte[] {'e'});
    var report =
        PlanGeneration.report(
            new ProcessRunner.Cancelled(evidence, ProcessLifecycleFixtures.unknown()), "a", "b");
    assertEquals(null, report.observation());
    assertTrue(report.summary().contains("Cancelled"));
    assertTrue(
        report.summary().contains("plan files or protections may have been partially changed"));
    assertEquals("o", report.stdout());
    assertEquals("e", report.stderr());
    assertTrue(
        PlanGeneration.report(
                new ProcessRunner.StartupFailure(
                    new java.io.IOException("missing"), ProcessLifecycleFixtures.notLaunched()),
                "a",
                "b")
            .summary()
            .contains("Startup failure"));
    assertTrue(
        PlanGeneration.report(
                new ProcessRunner.Nonzero(3, "bad", "error", ProcessLifecycleFixtures.exited()),
                "a",
                "b")
            .summary()
            .contains("Inspect them before retrying"));
    assertFalse(new PlanGeneration().run(null).summary().contains("partially changed"));
  }
}
