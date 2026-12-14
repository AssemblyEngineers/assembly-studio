package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteArtifactsTest {
  @TempDir Path site;

  @Test
  void plansUseManifestDateRatherThanHashOrRenderDirectoryDate() throws Exception {
    var older = "p-ffffffffffffffff";
    var newer = "p-0000000000000000";
    plan(older, "2026-11-15T10:00:00Z");
    plan(newer, "2026-11-16T10:00:00Z");
    var oldDirectory = site.resolve(".ae/plans/" + older);
    Files.createDirectories(oldDirectory.resolve("renders"));
    Files.writeString(oldDirectory.resolve("renders/renders.json"), "{}");
    Files.setLastModifiedTime(oldDirectory, FileTime.from(Instant.parse("2026-11-17T10:00:00Z")));

    var snapshot = SiteArtifacts.read(site);

    assertEquals(
        List.of(newer, older), snapshot.plans().stream().map(SiteArtifacts.Plan::id).toList());
    assertEquals(Instant.parse("2026-11-15T10:00:00Z"), snapshot.plans().getLast().modified());
  }

  @Test
  void discoversNewFilesAndPublicReceiptsNewestFirst() throws Exception {
    var plan = "p-0000000000000000";
    assertTrue(SiteArtifacts.read(site).plans().isEmpty());
    plan(plan, "2026-11-17T10:00:00Z");
    receipt("r-000000000009", plan, "prepared", "2026-11-15T10:00:00Z");
    receipt("r-000000000001", plan, "done", "2026-11-16T10:00:00Z");
    Files.createDirectories(site.resolve(".ae/receipts/r-000000000099"));

    var snapshot = SiteArtifacts.read(site);

    assertEquals(1, snapshot.plans().size());
    assertTrue(snapshot.plans().getFirst().applied());
    assertEquals(
        List.of("r-000000000001", "r-000000000009"),
        snapshot.receipts().stream().map(SiteArtifacts.Receipt::id).toList());
    assertEquals("prepared", snapshot.receipts().getLast().state());
  }

  @Test
  void rolledBackOrMalformedReceiptsCannotMarkPlanApplied() throws Exception {
    var plan = "p-0000000000000000";
    plan(plan, "2026-11-17T10:00:00Z");
    receipt("r-000000000001", plan, "rolled_back", "2026-11-16T10:00:00Z");
    var directory = Files.createDirectories(site.resolve("receipts/r-000000000002"));
    Files.writeString(directory.resolve("receipt.json"), "{broken");

    var snapshot = SiteArtifacts.read(site);

    assertFalse(snapshot.plans().getFirst().applied());
    assertEquals("unavailable", snapshot.receipts().getFirst().state());
    assertEquals(2, snapshot.receipts().size());
  }

  @Test
  void missingManifestHasNoInventedDate() throws Exception {
    Files.createDirectories(site.resolve(".ae/plans/p-0000000000000000/renders"));
    assertEquals(Instant.EPOCH, SiteArtifacts.read(site).plans().getFirst().modified());
  }

  private void plan(String id, String time) throws Exception {
    var directory = Files.createDirectories(site.resolve(".ae/plans/" + id));
    Files.writeString(directory.resolve("manifest.json"), "{}");
    Files.setLastModifiedTime(
        directory.resolve("manifest.json"), FileTime.from(Instant.parse(time)));
  }

  private void receipt(String id, String plan, String state, String time) throws Exception {
    var directory = Files.createDirectories(site.resolve("receipts/" + id));
    var file = directory.resolve("receipt.json");
    Files.writeString(
        file,
        "{\"dimension\":\"minecraft:overworld\",\"kind\":\"apply\",\"plan_id\":\""
            + plan
            + "\",\"receipt_id\":\""
            + id
            + "\",\"server\":\"sandbox\",\"state\":\""
            + state
            + "\"}");
    Files.setLastModifiedTime(file, FileTime.from(Instant.parse(time)));
  }
}
