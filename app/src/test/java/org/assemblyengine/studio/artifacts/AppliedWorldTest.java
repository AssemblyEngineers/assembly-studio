package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.BuiltSnapshots.Block;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppliedWorldTest {
  /// Two chunks of one layer each: stone under air.
  private static final String WORLD =
      "{\"chunks\":["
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

  private static String manifest(String tile) {
    return "{\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":1,"
        + "\"tiles\":[{\"digest\":\"%s\"}]}".formatted(tile);
  }
}
