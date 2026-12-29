package org.assemblyengine.studio.artifacts;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Validation against the pinned engine receipt-request schema. */
final class ReceiptRequestSchema {
  static final class Unsupported extends IllegalArgumentException {
    Unsupported() {
      super("Unknown receipt request property");
    }
  }

  static final int MAX_UNIT_CELLS = 4096;
  private static final Set<String> TURNING_SOILS =
      Set.of("minecraft:dirt", "minecraft:grass_block", "minecraft:mycelium");

  private ReceiptRequestSchema() {}

  /// Checks the members of a request, whose units are either whole or the [ReceiptSchema.Listed]
  /// count of those a [RecordReader] checked.
  static void validate(Map<?, ?> request) {
    require(request != null);
    object(
        request,
        Set.of("dimension", "key", "masks", "not_after_tick", "units"),
        Set.of("dimension", "key", "masks", "not_after_tick", "units", "purpose"));
    resource(request.get("dimension"));
    match(request.get("key"), "[A-Za-z0-9._:-]{1,128}");
    require(request.get("not_after_tick") instanceof Long tick && tick >= 0);
    if (request.containsKey("purpose")) require("fidelity".equals(request.get("purpose")));
    for (var entry : map(request.get("masks")).entrySet()) {
      resource(entry.getKey());
      mask(map(entry.getValue()));
    }
    units(request.get("units"));
  }

  private static void units(@Nullable Object value) {
    // The reader checked each cell and each unit's count as it read them.
    if (value instanceof ReceiptSchema.Listed listed) {
      require(listed.count() > 0);
      return;
    }
    List<?> units = list(value);
    require(!units.isEmpty());
    for (Object unit : units) {
      List<?> cells = list(unit);
      require(!cells.isEmpty() && cells.size() <= MAX_UNIT_CELLS);
      for (Object cell : cells) cell(map(cell), null);
    }
  }

  static void cell(Map<?, ?> cell, @Nullable String original) {
    object(
        cell, Set.of("at", "expect", "write"), Set.of("at", "expect", "write", "running_water_of"));
    List<?> position = list(cell.get("at"));
    require(position.size() == 3);
    for (Object coordinate : position) require(coordinate instanceof Long);
    var expect = map(cell.get("expect"));
    content(expect);
    content(map(cell.get("write")));
    if (cell.containsKey("running_water_of")) {
      require(original != null && original.equals(cell.get("running_water_of")));
      require(airOrRunningWater(expect));
    }
  }

  private static boolean airOrRunningWater(Map<?, ?> expect) {
    if ("minecraft:air".equals(expect.get("block")))
      return !expect.containsKey("payload") && map(expect.get("properties")).isEmpty();
    return runningWater(expect);
  }

  static boolean runningWater(Map<?, ?> expect) {
    if (expect.containsKey("payload")) return false;
    var properties = map(expect.get("properties"));
    return "minecraft:water".equals(expect.get("block"))
        && properties.size() == 1
        && properties.get("level") instanceof String level
        && level.matches("[1-9]|1[0-5]");
  }

  /// Grass, mycelium and dirt turn into one another in a running world, so a rollback may expect
  /// any of them where its apply wrote one.
  static boolean turningSoil(Map<?, ?> content) {
    return !content.containsKey("payload")
        && content.get("block") instanceof String block
        && TURNING_SOILS.contains(block)
        && Set.of("snowy").containsAll(map(content.get("properties")).keySet());
  }

  private static void content(Map<?, ?> content) {
    object(content, Set.of("block", "properties"), Set.of("block", "properties", "payload"));
    resource(content.get("block"));
    for (var entry : map(content.get("properties")).entrySet()) {
      name(entry.getKey());
      name(entry.getValue());
    }
    if (content.containsKey("payload")) {
      String payload = string(content.get("payload"));
      require(base64Shape(payload));
    }
  }

  // A repeated regex group can exhaust the thread stack on bounded but large payloads.
  private static boolean base64Shape(String value) {
    int size = value.length();
    if (size < 4 || size % 4 != 0) return false;
    int end = size;
    if (value.charAt(end - 1) == '=') {
      end--;
      if (value.charAt(end - 1) == '=') end--;
    }
    for (int i = 0; i < end; i++) {
      char c = value.charAt(i);
      if (!(c >= 'A' && c <= 'Z')
          && !(c >= 'a' && c <= 'z')
          && !(c >= '0' && c <= '9')
          && c != '+'
          && c != '/') return false;
    }
    return true;
  }

  private static void mask(Map<?, ?> mask) {
    object(
        mask,
        Set.of("fields", "properties", "transition"),
        Set.of("fields", "predicted", "properties", "transition"));
    List<?> properties = unique(mask.get("properties"));
    for (Object property : properties) name(property);
    if (mask.containsKey("predicted")) predicted(mask.get("predicted"), properties);
    List<?> transitions = unique(mask.get("transition"));
    for (Object transition : transitions) resource(transition);
    List<?> fields = unique(mask.get("fields"));
    for (Object field : fields) {
      List<?> path = list(field);
      require(!path.isEmpty());
      for (Object part : path) require(!string(part).isEmpty());
      require(!Set.of("id", "x", "y", "z").contains(path.get(0)));
    }
  }

  /// Left out when there is none, and naming none of the owned properties.
  private static void predicted(@Nullable Object value, List<?> properties) {
    List<?> predicted = unique(value);
    require(!predicted.isEmpty() && Collections.disjoint(predicted, properties));
    for (Object property : predicted) name(property);
  }

  private static List<?> unique(@Nullable Object value) {
    List<?> list = list(value);
    require(new HashSet<>(list).size() == list.size());
    return list;
  }

  private static void resource(@Nullable Object value) {
    String s = string(value);
    require(s.length() <= 256 && s.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"));
  }

  private static void name(@Nullable Object value) {
    String s = string(value);
    require(s.length() <= 64 && s.matches("[a-z0-9_]+"));
  }

  private static void match(@Nullable Object value, String regex) {
    require(string(value).matches(regex));
  }

  private static void object(Map<?, ?> value, Set<String> required, Set<String> allowed) {
    require(value.keySet().containsAll(required));
    if (!allowed.containsAll(value.keySet())) throw new Unsupported();
  }

  private static String string(@Nullable Object value) {
    if (value instanceof String s) return s;
    throw invalid();
  }

  private static Map<?, ?> map(@Nullable Object value) {
    if (value instanceof Map<?, ?> m) return m;
    throw invalid();
  }

  private static List<?> list(@Nullable Object value) {
    if (value instanceof List<?> l) return l;
    throw invalid();
  }

  private static void require(boolean condition) {
    if (!condition) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid receipt request");
  }
}
