package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CheckEventsTest {
  private static final String RECEIPT = "r-000000000001";
  private static final String START =
      "{\"event\":\"started\",\"command\":\"check\",\"receipt_id\":\"r-000000000001\",\"snapshot\":\"abc\"}\n";
  private static final String BASE = "\"event\":\"finished\",\"receipt_id\":\"r-000000000001\",";
  private static final String PLAN = "\"plan_id\":\"p-1234567890abcdef\",";

  private CheckEvents.Result parse(String terminal, int exit) {
    return CheckEvents.parse(START + terminal + "\n", exit, RECEIPT, "sha256:abc");
  }

  @Test
  void recordedCheckEventsRejectAnExtraMember() throws Exception {
    try (var in =
        getClass()
            .getResourceAsStream("/cli/check/check-not-checked-failed-not-put-back-capped.jsonl")) {
      var stream = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
      assertInstanceOf(CheckEvents.NotChecked.class, CheckEvents.parse(stream, 0, RECEIPT, "3490"));
      for (var event : stream.lines().toList()) {
        var changed = stream.replace(event, "{\"extra\":1," + event.substring(1));
        assertInstanceOf(CheckEvents.Invalid.class, CheckEvents.parse(changed, 0, RECEIPT, "3490"));
      }
    }
  }

  @Test
  void verdictsAndCountsAreDistinct() {
    assertInstanceOf(
        CheckEvents.Landed.class,
        parse("{" + BASE + PLAN + "\"verdict\":\"landed\",\"not_checked\":[]}", 0));
    var claimed =
        assertInstanceOf(
            CheckEvents.Landed.class,
            parse(
                "{"
                    + BASE
                    + PLAN
                    + "\"verdict\":\"landed\",\"not_checked\":[],\"cells_claimed\":2,\"cells_judged\":0}",
                0));
    assertEquals(2L, claimed.cellsClaimed());
    for (String measure : new String[] {"cells_differing", "physical_findings"}) {
      var differs =
          assertInstanceOf(
              CheckEvents.Differs.class,
              parse("{" + BASE + PLAN + "\"verdict\":\"differs\",\"" + measure + "\":1}", 0));
      assertEquals(measure, differs.measure());
    }
    var result =
        assertInstanceOf(
            CheckEvents.NotChecked.class,
            parse(
                "{"
                    + BASE
                    + "\"verdict\":\"not_checked\",\"findings\":[{\"code\":\"AE6010\",\"cause\":\"early_snapshot\",\"message\":\"Too early\"}]}",
                0));
    assertEquals("early_snapshot", result.findings().getFirst().cause());
  }

  @Test
  void rejectsConflictingAndMalformedStreams() {
    String landed = "{" + BASE + PLAN + "\"verdict\":\"landed\",\"not_checked\":[]}";
    assertInstanceOf(CheckEvents.Invalid.class, parse(landed, 1));
    assertInstanceOf(
        CheckEvents.Invalid.class, CheckEvents.parse(START + landed, 0, RECEIPT, "abc"));
    assertInstanceOf(
        CheckEvents.Invalid.class, CheckEvents.parse(START + landed + "\n{}\n", 0, RECEIPT, "abc"));
    assertInstanceOf(
        CheckEvents.Invalid.class, CheckEvents.parse(START + landed + "\n", 0, RECEIPT, "abd"));
    assertInstanceOf(
        CheckEvents.Invalid.class,
        parse(landed.replace("landed", "landed\",\"verdict\":\"landed"), 0));
    assertInstanceOf(
        CheckEvents.Invalid.class,
        parse(
            "{" + BASE + PLAN + "\"verdict\":\"landed\",\"not_checked\":[],\"cells_claimed\":1}",
            0));
    assertInstanceOf(
        CheckEvents.Invalid.class,
        parse("{" + BASE + PLAN + "\"verdict\":\"differs\",\"cells_differing\":0}", 0));
    assertInstanceOf(
        CheckEvents.Invalid.class,
        parse("{" + BASE + "\"verdict\":\"not_checked\",\"findings\":[]}", 0));
    assertInstanceOf(
        CheckEvents.Invalid.class, parse("{\"event\":\"refused\",\"findings\":[]}", 1));
    assertInstanceOf(CheckEvents.Invalid.class, CheckEvents.parse("", 2, RECEIPT, "abc"));
  }

  @Test
  void faultExitMustAgree() {
    String fault =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"invariant\":\"x\",\"message\":\"bad\"}}";
    assertInstanceOf(CheckEvents.EngineFailure.class, parse(fault, 3));
    assertInstanceOf(CheckEvents.Invalid.class, parse(fault, 4));
    assertInstanceOf(
        CheckEvents.IoFailure.class,
        parse(
            "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"path\":\"x\",\"message\":\"bad\"}}",
            4));
  }

  @Test
  void invocationRejectsInvalidInputsAndPreservesArguments() {
    var command =
        CheckEvidence.invocation(Path.of("/bin/true"), Path.of("/tmp"), RECEIPT, "sha256:abc");
    assertEquals(
        java.util.List.of("--json", "check", RECEIPT, "--snapshot", "sha256:abc"),
        command.arguments());
    assertThrows(
        IllegalArgumentException.class,
        () -> CheckEvidence.invocation(Path.of("/bin/true"), Path.of("/tmp"), "r-1", "abc"));
    assertThrows(
        IllegalArgumentException.class,
        () -> CheckEvidence.invocation(Path.of("/bin/true"), Path.of("/tmp"), RECEIPT, "ABC"));
  }

  @Test
  void reportRetainsEvidenceAndDoesNotClaimUncheckedLanded() {
    String stdout =
        START
            + "{"
            + BASE
            + "\"verdict\":\"not_checked\",\"findings\":[{\"code\":\"AE6010\",\"cause\":\"early_snapshot\",\"message\":\"Too early\"}]}\n";
    var report =
        CheckEvidence.report(
            new ProcessRunner.Completed(stdout, "warning", ProcessLifecycleFixtures.exited()),
            RECEIPT,
            "abc");
    var observation = assertInstanceOf(CommandReport.Check.class, report.observation());
    var unchecked = assertInstanceOf(CheckEvents.NotChecked.class, observation.result());
    assertEquals("AE6010", unchecked.findings().getFirst().code());
    assertTrue(report.summary().contains("Applied change could not be checked"));
    assertTrue(report.summary().contains("Too early"));
    assertEquals(stdout, report.stdout());
    assertEquals("warning", report.stderr());
  }

  @Test
  void rejectsAdverseVerdictShapesAndIdentities() {
    String landed = "{" + BASE + PLAN + "\"verdict\":\"landed\",\"not_checked\":[]}";
    String differs = "{" + BASE + PLAN + "\"verdict\":\"differs\",\"cells_differing\":1}";
    for (String bad :
        new String[] {
          landed.replace("p-1234567890abcdef", "p-invalid"),
          landed.replace("r-000000000001", "r-000000000002"),
          landed.replace("[]}", "[],\"extra\":1}"),
          landed.replace("[]}", "[],\"cells_judged\":0}"),
          differs.replace("1}", "-1}"),
          differs.replace("1}", "1.5}"),
          differs.replace("1}", "9223372036854775808}"),
          differs.replace("1}", "1,\"physical_findings\":1}")
        }) assertInstanceOf(CheckEvents.Invalid.class, parse(bad, 0), bad);
    assertInstanceOf(
        CheckEvents.Invalid.class, CheckEvents.parse(landed + "\n" + START, 0, RECEIPT, "abc"));
    assertInstanceOf(
        CheckEvents.Invalid.class,
        CheckEvents.parse(START.replace("abc", "ABC") + landed + "\n", 0, RECEIPT, "abc"));
    assertInstanceOf(
        CheckEvents.Invalid.class,
        parse(
            "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"path\":\"x\",\"message\":\"bad\"}}",
            3));
    assertInstanceOf(
        CheckEvents.Landed.class,
        parse(landed.replace("[]}", "[],\"cells_claimed\":2,\"cells_judged\":3}"), 0));
  }

  @Test
  void findingsKeepOrderAndRejectUnsupportedFields() {
    String findings =
        "[{\"code\":\"AE6010\",\"cause\":\"designs_changed\",\"message\":\"First\"},{\"code\":\"AE6010\",\"cause\":\"unread_cells\",\"message\":\"Second\"}]";
    String terminal = "{" + BASE + "\"verdict\":\"not_checked\",\"findings\":" + findings + "}";
    var result = assertInstanceOf(CheckEvents.NotChecked.class, parse(terminal, 0));
    assertEquals(
        java.util.List.of("First", "Second"),
        result.findings().stream().map(f -> f.message()).toList());
    assertInstanceOf(
        CheckEvents.Invalid.class, parse(terminal.replace("\"First\"", "\"First\",\"line\":1"), 0));
  }

  @Test
  void reportSummariesSeparateCompletedVerdicts() {
    String landed = START + "{" + BASE + PLAN + "\"verdict\":\"landed\",\"not_checked\":[]}\n";
    String differs =
        START + "{" + BASE + PLAN + "\"verdict\":\"differs\",\"physical_findings\":2}\n";
    assertTrue(
        CheckEvidence.report(
                new ProcessRunner.Completed(landed, "", ProcessLifecycleFixtures.exited()),
                RECEIPT,
                "abc")
            .summary()
            .contains("Applied change matches world snapshot:"));
    var report =
        CheckEvidence.report(
            new ProcessRunner.Completed(differs, "", ProcessLifecycleFixtures.exited()),
            RECEIPT,
            "abc");
    assertTrue(report.summary().contains("World snapshot differs from applied change:"));
    var observation = assertInstanceOf(CommandReport.Check.class, report.observation());
    assertEquals(2, assertInstanceOf(CheckEvents.Differs.class, observation.result()).count());
    var malformed =
        CheckEvidence.report(
            new ProcessRunner.Completed("bad", "", ProcessLifecycleFixtures.exited()),
            RECEIPT,
            "abc");
    assertInstanceOf(
        CheckEvents.Invalid.class, ((CommandReport.Check) malformed.observation()).result());
  }
}
