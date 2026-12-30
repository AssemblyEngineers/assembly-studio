package org.assemblyengine.studio.artifacts;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Validation against the pinned engine plan cells schema. */
final class PlanCellsSchema {
  static final class Unsupported extends IllegalArgumentException {
    Unsupported() {
      super("Unknown plan cell property");
    }
  }

  // Compiled once, since a plan has millions of names.
  private static final Pattern RESOURCE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
  private static final Pattern NAME = Pattern.compile("[a-z0-9_]+");

  private PlanCellsSchema() {}

  static void validate(@Nullable Object value) {
    validate(value, null);
  }

  static void validate(@Nullable Object value, @Nullable String assembly) {
    List<?> cells = list(value);
    require(!cells.isEmpty());
    for (Object cell : cells) validateCell(cell, assembly);
  }

  /// One entry of a cell file.
  static Map<?, ?> validateCell(@Nullable Object value) {
    return validateCell(value, null);
  }

  static Map<?, ?> validateCell(@Nullable Object value, @Nullable String assembly) {
    return validateCell(value, assembly, assembly != null);
  }

  static Map<?, ?> validateCell(@Nullable Object value, @Nullable String assembly, boolean world) {
    var entry = map(value);
    cell(entry, assembly);
    if (world && "conflict".equals(entry.get("kind"))) {
      String previous = null;
      for (Object contender : list(entry.get("elements"))) {
        String name = string(contender);
        require(previous == null || previous.compareTo(name) < 0);
        previous = name;
      }
    }
    return entry;
  }

  private static void cell(Map<?, ?> cell, @Nullable String assembly) {
    String kind = string(cell.get("kind"));
    switch (kind) {
      case "write" -> {
        object(
            cell,
            Set.of("at", "from", "kind", "owner", "to"),
            Set.of("at", "from", "kind", "owner", "to", "co_owners"));
        common(cell, true, assembly);
        Map<?, ?> to = map(cell.get("to"));
        content(to);
        require(
            !("minecraft:air".equals(to.get("block"))
                && map(to.get("properties")).isEmpty()
                && !to.containsKey("payload")));
        if (cell.containsKey("co_owners")) {
          owner(map(cell.get("owner")), assembly);
          elements(cell.get("co_owners"), 1, assembly);
        }
      }
      case "clear", "confirm" -> {
        object(cell, Set.of("at", "from", "kind", "owner"), Set.of("at", "from", "kind", "owner"));
        common(cell, kind.equals("clear"), assembly);
      }
      case "conflict" -> {
        object(cell, Set.of("at", "elements", "kind"), Set.of("at", "elements", "kind"));
        position(cell.get("at"));
        elements(cell.get("elements"), 2, assembly);
      }
      default -> throw invalid();
    }
  }

  private static void common(Map<?, ?> cell, boolean nullableOwner, @Nullable String assembly) {
    position(cell.get("at"));
    content(map(cell.get("from")));
    if (cell.get("owner") != null || !nullableOwner) owner(map(cell.get("owner")), assembly);
  }

  private static void position(@Nullable Object value) {
    List<?> position = list(value);
    require(position.size() == 3);
    for (Object coordinate : position) require(coordinate instanceof Long);
  }

  private static void content(Map<?, ?> content) {
    object(content, Set.of("block", "properties"), Set.of("block", "properties", "payload"));
    resource(content.get("block"));
    for (var entry : map(content.get("properties")).entrySet()) {
      name(entry.getKey());
      name(entry.getValue());
    }
    if (content.containsKey("payload")) require(base64Shape(string(content.get("payload"))));
  }

  // Repeated regex groups can exhaust the stack on large payloads.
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

  private static void owner(Map<?, ?> owner, @Nullable String assembly) {
    object(owner, Set.of("element", "role"), Set.of("element", "role"));
    require(PlanManifestSchema.elementName(string(owner.get("element")), assembly));
    resource(owner.get("role"));
  }

  private static void elements(@Nullable Object value, int minimum, @Nullable String assembly) {
    List<?> elements = list(value);
    require(elements.size() >= minimum && new HashSet<>(elements).size() == elements.size());
    for (Object element : elements)
      require(PlanManifestSchema.elementName(string(element), assembly));
  }

  private static void resource(@Nullable Object value) {
    String s = string(value);
    require(s.length() <= 256 && RESOURCE.matcher(s).matches());
  }

  private static void name(@Nullable Object value) {
    String s = string(value);
    require(s.length() <= 64 && NAME.matcher(s).matches());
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

  static void require(boolean condition) {
    if (!condition) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid plan cells");
  }
}
