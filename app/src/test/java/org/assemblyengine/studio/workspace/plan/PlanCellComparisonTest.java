package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanCellComparisonTest {
  private static final String BOX = "p-49bcd844612d72ac";
  private static final String ADOPT = "p-4013f2f5601069e5";
  private static final String STAGED = "p-e97e74ba688be2ce";

  @TempDir Path site;

  @Test
  void comparesRecordedRolesElementsAndPositionsInBothDirections() throws Exception {
    copyPlan("one-box", BOX);
    copyPlan("adopt-all-in-place", ADOPT);

    var forward = PlanCellComparison.describe(site, BOX, ADOPT);

    assertTrue(forward.contains("Write: 256 → 0 (-256)"), forward);
    assertTrue(forward.contains("Confirm ownership: 0 → 4 (+4)"), forward);
    assertTrue(forward.contains("core:base: 256 → 4 (-252)"), forward);
    assertTrue(forward.contains("floor: 256 → 0 (-256)"), forward);
    assertTrue(forward.contains("footing: 0 → 4 (+4)"), forward);
    assertTrue(forward.contains("Only in From: 256"), forward);
    assertTrue(forward.contains("Only in To: 4"), forward);
    assertTrue(forward.contains("(0, -2, 0)  Confirm ownership minecraft:stone"), forward);
    assertTrue(forward.contains("224 more entries"), forward);

    var reverse = PlanCellComparison.describe(site, ADOPT, BOX);
    assertTrue(reverse.contains("Write: 0 → 256 (+256)"), reverse);
    assertTrue(reverse.contains("Only in From: 4"), reverse);
    assertTrue(reverse.contains("Only in To: 256"), reverse);
  }

  @Test
  void reusesInspectedCellsAndDetectsChangesWithTheSameCounts() throws Exception {
    copyPlan("one-box", BOX);
    var revised = copyPlan("staged", STAGED);
    var cellFile = revised.resolve("cells/c.0.0.json");
    var rows = Json.array(Json.read(cellFile));
    var first = Json.object(rows.getFirst());
    first.put("co_owners", List.of("wing"));
    Json.object(first.get("to")).put("block", "minecraft:glass");
    rows.set(0, new TreeMap<>(first));
    var cellText = Json.encode(rows);
    Files.writeString(cellFile, cellText);
    var manifest = manifest(revised);
    Json.object(manifest.get("files")).put("cells/c.0.0.json", "sha256:" + digest(cellText));
    manifest.put("elements", List.of("floor", "wing"));
    var to = saveManifest(revised, manifest);
    var left = PlanInspection.inspect(site, BOX);
    var right = PlanInspection.inspect(site, to);
    Files.delete(revised.resolveSibling(to).resolve("cells/c.0.0.json"));

    var report = PlanCellComparison.describe(site, BOX, to, left, right);

    assertTrue(report.contains("Write: 256 → 256 (0)"), report);
    assertTrue(report.contains("Different in both plans: 1"), report);
    assertTrue(report.contains("(0, 0, 0)  Write minecraft:stone → Write minecraft:glass"), report);
    assertTrue(report.contains("Ownership differs"), report);
    assertTrue(report.contains("wing: 0 → 1 (+1)"), report);
    assertFalse(PlanCellComparison.describe(site, BOX, to, right, left).contains("Cells by kind"));
  }

  @Test
  void reportsCountsWithoutMatchingCoordinatesAcrossDifferentDimensionsOrSnapshots()
      throws Exception {
    copyPlan("one-box", BOX);
    var candidate = copyPlan("adopt-all-in-place", ADOPT);
    var manifest = manifest(candidate);
    manifest.put("dimension", "minecraft:the_nether");
    var otherDimension = saveManifest(candidate, manifest);

    var report = PlanCellComparison.describe(site, BOX, otherDimension);
    assertTrue(report.contains("Positions are in different dimensions"), report);
    assertTrue(report.contains("Confirm ownership: 0 → 4 (+4)"), report);
    assertFalse(report.contains("Recorded positions"), report);

    candidate = copyPlan("adopt-all-in-place", ADOPT);
    manifest = manifest(candidate);
    Json.object(manifest.get("info")).put("snapshot", "sha256:" + "0".repeat(64));
    var otherSnapshot = saveManifest(candidate, manifest);
    assertEquals(ADOPT, otherSnapshot);
    report = PlanCellComparison.describe(site, BOX, otherSnapshot);
    assertTrue(report.contains("World snapshot: different"), report);
    assertTrue(report.contains("Confirm ownership: 0 → 4 (+4)"), report);
    assertFalse(report.contains("Recorded positions"), report);
  }

  @Test
  void refusesSelfComparisonAndDoesNotTreatAnUnavailablePlanAsEmpty() throws Exception {
    copyPlan("one-box", BOX);
    assertEquals("Choose two different saved plans.", PlanCellComparison.describe(site, BOX, BOX));

    var missing = PlanCellComparison.describe(site, BOX, ADOPT);
    assertTrue(missing.contains("To plan: Plan or manifest is absent"), missing);
    assertFalse(missing.contains("Cells by kind"), missing);
    assertFalse(missing.contains("Recorded positions"), missing);
  }

  private Path copyPlan(String fixture, String id) throws Exception {
    var source =
        Path.of(
            getClass()
                .getResource("/contracts/plan-directory/" + fixture + "/.ae/plans/" + id)
                .toURI());
    var target = site.resolve(".ae/plans").resolve(id);
    try (var paths = Files.walk(source)) {
      for (var file : paths.toList()) {
        var destination = target.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(destination);
        else Files.copy(file, destination);
      }
    }
    return target;
  }

  private static TreeMap<String, Object> manifest(Path plan) {
    return new TreeMap<>(Json.object(Json.read(plan.resolve("manifest.json"))));
  }

  private static String saveManifest(Path plan, TreeMap<String, Object> manifest) throws Exception {
    var identity = new TreeMap<>(manifest);
    identity.remove("info");
    identity.remove("plan_id");
    String id = "p-" + digest(Json.encode(identity)).substring(0, 16);
    manifest.put("plan_id", id);
    Files.writeString(plan.resolve("manifest.json"), Json.encode(manifest));
    if (!id.equals(plan.getFileName().toString())) Files.move(plan, plan.resolveSibling(id));
    return id;
  }

  private static String digest(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }
}
