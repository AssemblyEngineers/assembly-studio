package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.assemblyengine.studio.workspace.plan.SavedArtifactSelection.PlanPresentation;
import org.junit.jupiter.api.Test;

class SavedArtifactSelectionTest {
  private static final String FIRST = "p-0000000000000001";
  private static final String SECOND = "p-0000000000000002";
  private static final String RECEIPT = "r-000000000001";

  @Test
  void pendingSelectionAndDisplayedProvenanceHaveDifferentLifetimes() {
    var selection = new SavedArtifactSelection();
    var first = selection.followPlanCatalog(FIRST, false, null, false);
    assertEquals(PlanPresentation.SUMMARY, first.presentation());
    assertNull(selection.followPlanCatalog(FIRST, false, "first", true));
    assertTrue(selection.publishPlan(first, provenance(FIRST, "first")));

    var second = selection.selectPlan(SECOND, PlanPresentation.INSPECTION);
    assertEquals(FIRST, selection.displayedPlan().id());
    assertNull(selection.followPlanCatalog(FIRST, true, "second", true));
    assertFalse(selection.publishPlan(first, provenance(FIRST, "first")));
    assertTrue(selection.publishPlan(second, provenance(SECOND, "second")));
    assertSame(second, selection.followPlanCatalog(FIRST, true, "replacement", false));
    assertEquals("second", selection.displayedPlan().manifestFingerprint());
    var reopened = selection.selectPlan(SECOND, PlanPresentation.INSPECTION);
    assertFalse(selection.publishPlan(second, provenance(SECOND, "replacement")));
    assertTrue(selection.publishPlan(reopened, provenance(SECOND, "replacement")));
  }

  @Test
  void receiptRetiresPlansAndOnlyItsOwnReadCanConsumeItsQueuedRefresh() {
    var selection = new SavedArtifactSelection();
    var plan = selection.selectPlan(FIRST, PlanPresentation.INSPECTION);
    var receipt = selection.selectReceipt(RECEIPT);
    assertNull(selection.displayedPlan());
    assertFalse(selection.publishPlan(plan, provenance(FIRST, "first")));
    assertFalse(selection.leavePlan());
    assertNull(selection.followPlanCatalog(SECOND, false, null, false));

    assertFalse(selection.refreshReceiptNow(true));
    var reopened = selection.selectReceipt(RECEIPT);
    assertFalse(selection.isCurrent(receipt));
    assertFalse(selection.takeReceiptRefresh(reopened));
    assertFalse(selection.refreshReceiptNow(true));
    assertFalse(selection.refreshReceiptNow(true));
    assertFalse(selection.takeReceiptRefresh(receipt));
    assertTrue(selection.takeReceiptRefresh(reopened));
    assertFalse(selection.takeReceiptRefresh(reopened));

    assertFalse(selection.refreshReceiptNow(true));
    selection.selectPlan(FIRST, PlanPresentation.INSPECTION);
    assertFalse(selection.takeReceiptRefresh(reopened));
  }

  @Test
  void leavingAnInspectionLetsTheCatalogSupplyADefaultAgain() {
    var selection = new SavedArtifactSelection();
    var first = selection.selectPlan(FIRST, PlanPresentation.INSPECTION);
    assertTrue(selection.publishPlan(first, provenance(FIRST, "first")));
    assertNull(selection.followPlanCatalog(SECOND, false, "first", false));
    assertTrue(selection.leavePlan());
    assertNull(selection.displayedPlan());
    var second = selection.followPlanCatalog(SECOND, false, null, false);
    assertEquals(SECOND, second.id());
    assertEquals(PlanPresentation.SUMMARY, second.presentation());
  }

  private static PlanProvenance provenance(String id, String version) {
    return new PlanProvenance(id, null, version, CommandFlow.Inputs.UNKNOWN);
  }
}
