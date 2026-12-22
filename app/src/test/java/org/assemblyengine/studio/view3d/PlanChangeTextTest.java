package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.artifacts.PlanCells.Content;
import org.junit.jupiter.api.Test;

class PlanChangeTextTest {
  private static Content block(String id, String... properties) {
    var map = new java.util.HashMap<String, String>();
    for (int i = 0; i < properties.length; i += 2) map.put(properties[i], properties[i + 1]);
    return new Content(id, Map.copyOf(map), null);
  }

  private static String text(Content from, Content to) {
    return PlanChangeText.of(new Change(0, 0, 0, "deck", from, to));
  }

  @Test
  void bothBlocksAreNamedInTheOrderTheyStand() {
    assertEquals(
        "Smooth stone replaces grass block",
        text(block("minecraft:grass_block"), block("minecraft:smooth_stone")));
    assertEquals("Oak planks added", text(block("minecraft:air"), block("minecraft:oak_planks")));
    assertEquals("Grass block removed", text(block("minecraft:grass_block"), null));
  }

  @Test
  void aBlockThatStaysNamesOnlyWhatChangesAboutIt() {
    assertEquals(
        "Oak stairs, facing north to east",
        text(
            block("minecraft:oak_stairs", "facing", "north", "half", "bottom"),
            block("minecraft:oak_stairs", "facing", "east", "half", "bottom")));
    assertEquals(
        "Chest with changed contents", text(block("minecraft:chest"), block("minecraft:chest")));
  }
}
