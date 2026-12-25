package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanInspectionTest {
  private static final String ID = "p-4013f2f5601069e5";
  @TempDir Path site;

  private Path manifest() throws Exception {
    Path dir = Files.createDirectories(site.resolve(".ae/plans").resolve(ID));
    Path file = dir.resolve("manifest.json");
    try (var input = getClass().getResourceAsStream("manifest.json")) {
      Files.copy(input, file);
    }
    return file;
  }

  @Test
  void identifiesIncompletePinnedManifestFixture() throws Exception {
    manifest();
    var result = PlanInspection.inspect(site, ID);
    assertEquals(PlanInspection.Status.PARTIAL, result.status());
    assertTrue(result.reason().contains("absent"));
    assertEquals(PlanCells.Status.UNAVAILABLE, result.cells().status());
    assertEquals(result.reason(), result.cells().reason());
    assertTrue(result.cells().cells().isEmpty());
  }

  /// Whether a plan releases an element is read from its manifest alone, and unknown when it can't
  /// be read, so nothing is taken to release nothing that wasn't seen to.
  @Test
  @SuppressWarnings("unchecked")
  void whetherAPlanReleasesIsReadFromItsManifest() throws Exception {
    assertEquals(null, PlanInspection.releases(site, ID));
    var file = manifest();
    assertEquals(false, PlanInspection.releases(site, ID));
    var manifest =
        new java.util.TreeMap<String, Object>(
            (java.util.Map<String, Object>)
                org.assemblyengine.studio.json.Json.parse(Files.readString(file)));
    manifest.put("releases", java.util.List.of("old"));
    Files.writeString(file, CanonicalJson.encode(manifest));
    assertEquals(true, PlanInspection.releases(site, ID));
    assertEquals(null, PlanInspection.releases(site, "p-x"));
  }

  @Test
  void distinguishesMissingAndInvalidIdentity() {
    assertEquals(PlanInspection.Status.ABSENT, PlanInspection.inspect(site, ID).status());
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(site, "../escape").status());
  }

  @Test
  void refusesMalformedOversizedAndMismatchedManifests() throws Exception {
    Path file = manifest();
    String original = Files.readString(file);
    Files.writeString(file, original.replace(ID, "p-0000000000000000"));
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, "{\"plan_id\":null,\"plan_id\":null}");
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, " ".repeat(16 * 1_048_576 + 1));
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, original.replace("\"blocking\":false", "\"blocking\":null"));
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(site, ID).status());
  }

  @Test
  void refusesSymlinkEscape() throws Exception {
    Path outside = Files.createDirectory(site.resolve("outside"));
    Files.createDirectories(site.resolve(".ae/plans"));
    Files.createSymbolicLink(site.resolve(".ae/plans").resolve(ID), outside);
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(site, ID).status());
  }

  @Test
  void rejectsInvalidResultStates() {
    assertThrows(NullPointerException.class, () -> new PlanInspection.Result(null, "reason", null));
    assertThrows(
        NullPointerException.class,
        () -> new PlanInspection.Result(PlanInspection.Status.ABSENT, null, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PlanInspection.Result(PlanInspection.Status.UNVERIFIED, "reason", null));
    var manifest =
        new PlanInspection.Manifest(
            ID,
            false,
            0,
            new PlanInspection.Provenance("model", "snapshot", "build"),
            java.util.List.of("iso", "top"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PlanInspection.Result(PlanInspection.Status.ABSENT, "reason", manifest));
  }

  @Test
  void rejectsInvalidEncodingAndShapes() throws Exception {
    Path file = manifest();
    String original = Files.readString(file);
    Files.write(file, new byte[] {(byte) 0xc3, (byte) 0x28});
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, original.replace("\"blocking\":false,", ""));
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, original.replace("sha256:", "invalid:"));
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, original.replace(",\"info\":", ",\"future\":true,\"info\":"));
    assertEquals(PlanInspection.Status.UNSUPPORTED, PlanInspection.inspect(site, ID).status());
  }

  @Test
  void requiresCanonicalJsonBytes() throws Exception {
    Path file = manifest();
    String original = Files.readString(file);
    String[][] mutations = {
      {"leading whitespace", " " + original},
      {"final newline", original + "\n"},
      {
        "key order",
        original.replace(
            "{\"blocking\":false,\"dimension\":\"minecraft:overworld\"",
            "{\"dimension\":\"minecraft:overworld\",\"blocking\":false")
      },
      {"alternate escape", original.replace("\"dimension\"", "\"\\u0064imension\"")}
    };
    for (String[] mutation : mutations) {
      Files.writeString(file, mutation[1]);
      var result = PlanInspection.inspect(site, ID);
      assertEquals(PlanInspection.Status.MALFORMED, result.status(), mutation[0]);
      assertTrue(result.reason().toLowerCase().contains("canonical"), mutation[0]);
    }
  }

  @Test
  void boundsNestingWithoutCountingBracesInsideStrings() throws Exception {
    Path file = manifest();
    String original = Files.readString(file);
    Files.writeString(file, "[".repeat(33) + "]".repeat(33));
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, "[".repeat(32) + "]".repeat(32));
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(site, ID).status());
    Files.writeString(file, original.replace("minecraft:overworld", "minecraft:" + "{".repeat(40)));
    var result = PlanInspection.inspect(site, ID);
    assertEquals(PlanInspection.Status.MALFORMED, result.status());
    assertTrue(!result.reason().contains("nesting"));
  }

  @Test
  void distinguishesNonregularManifest() throws Exception {
    Files.createDirectories(site.resolve(".ae/plans").resolve(ID).resolve("manifest.json"));
    assertEquals(PlanInspection.Status.UNREADABLE, PlanInspection.inspect(site, ID).status());
  }

  @Test
  void refusesLinksInEveryPlanPathComponent() throws Exception {
    Path outside = Files.createDirectory(site.resolve("outside"));
    Files.createSymbolicLink(site.resolve(".ae"), outside);
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(site, ID).status());
    Files.delete(site.resolve(".ae"));
    Files.createDirectory(site.resolve(".ae"));
    Files.createSymbolicLink(site.resolve(".ae/plans"), outside);
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(site, ID).status());
    Files.delete(site.resolve(".ae/plans"));
    Path plan = Files.createDirectories(site.resolve(".ae/plans").resolve(ID));
    Files.createSymbolicLink(plan.resolve("manifest.json"), outside);
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(site, ID).status());
  }

  @Test
  void theChangedPositionsOfAnElementAreOfTheCellsAPlanWritesOrClears(
      @org.junit.jupiter.api.io.TempDir Path site) throws Exception {
    String placing = BoxPlan.of(4, 1, 4).write(site);
    String clearing = BoxPlan.of(4, 1, 4).cleared().write(site);
    String inPlace = BoxPlan.of(4, 1, 4).inPlace().write(site);

    for (String id : List.of(placing, clearing))
      assertEquals(16, PlanInspection.changedPositions(site, id, "floor").orElseThrow().size(), id);
    assertEquals(Set.of(), PlanInspection.changedPositions(site, inPlace, "floor").orElseThrow());
  }
}
