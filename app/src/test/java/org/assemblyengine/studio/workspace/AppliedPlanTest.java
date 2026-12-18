package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Whether a plan is applied, which takes Apply away in the toolbar and puts Roll back in its place
/// in the Plan pane, follows the engine's own rule: by the receipts of the server applied to alone,
/// and for a staged plan by the latest receipt of each stage.
class AppliedPlanTest {
  private static final String PLAN = "p-0384289e78dc43de";
  private static final Instant AT = Instant.parse("2026-12-10T20:35:00Z");
  @TempDir Path site;

  private static SiteArtifacts.Receipt apply(String id, String state, String server, Long stage) {
    return new SiteArtifacts.Receipt(
        id, PLAN, "apply", state, server, AT, null, "minecraft:overworld", stage);
  }

  private static SiteArtifacts.Snapshot catalog(
      Integer stages, String server, SiteArtifacts.Receipt... receipts) {
    var list = List.of(receipts);
    var plan =
        new SiteArtifacts.Plan(
            PLAN,
            AT,
            SiteArtifacts.holdingApply(list, PLAN, stages, server) != null,
            true,
            null,
            null,
            null,
            null,
            stages);
    return new SiteArtifacts.Snapshot(List.of(plan), list, server);
  }

  /// A staged plan whose second stage failed after its first is not applied: Apply stays open, and
  /// the pane says it stopped partway. Once a later receipt of that stage is done, it is applied,
  /// held by the last stage's receipt.
  @Test
  void aStagedPlanIsAppliedOnlyWhenItsLastStageIs() {
    var first = apply("r-000000000001", "done", "sandbox", 0L);
    var failed = apply("r-000000000002", "failed", "sandbox", 1L);
    var partly = catalog(2, "sandbox", first, failed);
    assertFalse(partly.plans().getFirst().applied());
    assertNull(PlanHistory.applyOf(partly, PLAN));
    assertEquals(
        "An earlier Apply stopped partway: 1 of 2 stages are applied on sandbox. Apply sends the"
            + " rest.",
        PlanHistory.stoppedPartway(partly, PLAN));

    var finished = apply("r-000000000003", "done", "sandbox", 1L);
    var whole = catalog(2, "sandbox", first, failed, finished);
    assertTrue(whole.plans().getFirst().applied());
    assertEquals("r-000000000003", PlanHistory.applyOf(whole, PLAN));
    assertNull(PlanHistory.stoppedPartway(whole, PLAN));

    // The latest receipt of a stage decides it: a later failed one undoes an earlier done one.
    var again = apply("r-000000000004", "failed", "sandbox", 1L);
    assertNull(PlanHistory.applyOf(catalog(2, "sandbox", first, failed, finished, again), PLAN));
  }

  /// An Apply rehearsed on a sandbox says nothing of the live server, and Roll back opens the
  /// receipt of the server applied to.
  @Test
  void onlyTheReceiptsOfTheServerAppliedToCount() {
    var rehearsal = apply("r-000000000001", "done", "rehearsal", null);
    assertNull(PlanHistory.applyOf(catalog(null, "live", rehearsal), PLAN));
    assertFalse(catalog(null, "live", rehearsal).plans().getFirst().applied());
    assertEquals(
        "r-000000000001", PlanHistory.applyOf(catalog(null, "rehearsal", rehearsal), PLAN));
    var live = apply("r-000000000002", "done", "live", null);
    var rehearsedAgain = apply("r-000000000003", "done", "rehearsal", null);
    assertEquals(
        "r-000000000002",
        PlanHistory.applyOf(catalog(null, "live", rehearsal, live, rehearsedAgain), PLAN));
    // A staged plan's stages count on the server applied to alone.
    var stage0 = apply("r-000000000004", "done", "rehearsal", 0L);
    var stage1 = apply("r-000000000005", "done", "live", 1L);
    assertNull(PlanHistory.applyOf(catalog(2, "live", stage0, stage1), PLAN));
    // A rolled back receipt no longer holds the plan.
    assertNull(
        PlanHistory.applyOf(
            catalog(null, "live", apply("r-000000000006", "rolled_back", "live", null)), PLAN));
  }

  /// The catalog reads how many stages a plan has from its `stages.json`.
  @Test
  void theCatalogReadsAPlansStages() throws Exception {
    var directory = Files.createDirectories(site.resolve(".ae/plans/" + PLAN));
    Files.writeString(
        directory.resolve("manifest.json"),
        "{\"blocking\":false,\"dimension\":\"minecraft:overworld\",\"files\":{\"stages.json\":"
            + "\"sha256:"
            + "0".repeat(64)
            + "\"},\"plan_id\":\""
            + PLAN
            + "\"}");
    Files.writeString(directory.resolve("stages.json"), "{\"max_cells\":10,\"stages\":[4,3]}");
    var read = SiteArtifacts.read(site, "sandbox");
    assertEquals(2, read.plans().getFirst().stages());
    assertEquals("sandbox", read.server());
    assertFalse(read.plans().getFirst().applied());
  }
}
