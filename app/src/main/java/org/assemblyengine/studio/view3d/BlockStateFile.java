package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Chooses the models a block state file of an asset archive gives a block with some properties, as
/// the engine chooses them for a scene tile. Where the game picks one of several at random, this
/// takes the first, as the engine does.
///
/// A file of another shape fails with a `RuntimeException`, which [BlockModels] reads as no model.
final class BlockStateFile {
  private static final int QUARTER = 90;

  private BlockStateFile() {}

  /// A chosen model and the quarter turns about x and then y that place it.
  record Choice(String model, int quartersX, int quartersY) {}

  /// The chosen models, none when the file has none for these properties.
  static List<Choice> choose(Object file, Map<String, String> properties) {
    var state = Json.object(file);
    var chosen = new ArrayList<Choice>();
    if (state.get("variants") instanceof Map<?, ?> variants) {
      for (var variant : variants.entrySet())
        if (named((String) variant.getKey(), properties))
          return List.of(choice(variant.getValue()));
    } else if (state.get("multipart") instanceof List<?> parts) {
      for (var item : parts) {
        var part = Json.object(Objects.requireNonNull(item));
        if (!part.containsKey("when")
            || met(Json.object(Objects.requireNonNull(part.get("when"))), properties))
          chosen.add(choice(part.get("apply")));
      }
    }
    return List.copyOf(chosen);
  }

  /// Whether a variant's name, which is empty or `name=value` pairs joined by commas, fits.
  private static boolean named(String name, Map<String, String> properties) {
    if (name.isEmpty()) return true;
    for (var pair : name.split(",", -1)) {
      int equals = pair.indexOf('=');
      if (equals < 0
          || !pair.substring(equals + 1).equals(properties.get(pair.substring(0, equals))))
        return false;
    }
    return true;
  }

  private static boolean met(Map<String, @Nullable Object> when, Map<String, String> properties) {
    if (when.size() == 1 && when.get("OR") instanceof List<?> any)
      return any.stream().anyMatch(item -> met(Json.object(item), properties));
    if (when.size() == 1 && when.get("AND") instanceof List<?> every)
      return every.stream().allMatch(item -> met(Json.object(item), properties));
    return when.entrySet().stream()
        .allMatch(wanted -> holds(properties.get(wanted.getKey()), (String) wanted.getValue()));
  }

  /// Whether a property's value is one of `wanted`, joined by `|`, or none of them after a `!`.
  private static boolean holds(@Nullable String given, @Nullable String wanted) {
    if (given == null) return false;
    var written = Objects.requireNonNull(wanted);
    boolean negated = written.startsWith("!");
    var values = List.of((negated ? written.substring(1) : written).split("\\|", -1));
    return values.contains(given) != negated;
  }

  private static Choice choice(@Nullable Object value) {
    var written = value instanceof List<?> several ? several.getFirst() : value;
    var chosen = Json.object(Objects.requireNonNull(written));
    var model = (String) Objects.requireNonNull(chosen.get("model"));
    return new Choice(model, quarters(chosen, "x"), quarters(chosen, "y"));
  }

  private static int quarters(Map<String, @Nullable Object> chosen, String axis) {
    int degrees = ((Number) chosen.getOrDefault(axis, 0L)).intValue();
    if (degrees % QUARTER != 0) throw new IllegalArgumentException("Not a right angle: " + degrees);
    return Math.floorMod(degrees / QUARTER, 4);
  }
}
