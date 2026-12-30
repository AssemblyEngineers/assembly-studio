package org.assemblyengine.studio.artifacts;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Validation of manifest.json against the pinned engine plan manifest contract. */
final class PlanManifestSchema {
  private static final String FP = "sha256:[0-9a-f]{64}";
  private static final Set<String> CLASSES =
      Set.of("earth", "envelope", "body", "surface", "overlay", "edge", "fixture");

  static final class Unsupported extends IllegalArgumentException {
    Unsupported() {
      super("Unknown plan manifest member");
    }
  }

  private static final String RETIRED_LAYOUT = "File uses the retired plan layout: ";

  static String retiredLayout(String file) {
    return RETIRED_LAYOUT + file;
  }

  static boolean isRetiredLayout(String reason) {
    return reason.startsWith(RETIRED_LAYOUT);
  }

  static final class RetiredLayout extends IllegalArgumentException {
    RetiredLayout(String file) {
      super(retiredLayout(file));
    }
  }

  private PlanManifestSchema() {}

  static void validate(Map<?, ?> manifest) {
    validate(manifest, null);
  }

  static void validate(Map<?, ?> manifest, @Nullable WorldFormat world) {
    var allowed =
        new HashSet<>(
            Set.of(
                "blocking",
                "dimension",
                "elements",
                "files",
                "info",
                "model",
                "plan_id",
                "roles",
                "releases",
                "released_through",
                "data_files",
                "rule_margin"));
    if (world != null) {
      require(Long.valueOf(2).equals(manifest.get("format")));
      require(world.world().equals(manifest.get("world")));
      require(world.assembly().equals(manifest.get("assembly")));
      allowed.addAll(Set.of("format", "world", "assembly"));
    }
    object(
        manifest,
        Set.of("blocking", "dimension", "elements", "files", "info", "model", "plan_id", "roles"),
        allowed);
    require(manifest.get("blocking") instanceof Boolean);
    require(string(manifest.get("plan_id")).matches("p-[0-9a-f]{16}"));
    resourceId(manifest.get("dimension"));
    fingerprint(manifest.get("model"));
    String assembly = world == null ? null : world.assembly();
    List<?> elements = sorted(manifest.get("elements"), false, false, assembly);
    require(manifest.containsKey("releases") == manifest.containsKey("released_through"));
    if (manifest.containsKey("releases")) {
      List<?> releases = sorted(manifest.get("releases"), true, false, assembly);
      Set<?> elementSet = new HashSet<>(elements);
      for (Object release : releases) require(!elementSet.contains(release));
      integer(manifest.get("released_through"), 1, 999999999999L);
    }
    if (manifest.containsKey("data_files"))
      sorted(manifest.get("data_files"), true, true, assembly);
    if (manifest.containsKey("rule_margin")) integer(manifest.get("rule_margin"), 1, 16);
    Map<?, ?> roles = map(manifest.get("roles"));
    for (Map.Entry<?, ?> entry : roles.entrySet()) {
      resourceId(entry.getKey());
      Map<?, ?> role = map(entry.getValue());
      object(role, Set.of("class", "scoped"), Set.of("class", "scoped", "running_water"));
      if (role.containsKey("running_water"))
        require(Boolean.TRUE.equals(role.get("running_water")));
      require(CLASSES.contains(role.get("class")) && role.get("scoped") instanceof Boolean);
    }
    Map<?, ?> files = map(manifest.get("files"));
    for (Object path : files.keySet()) {
      if (path instanceof String name && name.endsWith(".gz")) throw new RetiredLayout(name);
    }
    require(files.containsKey("order.json") && files.containsKey("registry.json"));
    for (Map.Entry<?, ?> entry : files.entrySet()) {
      require(filePath(string(entry.getKey())));
      fingerprint(entry.getValue());
    }
    Map<?, ?> info = map(manifest.get("info"));
    object(info, Set.of("engine", "snapshot"), Set.of("engine", "snapshot"));
    fingerprint(info.get("snapshot"));
    Map<?, ?> engine = map(info.get("engine"));
    object(engine, Set.of("build"), Set.of("build"));
    fingerprint(engine.get("build"));
  }

  // The contract prose requires order and disjointness in addition to schema uniqueness.
  private static List<?> sorted(
      @Nullable Object value, boolean nonempty, boolean dataFiles, @Nullable String assembly) {
    if (!(value instanceof List<?> list)) throw invalid();
    require(!nonempty || !list.isEmpty());
    String previous = null;
    for (Object item : list) {
      String current = string(item);
      require(dataFiles ? dataPath(current, assembly) : elementName(current, assembly));
      require(previous == null || previous.compareTo(current) < 0);
      previous = current;
    }
    return list;
  }

  static boolean elementName(String value, @Nullable String assembly) {
    if (assembly == null) return name(value);
    return value.startsWith(assembly + ".") && name(value.substring(assembly.length() + 1));
  }

  private static boolean dataPath(String path, @Nullable String assembly) {
    int root = dataDirectoryOffset(path, assembly);
    if (root < 0 || !path.startsWith("data/", root)) return false;
    // Scan by segment so deeply nested paths do not require recursion or a split array.
    int start = root + "data/".length();
    while (start < path.length()) {
      int end = path.indexOf('/', start);
      if (end < 0) end = path.length();
      if (!dataSegment(path, start, end)) return false;
      if (end == path.length()) return true;
      start = end + 1;
    }
    return false;
  }

  private static int dataDirectoryOffset(String path, @Nullable String assembly) {
    String libraries = assembly == null ? ".ae/libraries/" : ".ae-world/libraries/";
    if (!path.startsWith(libraries)) {
      if (assembly == null) return 0;
      return path.startsWith(assembly + "/") ? assembly.length() + 1 : -1;
    }
    int digestStart = libraries.length();
    int digestEnd = digestStart + 64;
    if (path.length() <= digestEnd
        || !hex(path, digestStart, digestEnd)
        || path.charAt(digestEnd) != '/') return -1;
    return digestEnd + 1;
  }

  private static boolean dataSegment(String path, int start, int end) {
    int dot = start;
    while (dot < end && path.charAt(dot) != '.') dot++;
    if (!name(path.substring(start, dot))) return false;
    if (dot == end) return true;
    int extension = dot + 1;
    if (extension == end) return false;
    for (int i = extension; i < end; i++) if (!nameChar(path.charAt(i))) return false;
    return true;
  }

  private static boolean filePath(String path) {
    if (Set.of(
            "registry.json",
            "order.json",
            "stages.json",
            "downgrades.json",
            "floating.json",
            "views.json")
        .contains(path)) return true;
    if (path.startsWith("cells/c.") && path.endsWith(".json")) {
      // The two dots in the prefix and suffix can be the same dot in cells/c.json.
      if (path.length() < "cells/c.0.0.json".length()) return false;
      String coordinates = path.substring(8, path.length() - 5);
      int dot = coordinates.indexOf('.');
      return dot >= 0
          && coordinate(coordinates.substring(0, dot))
          && coordinate(coordinates.substring(dot + 1));
    }
    if (path.startsWith("reports/") && path.endsWith(".json")) {
      String report = path.substring(8, path.length() - 5);
      int dot = report.indexOf('.');
      return dot >= 0 && name(report.substring(0, dot)) && name(report.substring(dot + 1));
    }
    return false;
  }

  private static boolean coordinate(String value) {
    if (value.equals("0")) return true;
    int i = value.startsWith("-") ? 1 : 0;
    if (i == value.length() || value.charAt(i) < '1' || value.charAt(i) > '9') return false;
    for (i++; i < value.length(); i++)
      if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
    return true;
  }

  private static boolean name(String value) {
    if (value.isEmpty() || value.charAt(0) < 'a' || value.charAt(0) > 'z') return false;
    for (int i = 1; i < value.length(); i++) if (!nameChar(value.charAt(i))) return false;
    return true;
  }

  private static boolean nameChar(char c) {
    return c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_';
  }

  private static boolean hex(String value, int start, int end) {
    for (int i = start; i < end; i++) {
      char c = value.charAt(i);
      if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) return false;
    }
    return true;
  }

  private static void resourceId(@Nullable Object value) {
    String id = string(value);
    require(id.length() <= 256 && id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"));
  }

  private static void fingerprint(@Nullable Object value) {
    require(string(value).matches(FP));
  }

  private static void integer(@Nullable Object value, long min, long max) {
    require(value instanceof Long && (Long) value >= min && (Long) value <= max);
  }

  private static String string(@Nullable Object value) {
    if (value instanceof String s) return s;
    throw invalid();
  }

  private static Map<?, ?> map(@Nullable Object value) {
    if (value instanceof Map<?, ?> m) return m;
    throw invalid();
  }

  private static void object(Map<?, ?> value, Set<String> required, Set<String> allowed) {
    require(value.keySet().containsAll(required));
    if (!allowed.containsAll(value.keySet())) throw new Unsupported();
  }

  private static void require(boolean condition) {
    if (!condition) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid plan manifest metadata");
  }
}
