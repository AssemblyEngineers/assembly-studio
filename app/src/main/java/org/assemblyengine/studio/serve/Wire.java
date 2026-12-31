package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Reads of values that a [ContractSchema] has already accepted, so each narrowing is known to hold
/// and a failure here is a bug in the schema or the model, not bad input.
final class Wire {
  private Wire() {}

  static Object value(Object value, String member) {
    return Objects.requireNonNull(Json.object(value).get(member));
  }

  static Map<String, @Nullable Object> object(Object value, String member) {
    return Json.object(value(value, member));
  }

  static String string(Object value, String member) {
    return (String) value(value, member);
  }

  static Optional<String> optionalString(Object value, String member) {
    return Optional.ofNullable((@Nullable String) Json.object(value).get(member));
  }

  static long integer(Object value, String member) {
    return (Long) value(value, member);
  }

  static OptionalLong optionalInteger(Object value, String member) {
    return Json.object(value).get(member) instanceof Long n
        ? OptionalLong.of(n)
        : OptionalLong.empty();
  }

  static boolean flag(Object value, String member) {
    return (Boolean) value(value, member);
  }

  static List<Object> array(Object value, String member) {
    var items = new ArrayList<>();
    for (Object item : Json.array(value(value, member))) items.add(Objects.requireNonNull(item));
    return items;
  }

  static List<String> strings(Object value, String member) {
    var list = Json.object(value).get(member);
    if (list == null) return List.of();
    var strings = new ArrayList<String>();
    for (Object item : Json.array(list)) strings.add((String) Objects.requireNonNull(item));
    return List.copyOf(strings);
  }

  /// The buffer versions of a retained compile, by path.
  static Map<String, Integer> versions(Object value, String member) {
    var versions = new LinkedHashMap<String, Integer>();
    object(value, member)
        .forEach((path, version) ->
            versions.put(path, ((Long) Objects.requireNonNull(version)).intValue()));
    return Map.copyOf(versions);
  }
}
