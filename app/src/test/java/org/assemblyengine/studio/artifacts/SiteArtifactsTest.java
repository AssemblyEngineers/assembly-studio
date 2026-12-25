package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SiteArtifactsTest {
  private static final String DIGEST = "0123456789abcdef".repeat(4);

  @TempDir Path site;

  @Test
  void normalizesBareAndPrefixedDigests() {
    assertSame(DIGEST, SiteArtifacts.digest(DIGEST));
    assertEquals(DIGEST, SiteArtifacts.digest("sha256:" + DIGEST));
    assertNull(SiteArtifacts.digest("SHA256:" + DIGEST));
    assertNull(SiteArtifacts.digest(new StringBuilder(DIGEST)));
    assertNull(SiteArtifacts.digest(null));
  }

  @Test
  void rejectsPartialAndOverlongDigests() {
    for (String digits : List.of("", DIGEST.substring(0, 12), DIGEST.substring(1), DIGEST + "0")) {
      assertNull(SiteArtifacts.digest(digits));
      assertNull(SiteArtifacts.digest("sha256:" + digits));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/", ":", "`", "g", "A", "\uFF10", "\n", " "})
  void rejectsCharactersOutsideLowercaseAsciiHex(String character) {
    String invalid = DIGEST.substring(1) + character;
    assertNull(SiteArtifacts.digest(invalid));
    assertNull(SiteArtifacts.digest("sha256:" + invalid));
  }

  @Test
  void snapshotFactsRequireTheBareDigest() throws Exception {
    var manifests = Files.createDirectories(site.resolve(".ae/manifests"));
    var partial = DIGEST.substring(0, 12);
    var manifest = "{\"dimension\":\"minecraft:overworld\",\"tick\":42}";
    Files.writeString(manifests.resolve(DIGEST + ".json"), manifest);
    Files.writeString(manifests.resolve(partial + ".json"), manifest);

    assertEquals(
        new SiteArtifacts.SnapshotFacts(42, "minecraft:overworld"),
        SiteArtifacts.snapshotFacts(site, DIGEST));
    assertNull(SiteArtifacts.snapshotFacts(site, "sha256:" + DIGEST));
    assertNull(SiteArtifacts.snapshotFacts(site, partial));
    assertNull(SiteArtifacts.snapshotFacts(site, null));
  }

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

  @Test
  void onlyARecordKnownToHaveNoLaterStageIsRolledBackAlone() {
    var first = stage("r-000000000001", "plan", "done", "sandbox", 0L);
    var second = stage("r-000000000002", "plan", "done", "sandbox", 1L);
    var unstaged = stage("r-000000000003", "plan", "done", "sandbox", null);
    var unread =
        new SiteArtifacts.Receipt("r-000000000004", "", "", "unavailable", "", Instant.EPOCH);
    var all = List.of(first, second, unstaged);

    assertEquals(SiteArtifacts.LaterStages.APPLIED, SiteArtifacts.laterStages(all, first));
    assertEquals(SiteArtifacts.LaterStages.NONE, SiteArtifacts.laterStages(all, second));
    assertEquals(SiteArtifacts.LaterStages.NONE, SiteArtifacts.laterStages(all, unstaged));
    assertEquals(SiteArtifacts.LaterStages.UNKNOWN, SiteArtifacts.laterStages(all, unread));
    // A record that can't be read could be a later stage.
    assertEquals(
        SiteArtifacts.LaterStages.UNKNOWN,
        SiteArtifacts.laterStages(List.of(first, unread), first));
    assertEquals(
        SiteArtifacts.LaterStages.UNKNOWN,
        SiteArtifacts.laterStages(
            List.of(first, stage("r-000000000002", "plan", "prepared", "sandbox", 1L)), first));
    for (var other :
        List.of(
            stage("r-000000000002", "plan", "rolled_back", "sandbox", 1L),
            stage("r-000000000002", "plan", "done", "live", 1L),
            stage("r-000000000002", "another", "done", "sandbox", 1L)))
      assertEquals(
          SiteArtifacts.LaterStages.NONE,
          SiteArtifacts.laterStages(List.of(first, other), first),
          other.toString());
  }

  private static SiteArtifacts.Receipt stage(
      String id, String plan, String state, String server, Long stage) {
    return new SiteArtifacts.Receipt(
        id, plan, "apply", state, server, Instant.EPOCH, null, null, stage);
  }
}
