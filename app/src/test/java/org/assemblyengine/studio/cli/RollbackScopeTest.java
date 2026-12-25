package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.junit.jupiter.api.Test;

/// The Snowfield fixture records a 27-cell plan applied in stages of 10, 10 and 7 under receipts
/// `r-1`, `r-2` and `r-3`. Rollback review names every receipt it reverses.
class RollbackScopeTest {
  private static final String PLAN = "p-3e1954c11ad51d97";
  private static final Map<String, Long> CELLS =
      Map.of("r-000000000001", 10L, "r-000000000002", 10L, "r-000000000003", 7L);

  private static ReceiptStoreInspection.Receipt apply(String id, long stage, String state) {
    return new ReceiptStoreInspection.Receipt(
        id,
        "apply",
        state,
        PLAN,
        "sandbox",
        "minecraft:overworld",
        OptionalLong.of(stage),
        false,
        true,
        true,
        null);
  }

  private static MutationArtifactInspection.Receipt metadata(long stage, long cells) {
    return new MutationArtifactInspection.Receipt(
        "apply",
        "done",
        "sandbox",
        PLAN,
        "minecraft:overworld",
        OptionalLong.of(cells),
        OptionalLong.of(0),
        OptionalLong.of(stage),
        false);
  }

  private static RollbackScope staged(String named, List<ReceiptStoreInspection.Receipt> store) {
    return RollbackScope.staged(
        named,
        metadata(2, 7),
        store,
        id -> CELLS.containsKey(id) ? OptionalLong.of(CELLS.get(id)) : OptionalLong.empty());
  }

  private static List<ReceiptStoreInspection.Receipt> applied() {
    return new ArrayList<>(
        List.of(
            apply("r-000000000001", 0, "done"),
            apply("r-000000000002", 1, "done"),
            apply("r-000000000003", 2, "done")));
  }

  @Test
  void oneThenAllThenOneShowsSevenThenTwentySevenThenSeven() {
    var one = RollbackScope.single("r-000000000003", metadata(2, 7));
    assertEquals(OptionalLong.of(7), one.total());
    var all = staged("r-000000000003", applied());
    assertEquals(OptionalLong.of(27), all.total());
    assertEquals(
        List.of("r-000000000003", "r-000000000002", "r-000000000001"),
        all.stages().stream().map(RollbackScope.Stage::receipt).toList(),
        "reverse order, last stage first");
    assertEquals(
        List.of("Stage 3", "Stage 2", "Stage 1"),
        all.stages().stream().map(RollbackScope.Stage::label).toList());
    assertEquals(
        OptionalLong.of(7), RollbackScope.single("r-000000000003", metadata(2, 7)).total());
  }

  @Test
  void afterTheLastStageIsReversedTheRemainingTotalIsTwenty() {
    var store = applied();
    store.set(2, apply("r-000000000003", 2, "rolled_back"));
    var remaining = staged("r-000000000002", store);
    assertTrue(remaining.complete());
    assertEquals(OptionalLong.of(20), remaining.total());
    assertEquals(
        List.of("r-000000000002", "r-000000000001"),
        remaining.stages().stream().map(RollbackScope.Stage::receipt).toList());
  }

  @Test
  void aMissingReceiptLeavesTheAggregateUnknown() {
    var store = applied();
    store.removeIf(r -> r.id().equals("r-000000000002"));
    var scope = staged("r-000000000003", store);
    assertFalse(scope.complete());
    assertTrue(scope.total().isEmpty(), "never sum a set the records cannot name in full");
  }

  @Test
  void aStageWhoseRecordIsTooLargeSaysSo() {
    var store = applied();
    var two = store.get(1);
    store.set(
        1,
        new ReceiptStoreInspection.Receipt(
            two.id(),
            two.kind(),
            two.state(),
            two.planId(),
            two.server(),
            two.dimension(),
            two.stage(),
            false,
            true,
            true,
            null,
            "Record is too large for Studio."));
    var scope = staged("r-000000000003", store);
    assertEquals(
        List.of(false, true, false),
        scope.stages().stream().map(RollbackScope.Stage::tooLarge).toList());
  }

  @Test
  void anUnrecordedCountLeavesTheTotalUnknownButTheSetKnown() {
    var scope =
        RollbackScope.staged(
            "r-000000000003",
            metadata(2, 7),
            applied(),
            id -> id.equals("r-000000000002") ? OptionalLong.empty() : OptionalLong.of(1));
    assertTrue(scope.complete());
    assertTrue(scope.total().isEmpty());
  }

  @Test
  void anotherServersStagesAreLeftOut() {
    var store = applied();
    store.add(
        new ReceiptStoreInspection.Receipt(
            "r-000000000009",
            "apply",
            "done",
            PLAN,
            "other",
            "minecraft:overworld",
            OptionalLong.of(2),
            false,
            true,
            true,
            null));
    assertEquals(3, staged("r-000000000003", store).stages().size());
  }

  @Test
  void dryRunNamesTheFirstPendingStageAndTheTotalSeparately() {
    assertEquals(
        "Dry run passed for the first pending stage, stage 1 of 3. The plan has 27 cells."
            + " Nothing changed. "
            + DryRunScope.NOT_COMPARED,
        DryRunScope.passed(27, new DryRunScope.Staged(0, 3)));
    assertEquals(
        "Dry run passed for the first pending stage, stage 3 of 3. The plan has 27 cells."
            + " Nothing changed. "
            + DryRunScope.NOT_COMPARED,
        DryRunScope.passed(27, new DryRunScope.Staged(2, 3)));
    assertFalse(DryRunScope.passed(27, new DryRunScope.Unstaged()).contains("checked 27"));
    assertTrue(DryRunScope.passed(31, new DryRunScope.Unknown()).contains("first pending stage"));
  }

  @Test
  void dryRunUsesTheLatestReceiptForEachStageAndRefusesToGuessAcrossAGap() {
    var plan =
        new MutationArtifactInspection.Plan(
            "minecraft:overworld", 27, List.of(10L, 10L, 7L), false, true, "snapshot", 27, 0);
    var receipts = applied();
    receipts.removeLast();
    assertEquals(new DryRunScope.Staged(2, 3), DryRunScope.stages(plan, PLAN, "sandbox", receipts));
    receipts.add(apply("r-000000000004", 1, "failed"));
    assertEquals(new DryRunScope.Staged(1, 3), DryRunScope.stages(plan, PLAN, "sandbox", receipts));
    receipts.add(apply("r-000000000005", 2, "done"));
    assertInstanceOf(
        DryRunScope.Unknown.class, DryRunScope.stages(plan, PLAN, "sandbox", receipts));
  }

  @Test
  void aCompletedReversalCannotBeCountedAsAnActiveStage() {
    var receipts = applied();
    receipts.add(
        new ReceiptStoreInspection.Receipt(
            "r-000000000004",
            "rollback",
            "done",
            PLAN,
            "sandbox",
            "minecraft:overworld",
            OptionalLong.empty(),
            false,
            true,
            true,
            "r-000000000003"));
    assertFalse(staged("r-000000000003", receipts).complete());
  }

  @Test
  void aFinishedRollbackDoesNotLeadToCheck() {
    assertFalse(MutationOutcome.ROLLBACK_REPORTED.contains("check the applied change"));
    assertTrue(
        MutationOutcome.ROLLBACK_REPORTED.contains("fresh block samples from the reviewed reads"));
    assertTrue(
        MutationOutcome.ROLLBACK_REPORTED.contains(
            "original block states at recorded rollback positions"));
  }
}
