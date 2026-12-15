package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.workspace.PlanEvidence.Recovery;
import org.assemblyengine.studio.workspace.PlanHistory.World;
import org.junit.jupiter.api.Test;

class PlanEvidenceTest {
  private static final String PLAN = "p-93eac92c8fbfeb59";
  private static final String RECEIPT = "r-000000000001";
  private static final World CURRENT = new World(World.Kind.CURRENT, null);

  private static PlanInspection.Result noCells(boolean blocking, boolean releases) {
    var manifest = new PlanInspection.Manifest(PLAN, blocking, 0, null, List.of(), releases);
    var cells = new PlanCells.Result(PlanCells.Status.AVAILABLE, "", List.of());
    return new PlanInspection.Result(PlanInspection.Status.UNVERIFIED, "", manifest, cells);
  }

  @Test
  void aReleaseChangesOwnershipEvenWithoutWrites() {
    var evidence = PlanEvidence.inspect(noCells(false, true), true, true);
    assertTrue(evidence.renamed());
    assertFalse(evidence.drawsNothing());
    assertNull(evidence.apply(null, CURRENT, true).reason());
    assertEquals(
        "Awaiting engine",
        evidence.apply(null, CURRENT, true).withCommandReason("Awaiting engine").reason());
  }

  @Test
  void noCellsAloneCannotProveThatTheWorldHoldsTheDesign() {
    var empty = PlanEvidence.inspect(noCells(false, false), false, false);
    assertTrue(empty.drawsNothing());
    assertEquals(PlanEvidence.NO_ELEMENTS, empty.apply(null, CURRENT, true).reason());
    assertEquals(PlanEvidence.NO_CELLS, empty.apply(null, CURRENT, false).reason());
    assertEquals(Recovery.CREATE_PLAN, empty.apply(null, CURRENT, true).recovery());
  }

  @Test
  void laterWorldEvidenceChangesRecoveryWithoutReadingThePlanAgain() {
    var evidence = PlanEvidence.inspect(noCells(false, false), true, true);
    assertEquals(PlanEvidence.IN_WORLD, evidence.apply(null, CURRENT, false).reason());
    assertEquals(Recovery.NONE, evidence.apply(null, CURRENT, false).recovery());
    assertNull(evidence.renderReason(null));
    var rollback =
        new SiteArtifacts.Receipt(RECEIPT, PLAN, "rollback", "done", "local", Instant.EPOCH, 22L);
    var changed = new World(World.Kind.CHANGED, rollback);
    assertEquals(Recovery.FETCH_WORLD, evidence.apply(null, changed, false).recovery());
    assertEquals(Recovery.CREATE_PLAN, evidence.apply(null, World.UNKNOWN, false).recovery());
  }

  @Test
  void receiptEvidenceAndBlockingFindingsTakePrecedenceOverCommandAvailability() {
    var evidence = PlanEvidence.inspect(noCells(true, true), false, true);
    var applied = evidence.apply(RECEIPT, CURRENT, false).withCommandReason("Offline");
    assertEquals(Recovery.ROLL_BACK, applied.recovery());
    assertEquals(PlanEvidence.applied(RECEIPT), applied.reason());
    assertEquals(Recovery.FINDINGS, evidence.apply(null, CURRENT, false).recovery());
  }

  @Test
  void onlyAnInterruptedReadOffersRetry() {
    var failed =
        new PlanInspection.Result(
            PlanInspection.Status.UNREADABLE, "Cannot read plan: unavailable", null);
    var missing = new PlanInspection.Result(PlanInspection.Status.ABSENT, "Absent", null);
    assertEquals(
        Recovery.RETRY_READ,
        PlanEvidence.inspect(failed, false, false).apply(null, CURRENT, false).recovery());
    assertEquals(
        Recovery.CREATE_PLAN,
        PlanEvidence.inspect(missing, false, false).apply(null, CURRENT, false).recovery());
  }

  @Test
  void aPendingReadDelaysOnlyPresentationAndACompleteReadSupersedesTheCatalog() {
    var catalog =
        new SiteArtifacts.Snapshot(
            List.of(new SiteArtifacts.Plan(PLAN, Instant.EPOCH, false, false)), List.of());
    var pending = new PlanUse(PLAN, null, true);
    assertTrue(pending.waitingForRead());
    assertFalse(pending.omitRender());
    assertEquals(PlanUse.PLAN_NEEDS_ATTENTION, pending.applyPreflight(null, catalog));
    assertEquals("Engine unavailable", pending.applyPreflight("Engine unavailable", catalog));

    var inspected = PlanEvidence.inspect(noCells(false, true), false, false);
    var rereading = new PlanUse(PLAN, inspected, true);
    assertFalse(rereading.waitingForRead());
    assertNull(rereading.applyPreflight(null, catalog));
    assertEquals("Applied", rereading.applyPreflight("Applied", catalog));
  }
}
