package org.assemblyengine.studio.artifacts;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Validation of the pinned plan companion file schemas. */
final class PlanCompanionSchema {
  static final class Unsupported extends IllegalArgumentException {
    Unsupported() {
      super("Unknown plan companion property");
    }
  }

  private PlanCompanionSchema() {}

  static void order(@Nullable Object value) {
    Map<?, ?> object = map(value);
    object(object, Set.of("units"));
    for (Object unit : list(object.get("units"))) unit(unit);
  }

  /// One entry of `order.json`.
  static List<?> unit(@Nullable Object value) {
    List<?> cells = list(value);
    require(!cells.isEmpty() && cells.size() <= 4096);
    for (Object cell : cells) position(cell);
    return cells;
  }

  static void stages(@Nullable Object value) {
    Map<?, ?> object = map(value);
    object(object, Set.of("max_cells", "stages"));
    integer(object.get("max_cells"), 1, 2_000_000);
    for (Object count : list(object.get("stages"))) integer(count, 1, Long.MAX_VALUE);
  }

  static void floating(@Nullable Object value) {
    Map<?, ?> object = map(value);
    object(object, Set.of("components"));
    List<?> components = list(object.get("components"));
    require(!components.isEmpty());
    for (Object component : components) {
      List<?> cells = list(component);
      require(!cells.isEmpty());
      for (Object cell : cells) position(cell);
    }
  }

  static void views(@Nullable Object value) {
    Map<?, ?> object = map(value);
    object(object, Set.of("views"));
    List<?> views = list(object.get("views"));
    require(!views.isEmpty());
    String previous = null;
    for (Object item : views) {
      Map<?, ?> view = map(item);
      object(view, Set.of("box", "look", "name"));
      String name = string(view.get("name"));
      require(name(name) && !name.equals("iso") && !name.equals("top"));
      require(previous == null || previous.compareTo(name) < 0);
      previous = name;
      require(Set.of("iso", "top").contains(string(view.get("look"))));
      Map<?, ?> box = map(view.get("box"));
      object(box, Set.of("max", "min"));
      position(box.get("max"));
      position(box.get("min"));
    }
  }

  static void downgrades(@Nullable Object value) {
    downgrades(value, null);
  }

  static void downgrades(@Nullable Object value, @Nullable String assembly) {
    Map<?, ?> object = map(value);
    object(object, Set.of("downgrades"));
    List<?> downgrades = list(object.get("downgrades"));
    require(!downgrades.isEmpty());
    String previousElement = null;
    String previousCode = null;
    for (Object item : downgrades) {
      Map<?, ?> downgrade = map(item);
      object(downgrade, Set.of("cause", "code", "element", "reason"));
      String cause = string(downgrade.get("cause"));
      String element = string(downgrade.get("element"));
      String code = string(downgrade.get("code"));
      String reason = string(downgrade.get("reason"));
      require(name(cause) && PlanManifestSchema.elementName(element, assembly));
      require(code.matches("AE[1-8][0-9]{3}") && !reason.isEmpty());
      require(
          previousElement == null
              || previousElement.compareTo(element) < 0
              // The entry before set both.
              || previousElement.equals(element)
                  && Objects.requireNonNull(previousCode).compareTo(code) < 0);
      previousElement = element;
      previousCode = code;
    }
  }

  static List<?> position(@Nullable Object value) {
    List<?> position = list(value);
    require(position.size() == 3);
    for (Object coordinate : position) require(coordinate instanceof Long);
    return position;
  }

  private static boolean name(String value) {
    return value.matches("[a-z][a-z0-9_]*");
  }

  private static void integer(@Nullable Object value, long min, long max) {
    require(value instanceof Long number && number >= min && number <= max);
  }

  private static String string(@Nullable Object value) {
    if (value instanceof String string) return string;
    throw invalid();
  }

  private static List<?> list(@Nullable Object value) {
    if (value instanceof List<?> list) return list;
    throw invalid();
  }

  private static Map<?, ?> map(@Nullable Object value) {
    if (value instanceof Map<?, ?> map) return map;
    throw invalid();
  }

  private static void object(Map<?, ?> value, Set<String> required) {
    require(value.keySet().containsAll(required));
    if (!required.containsAll(value.keySet())) throw new Unsupported();
  }

  static void require(boolean condition) {
    if (!condition) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid plan companion metadata");
  }
}
