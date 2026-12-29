package org.assemblyengine.studio.artifacts;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Validation against the pinned engine stored registry schema. */
final class RegistrySchema {
  private static final Set<String> DIRECTIONS =
      Set.of("down", "up", "north", "south", "west", "east");

  static final class Unsupported extends IllegalArgumentException {
    Unsupported() {
      super("Unknown block list field");
    }
  }

  private RegistrySchema() {}

  static void validate(@Nullable Object value) {
    Map<?, ?> registry = map(value);
    object(registry, Set.of("game", "mods", "blocks"), Set.of("game", "mods", "blocks", "biomes"));
    nonempty(registry.get("game"));
    Map<?, ?> mods = map(registry.get("mods"));
    require(!mods.isEmpty());
    for (Map.Entry<?, ?> entry : mods.entrySet()) {
      string(entry.getKey());
      nonempty(entry.getValue());
    }
    Map<?, ?> blocks = map(registry.get("blocks"));
    require(!blocks.isEmpty());
    for (Map.Entry<?, ?> entry : blocks.entrySet()) {
      resourceId(entry.getKey());
      family(entry.getValue());
    }
    // A dump stored before biomes were dumped lacks them, so they are optional.
    if (registry.containsKey("biomes")) {
      Map<?, ?> biomes = map(registry.get("biomes"));
      require(!biomes.isEmpty());
      for (Map.Entry<?, ?> entry : biomes.entrySet()) {
        resourceId(entry.getKey());
        biome(entry.getValue());
      }
    }
  }

  private static void biome(Object value) {
    Map<?, ?> biome = map(value);
    object(
        biome,
        Set.of("colormap", "grass_modifier", "water_color"),
        Set.of("colormap", "grass_modifier", "water_color", "grass_color", "foliage_color"));
    for (String color : List.of("water_color", "grass_color", "foliage_color")) {
      if (biome.containsKey(color)) integer(biome.get(color), 16_777_215);
    }
    name(biome.get("grass_modifier"));
    Map<?, ?> colormap = map(biome.get("colormap"));
    object(colormap, Set.of("x", "y"), Set.of("x", "y"));
    integer(colormap.get("x"), 255);
    integer(colormap.get("y"), 255);
  }

  private static void resourceId(Object value) {
    String id = string(value);
    require(id.length() <= 256 && id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"));
  }

  private static void integer(@Nullable Object value, long maximum) {
    require(value instanceof Long number && number >= 0 && number <= maximum);
  }

  private static void family(Object value) {
    Map<?, ?> family = map(value);
    object(family, Set.of("mod", "states", "traits"), Set.of("mod", "states", "traits"));
    nonempty(family.get("mod"));
    Map<?, ?> states = map(family.get("states"));
    object(states, Set.of("default", "properties"), Set.of("default", "properties"));
    Map<?, ?> properties = map(states.get("properties"));
    for (Map.Entry<?, ?> entry : properties.entrySet()) {
      name(entry.getKey());
      List<?> values = list(entry.getValue(), 2);
      Set<Object> unique = new HashSet<>();
      for (Object item : values) {
        name(item);
        require(unique.add(item));
      }
    }
    names(states.get("default"));
    Map<?, ?> traits = map(family.get("traits"));
    object(
        traits,
        Set.of("block_entity"),
        Set.of(
            "block_entity", "connection_exception", "replaceable", "support", "partner", "sturdy"));
    require(traits.get("block_entity") instanceof Boolean);
    for (String flag : List.of("connection_exception", "replaceable")) {
      if (traits.containsKey(flag)) require(Boolean.TRUE.equals(traits.get(flag)));
    }
    for (String rule : List.of("support", "partner", "sturdy")) {
      if (traits.containsKey(rule)) {
        for (Object item : list(traits.get(rule), 1)) rule(rule, item);
      }
    }
  }

  private static void rule(String kind, Object value) {
    Map<?, ?> rule = map(value);
    String field = kind.equals("sturdy") ? "faces" : "direction";
    object(rule, Set.of(field, "when"), Set.of(field, "when"));
    names(rule.get("when"));
    if (kind.equals("sturdy")) {
      Set<Object> unique = new HashSet<>();
      for (Object face : list(rule.get(field), 1)) {
        require(face instanceof String && DIRECTIONS.contains(face) && unique.add(face));
      }
    } else {
      Object direction = rule.get(field);
      require(
          direction instanceof String
              && (kind.equals("partner") ? Set.of("down", "up") : DIRECTIONS).contains(direction));
    }
  }

  private static void names(@Nullable Object value) {
    for (Map.Entry<?, ?> entry : map(value).entrySet()) {
      name(entry.getKey());
      name(entry.getValue());
    }
  }

  private static void name(@Nullable Object value) {
    String name = string(value);
    require(name.length() <= 64 && name.matches("[a-z0-9_]+"));
  }

  private static void nonempty(@Nullable Object value) {
    require(!string(value).isEmpty());
  }

  private static String string(@Nullable Object value) {
    if (value instanceof String s) return s;
    throw invalid();
  }

  private static Map<?, ?> map(@Nullable Object value) {
    if (value instanceof Map<?, ?> m) return m;
    throw invalid();
  }

  private static List<?> list(@Nullable Object value, int minimum) {
    if (!(value instanceof List<?> list)) throw invalid();
    require(list.size() >= minimum);
    return list;
  }

  private static void object(Map<?, ?> value, Set<String> required, Set<String> allowed) {
    require(value.keySet().containsAll(required));
    for (Object key : value.keySet()) {
      if (!(key instanceof String)) throw invalid();
      if (!allowed.contains(key)) throw new Unsupported();
    }
  }

  private static void require(boolean condition) {
    if (!condition) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid block list details");
  }
}
