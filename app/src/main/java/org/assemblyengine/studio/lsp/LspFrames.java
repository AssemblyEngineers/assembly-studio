package org.assemblyengine.studio.lsp;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// Bounded LSP framing and JSON serialization for stdio.
final class LspFrames {
  static final int MAX_BODY = 8 * 1024 * 1024;
  private static final int MAX_HEADER = 8192;

  private LspFrames() {}

  static Map<String, Object> read(InputStream in) throws IOException {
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
    byte[] body = in.readNBytes(length);
    if (body.length != length) throw new EOFException();
    return Json.object(
        Json.parse(
            StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body)).toString()));
  }
}
