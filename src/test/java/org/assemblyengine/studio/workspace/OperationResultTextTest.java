package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.serve.RollbackComparison.At;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Reason;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.Test;

class OperationResultTextTest {
  private static final String PLAN = "p-0000000000000001";
  private static final String DIFFERENT = "r-000000000003";
  private static final String UNCHECKED = "r-000000000001";
  private static final String MATCHING = "r-000000000002";
  private static final String REVERSAL = "r-000000000004";
  private static final String SNAPSHOT = "8f".repeat(32);
  private static final String DIMENSION = "minecraft:overworld";

  @Test
  void applyResultReportsEachReceiptInStageOrder() {
    var operation = operation(true, PLAN, List.of(DIFFERENT, UNCHECKED, MATCHING));
    var state =
        WorldChangeTestHooks.state(
            operation,
            Phase.INCOMPLETE,
            SNAPSHOT,
            List.of(UNCHECKED),
            List.of(DIFFERENT),
            "Some receipts still need checking.");

    assertEquals("Apply · example · " + PLAN + " · r-3", OperationResultText.label(operation));
    assertEquals(
        "Some receipts still need checking.\n\nWorld snapshot\n"
            + SNAPSHOT
            + "\n\nApplied changes\n"
            + DIFFERENT
            + "  Differences\n"
            + UNCHECKED
            + "  Not checked\n"
            + MATCHING
            + "  Matches snapshot",
        OperationResultText.verification(state));
  }

  @Test
  void anApplyReceiptWithoutASnapshotIsUnchecked() {
    var state =
        WorldChangeTestHooks.state(
            operation(true, PLAN, List.of(UNCHECKED)),
            Phase.DEFERRED,
            null,
            List.of(),
            "Check later.");

    assertEquals(
        "Check later.\n\nApplied changes\n" + UNCHECKED + "  Not checked",
        OperationResultText.verification(state));
  }

  @Test
  void rollbackReceiptsKeepTheirKindAfterReadingASnapshot() {
    var state =
        WorldChangeTestHooks.state(
            operation(false, null, List.of(UNCHECKED)),
            Phase.ROLLED_BACK,
            SNAPSHOT,
            List.of(),
            "Read after roll back.");

    assertEquals(
        "Roll back · example · Saved records · r-1", OperationResultText.label(state.operation()));
    assertEquals(
        "Rollback verification\nNo block comparison result is available.\nRead after roll back."
            + "\n\nWorld snapshot\n"
            + SNAPSHOT
            + "\n\nRollbacks\nThe original applied changes are unavailable for this run.\n"
            + UNCHECKED,
        OperationResultText.verification(state));
  }

  @Test
  void reportLabelsTheEarliestReadAndKeepsDifferencesAndLeftPositionsSeparate() {
    var compared =
        new Compared(DIMENSION, 79, 31, 2, 4, List.of(new At(-1, 64, 7), new At(8, -4, -10)));
    String report = OperationResultText.verification(completed(compared));
    assertTrue(report.contains("World snapshot\n" + SNAPSHOT));
    assertTrue(report.contains("Earliest world read tick: 79 · Dimension: " + DIMENSION));
    assertTrue(
        report.contains("Positions compared: 31    Different positions: 2    Left alone: 4"));
    assertTrue(report.contains("Examples of differing positions: (-1, 64, 7), (8, -4, -10)."));
    assertTrue(report.contains("Chunks may be read at different ticks."));
    assertTrue(
        report.contains("Positions left alone and unrelated regions are outside the comparison."));
    assertTrue(
        report.endsWith(
            "Completed reversals and the changes they reversed\n"
                + REVERSAL
                + " reverses "
                + UNCHECKED));
  }

  @Test
  void neitherAWhollyLeftRollbackNorAnOlderEngineCanVerifyAnyBlocks() {
    String left =
        OperationResultText.verification(
            completed(new Compared(DIMENSION, 90, 0, 0, 6, List.of())));
    assertTrue(left.contains("No block positions were compared."));
    assertTrue(left.contains("Positions compared: 0    Different positions: 0    Left alone: 6"));
    assertFalse(left.contains("Examples of differing positions:"));

    var operation = rollbackOperation();
    var unsupported = new Unavailable(Reason.UNSUPPORTED);
    var old =
        new State(
            operation,
            Phase.ROLLED_BACK,
            SNAPSHOT,
            List.of(),
            List.of(),
            WorldChangeTestHooks.comparison(operation, unsupported),
            Optional.of(unsupported));
    String report = OperationResultText.verification(old);
    assertTrue(report.contains("No block comparison result is available."));
    assertTrue(report.contains("engine version doesn’t support rollback comparison"));
    assertTrue(report.contains(SNAPSHOT));
    assertFalse(report.contains("Positions compared:"));
  }

  @Test
  void pendingAndFailedReportsDescribeOnlyTheEvidenceTheyHave() {
    var operation = rollbackOperation();
    var deferred =
        WorldChangeTestHooks.state(
            operation, Phase.DEFERRED, null, List.of(), WorldChangeTestHooks.deferred(operation));
    var blockList =
        WorldChangeTestHooks.state(
            operation,
            Phase.READ_FAILED,
            SNAPSHOT,
            List.of(),
            WorldChangeTestHooks.readFailed(operation, true));
    var retry =
        WorldChangeTestHooks.state(
            operation,
            Phase.COMPARISON_FAILED,
            SNAPSHOT,
            List.of(),
            WorldChangeTestHooks.comparisonFailed(operation, "TIMEOUT"));
    assertUnverified(deferred, "Verify last operation", false);
    assertUnverified(blockList, "Retry the block list read.", true);
    assertUnverified(retry, "same saved snapshot", true);
  }

  private static void assertUnverified(State state, String reason, boolean namesSnapshot) {
    String report = OperationResultText.verification(state);
    assertTrue(report.contains("No block comparison result is available."));
    assertTrue(report.contains(reason));
    assertEquals(namesSnapshot, report.contains(SNAPSHOT));
    assertFalse(report.contains("Earliest world read tick:"));
    assertFalse(report.contains("Positions compared:"));
  }

  private static State completed(Compared compared) {
    var operation = rollbackOperation();
    return new State(
        operation,
        Phase.ROLLED_BACK,
        SNAPSHOT,
        List.of(),
        List.of(),
        WorldChangeTestHooks.comparison(operation, compared),
        Optional.of(compared));
  }

  private static Operation rollbackOperation() {
    return new Operation(
        false,
        "example",
        List.of(),
        List.of(REVERSAL),
        Path.of("ae"),
        Path.of("site"),
        PLAN,
        null,
        null,
        List.of(new Receipt(REVERSAL, UNCHECKED, Optional.of("sha256:" + SNAPSHOT))));
  }

  private static Operation operation(boolean apply, String plan, List<String> receipts) {
    return WorldChangeTestHooks.operation(
        apply, "example", List.of(), receipts, Path.of("ae"), Path.of("site"), plan, null, null);
  }
}
