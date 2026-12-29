package org.assemblyengine.studio.artifacts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Checks the canonical representation of a value already read by Studio's JSON parser.
final class CanonicalJson {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private CanonicalJson() {}

  static void requireCanonical(String text, @Nullable Object parsed) {
    if (!encode(parsed).equals(text)) {
      throw new IllegalArgumentException("JSON is not canonical");
    }
  }

  static String encode(@Nullable Object value) {
    var output = new StringBuilder();
    write(value, output);
    return output.toString();
  }

  private static void write(@Nullable Object value, StringBuilder out) {
    if (value == null) {
      out.append("null");
    } else if (value instanceof Boolean || value instanceof Long) {
      out.append(value);
    } else if (value instanceof String string) {
      writeString(string, out);
    } else if (value instanceof List<?> list) {
      out.append('[');
      boolean first = true;
      for (var item : list) {
        if (!first) out.append(',');
        first = false;
        write(item, out);
      }
      out.append(']');
    } else if (value instanceof Map<?, ?> map) {
      var keys = new ArrayList<String>();
      for (var key : map.keySet()) {
        if (!(key instanceof String string)) {
          throw new IllegalArgumentException("JSON object key is not a string");
        }
        keys.add(string);
      }
      keys.sort(CanonicalJson::compareCodePoints);
      out.append('{');
      boolean first = true;
      for (var key : keys) {
        if (!first) out.append(',');
        first = false;
        writeString(key, out);
        out.append(':');
        write(map.get(key), out);
      }
      out.append('}');
    } else {
      throw new IllegalArgumentException("JSON value is not a canonical value");
    }
  }

  static int compareCodePoints(String left, String right) {
    int a = 0;
    int b = 0;
    while (a < left.length() && b < right.length()) {
      int x = left.codePointAt(a);
      int y = right.codePointAt(b);
      if (x != y) return Integer.compare(x, y);
      a += Character.charCount(x);
      b += Character.charCount(y);
    }
    return Integer.compare(left.length() - a, right.length() - b);
  }

  private static void writeString(String value, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (Character.isHighSurrogate(c)) {
        if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
          throw new IllegalArgumentException("JSON string contains a lone surrogate");
        }
        out.append(c).append(value.charAt(++i));
      } else if (Character.isLowSurrogate(c)) {
        throw new IllegalArgumentException("JSON string contains a lone surrogate");
      } else {
        switch (c) {
          case '"' -> out.append("\\\"");
          case '\\' -> out.append("\\\\");
          case '\b' -> out.append("\\b");
          case '\t' -> out.append("\\t");
          case '\n' -> out.append("\\n");
          case '\f' -> out.append("\\f");
          case '\r' -> out.append("\\r");
          default -> {
            if (c < 0x20) {
              out.append("\\u00").append(HEX[c >> 4]).append(HEX[c & 15]);
            } else {
              out.append(c);
            }
          }
        }
      }
    }
    out.append('"');
  }
}
