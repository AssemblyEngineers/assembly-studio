package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview.Mode;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.assemblyengine.studio.contracts.RollbackLeft.Cause;
import org.junit.jupiter.api.Test;

class RollbackReportTest {
  private static final Path CLI = Path.of("src/test/resources/cli/mutation");
  private static final String ORIGINAL = "r-000000000001";

  @Test
  void stagedReportCountsRequestsAndLeftCellsSeparatelyInReverseStageOrder() throws Exception {
    var output = Files.readString(CLI.resolve("rollback-live-rolled-back-stages-json.jsonl"));
    var result = result(output, Mode.ROLLBACK_STAGED);
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, result.status());
    var text = details(result, Mode.ROLLBACK_STAGED);
    assertTrue(text.contains("The engine reported 1 cell requested for reversal."));
    assertTrue(text.contains("Across the stages, the engine reported 2 cells left in place."));
    assertTrue(text.contains("Positions include stage 1 (3, 0, 1)."));
    assertTrue(text.contains("Positions include stage 1 (3, 1, 1)."));
    var last = "Reported stage 2: receipt r-000000000003, 1 cell requested for reversal";
    var first =
        "Reported stage 1: receipt r-000000000004, 0 cells requested for reversal, 2 cells left";
    assertTrue(text.indexOf(last) >= 0);
    assertTrue(text.indexOf(first) > text.indexOf(last));
  }

  @Test
  void incompleteStagedReportKeepsStageFactsWithoutPromotingTheTerminal() throws Exception {
    var output = Files.readString(CLI.resolve("rollback-live-rolled-back-stages-json.jsonl"));
    var result = result(output + "bad suffix\n", Mode.ROLLBACK_STAGED);
    assertEquals(MutationOutcome.Status.UNKNOWN, result.status());
    var summary = new StringBuilder();
    RollbackReport.appendProcess(summary, result, false);
    assertTrue(summary.isEmpty());
    var text = details(result, Mode.ROLLBACK_STAGED);
    assertTrue(
        text.contains("For the stages it reported, the engine listed 2 cells left in place."));
    assertTrue(
        text.contains("Reported stage 1: receipt r-000000000004, 0 cells requested for reversal"));
    assertFalse(text.contains("The engine reported 1 cell requested for reversal."));
  }

  @Test
  void causeTotalsCountTheFullListAndCoordinatesAreBounded() {
    var entries = new ArrayList<RollbackLeft.Cell>();
    for (int i = 0; i < 1234; i++) entries.add(new RollbackLeft.Cell(i, 0, 0, Cause.SUPPORT));
    entries.add(new RollbackLeft.Cell(0, 1, 0, Cause.UNIT));
    entries.add(new RollbackLeft.Cell(1, 1, 0, Cause.CHANGED));
    var text = RollbackReport.recordedLeft(new RollbackLeft(entries));
    assertTrue(text.startsWith("The receipt records 1,236 cells left in place."));
    assertTrue(
        text.contains(
            "1,234 cells left because restoring the original block would remove support for another block."));
    assertTrue(text.contains("(0, 0, 0), (1, 0, 0) (1,232 more)"));
    assertFalse(text.contains("(2, 0, 0)"));
    assertTrue(text.contains("the block changed after Apply. Positions include (1, 1, 0)."));
    assertTrue(
        text.contains(
            "another cell in the same unit was left in place. Positions include (0, 1, 0)."));
  }

  @Test
  void headerWithoutARequestFingerprintDoesNotProveZero() {
    var receipt =
        new ReceiptInspection.Receipt(
            "r-000000000002", "p-49bcd844612d72ac", "rollback", "sandbox", "done", null);
    var result = new ReceiptInspection.Result(ReceiptInspection.Status.UNVERIFIED, "", receipt);
    assertEquals("Reversal request count unknown", RollbackReport.recordedRequest(result));
  }

  private static MutationOutcome.Result result(String stdout, Mode mode) {
    var process = new ProcessRunner.Completed(stdout, "", ProcessLifecycleFixtures.exited());
    var observation = new MutationRuns.Observation(process, null, false, false, false);
    return MutationOutcome.interpret(observation, mode, ORIGINAL, "live");
  }

  private static String details(MutationOutcome.Result result, Mode mode) {
    var text = new StringBuilder();
    MutationEventDisplay.appendReport(text, result, mode);
    return text.toString();
  }
}
