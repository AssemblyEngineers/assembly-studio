package org.assemblyengine.studio.serve;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Reads a tile file from a stream without holding its text or a tree of boxed numbers.
///
/// A tile of a million quads is about 270 MB of JSON and twenty-five million numbers, which [Json]
/// would hold as as many `Long` objects. Here the arrays of `quads` go straight into `int[]`, each
/// number checked against its range in the schema as it is read, and every other member is cut out
/// as text and read by [Json], then held to the schema with the arrays left empty. An array never
/// grows past what `count` says, or past the contract's limit when `count` has not been read, so a
/// file that lies about its size costs what the lie says and no more.
final class TileReader {
  /// Matches the schema's `count` maximum.
  static final int MAX_QUADS = 1_048_576;

  /// The largest member other than the quad arrays: the textures of a tile, a few kilobytes.
  private static final int MAX_MEMBER_BYTES = 16 * 1024 * 1024;

  private static final int MAX_NESTING = 128;
  private static final int MAX_DIGITS = 18;
  private static final Set<String> ARRAYS =
      Set.of("marks", "shades", "textures", "tints", "translucent", "vertices");

  // The ranges of the schema's `quads` items, which a test holds to the vendored schema.
  static final long[] MARKS = {0, 5};
  static final long[] SHADES = {0, 1};
  static final long[] TEXTURES = {-1, Integer.MAX_VALUE};
  static final long[] TINTS = {-1, 16777215};
  static final long[] TRANSLUCENT = {0, 1};
  static final long[] VERTICES = {Integer.MIN_VALUE, Integer.MAX_VALUE};

  /// The quad arrays as read. `translucent` is null when the tile has no such member, which is a
  /// tile of `format` 2: the schema does not yet require it, and the tile holds no `format` to say
  /// which it is.
  record Quads(
      IntColumn marks,
      IntColumn shades,
      IntColumn textures,
      IntColumn tints,
      @Nullable IntColumn translucent,
      IntColumn vertices) {}

  /// A tile file's head, which satisfies the schema once the arrays are left out, and its arrays.
  record Parsed(Map<String, Object> head, Quads quads) {}

  private final InputStream in;
  private final byte[] buffer = new byte[1 << 16];
  private int at;
  private int end;
  private long consumed;

  TileReader(InputStream in) {
    this.in = in;
  }

  /// Reads the whole stream as one tile.
  ///
  /// @throws IllegalArgumentException if it is not a tile; the message says where
  /// @throws IOException if the stream fails
  Parsed parse() throws IOException {
    var head = new LinkedHashMap<String, Object>();
    var skeleton = new LinkedHashMap<String, Object>();
    Quads quads = null;
    skipSpace();
    expect('{');
    skipSpace();
    if (peek() == '}') {
      next();
    } else {
      while (true) {
        skipSpace();
        String key = string();
        skipSpace();
        expect(':');
        skipSpace();
        if (head.containsKey(key) || (key.equals("quads") && quads != null))
          throw error("each key once");
        if (key.equals("quads")) {
          quads = quads(head, skeleton);
        } else {
          head.put(key, Json.parse(strict(capture())));
        }
        skipSpace();
        int c = next();
        if (c == '}') break;
        if (c != ',') throw error("',' or '}'");
      }
    }
    skipSpace();
    if (peek() != -1) throw error("the end of the file");
    var checked = new LinkedHashMap<>(head);
    if (quads != null) checked.put("quads", skeleton);
    SceneTile.SCHEMA.validate(checked);
    // The schema requires the member, so the arrays were read.
    return new Parsed(head, Objects.requireNonNull(quads));
  }

  private Quads quads(Map<String, Object> head, Map<String, Object> skeleton) throws IOException {
    long declared = head.get("count") instanceof Long n ? n : MAX_QUADS;
    int count = (int) Math.max(0, Math.min(declared, MAX_QUADS));
    var arrays = new LinkedHashMap<String, IntColumn>();
    expect('{');
    skipSpace();
    if (peek() == '}') {
      next();
    } else {
      while (true) {
        skipSpace();
        String key = string();
        skipSpace();
        expect(':');
        skipSpace();
        if (arrays.containsKey(key)) throw error("each key once");
        if (ARRAYS.contains(key)) {
          long limit = key.equals("vertices") ? (long) SceneTile.VERTEX_NUMBERS * count : count;
          arrays.put(key, ints(key, limit));
        } else {
          // The schema forbids the member and names it when the head is checked.
          capture();
          arrays.put(key, IntColumn.EMPTY);
        }
        skipSpace();
        int c = next();
        if (c == '}') break;
        if (c != ',') throw error("',' or '}'");
      }
    }
    for (var key : arrays.keySet()) skeleton.put(key, new ArrayList<>());
    // A member that is missing makes the schema fail on the skeleton before this is used.
    return new Quads(
        arrays.getOrDefault("marks", IntColumn.EMPTY),
        arrays.getOrDefault("shades", IntColumn.EMPTY),
        arrays.getOrDefault("textures", IntColumn.EMPTY),
        arrays.getOrDefault("tints", IntColumn.EMPTY),
        arrays.get("translucent"),
        arrays.getOrDefault("vertices", IntColumn.EMPTY));
  }

  private IntColumn ints(String member, long limit) throws IOException {
    long[] range =
        switch (member) {
          case "marks" -> MARKS;
          case "shades" -> SHADES;
          case "textures" -> TEXTURES;
          case "tints" -> TINTS;
          case "translucent" -> TRANSLUCENT;
          default -> VERTICES;
        };
    expect('[');
    skipSpace();
    if (peek() == ']') {
      next();
      return IntColumn.EMPTY;
    }
    var values = new IntColumn((int) limit);
    while (true) {
      skipSpace();
      long value = integer();
      if (value < range[0] || value > range[1])
        throw error("a " + member + " number from " + range[0] + " to " + range[1]);
      if (!values.hasRoom()) throw error("no more " + member + " numbers than the count allows");
      values.add((int) value);
      skipSpace();
      int c = next();
      if (c == ']') break;
      if (c != ',') throw error("',' or ']'");
    }
    return values;
  }

  /// One integer in the JSON grammar: no fraction, no exponent, no leading zero.
  private long integer() throws IOException {
    boolean negative = false;
    int c = peek();
    if (c == '-') {
      negative = true;
      next();
      c = peek();
    }
    if (c < '0' || c > '9') throw error("an integer");
    long value = 0;
    if (c == '0') {
      next();
    } else {
      int digits = 0;
      while ((c = peek()) >= '0' && c <= '9') {
        if (++digits > MAX_DIGITS) throw error("an integer of at most " + MAX_DIGITS + " digits");
        value = value * 10 + (next() - '0');
      }
    }
    c = peek();
    if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E') throw error("an integer");
    return negative ? -value : value;
  }

  /// A member name, which the schema's members all write without an escape.
  private String string() throws IOException {
    var raw = new ByteArrayOutputStream();
    captureString(raw);
    // The text is a string literal, so it reads as one.
    return (String) Objects.requireNonNull(Json.parse(strict(raw.toByteArray())));
  }

  /// The bytes of the next value, to be read by [Json].
  private byte[] capture() throws IOException {
    var out = new ByteArrayOutputStream();
    int c = peek();
    if (c == '"') {
      captureString(out);
    } else if (c == '{' || c == '[') {
      captureContainer(out);
    } else {
      while ((c = peek()) >= 0 && ",}] \t\r\n".indexOf(c) < 0) {
        if (out.size() >= MAX_MEMBER_BYTES) throw error("a short value");
        out.write(next());
      }
    }
    return out.toByteArray();
  }

  private void captureContainer(ByteArrayOutputStream out) throws IOException {
    // The depth only delimits this value. Json checks that the brackets match.
    int depth = 0;
    do {
      int b = captureByte(out, CaptureScope.MEMBER);
      if (b == '"') {
        captureQuotedContent(out, CaptureScope.MEMBER);
      } else if (b == '{' || b == '[') {
        if (++depth > MAX_NESTING) throw error("at most " + MAX_NESTING + " nested containers");
      } else if (b == '}' || b == ']') {
        depth--;
      }
    } while (depth > 0);
  }

  private void captureString(ByteArrayOutputStream out) throws IOException {
    if (peek() != '"') throw error("'\"'");
    out.write(next());
    captureQuotedContent(out, CaptureScope.STRING);
  }

  private void captureQuotedContent(ByteArrayOutputStream out, CaptureScope scope)
      throws IOException {
    boolean escaped = false;
    while (true) {
      int b = captureByte(out, scope);
      if (escaped) escaped = false;
      else if (b == '\\') escaped = true;
      else if (b == '"') return;
    }
  }

  private int captureByte(ByteArrayOutputStream out, CaptureScope scope) throws IOException {
    int b = next();
    if (b < 0) throw error(scope.end);
    if (out.size() >= MAX_MEMBER_BYTES) throw error(scope.limit);
    out.write(b);
    return b;
  }

  /// The same quote scanner may be reading a standalone string or part of a larger member.
  private enum CaptureScope {
    STRING("a closing quote", "a string"),
    MEMBER("the end of a value", "a member");

    final String end;
    final String limit;

    CaptureScope(String end, String kind) {
      this.end = end;
      limit = kind + " of at most " + MAX_MEMBER_BYTES + " bytes";
    }
  }

  private static String strict(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException e) {
      throw new IllegalArgumentException("Not UTF-8");
    }
  }

  private int peek() throws IOException {
    if (at == end && !fill()) return -1;
    return buffer[at] & 0xff;
  }

  private int next() throws IOException {
    int c = peek();
    if (c >= 0) at++;
    return c;
  }

  private boolean fill() throws IOException {
    consumed += end;
    at = 0;
    end = 0;
    int n = in.read(buffer, 0, buffer.length);
    while (n == 0) n = in.read(buffer, 0, buffer.length);
    if (n < 0) return false;
    end = n;
    return true;
  }

  private void skipSpace() throws IOException {
    int c;
    while ((c = peek()) == ' ' || c == '\t' || c == '\r' || c == '\n') at++;
  }

  private void expect(char c) throws IOException {
    if (peek() != c) throw error("'" + c + "'");
    at++;
  }

  private IllegalArgumentException error(String wanted) {
    return new IllegalArgumentException("JSON: expected " + wanted + " at byte " + (consumed + at));
  }
}
