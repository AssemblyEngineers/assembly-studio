package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class MutationEventsTest {
  private static final String PLAN = "p-7ec90a3f5aa5d8b2";

  private static String fixture(String name) throws Exception {
    try (var in =
        MutationEventsTest.class.getResourceAsStream("/cli/mutation/" + name + ".jsonl")) {
      assertNotNull(in);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static MutationEvents.Evidence parse(
      String text, int exit, MutationReview.Mode mode, String id, boolean complete) {
    return MutationEvents.parse(text, OptionalInt.of(exit), mode, id, "sandbox", complete);
  }

  @Test
  void resumedStageIsReportedOnlyAfterTheEngineFinishesItsOwnLine() throws Exception {
    var lines = fixture("apply-applied-staged-json").lines().toList();
    var progress = new StageProgress(PLAN, "sandbox", 3);
    progress.accept((lines.get(0) + "\n").getBytes(StandardCharsets.UTF_8));
    progress.accept(lines.get(2).getBytes(StandardCharsets.UTF_8));
    assertEquals(0, progress.finished());
    progress.accept(new byte[] {'\n'});
    assertEquals(2, progress.finished());
    var foreign = new StageProgress("p-0000000000000000", "sandbox", 3);
    foreign.accept((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
    assertEquals(0, foreign.finished());
  }

  @Test
  void pinnedIndividualAndStagedResults() throws Exception {
    var apply =
        parse(
            fixture("apply-applied-json"),
            0,
            MutationReview.Mode.APPLY,
            "p-5160af9d302b9546",
            true);
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, apply.status());
    assertEquals("r-000000000001", apply.reportedTerminal().receiptId());
    var staged =
        parse(fixture("apply-applied-staged-json"), 0, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, staged.status());
    assertEquals(2, staged.reportedStages().size());
    var rollback =
        parse(
            fixture("rollback-rolled-back-json"),
            0,
            MutationReview.Mode.ROLLBACK,
            "r-000000000001",
            true);
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, rollback.status());
    var stagedRollback =
        parse(
            fixture("rollback-rolled-back-stages-json"),
            0,
            MutationReview.Mode.ROLLBACK_STAGED,
            "r-000000000002",
            true);
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, stagedRollback.status());
    assertEquals("r-000000000001", stagedRollback.reportedStages().get(1).rollsBack());
  }

  @Test
  void partialEvidenceSurvivesMalformedTailAndIncompleteCapture() throws Exception {
    String stream = fixture("apply-applied-staged-json");
    var badTail = parse(stream + "garbage\n", 0, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.INCOMPLETE, badTail.status());
    assertEquals(2, badTail.reportedStages().size());
    assertNotNull(badTail.reportedTerminal());
    var capped = parse(stream, 0, MutationReview.Mode.APPLY, PLAN, false);
    assertEquals(MutationEvents.Status.INCOMPLETE, capped.status());
    assertEquals(2, capped.reportedStages().size());
    var truncated =
        parse(
            stream.substring(0, stream.lastIndexOf('{')),
            0,
            MutationReview.Mode.APPLY,
            PLAN,
            false);
    assertEquals(2, truncated.reportedStages().size());
    assertEquals(MutationEvents.Status.INCOMPLETE, truncated.status());
  }

  @Test
  void wrongIdentityOrderSumExitAndDuplicateKeysAreRejected() throws Exception {
    String stream = fixture("apply-applied-staged-json");
    assertEquals(
        MutationEvents.Status.INCOMPLETE,
        parse(stream, 0, MutationReview.Mode.APPLY, "p-0000000000000000", true).status());
    assertEquals(
        MutationEvents.Status.INCOMPLETE,
        parse(
                stream.replace("\"stage\":1", "\"stage\":0"),
                0,
                MutationReview.Mode.APPLY,
                PLAN,
                true)
            .status());
    assertEquals(
        MutationEvents.Status.INCOMPLETE,
        parse(
                stream.replace("\"cells\":3", "\"cells\":4"),
                0,
                MutationReview.Mode.APPLY,
                PLAN,
                true)
            .status());
    assertEquals(
        MutationEvents.Status.INCOMPLETE,
        parse(stream, 1, MutationReview.Mode.APPLY, PLAN, true).status());
    assertEquals(
        MutationEvents.Status.INCOMPLETE,
        parse(
                stream.replace("\"stage\":1", "\"stage\":1,\"stage\":1"),
                0,
                MutationReview.Mode.APPLY,
                PLAN,
                true)
            .status());
  }

  @Test
  void refusalAndFaultPreservePriorReportedStages() throws Exception {
    String stream = fixture("apply-applied-staged-json");
    String prefix = stream.substring(0, stream.lastIndexOf('{'));
    String refusal =
        "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6007\",\"cause\":\"test\",\"message\":\"test\"}]}\n";
    var result = parse(prefix + refusal, 1, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.REFUSED, result.status());
    assertEquals(2, result.reportedStages().size());
    String fault =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"invariant\":\"test\",\"message\":\"test\"}}\n";
    assertEquals(
        MutationEvents.Status.FAULT,
        parse(prefix + fault, 3, MutationReview.Mode.APPLY, PLAN, true).status());
  }

  @Test
  void rejectsMalformedStagesAndKeepsEarlierValidatedFacts() throws Exception {
    String stream = fixture("apply-applied-staged-json");
    for (String replacement :
        java.util.List.of(
            "\"stage\":-1",
            "\"stage\":1.5",
            "\"stage\":2147483648",
            "\"stage\":1,\"unexpected\":true")) {
      var result =
          parse(
              stream.replace("\"stage\":1", replacement), 0, MutationReview.Mode.APPLY, PLAN, true);
      assertEquals(MutationEvents.Status.INCOMPLETE, result.status(), replacement);
      assertEquals(1, result.reportedStages().size(), replacement);
    }
    var duplicate =
        parse(
            stream.replace("r-000000000002", "r-000000000001"),
            0,
            MutationReview.Mode.APPLY,
            PLAN,
            true);
    assertEquals(MutationEvents.Status.INCOMPLETE, duplicate.status());
    assertEquals(1, duplicate.reportedStages().size());
  }

  @Test
  void rejectsRollbackDuplicatesAndWrongOrderOrIdentity() throws Exception {
    String stream = fixture("rollback-rolled-back-stages-json");
    var duplicateReceipt =
        parse(
            stream.replace("r-000000000004", "r-000000000003"),
            0,
            MutationReview.Mode.ROLLBACK_STAGED,
            "r-000000000002",
            true);
    assertEquals(MutationEvents.Status.INCOMPLETE, duplicateReceipt.status());
    assertEquals(1, duplicateReceipt.reportedStages().size());
    var duplicateOriginal =
        parse(
            stream.replace(
                "\"rolls_back\":\"r-000000000001\"", "\"rolls_back\":\"r-000000000002\""),
            0,
            MutationReview.Mode.ROLLBACK_STAGED,
            "r-000000000002",
            true);
    assertEquals(MutationEvents.Status.INCOMPLETE, duplicateOriginal.status());
    assertEquals(1, duplicateOriginal.reportedStages().size());
    var ascending =
        parse(
            stream.replace("\"stage\":0", "\"stage\":2"),
            0,
            MutationReview.Mode.ROLLBACK_STAGED,
            "r-000000000002",
            true);
    assertEquals(MutationEvents.Status.INCOMPLETE, ascending.status());
    assertEquals(1, ascending.reportedStages().size());
    String individual =
        fixture("rollback-rolled-back-json")
            .replace("\"rolls_back\":\"r-000000000001\"", "\"rolls_back\":\"r-000000000009\"");
    assertEquals(
        MutationEvents.Status.INCOMPLETE,
        parse(individual, 0, MutationReview.Mode.ROLLBACK, "r-000000000001", true).status());
  }

  @Test
  void missingTerminalNewlineOrExitCannotEstablishSuccess() throws Exception {
    String stream = fixture("apply-applied-staged-json");
    var missing =
        parse(
            stream.substring(0, stream.lastIndexOf('{')), 0, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.INCOMPLETE, missing.status());
    assertEquals(2, missing.reportedStages().size());
    var newline =
        parse(stream.substring(0, stream.length() - 1), 0, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.INCOMPLETE, newline.status());
    assertEquals(2, newline.reportedStages().size());
    var noExit =
        MutationEvents.parse(
            stream, OptionalInt.empty(), MutationReview.Mode.APPLY, PLAN, "sandbox", true);
    assertEquals(MutationEvents.Status.INCOMPLETE, noExit.status());
    assertNotNull(noExit.reportedTerminal());
  }

  @Test
  void captureLimitPreservesCompleteStagesButDoesNotAcceptACutOffTerminal() throws Exception {
    String stream = fixture("apply-applied-staged-json");
    int terminal = stream.lastIndexOf('{');
    String oversized =
        stream.substring(0, terminal) + " ".repeat(1024 * 1024) + stream.substring(terminal);
    var result = parse(oversized, 0, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.INCOMPLETE, result.status());
    assertEquals(2, result.reportedStages().size());
    assertNull(result.reportedTerminal());
  }

  @Test
  void rejectsCellSumOverflowAndFaultExitConflict() throws Exception {
    String stream = fixture("apply-applied-staged-json");
    String overflow = stream.replace("\"cells\":2", "\"cells\":9223372036854775807");
    var result = parse(overflow, 0, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.INCOMPLETE, result.status());
    assertEquals(1, result.reportedStages().size());
    String prefix = stream.substring(0, stream.lastIndexOf('{'));
    String fault =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"path\":\"/site\",\"message\":\"failed\"}}\n";
    assertEquals(
        MutationEvents.Status.FAULT,
        parse(prefix + fault, 4, MutationReview.Mode.APPLY, PLAN, true).status());
    var mismatch = parse(prefix + fault, 3, MutationReview.Mode.APPLY, PLAN, true);
    assertEquals(MutationEvents.Status.INCOMPLETE, mismatch.status());
    assertEquals(2, mismatch.reportedStages().size());
  }
}
