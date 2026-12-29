package org.assemblyengine.studio.json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// A small JSON reader that produces plain Java values.
///
/// Objects become `Map<String, Object>` in document order, arrays become `List<Object>`, integers
/// become `Long`, other numbers become `BigDecimal`, and strings, booleans and null become
/// `String`, `Boolean` and `null`. Integers and decimals stay apart so a value the engine wrote as
/// an integer is never read back as a float.
///
/// Studio only reads files the engine writes and fixtures shaped like them, so a small reader is
/// enough and keeps a JSON library out of the dependencies. It rejects text after the value,
/// repeated keys, malformed JSON numbers, unknown escapes, raw control characters in strings, and
/// documents nested more than 128 containers deep. Unicode escapes require four ASCII hex digits;
/// escaped surrogate code units are retained without validating pairs.
///
/// [#object] and [#array] narrow a parsed value to the type the caller expects. They do not check
/// the shape of the document, so a caller that reads a value of the wrong type gets a
/// `ClassCastException` from the first use.
public final class Json {
  private static final int MAX_NESTING = 128;

  private final String text;
  private int at;

  private Json(String text) {
    this.text = text;
  }

  /// Parses one JSON value, which may be surrounded by whitespace.
  ///
  /// @throws IllegalArgumentException if the text is not a single well-formed value; the message
  ///   gives the offset where parsing stopped
  public static @Nullable Object parse(String text) {
    var json = new Json(text);

    json.skipSpace();
    var value = json.value(0);
    json.skipSpace();

    if (json.at != text.length()) {
      throw json.error("text after the value");
    }
    return value;
  }

  /// Parses the UTF-8 file at the given path as one JSON value.
  ///
  /// @throws UncheckedIOException if the file cannot be read
  /// @throws IllegalArgumentException if the file's text is not a single well-formed value
  public static @Nullable Object read(Path file) {
    try {
      return parse(Files.readString(file, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// Narrows a parsed value to a JSON object.
  @SuppressWarnings("unchecked")
  public static Map<String, @Nullable Object> object(Object value) {
    return (Map<String, @Nullable Object>) value;
  }

  /// Narrows a parsed value to a JSON array.
  @SuppressWarnings("unchecked")
  public static List<@Nullable Object> array(Object value) {
    return (List<@Nullable Object>) value;
  }

  /// Encodes the plain Java values accepted by the protocol clients.
  public static String encode(@Nullable Object v) {
    if (v == null) return "null";
    if (v instanceof String s) {
      var b = new StringBuilder("\"");
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        switch (c) {
          case '"' -> b.append("\\\"");
          case '\\' -> b.append("\\\\");
          case '\n' -> b.append("\\n");
          case '\r' -> b.append("\\r");
          case '\t' -> b.append("\\t");
          default -> {
            if (c < 32
                || Character.isSurrogate(c)
                    && (Character.isHighSurrogate(c)
                        ? i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))
                        : i == 0 || !Character.isHighSurrogate(s.charAt(i - 1))))
              b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
          }
        }
      }
      return b.append('"').toString();
    }
    if (v instanceof Number || v instanceof Boolean) return v.toString();
    if (v instanceof Map<?, ?> m) {
      var b = new StringBuilder("{");
      boolean first = true;
      for (var e : m.entrySet()) {
        if (!first) b.append(',');
        first = false;
        b.append(encode(e.getKey())).append(':').append(encode(e.getValue()));
      }
      return b.append('}').toString();
    }
    if (v instanceof List<?> l) {
      var b = new StringBuilder("[");
      boolean first = true;
      for (var e : l) {
        if (!first) b.append(',');
        first = false;
        b.append(encode(e));
      }
      return b.append(']').toString();
    }
    throw new IllegalArgumentException("Unsupported JSON value");
  }

  private @Nullable Object value(int nesting) {
    if (at >= text.length()) {
      throw error("a value");
    }

    char first = text.charAt(at);
    if ((first == '{' || first == '[') && nesting >= MAX_NESTING) {
      throw error("at most " + MAX_NESTING + " nested containers");
    }

    return switch (first) {
      case '{' -> objectValue(nesting + 1);
      case '[' -> arrayValue(nesting + 1);
      case '"' -> string();
      case 't' -> literal("true", Boolean.TRUE);
      case 'f' -> literal("false", Boolean.FALSE);
      case 'n' -> literal("null", null);
      default -> number();
    };
  }

  private Map<String, @Nullable Object> objectValue(int nesting) {
    var map = new LinkedHashMap<String, @Nullable Object>();
    at++;
    skipSpace();
    if (peek('}')) {
      at++;
      return map;
    }

    while (true) {
      skipSpace();
      var key = string();
      skipSpace();
      expect(':');
      skipSpace();

      var value = value(nesting);
      if (map.containsKey(key)) {
        throw error("each key once");
      }
      map.put(key, value);

      skipSpace();
      if (!peek(',')) {
        expect('}');
        return map;
      }
      at++;
    }
  }

  private List<@Nullable Object> arrayValue(int nesting) {
    var list = new ArrayList<@Nullable Object>();
    at++;
    skipSpace();
    if (peek(']')) {
      at++;
      return list;
    }

    while (true) {
      skipSpace();
      list.add(value(nesting));
      skipSpace();

      if (!peek(',')) {
        expect(']');
        return list;
      }
      at++;
    }
  }

  private String string() {
    expect('"');
    var out = new StringBuilder();

    while (true) {
      if (at >= text.length()) {
        throw error("a closing quote");
      }

      char c = text.charAt(at++);
      if (c == '"') {
        return out.toString();
      }
      if (c == '\\') {
        out.append(escape());
      } else {
        if (c < 0x20) {
          throw error("an escaped control character");
        }
        out.append(c);
      }
    }
  }

  /// Reads the escape sequence after a backslash and returns the character it stands for.
  private char escape() {
    if (at >= text.length()) {
      throw error("an escape");
    }

    char code = text.charAt(at++);
    return switch (code) {
      case '"', '\\', '/' -> code;
      case 'b' -> '\b';
      case 'f' -> '\f';
      case 'n' -> '\n';
      case 'r' -> '\r';
      case 't' -> '\t';
      case 'u' -> unicodeEscape();
      default -> throw error("a known escape");
    };
  }

  private char unicodeEscape() {
    if (at + 4 > text.length()) {
      throw error("four hex digits");
    }

    int value = 0;
    for (int i = 0; i < 4; i++) {
      char digit = text.charAt(at++);
      int hex = asciiHexValue(digit);
      if (hex < 0) {
        throw error("four ASCII hex digits");
      }
      value = value * 16 + hex;
    }
    return (char) value;
  }

  private Object number() {
    int start = at;
    if (peek('-')) {
      at++;
    }
    integerPart();

    boolean fractional = peek('.');
    if (fractional) {
      at++;
      digits("a digit after the decimal point");
    }
    boolean exponential = peek('e') || peek('E');
    if (exponential) {
      exponentPart();
    }

    // Protocol integers are distinguished by their spelling, even for a whole decimal value.
    var digits = text.substring(start, at);
    return fractional || exponential ? new BigDecimal(digits) : Long.parseLong(digits);
  }

  private void integerPart() {
    if (peek('0')) {
      at++;
      if (at < text.length() && isDigit(text.charAt(at))) {
        throw error("a digit boundary after zero");
      }
    } else {
      digits("an integer part");
    }
  }

  private void exponentPart() {
    at++;
    if (peek('+') || peek('-')) {
      at++;
    }
    digits("an exponent digit");
  }

  private void digits(String wanted) {
    if (at >= text.length() || !isDigit(text.charAt(at))) {
      throw error(wanted);
    }
    do {
      at++;
    } while (at < text.length() && isDigit(text.charAt(at)));
  }

  private static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  private static int asciiHexValue(char c) {
    if (c >= '0' && c <= '9') {
      return c - '0';
    }
    if (c >= 'a' && c <= 'f') {
      return c - 'a' + 10;
    }
    if (c >= 'A' && c <= 'F') {
      return c - 'A' + 10;
    }
    return -1;
  }

  private @Nullable Object literal(String word, @Nullable Object value) {
    if (!text.startsWith(word, at)) {
      throw error(word);
    }
    at += word.length();
    return value;
  }

  private boolean peek(char c) {
    return at < text.length() && text.charAt(at) == c;
  }

  private void expect(char c) {
    if (!peek(c)) {
      throw error("'" + c + "'");
    }
    at++;
  }

  private void skipSpace() {
    while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) {
      at++;
    }
  }

  private IllegalArgumentException error(String wanted) {
    return new IllegalArgumentException("JSON: expected " + wanted + " at offset " + at);
  }
}
