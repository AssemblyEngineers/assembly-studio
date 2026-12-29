package org.assemblyengine.studio.lsp;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Bounded LSP framing and JSON serialization for stdio.
final class LspFrames {
  /// The most bytes of body a frame holds either way. It is the Engine's own bound on a message:
  /// `ae serve` answers `Response too large` rather than send a longer reply (`R-LSP-190`), and
  /// queues no more than this of what it is sent (`R-SERVE-18`).
  static final int MAX_BODY = 64 * 1024 * 1024;

  private static final int MAX_HEADER = 8192;

  private LspFrames() {}

  static Map<String, @Nullable Object> read(InputStream in) throws IOException {
    int length = -1;
    int count = 0;
    String line;
    do {
      var bytes = new ByteArrayOutputStream();
      int c;
      while ((c = in.read()) != -1 && c != '\n') {
        if (++count > MAX_HEADER) throw new IOException("Header too large");
        bytes.write(c);
      }
      if (c == -1) throw new EOFException();
      line = bytes.toString(StandardCharsets.US_ASCII).strip();
      if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
        if (length != -1) throw new IOException("Duplicate length");
        try {
          length = Integer.parseInt(line.substring(15).strip());
        } catch (NumberFormatException e) {
          throw new IOException("Invalid length", e);
        }
      }
    } while (!line.isEmpty());
    if (length < 0 || length > MAX_BODY) throw new IOException("Invalid length");
    return Json.object(Objects.requireNonNull(Json.parse(text(in, length)), "Empty message"));
  }

  /// The body as text. The bytes are taken as they arrive, so a length that is claimed and never
  /// sent allocates nothing, and they are let go on return, so they are not held beside the parsed
  /// reply.
  private static String text(InputStream in, int length) throws IOException {
    byte[] body = in.readNBytes(length);
    if (body.length != length) throw new EOFException();
    return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body)).toString();
  }
}
