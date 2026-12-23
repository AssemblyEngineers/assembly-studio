package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.junit.jupiter.api.Test;

/// The engine's recorded streams that name cells a failed change could not put back.
class NotPutBackStreamsTest {
  private static final String APPLY = "p-fa33de085ac59a25";
  private static final String STAGED = "p-1642bd70e9e7f1b2";
  private static final String ORIGINAL = "r-000000000001";

  private static String fixture(String name) throws Exception {
    try (var in = NotPutBackStreamsTest.class.getResourceAsStream("/cli/" + name + ".jsonl")) {
      assertNotNull(in, name);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static MutationOutcome.Result refused(
      String name, MutationReview.Mode mode, String input, int stages) throws Exception {
    var process =
        new ProcessRunner.Nonzero(
            1, fixture("mutation/" + name), "", ProcessLifecycleFixtures.exited());
    var outcome =
        MutationOutcome.interpret(
            new MutationRuns.Observation(process, null, false, false, false),
            mode,
            input,
            "sandbox");
    assertEquals(MutationOutcome.Status.REPORTED_REFUSAL, outcome.status(), name);
    assertEquals(MutationOutcome.Completeness.COMPLETE, outcome.completeness(), name);
    assertEquals(stages, outcome.reportedEvents().reportedStages().size(), name);
    return outcome;
  }

  /// Each finding as its code, the cells it lists and how many more it leaves out.
  private static List<String> read(List<EngineFinding> findings) {
    return findings.stream()
        .map(f -> f.code() + " " + f.cells().cells().size() + "+" + f.cells().omitted())
        .toList();
  }

  private static List<String> read(MutationOutcome.Result outcome) {
    return read(outcome.reportedEvents().reportedTerminal().findings());
  }

  @Test
  void aFailedApplyIsReadAsRefusedWithBothFindings() throws Exception {
    var apply = MutationReview.Mode.APPLY;
    var failed = refused("apply-failed-not-put-back-json", apply, APPLY, 0);
    assertEquals(List.of("AE6007 0+0", "AE6019 2+0"), read(failed));
    var staged = refused("apply-failed-staged-not-put-back-json", apply, STAGED, 1);
    assertEquals(List.of("AE6007 0+0", "AE6019 1+0"), read(staged));
  }

  @Test
  void aFailedRollbackIsReadAsRefusedWithEveryFinding() throws Exception {
    var rollback = MutationReview.Mode.ROLLBACK;
    assertEquals(
        List.of("AE6007 0+0", "AE6019 2+0"),
        read(refused("rollback-failed-not-put-back-json", rollback, ORIGINAL, 0)));
    assertEquals(
        List.of("AE6009 0+0", "AE6019 16+4"),
        read(refused("rollback-refused-not-done-not-put-back-capped", rollback, ORIGINAL, 0)));
    var stages = MutationReview.Mode.ROLLBACK_STAGED;
    assertEquals(
        List.of("AE6007 0+0", "AE6019 1+0"),
        read(refused("rollback-failed-stages-not-put-back-json", stages, ORIGINAL, 1)));
  }

  @Test
  void cellsLeftByAnEarlierChangeAreNotAFailureOfThisRun() throws Exception {
    var apply = MutationReview.Mode.APPLY;
    var settled = refused("apply-reconciled-not-put-back-json", apply, APPLY, 0);
    assertEquals(List.of("AE6019 2+0"), read(settled));
    assertEquals(true, settled.reportedEvents().onlyEarlierCellsLeft());
    assertEquals(
        "The engine reported cells that an earlier change could not put back, and sent nothing"
            + " after settling that change. This report does not prove the world’s current state.",
        settled.summary());

    var failed = refused("apply-failed-not-put-back-json", apply, APPLY, 0);
    assertEquals(false, failed.reportedEvents().onlyEarlierCellsLeft());
  }

  @Test
  void anUncheckedChangeIsReadWithEveryFinding() throws Exception {
    var result =
        CheckEvents.parse(
            fixture("check/check-not-checked-failed-not-put-back-capped"), 0, ORIGINAL, "3490");
    var unchecked = assertInstanceOf(CheckEvents.NotChecked.class, result);
    assertEquals(List.of("AE6010 0+0", "AE6019 16+4"), read(unchecked.findings()));
  }
}
