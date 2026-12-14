package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class RegistrySchemaTest {
  private static Map<String, Object> registry(Object states, Object traits) {
    return new HashMap<>(
        Map.of(
            "game",
            "1",
            "mods",
            Map.of("mod", "1"),
            "blocks",
            Map.of("mod:block", Map.of("mod", "mod", "states", states, "traits", traits))));
  }

  private static Map<String, Object> states() {
    return Map.of("properties", Map.of("axis", List.of("x", "y")), "default", Map.of("axis", "x"));
  }

  private static Map<String, Object> traits() {
    return Map.of(
        "block_entity",
        false,
        "connection_exception",
        true,
        "replaceable",
        true,
        "support",
        List.of(Map.of("direction", "north", "when", Map.of("axis", "x"))),
        "partner",
        List.of(Map.of("direction", "up", "when", Map.of())),
        "sturdy",
        List.of(Map.of("faces", List.of("down", "east"), "when", Map.of())));
  }

  @Test
  void acceptsPinnedFixturesAndCompleteRules() throws Exception {
    Path base = Path.of("src/test/resources/contracts/plan-directory");
    for (String fixture : List.of("views", "staged", "one-box", "adopt-all-in-place")) {
      Path path =
          base.resolve(fixture)
              .resolve(
                  ".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
      Object value = Json.parse(Files.readString(path));
      assertDoesNotThrow(() -> RegistrySchema.validate(value));
    }
    assertDoesNotThrow(() -> RegistrySchema.validate(registry(states(), traits())));
  }

  @Test
  void acceptsAndChecksBiomes() {
    Map<String, Object> biome =
        new HashMap<>(
            Map.of(
                "colormap",
                Map.of("x", 12L, "y", 36L),
                "grass_modifier",
                "none",
                "water_color",
                4159204L));
    Map<String, Object> value = registry(states(), traits());
    value.put("biomes", Map.of("minecraft:bamboo_jungle", biome));
    assertDoesNotThrow(() -> RegistrySchema.validate(value));
    biome.put("grass_color", 9470285L);
    biome.put("foliage_color", 10387789L);
    assertDoesNotThrow(() -> RegistrySchema.validate(value));

    biome.put("water_color", 16_777_216L);
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(value));
    biome.put("water_color", 4159204L);
    biome.put("colormap", Map.of("x", 256L, "y", 0L));
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(value));
    biome.put("colormap", Map.of("x", 0L, "y", 0L));
    biome.put("extra", true);
    assertThrows(RegistrySchema.Unsupported.class, () -> RegistrySchema.validate(value));
    biome.remove("extra");
    biome.remove("grass_modifier");
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(value));
    value.put("biomes", Map.of());
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(value));
  }

  @Test
  void rejectsUnknownMembersAtEveryFixedObjectLevel() {
    Map<String, Object> value = registry(states(), traits());
    value.put("other", true);
    Map<String, Object> top = value;
    assertThrows(RegistrySchema.Unsupported.class, () -> RegistrySchema.validate(top));
    value = registry(Map.of("properties", Map.of(), "default", Map.of(), "other", true), traits());
    Map<String, Object> nested = value;
    assertThrows(RegistrySchema.Unsupported.class, () -> RegistrySchema.validate(nested));
    Map<String, Object> badRule =
        registry(
            states(),
            Map.of(
                "block_entity",
                false,
                "support",
                List.of(Map.of("direction", "down", "when", Map.of(), "other", true))));
    assertThrows(RegistrySchema.Unsupported.class, () -> RegistrySchema.validate(badRule));
  }

  @Test
  void rejectsInvalidNamesValuesAndRules() {
    for (Object badStates :
        List.of(
            Map.of("properties", Map.of("Bad", List.of("x", "y")), "default", Map.of()),
            Map.of("properties", Map.of("x", List.of("a", "a")), "default", Map.of()),
            Map.of("properties", Map.of("x", List.of("a")), "default", Map.of()),
            Map.of("properties", Map.of(), "default", Map.of("x", "a".repeat(65))))) {
      assertThrows(
          IllegalArgumentException.class,
          () -> RegistrySchema.validate(registry(badStates, traits())));
    }
    for (Object badTraits :
        List.of(
            Map.of("block_entity", false, "replaceable", false),
            Map.of("block_entity", false, "support", List.of()),
            Map.of(
                "block_entity",
                false,
                "partner",
                List.of(Map.of("direction", "north", "when", Map.of()))),
            Map.of(
                "block_entity",
                false,
                "sturdy",
                List.of(Map.of("faces", List.of("up", "up"), "when", Map.of()))),
            Map.of(
                "block_entity",
                false,
                "sturdy",
                List.of(Map.of("faces", List.of("side"), "when", Map.of()))))) {
      assertThrows(
          IllegalArgumentException.class,
          () -> RegistrySchema.validate(registry(states(), badTraits)));
    }
  }

  @Test
  void rejectsInvalidTopLevelAndNulls() {
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(null));
    Map<String, Object> value = registry(states(), traits());
    value.put("game", null);
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(value));
    value.put("game", "1");
    value.put("mods", Map.of());
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(value));
    value.put("mods", Map.of("m", "1"));
    value.put("blocks", Map.of("m:" + "a".repeat(255), Map.of()));
    assertThrows(IllegalArgumentException.class, () -> RegistrySchema.validate(value));
  }
}
