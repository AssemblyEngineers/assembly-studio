package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Shared resource limits for inspection, not Engine validity rules.
final class ArtifactJson {
  private static final int MAX_BYTES = 1_048_576;
  private static final int MAX_DEPTH = 32;

  static final class LimitException extends IOException {
    LimitException(String message) {
      super(message);
    }
  }

  private ArtifactJson() {}

  static String read(Path path) throws IOException {
    try (var input = WorldFiles.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      return read(input);
    }
  }

  static String read(InputStream input) throws IOException {
    return decode(input.readNBytes(MAX_BYTES + 1));
  }

  /// As [#read(Path)], for a file that has a limit of its own.
  static String read(Path path, int limit) throws IOException {
    try (var input = WorldFiles.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      return read(input, limit);
    }
  }

  static String read(InputStream input, int limit) throws IOException {
    return decode(input.readNBytes(limit + 1), limit);
  }

  static String decode(byte[] bytes) throws IOException {
    return decode(bytes, MAX_BYTES);
  }

  /// As [#decode(byte[])], for a file that has a limit of its own.
  static String decode(byte[] bytes, int limit) throws IOException {
    if (bytes.length > limit) throw new LimitException("File exceeds the read size limit");
    String text =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString();
    if (tooDeep(text)) throw new LimitException("File exceeds the nesting limit");
    return text;
  }

  // Artifact fingerprints identify exact bytes, so accepting a repaired value would hide
  // corruption.
  static @Nullable Object parse(String text) {
    Object value = Json.parse(text);
    CanonicalJson.requireCanonical(text, value);
    return value;
  }

  static boolean hasNull(@Nullable Object value) {
    if (value == null) return true;
    if (value instanceof Map<?, ?> map)
      return map.values().stream().anyMatch(ArtifactJson::hasNull);
    if (value instanceof List<?> list) return list.stream().anyMatch(ArtifactJson::hasNull);
    return false;
  }

  private static boolean tooDeep(String text) {
    int depth = 0;
    boolean string = false;
    boolean escape = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (string) {
        if (escape) escape = false;
        else if (c == '\\') escape = true;
        else if (c == '"') string = false;
      } else if (c == '"') string = true;
      else if (c == '{' || c == '[') {
        if (++depth > MAX_DEPTH) return true;
      } else if (c == '}' || c == ']') depth--;
    }
    return false;
  }
}
