package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.OperationFollowThrough.State;
import org.junit.jupiter.api.Test;

class OperationResultTextTest {
  private static final String PLAN = "p-0000000000000001";
  private static final String DIFFERENT = "r-000000000003";
  private static final String UNCHECKED = "r-000000000001";
  private static final String MATCHING = "r-000000000002";
  private static final String SNAPSHOT = "8f".repeat(32);

  @Test
  void applyResultReportsEachReceiptInStageOrder() {
    var operation = operation(true, PLAN, List.of(DIFFERENT, UNCHECKED, MATCHING));
    var state =
        new State(
            operation,
            Phase.INCOMPLETE,
            SNAPSHOT,
            List.of(UNCHECKED),
            List.of(DIFFERENT),
            "Some receipts still need checking.");

    assertEquals("Apply · example · " + PLAN, OperationResultText.label(operation));
    assertEquals(
        "Some receipts still need checking.\n\nWorld snapshot\n"
            + SNAPSHOT
            + "\n\nReceipts\n"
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
        new State(
            operation(true, PLAN, List.of(UNCHECKED)),
            Phase.DEFERRED,
            null,
            List.of(),
            "Check later.");

    assertEquals(
        "Check later.\n\nReceipts\n" + UNCHECKED + "  Not checked",
        OperationResultText.verification(state));
  }

  @Test
  void rollbackReceiptsKeepTheirKindAfterReadingASnapshot() {
    var state =
        new State(
            operation(false, null, List.of(UNCHECKED)),
            Phase.ROLLED_BACK,
            SNAPSHOT,
            List.of(),
            "Read after roll back.");

    assertEquals(
        "Roll back · example · Saved receipts", OperationResultText.label(state.operation()));
    assertEquals(
        "Read after roll back.\n\nWorld snapshot\n"
            + SNAPSHOT
            + "\n\nReceipts\n"
            + UNCHECKED
            + "  Roll back",
        OperationResultText.verification(state));
  }

  private static Operation operation(boolean apply, String plan, List<String> receipts) {
    return new Operation(
        apply, "example", List.of(), receipts, Path.of("ae"), Path.of("site"), plan, null, null);
  }
}
