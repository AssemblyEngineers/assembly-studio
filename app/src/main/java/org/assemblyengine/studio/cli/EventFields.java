package org.assemblyengine.studio.cli;

import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.json.Json;

/** Shared checks for the pinned CLI event shapes. */
final class EventFields {
  private EventFields() {}

  static Map<String, Object> object(Object value) {
    if (!(value instanceof Map<?, ?> map)) throw bad("expected object");
    for (Object key : map.keySet()) if (!(key instanceof String)) throw bad("invalid key");
    return Json.object(value);
  }

  static void keys(Map<String, Object> value, Set<String> required, Set<String> optional) {
    if (!value.keySet().containsAll(required)
        || value.keySet().stream().anyMatch(k -> !required.contains(k) && !optional.contains(k)))
      throw bad("unexpected members");
  }

  static String string(Map<String, Object> value, String key) {
    if (!(value.get(key) instanceof String text)) throw bad("expected string: " + key);
    return text;
  }

  static long integer(Map<String, Object> value, String key) {
    if (!(value.get(key) instanceof Long number) || number < 0)
      throw bad("expected nonnegative integer: " + key);
    return number;
  }

  /// Checks that a command's output is whole lines, each ended by LF.
  ///
  /// @throws IllegalArgumentException when it is empty or its last line has no LF
  static void requireLines(String stdout) {
    if (stdout == null || stdout.isEmpty()) throw bad("the command printed nothing");
    if (!stdout.endsWith("\n")) throw bad("missing LF-terminated stream");
  }

  static IllegalArgumentException bad(String reason) {
    return new IllegalArgumentException(reason);
  }
}
