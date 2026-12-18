package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.command.PlanInputScope;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.junit.jupiter.api.Test;

class SavedArtifactCatalogTest {
  private static final String PLAN = "p-0000000000000001";
  private static final String OTHER = "p-0000000000000002";
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String LATER = "b".repeat(64);
  private static final String REGISTRY = "c".repeat(64);
  private static final String VERSION = "sha256:" + "d".repeat(64);
  private static final String REPLACEMENT = "sha256:" + "e".repeat(64);
  private static final String DIMENSION = "minecraft:overworld";
  private static final Instant MODIFIED = Instant.ofEpochSecond(1);
  private static final CommandFlow.Inputs USED = new CommandFlow.Inputs(SNAPSHOT, REGISTRY);

  private final SavedArtifactCatalog catalog = new SavedArtifactCatalog();

  @Test
  void aKeptResultWaitsForALaterReadThenTracksTheManifestEvenAtTheSameFileTime() {
    var key = catalog.keepResult(PLAN, 1, VERSION);
    assertNull(catalog.publish(read(1, List.of()), null, null).expiredResult());
    assertNull(catalog.publish(read(2, List.of(plan(PLAN, VERSION))), null, null).expiredResult());
    assertEquals(
        key,
        catalog.publish(read(3, List.of(plan(PLAN, REPLACEMENT))), null, null).expiredResult());
  }

  @Test
  void theFirstReadMustStillMatchTheKnownResultAndLaterNewPlansRetireIt() {
    var key = catalog.keepResult(PLAN, 0, VERSION);
    assertEquals(
        key,
        catalog.publish(read(1, List.of(plan(PLAN, REPLACEMENT))), null, null).expiredResult());
    key = catalog.keepResult(PLAN, 1, REPLACEMENT);
    var reused = plan(PLAN, REPLACEMENT);
    assertNull(catalog.publish(read(2, List.of(reused)), null, null).expiredResult());
    assertNull(catalog.publish(read(3, List.of(reused)), null, null).expiredResult());
    assertEquals(
        key,
        catalog
            .publish(read(4, List.of(reused, plan(OTHER, VERSION))), null, null)
            .expiredResult());
  }

  @Test
  void worldEvidenceUsesOneAcceptedServerAndKeepsAnInterruptedReceiptUncertain() {
    var receipt =
        new SiteArtifacts.Receipt(
            "r-000000000001", PLAN, "apply", "prepared", "sandbox", MODIFIED, Long.MAX_VALUE);
    var saved = plan(PLAN, VERSION);
    var sandbox = read(1, new SiteArtifacts.Snapshot(List.of(saved), List.of(receipt), "sandbox"));
    assertNull(catalog.publish(sandbox, "live", null));
    assertFalse(catalog.loaded());
    catalog.publish(sandbox, "sandbox", null);
    assertEquals(receipt, catalog.planWorld(PLAN, VERSION, USED).receipt());
    assertEquals(PlanHistory.World.Kind.CHANGED, catalog.siteWorld(USED).kind());

    var later = new CommandFlow.Inputs(LATER, REGISTRY);
    assertEquals(
        PlanHistory.World.Kind.OTHER_SNAPSHOT, catalog.planWorld(PLAN, VERSION, later).kind());
    assertNull(catalog.siteWorld(later));
    catalog.recordTick(LATER, new SiteArtifacts.SnapshotFacts(12, DIMENSION));
    assertEquals(PlanHistory.World.Kind.CHANGED, catalog.siteWorld(later).kind());

    var live = read(2, new SiteArtifacts.Snapshot(List.of(saved), List.of(receipt), "live"));
    catalog.publish(live, "live", null);
    assertEquals(PlanHistory.World.Kind.CURRENT, catalog.planWorld(PLAN, VERSION, USED).kind());
    assertEquals(PlanHistory.World.UNKNOWN, catalog.planWorld(PLAN, REPLACEMENT, USED));
    var otherRegistry = new CommandFlow.Inputs(SNAPSHOT, LATER);
    assertEquals(PlanHistory.World.UNKNOWN, catalog.planWorld(PLAN, VERSION, otherRegistry));
    assertEquals(PlanHistory.World.Kind.CURRENT, catalog.siteWorld(USED).kind());
  }

  @Test
  void rejectedConfirmationDoesNotRetireTheResultOrReplaceThePublishedFacts() {
    var saved = plan(PLAN, VERSION);
    var baseline = read(1, List.of(saved));
    catalog.publish(baseline, null, null);
    var confirmation = new SiteState.Planned(PLAN, null, 2, SNAPSHOT, REGISTRY, VERSION);
    var key = catalog.keepResult(PLAN, 1, VERSION);
    assertNull(catalog.publish(read(2, List.of()), null, confirmation));
    assertEquals(baseline.artifacts(), catalog.artifacts());
    assertEquals(key, catalog.publish(read(3, List.of()), null, null).expiredResult());
  }

  @Test
  void anInspectedReceiptCannotBorrowTheDateOfAnotherServerUnderTheSameId() {
    var id = "r-000000000001";
    var receipt = new SiteArtifacts.Receipt(id, PLAN, "apply", "done", "sandbox", MODIFIED);
    catalog.publish(read(1, new SiteArtifacts.Snapshot(List.of(), List.of(receipt))), null, null);
    var matching = new ReceiptInspection.Receipt(id, PLAN, "apply", "sandbox", "done", null);
    var different = new ReceiptInspection.Receipt(id, PLAN, "apply", "live", "done", null);
    assertEquals(ArtifactDate.fileTime(MODIFIED), catalog.receiptDetails(id, matching).date());
    assertEquals("Date unavailable", catalog.receiptDetails(id, different).date());
  }

  private static SiteArtifactReads.Catalog read(long generation, List<SiteArtifacts.Plan> plans) {
    return read(generation, new SiteArtifacts.Snapshot(plans, List.of()));
  }

  private static SiteArtifactReads.Catalog read(long generation, SiteArtifacts.Snapshot artifacts) {
    return new SiteArtifactReads.Catalog(
        generation,
        null,
        SNAPSHOT,
        artifacts,
        Map.of(),
        new CommandFlow.Facts(
            List.of(CommandTestHooks.stored(SNAPSHOT, "manifest", MODIFIED)),
            true,
            null,
            false,
            CommandFlow.Inputs.UNKNOWN,
            Map.of()),
        PlanInputScope.EMPTY,
        DemoSite.Listing.none(),
        List.of(),
        Optional.empty(),
        Map.of(),
        Map.of(SNAPSHOT, new SiteArtifacts.SnapshotFacts(10, DIMENSION)));
  }

  private static SiteArtifacts.Plan plan(String id, String version) {
    return new SiteArtifacts.Plan(
        id,
        MODIFIED,
        false,
        true,
        SNAPSHOT,
        REGISTRY,
        DIMENSION,
        null,
        null,
        new PlanDesignInputs(version, List.of()));
  }
}
