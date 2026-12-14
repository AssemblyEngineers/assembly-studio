package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.settings.SiteState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Whether a plan of a design already in the world can still say so comes from facts that stay
/// true: the snapshot it was made from and the one the site uses, the tick in that snapshot and the
/// tick by which each receipt's run finished. The same site then says the same after a restart.
class PlanWorldTest {
  private static final String MADE = "a".repeat(64);
  private static final String NEWER = "b".repeat(64);
  private static final String PLAN = "p-0041afa87b000a31";
  private static final Instant AT = Instant.parse("2026-12-10T09:44:00Z");
  @TempDir Path site;

  private static SiteArtifacts.Receipt receipt(String id, String kind, Long tick) {
    return new SiteArtifacts.Receipt(id, "p-93eac92c8fbfeb59", kind, "done", "sandbox", AT, tick);
  }

  private static final String OVERWORLD = "minecraft:overworld";

  private static SiteArtifacts.SnapshotFacts at(long tick) {
    return new SiteArtifacts.SnapshotFacts(tick, OVERWORLD);
  }

  private static SiteArtifacts.Snapshot receipts(SiteArtifacts.Receipt... receipts) {
    return new SiteArtifacts.Snapshot(List.of(), List.of(receipts));
  }

  @Test
  void aRollbackUpdatesOnlyTheServerItRestored() {
    var sandbox =
        new SiteArtifacts.Receipt("r-000000000001", PLAN, "rollback", "done", "sandbox", AT);
    var other = new SiteArtifacts.Receipt("r-000000000002", PLAN, "rollback", "done", "other", AT);
    var receipts = List.of(sandbox, other);
    var plans = List.of(new SiteArtifacts.Plan(PLAN, AT, false, true));
    assertEquals(
        sandbox,
        PlanHistory.rollbackOf(new SiteArtifacts.Snapshot(plans, receipts, "sandbox"), PLAN));
    assertNull(PlanHistory.rollbackOf(new SiteArtifacts.Snapshot(plans, receipts, "third"), PLAN));
    assertEquals(other, PlanHistory.rollbackOf(new SiteArtifacts.Snapshot(plans, receipts), PLAN));
  }

  @Test
  void aRunThatFinishedAfterTheSnapshotChangedTheWorld() {
    var made = new CommandFlow.Inputs(MADE, null);
    var apply = receipt("r-000000000001", "apply", 2_575_000L);
    // The Apply came before the fetch the plan was made from: the snapshot shows what it wrote.
    assertEquals(
        PlanHistory.World.Kind.CURRENT,
        PlanHistory.World.of(receipts(apply), made, made, at(2_577_096L), "sandbox").kind());
    var rollback = receipt("r-000000000002", "rollback", 2_579_397L);
    var changed =
        PlanHistory.World.of(receipts(apply, rollback), made, made, at(2_577_096L), "sandbox");
    assertEquals(PlanHistory.World.Kind.CHANGED, changed.kind());
    assertEquals(rollback, changed.receipt());
    assertEquals(
        "Roll back r-2 changed the world after this plan's world snapshot was fetched. Fetch the"
            + " world again to see what it holds now.",
        changed.changed());
    // A run still under way may be writing to the world now.
    var running = receipt("r-000000000003", "apply", Long.MAX_VALUE);
    var unfinished = PlanHistory.World.of(receipts(running), made, made, at(2_577_096L), "sandbox");
    assertEquals(PlanHistory.World.Kind.CHANGED, unfinished.kind());
    assertEquals(
        "Apply r-3 hasn't finished, so the world may have changed after this plan's world"
            + " snapshot was fetched. Fetch the world again to see what it holds now.",
        unfinished.changed());
    // A receipt that records no run wrote nothing.
    assertEquals(
        PlanHistory.World.Kind.CURRENT,
        PlanHistory.World.of(
                receipts(receipt("r-000000000004", "apply", null)), made, made, at(1L), "sandbox")
            .kind());
  }

  /// Ticks of another server or another dimension say nothing of the world the snapshot shows.
  @Test
  void onlyRunsOnTheSnapshotsServerAndDimensionCount() {
    var made = new CommandFlow.Inputs(MADE, null);
    var plan =
        new SiteArtifacts.Plan(
            "p-93eac92c8fbfeb59", AT, false, true, null, null, "minecraft:the_nether");
    var elsewhere =
        new SiteArtifacts.Receipt(
            "r-000000000005", "p-0000000000000001", "apply", "done", "live", AT, 9_000_000L);
    var nether =
        new SiteArtifacts.Receipt(
            "r-000000000006", plan.id(), "apply", "done", "sandbox", AT, 9_000_000L);
    var catalog = new SiteArtifacts.Snapshot(List.of(plan), List.of(elsewhere, nether));
    assertEquals(
        PlanHistory.World.Kind.CURRENT,
        PlanHistory.World.of(catalog, made, made, at(2_577_096L), "sandbox").kind());
    // Studio names no server: every run might have written to this world.
    assertEquals(
        PlanHistory.World.Kind.CHANGED,
        PlanHistory.World.of(catalog, made, made, at(2_577_096L), null).kind());
    // A plan of the overworld, or one Studio can't read, is of the snapshot's world.
    var overworld =
        new SiteArtifacts.Snapshot(
            List.of(new SiteArtifacts.Plan(plan.id(), AT, false, true, null, null, OVERWORLD)),
            List.of(nether));
    assertEquals(
        PlanHistory.World.Kind.CHANGED,
        PlanHistory.World.of(overworld, made, made, at(2_577_096L), "sandbox").kind());
    assertEquals(
        PlanHistory.World.Kind.CHANGED,
        PlanHistory.World.of(receipts(nether), made, made, at(2_577_096L), "sandbox").kind());
  }

  @Test
  void aNewerSnapshotOrAnUnknownOneIsNeverTheWorld() {
    var made = new CommandFlow.Inputs(MADE, null);
    var rollback = receipt("r-000000000002", "rollback", 2_579_397L);
    // After a fetch the site uses a newer snapshot, which comes first.
    assertEquals(
        PlanHistory.World.Kind.OTHER_SNAPSHOT,
        PlanHistory.World.of(
                receipts(rollback), made, new CommandFlow.Inputs(NEWER, null), at(1L), "sandbox")
            .kind());
    assertEquals(
        PlanHistory.World.Kind.UNKNOWN,
        PlanHistory.World.of(receipts(), made, made, null, "sandbox").kind());
    assertEquals(
        PlanHistory.World.Kind.UNKNOWN,
        PlanHistory.World.of(receipts(), CommandFlow.Inputs.UNKNOWN, made, at(5L), "sandbox")
            .kind());
  }

  /// The ticks come from the engine's own files: a manifest of tiles gives its own, and a stored
  /// snapshot ends with it. A receipt's run gives the tick by which it finished.
  @Test
  void theTicksAreReadFromTheSnapshotAndTheReceipt() throws Exception {
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(
        site.resolve(".ae/manifests/" + MADE + ".json"),
        "{\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,\"tick\":2577096,"
            + "\"tiles\":[]}");
    Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.writeString(
        site.resolve(".ae/snapshots/" + NEWER + ".json"),
        "{\"box\":{},\"chunks\":[{\"tick\":5,\"x\":\""
            + "y".repeat(4000)
            + "\"}],\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,"
            + "\"tick\":2579990}\n");
    assertEquals(2_577_096L, SiteArtifacts.snapshotTick(site, MADE));
    assertEquals(2_579_990L, SiteArtifacts.snapshotTick(site, NEWER));
    assertNull(SiteArtifacts.snapshotTick(site, "c".repeat(64)));

    var receipt = Files.createDirectories(site.resolve("receipts/r-000000000002"));
    Files.writeString(
        receipt.resolve("receipt.json"),
        "{\"index\":{\"after\":\"sha256:"
            + "8".repeat(64)
            + "\"},\"kind\":\"rollback\",\"plan_id\":\"p-93eac92c8fbfeb59\","
            + "\"receipt_id\":\"r-000000000002\",\"request\":\"sha256:"
            + "b".repeat(64)
            + "\",\"result\":{\"cells\":183,\"finished_tick\":2579397,\"id\":\"tx-"
            + "4".repeat(64)
            + "\",\"key\":\"p-93eac92c8fbfeb59:r-000000000002\",\"request\":\"sha256:"
            + "b".repeat(64)
            + "\",\"state\":\"done\",\"written\":183},\"rolls_back\":\"r-000000000001\","
            + "\"server\":\"sandbox\",\"state\":\"done\"}");
    // A prepared receipt with a request and no result is a run under way.
    var prepared = Files.createDirectories(site.resolve("receipts/r-000000000003"));
    Files.writeString(
        prepared.resolve("receipt.json"),
        "{\"kind\":\"apply\",\"plan_id\":\"p-93eac92c8fbfeb59\","
            + "\"receipt_id\":\"r-000000000003\",\"request\":\"sha256:"
            + "c".repeat(64)
            + "\",\"server\":\"sandbox\",\"state\":\"prepared\"}");
    var read = SiteArtifacts.read(site).receipts();
    assertEquals(2, read.size());
    var ticks = new java.util.HashMap<String, Long>();
    for (var one : read) ticks.put(one.id(), one.changedTick());
    assertEquals(2_579_397L, ticks.get("r-000000000002"));
    assertEquals(Long.MAX_VALUE, ticks.get("r-000000000003"));
    assertEquals(
        new SiteArtifacts.SnapshotFacts(2_579_990L, OVERWORLD),
        SiteArtifacts.snapshotFacts(site, NEWER));
  }

  /// What the run that made a plan said of its cells is kept with the plan's date, so after a
  /// restart the plan reads as it did before.
  @Test
  void theRunsWordThatTheCellsWereInPlaceOutlivesARestart() {
    var saved =
        ArtifactDate.remember(
            site, Map.of(PLAN, new ArtifactDate(AT, "Confirmed", true)), List.of(), Map.of());
    assertEquals(
        new SiteState.Dated(AT.toEpochMilli(), SiteState.DateSource.CONFIRMED, "", true),
        saved.get(PLAN));
    var after =
        ArtifactDate.recorded(
            site, null, new LocalCommandRuns(), new MutationRuns(), List.of(), saved);
    assertEquals(new ArtifactDate(AT, "Confirmed", true), after.get(PLAN));
  }

  /// The site's own world snapshot may be one no plan was made from, as after a fetch and a Roll
  /// back, so its tick is read with the plans'. The Inspector then says what the Plan pane says of
  /// it: that a run wrote to the world after it was fetched.
  @Test
  void theSitesOwnSnapshotIsReadSoTheInspectorKnowsARunCameAfterIt() throws Exception {
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.writeString(
        site.resolve(".ae/manifests/" + MADE + ".json"),
        "{\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,\"tick\":2577096,"
            + "\"tiles\":[]}");
    var stored = new StoredInputs.Stored(MADE, "manifest", AT);
    var ticks = SiteArtifactReads.snapshotTicks(site, receipts(), null, List.of(stored), null);
    assertEquals(at(2_577_096L), ticks.get(MADE));
    // A tile of the same fetch is not read for the chooser's sake.
    var tile = List.of(new StoredInputs.Stored(MADE, "snapshot", AT, true));
    assertEquals(Map.of(), SiteArtifactReads.snapshotTicks(site, receipts(), null, tile, null));
    // The Inspector needs the selected tile’s tick to compare it with a later run.
    assertEquals(
        Map.of(MADE, at(2_577_096L)),
        SiteArtifactReads.snapshotTicks(site, receipts(), null, tile, MADE));

    var used = new CommandFlow.Inputs(MADE, null);
    var rollback = receipt("r-000000000002", "rollback", 2_579_397L);
    var world = PlanHistory.World.of(receipts(rollback), used, used, ticks.get(MADE), "sandbox");
    assertEquals(PlanHistory.World.Kind.CHANGED, world.kind());
    assertEquals(
        "The world snapshot is older than Roll back r-2, so Studio can't tell whether these cells"
            + " are in place now.",
        world.olderSnapshot());
    var running = receipt("r-000000000003", "apply", Long.MAX_VALUE);
    assertEquals(
        "Apply r-3 hasn't finished, so the world snapshot may be older than what it wrote. Studio"
            + " can't tell whether these cells are in place now.",
        PlanHistory.World.of(receipts(running), used, used, ticks.get(MADE), "sandbox")
            .olderSnapshot());
  }
}
