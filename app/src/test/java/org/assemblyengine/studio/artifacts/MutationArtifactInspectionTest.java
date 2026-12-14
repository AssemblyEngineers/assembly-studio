package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MutationArtifactInspectionTest {
  private static final Path FIXTURES = Path.of("src/test/resources/contracts");

  @Test
  void planMetadataUsesOrderCellsAndStageUnitCounts() {
    var result =
        MutationArtifactInspection.plan(
            FIXTURES.resolve("plan-directory/staged"), "p-e97e74ba688be2ce");
    assertTrue(result.available(), result.refusal());
    assertEquals("minecraft:overworld", result.metadata().dimension());
    assertEquals(256, result.metadata().cells());
    assertEquals(java.util.List.of(100L, 100L, 56L), result.metadata().stageUnits());
    assertTrue(result.metadata().staged());
    assertFalse(
        MutationArtifactInspection.plan(
                FIXTURES.resolve("plan-directory/one-box"), "p-49bcd844612d72ac")
            .metadata()
            .staged());
    assertFalse(result.metadata().blocking());
  }

  @Test
  void receiptMetadataDoesNotClaimStoreEligibility() {
    var result =
        MutationArtifactInspection.receipt(
            FIXTURES.resolve("receipt-store/applied"), "r-000000000001");
    assertTrue(result.available(), result.refusal());
    var receipt = result.metadata();
    assertEquals("minecraft:overworld", receipt.dimension());
    assertEquals("sandbox", receipt.originalServer());
    assertEquals(256, receipt.cells().orElseThrow());
    assertEquals(0, receipt.clearedCells().orElseThrow());
    assertEquals("p-49bcd844612d72ac", receipt.planId());
    assertFalse(receipt.rejectsIndividualRollback());
    assertTrue(receipt.rejectsStagedRollback());
  }

  @Test
  void malformedAndIneligibleReceiptsAreNotAccepted() {
    var invalid =
        MutationArtifactInspection.receipt(
            FIXTURES.resolve("receipt-store/result-of-another-request"), "r-000000000001");
    assertFalse(invalid.available());
    var rolledBack =
        MutationArtifactInspection.receipt(
            FIXTURES.resolve("receipt-store/rolled-back"), "r-000000000001");
    assertTrue(rolledBack.available(), rolledBack.refusal());
    assertTrue(rolledBack.metadata().rejectsIndividualRollback());
  }
}
