package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.BuiltSnapshots.Block;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppliedWorldTest {
  /// Two chunks of one layer each: stone under air.
  private static final String BOX = "{\"count_x\":2,\"count_z\":1,\"cx\":0,\"cz\":0}";

  private static final String WORLD =
      "{\"box\":"
          + BOX
          + ",\"chunks\":["
          + chunk(0)
          + ","
          + chunk(1)
          + "],"
          + "\"dimension\":\"minecraft:overworld\","
          + "\"height\":16,\"min_y\":0,\"tick\":1}";

  private static final String BEFORE = "a".repeat(64);
  private static final Block DECK = new Block(2, 1, 3, "minecraft:stone_bricks");
  private static final Block CLEARED = new Block(4, 0, 5, "minecraft:air");

  @TempDir Path site;

  private static String chunk(int x) {
    return "{\"chunk\":[%d,0],\"status\":\"ok\",\"palette\":[".formatted(x)
        + "{\"block\":\"minecraft:stone\",\"properties\":{}},"
        + "{\"block\":\"minecraft:air\",\"properties\":{}}],\"runs\":[0,256,1,3840]}";
  }

  @BeforeEach
  void savesAPlanAndTheWorldItWasMadeFrom() throws IOException {
    Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.writeString(site.resolve(".ae/snapshots/" + BEFORE + ".json"), WORLD);
    var cells = Files.createDirectories(site.resolve(".ae/plans/deck/cells"));
    Files.writeString(
        cells.resolve("c.0.0.json"),
        "[{\"at\":[2,1,3],\"from\":{\"block\":\"minecraft:air\",\"properties\":{}},"
            + "\"kind\":\"write\",\"owner\":{\"element\":\"a\",\"role\":\"core:base\"},"
            + "\"to\":{\"block\":\"minecraft:stone_bricks\",\"properties\":{}}},"
            + "{\"at\":[4,0,5],\"from\":{\"block\":\"minecraft:stone\",\"properties\":{}},"
            + "\"kind\":\"clear\",\"owner\":{\"element\":\"a\",\"role\":\"core:base\"}}]");
  }

  private boolean holds(Block... blocks) throws IOException {
    var after = BuiltSnapshots.save(site, BEFORE, List.of(blocks));
    return AppliedWorld.holds(site, "deck", BEFORE, after);
  }

  @Test
  void theEarlierWorldWithThePlanBuiltInItIsTheBuildAlone() throws IOException {
    assertTrue(holds(DECK, CLEARED));
  }

  @Test
  void anyOtherBlockThatChangedIsNotTheBuildAlone() throws IOException {
    // Beside the plan, and in a chunk the plan never reaches.
    assertFalse(holds(DECK, CLEARED, new Block(2, 2, 3, "minecraft:gold_block")));
    assertFalse(holds(DECK, CLEARED, new Block(20, 0, 3, "minecraft:gold_block")));
  }

  @Test
  void aPlanThatIsNotAllInTheWorldIsNotBuilt() throws IOException {
    assertFalse(holds(DECK));
    assertFalse(holds(CLEARED));
    assertFalse(holds(new Block(2, 1, 3, "minecraft:gold_block"), CLEARED));
  }

  @Test
  void whatCannotBeReadProvesNothing() throws IOException {
    var after = BuiltSnapshots.save(site, BEFORE, List.of(DECK, CLEARED));

    assertFalse(AppliedWorld.holds(site, "another", BEFORE, after));
    assertFalse(AppliedWorld.holds(site, "deck", "b".repeat(64), after));
    assertFalse(AppliedWorld.holds(site, "deck", BEFORE, "b".repeat(64)));
    assertFalse(AppliedWorld.holds(site, "deck", null, after));
    assertFalse(AppliedWorld.holds(site, "deck", after, after));
  }

  @Test
  void aWorldStoredInTilesIsReadAsOneWorld() throws IOException {
    var after = BuiltSnapshots.save(site, BEFORE, List.of(DECK, CLEARED));
    var manifests = Files.createDirectories(site.resolve(".ae/manifests"));
    var before = "c".repeat(64);
    var fetched = "d".repeat(64);
    Files.writeString(manifests.resolve(before + ".json"), manifest(BEFORE));
    Files.writeString(manifests.resolve(fetched + ".json"), manifest(after));

    assertTrue(AppliedWorld.holds(site, "deck", before, fetched));
  }

  @Test
  void aTileMustMatchItsManifestEvenIfBothCapturesUseTheSameWrongNamespace() throws IOException {
    var after = BuiltSnapshots.save(site, BEFORE, List.of(DECK, CLEARED));
    var manifests = Files.createDirectories(site.resolve(".ae/manifests"));
    var before = "c".repeat(64);
    var fetched = "d".repeat(64);
    for (var wrong :
        List.of("minecraft:the_nether", "\"height\":32", "\"min_y\":-16", "\"cx\":1")) {
      var original =
          switch (wrong) {
            case "minecraft:the_nether" -> "minecraft:overworld";
            case "\"height\":32" -> "\"height\":16";
            case "\"min_y\":-16" -> "\"min_y\":0";
            default -> "\"cx\":0";
          };
      Files.writeString(
          manifests.resolve(before + ".json"), manifest(BEFORE).replace(original, wrong));
      Files.writeString(
          manifests.resolve(fetched + ".json"), manifest(after).replace(original, wrong));
      assertFalse(AppliedWorld.holds(site, "deck", before, fetched), wrong);
    }
  }

  @Test
  void bothCapturesMustCoverEveryPositionInTheirBox() throws IOException {
    var after = BuiltSnapshots.save(site, BEFORE, List.of(DECK, CLEARED));
    var snapshots = site.resolve(".ae/snapshots");
    var fetched = Files.readString(snapshots.resolve(after + ".json"));
    for (var wrong : List.of("[1]", "[1,0,0]", "[2,0]", "[0,0]", "[1,\"0\"]", "")) {
      for (var digest : List.of(BEFORE, after)) {
        var text = digest.equals(BEFORE) ? WORLD : fetched;
        var invalid =
            wrong.isEmpty() ? text.replace("," + chunk(1), "") : text.replace("[1,0]", wrong);
        assertFalse(invalid.equals(text));
        Files.writeString(snapshots.resolve(digest + ".json"), invalid);
      }
      assertFalse(AppliedWorld.holds(site, "deck", BEFORE, after), wrong);
    }
  }

  @Test
  void anUnreadNeighborCannotProveTheBuildEvenWhenUnchanged() throws IOException {
    var after = BuiltSnapshots.save(site, BEFORE, List.of(DECK, CLEARED));
    for (var digest : List.of(BEFORE, after)) {
      var file = site.resolve(".ae/snapshots/" + digest + ".json");
      var text = Files.readString(file);
      assertTrue(text.contains(chunk(1)));
      Files.writeString(
          file, text.replace(chunk(1), "{\"chunk\":[1,0],\"status\":\"ungenerated\"}"));
    }
    assertFalse(AppliedWorld.holds(site, "deck", BEFORE, after));
  }

  @Test
  void invalidRunsAndPaletteIndicesCannotProveTheBuild() throws IOException {
    var after = BuiltSnapshots.save(site, BEFORE, List.of(DECK, CLEARED));
    var file = site.resolve(".ae/snapshots/" + BEFORE + ".json");
    for (var runs : List.of("2,256,1,3840", "0,256,1,9223372036854775807", "0,256,1,3840,0")) {
      Files.writeString(file, WORLD.replace("0,256,1,3840", runs));
      assertFalse(AppliedWorld.holds(site, "deck", BEFORE, after), runs);
    }
  }

  @Test
  void aWorldBuildNeedsTheOpenAssemblyAndTheSameAppliedRecord() throws IOException {
    var root = site.toRealPath().resolve("hall");
    var store = Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(store.resolve("format.json"), WorldFormat.newDeclaration("hall", "bay"));
    var world = WorldFormat.read(root, "hall", "bay");
    var plan = WorldPlanFixtures.current(root);
    var snapshots = Files.createDirectory(store.resolve("snapshots"));
    String snapshot =
        CanonicalJson.encode(
            Json.parse(
                WORLD
                    .replace("{\"block\":\"minecraft:stone\",\"properties\":{}},", "")
                    .replace("0,256,1,3840", "0,4096")
                    .replace("\"tick\":1", "\"tick\":99")));
    var before = ArtifactSha256.hexDigest(snapshot.getBytes(StandardCharsets.UTF_8));
    Files.writeString(snapshots.resolve(before + ".json"), snapshot);
    assertTrue(WorldSnapshotFacts.read(ArtifactScope.world(world), before) != null);
    var manifest = store.resolve("plans").resolve(plan).resolve("manifest.json");
    Files.writeString(
        manifest,
        Files.readString(manifest)
            .replace("\"snapshot\":\"sha256:" + BEFORE, "\"snapshot\":\"sha256:" + before));
    var after = BuiltSnapshots.save(world, before, List.of(new Block(0, 0, 0, "minecraft:stone")));
    assertFalse(AppliedWorld.holds(world, SiteArtifacts.read(world), plan, before, after));

    WorldPlanFixtures.recordApply(world, plan, 100);
    var catalog = SiteArtifacts.read(world);
    assertTrue(catalog.plans().getFirst().applied(), catalog::toString);
    assertTrue(
        AppliedWorld.holds(world, catalog, plan, before, after),
        () -> PlanInspection.inspect(world, plan).toString());
    assertFalse(
        AppliedWorld.holds(WorldFormat.read(root, "hall", "other"), catalog, plan, before, after));
    var fetched = Files.readString(snapshots.resolve(after + ".json"));
    for (var invalid :
        List.of(
            fetched.replace("\"tick\":100", "\"tick\":99"),
            fetched.replace("minecraft:overworld", "minecraft:the_nether"))) {
      var digest = ArtifactSha256.hexDigest(invalid.getBytes(StandardCharsets.UTF_8));
      Files.writeString(snapshots.resolve(digest + ".json"), invalid);
      assertFalse(AppliedWorld.holds(world, catalog, plan, before, digest));
    }

    var request = store.resolve("history/entries/r-000000000001/request.json");
    var original = Files.readString(request);
    Files.writeString(request, original.replace("minecraft:stone", "minecraft:gold_block"));
    assertFalse(AppliedWorld.holds(world, catalog, plan, before, after));
    Files.delete(request);
    assertFalse(AppliedWorld.holds(world, catalog, plan, before, after));
    Files.writeString(request, original);
    assertTrue(AppliedWorld.holds(world, catalog, plan, before, after));
    var receipt = store.resolve("history/entries/r-000000000001/receipt.json");
    Files.writeString(receipt, Files.readString(receipt).replace("sandbox", "outside"));
    assertFalse(AppliedWorld.holds(world, catalog, plan, before, after));
  }

  private static String manifest(String tile) {
    return "{\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":1,"
        + "\"tiles\":[{\"box\":"
        + BOX
        + ",\"digest\":\"%s\"}]}".formatted(tile);
  }
}
