package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.command.PlanEvidence.Findings;
import org.assemblyengine.studio.workspace.command.PlanEvidence.Recovery;
import org.assemblyengine.studio.workspace.command.PlanHistory.World;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.plan.PlanUse;
import org.junit.jupiter.api.Test;

class PlanEvidenceTest {
  private static final String PLAN = "p-93eac92c8fbfeb59";
  private static final String RECEIPT = "r-000000000001";
  private static final World CURRENT = new World(World.Kind.CURRENT, null);

  private static PlanInspection.Result noCells(boolean blocking, boolean releases) {
    return noCells(blocking, releases, Optional.empty());
  }

  private static PlanInspection.Result noCells(
      boolean blocking, boolean releases, Optional<PlanInspection.Staging> staging) {
    var manifest =
        new PlanInspection.Manifest(PLAN, blocking, 1, null, List.of(), releases, staging);
    var cells = new PlanCells.Result(PlanCells.Status.AVAILABLE, "", List.of());
    return new PlanInspection.Result(PlanInspection.Status.UNVERIFIED, "", manifest, cells);
  }

  @Test
  void aPlanCountedButNotListedIsAppliedByItsCounts() {
    var plan = noCells(false, false);
    var tally = new PlanCells.Tally(102_400, 0, 0, 102_400, 0, 0, 0, Map.of(), List.of());
    var cells =
        new PlanCells.Result(PlanCells.Status.LIMIT_EXCEEDED, "Too many to list", List.of(), tally);
    var evidence =
        PlanEvidence.inspect(
            new PlanInspection.Result(plan.status(), plan.reason(), plan.manifest(), cells));
    assertEquals("102,400 added", evidence.summary());
    assertNull(evidence.apply(null, CURRENT, false).reason());
  }

  @Test
  void aPlanTooLargeForStudioNamesTheCommandLineWhereItTakesThePlanAndOffersNoNewPlan() {
    var said =
        Map.of(
            PlanInspection.CommandLine.APPLIES,
            "This plan is too large for Studio. You can apply it from the command line.",
            PlanInspection.CommandLine.NEEDS_STAGES,
            "This plan is too large for Studio. It writes or clears more cells than one apply"
                + " takes, so plan it again with --stage.",
            PlanInspection.CommandLine.BLOCKED,
            "This plan is too large for Studio. It records findings that prevent Apply.",
            PlanInspection.CommandLine.NOTHING,
            "This plan is too large for Studio.");
    for (var commandLine : PlanInspection.CommandLine.values()) {
      var refused =
          new PlanInspection.Result(
              PlanInspection.Status.REFUSED,
              "Plan is too large for Studio. It has one more.",
              null,
              new PlanCells.Result(PlanCells.Status.UNAVAILABLE, "Too large", List.of()),
              null,
              commandLine);
      var decision = PlanEvidence.inspect(refused).apply(null, CURRENT, false);
      assertEquals(said.get(commandLine), decision.reason());
      assertEquals(Recovery.NONE, decision.recovery());
    }
  }

  @Test
  void aReleaseChangesOwnershipEvenWithoutWrites() {
    var evidence = PlanEvidence.inspect(noCells(false, true)).withFindings(Findings.SOME_IN_PLACE);
    assertTrue(evidence.renamed());
    assertFalse(evidence.drawsNothing());
    assertEquals("No blocks changed\nThis plan releases elements.", evidence.summary());
    assertNull(evidence.apply(null, CURRENT, true).reason());
    assertEquals(
        "Awaiting engine",
        evidence.apply(null, CURRENT, true).withCommandReason("Awaiting engine").reason());
  }

  @Test
  void noCellsAloneCannotProveThatTheWorldHoldsTheDesign() {
    var empty = PlanEvidence.inspect(noCells(false, false)).withFindings(Findings.SOME_IN_PLACE);
    assertTrue(empty.drawsNothing());
    assertEquals("No blocks changed", empty.summary());
    assertEquals(CommandTestHooks.NO_ELEMENTS, empty.apply(null, CURRENT, true).reason());
    assertEquals(CommandTestHooks.NO_CELLS, empty.apply(null, CURRENT, false).reason());
    assertEquals(Recovery.CREATE_PLAN, empty.apply(null, CURRENT, true).recovery());
  }

  @Test
  void zeroStagesDescribeARecordedLimitAndLeaveBlockingFindingsInControl() {
    var staging = Optional.of(new PlanInspection.Staging(0, 1));
    var evidence =
        PlanEvidence.inspect(noCells(true, false, staging)).withFindings(Findings.ALL_IN_PLACE);
    assertEquals("No blocks changed\n0 stages, up to 1 cell per stage", evidence.summary());
    assertEquals(Recovery.FINDINGS, evidence.apply(null, CURRENT, true).recovery());
  }

  @Test
  void laterWorldEvidenceChangesRecoveryWithoutReadingThePlanAgain() {
    var evidence = PlanEvidence.inspect(noCells(false, false)).withFindings(Findings.ALL_IN_PLACE);
    assertEquals(PlanEvidence.IN_WORLD, evidence.apply(null, CURRENT, false).reason());
    assertEquals(Recovery.NONE, evidence.apply(null, CURRENT, false).recovery());
    assertEquals("This plan has no cells to render.", evidence.renderReason(null));
    var rollback =
        new SiteArtifacts.Receipt(RECEIPT, PLAN, "rollback", "done", "local", Instant.EPOCH, 22L);
    var changed = new World(World.Kind.CHANGED, rollback);
    assertEquals(Recovery.FETCH_WORLD, evidence.apply(null, changed, false).recovery());
    assertEquals(Recovery.CREATE_PLAN, evidence.apply(null, World.UNKNOWN, false).recovery());
  }

  @Test
  void confirmedCellsAndUnavailableCellsKeepTheirOwnStates() {
    var plan = noCells(false, false);
    var confirmed =
        new PlanCells.Cell(0, 0, 0, PlanCells.Kind.CONFIRM, null, List.of(), List.of(), null, null);
    var cells = new PlanCells.Result(PlanCells.Status.AVAILABLE, "", List.of(confirmed));
    var withCells = new PlanInspection.Result(plan.status(), plan.reason(), plan.manifest(), cells);
    var unavailable = new PlanInspection.Result(plan.status(), plan.reason(), plan.manifest());
    assertEquals(
        PlanEvidence.CellState.NO_BLOCK_CHANGES,
        PlanEvidence.inspect(withCells).withFindings(Findings.ALL_IN_PLACE).cells());
    assertEquals(
        PlanEvidence.CellState.UNKNOWN,
        PlanEvidence.inspect(unavailable).withFindings(Findings.ALL_IN_PLACE).cells());
  }

  @Test
  void receiptEvidenceAndBlockingFindingsTakePrecedenceOverCommandAvailability() {
    var evidence = PlanEvidence.inspect(noCells(true, true)).withFindings(Findings.SOME_IN_PLACE);
    var applied = evidence.apply(RECEIPT, CURRENT, false).withCommandReason("Offline");
    assertEquals(Recovery.ROLL_BACK, applied.recovery());
    assertEquals(CommandTestHooks.applied(RECEIPT), applied.reason());
    assertEquals(Recovery.FINDINGS, evidence.apply(null, CURRENT, false).recovery());
  }

  @Test
  void onlyAnInterruptedReadOffersRetry() {
    var failed =
        new PlanInspection.Result(
            PlanInspection.Status.UNREADABLE, "Cannot read plan: unavailable", null);
    var missing = new PlanInspection.Result(PlanInspection.Status.ABSENT, "Absent", null);
    assertEquals(
        Recovery.RETRY_READ, PlanEvidence.inspect(failed).apply(null, CURRENT, false).recovery());
    assertEquals(
        Recovery.CREATE_PLAN, PlanEvidence.inspect(missing).apply(null, CURRENT, false).recovery());
  }

  @Test
  void aPendingReadDelaysOnlyPresentationAndACompleteReadSupersedesTheCatalog() {
    var catalog =
        new SiteArtifacts.Snapshot(
            List.of(new SiteArtifacts.Plan(PLAN, Instant.EPOCH, false, false)), List.of());
    var pending = new PlanUse(PLAN, null, true);
    assertTrue(pending.waitingForRead());
    assertFalse(pending.omitRender());
    assertEquals(PlanTestHooks.PLAN_NEEDS_ATTENTION, pending.applyPreflight(null, catalog));
    assertEquals("Engine unavailable", pending.applyPreflight("Engine unavailable", catalog));

    var inspected = PlanEvidence.inspect(noCells(false, true));
    var rereading = new PlanUse(PLAN, inspected, true);
    assertFalse(rereading.waitingForRead());
    assertNull(rereading.applyPreflight(null, catalog));
    assertEquals("Applied", rereading.applyPreflight("Applied", catalog));
  }
}
