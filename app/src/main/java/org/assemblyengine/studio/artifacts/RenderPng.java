package org.assemblyengine.studio.artifacts;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/// Checks the render contract before exposing its pixels to the interface.
final class RenderPng {
  private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
  private static final int WIDTH = 1600;
  private static final int HEIGHT = 900;
  private static final int ROW = WIDTH * 3 + 1;

  static final class Invalid extends Exception {
    final boolean unsupported;

    Invalid(String message, boolean unsupported) {
      super(message);
      this.unsupported = unsupported;
    }
  }

  static BufferedImage decode(byte[] bytes, String expectedHash) throws Invalid {
    if (bytes.length < 33 || !Arrays.equals(SIGNATURE, Arrays.copyOf(bytes, 8)))
      throw invalid("Invalid PNG signature");
    boolean sha256 = expectedHash != null && expectedHash.startsWith("sha256:");
    if (sha256) {
      if (!expectedHash.matches("sha256:[0-9a-f]{64}")) throw invalid("Invalid render SHA-256");
      try {
        String actual =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!actual.equals(expectedHash.substring(7)))
          throw invalid("Render SHA-256 does not match image");
      } catch (NoSuchAlgorithmException e) {
        throw new AssertionError(e);
      }
    } else if (expectedHash == null || !expectedHash.matches("[0-9a-f]{16}")) {
      throw invalid("Invalid render difference hash");
    }
    var input = ByteBuffer.wrap(bytes);
    int pos = 8;
    int state = 0;
    int previousLength = 0;
    var compressed = new ByteArrayOutputStream();
    while (pos < bytes.length) {
      if (bytes.length - pos < 12) throw invalid("Truncated PNG chunk");
      int length = input.getInt(pos);
      if (length < 0 || length > bytes.length - pos - 12) throw invalid("Invalid PNG chunk length");
      int type = input.getInt(pos + 4);
      var crc = new CRC32();
      crc.update(bytes, pos + 4, length + 4);
      if ((int) crc.getValue() != input.getInt(pos + 8 + length)) throw invalid("Invalid PNG CRC");
      if (type == 0x49484452 && state == 0) {
        if (length != 13) throw invalid("Invalid PNG header length");
        if (input.getInt(pos + 8) != WIDTH
            || input.getInt(pos + 12) != HEIGHT
            || bytes[pos + 16] != 8
            || bytes[pos + 17] != 2)
          throw new Invalid("Render image is not 1600 by 900 RGB8 PNG", true);
        if (bytes[pos + 18] != 0 || bytes[pos + 19] != 0 || bytes[pos + 20] != 0)
          throw invalid("Invalid PNG methods");
        state = 1;
      } else if (type == 0x49444154 && (state == 1 || state == 2)) {
        if (length < 1 || length > 65536 || (state == 2 && previousLength != 65536))
          throw invalid("Invalid PNG data chunk length");
        compressed.write(bytes, pos + 8, length);
        previousLength = length;
        state = 2;
      } else if (type == 0x49454e44 && state == 2 && length == 0) {
        state = 3;
      } else {
        throw invalid("Invalid PNG chunk order or type");
      }
      pos += length + 12;
      if (state == 3 && pos != bytes.length) throw invalid("Trailing PNG data");
    }
    if (state != 3) throw invalid("Incomplete PNG");
    byte[] data = compressed.toByteArray();
    if (data.length < 2 || (data[0] & 255) != 0x78 || (data[1] & 255) != 0xda)
      throw invalid("Invalid zlib header");
    byte[] rows = new byte[ROW * HEIGHT];
    var inflater = new Inflater();
    try {
      inflater.setInput(data);
      int offset = 0;
      while (offset < rows.length && !inflater.finished()) {
        int n = inflater.inflate(rows, offset, rows.length - offset);
        if (n == 0) throw invalid("Incomplete zlib stream");
        offset += n;
      }
      // Finish consuming the checksum without allowing another decompressed byte.
      byte[] extra = new byte[1];
      if (offset != rows.length
          || inflater.inflate(extra) != 0
          || !inflater.finished()
          || inflater.getRemaining() != 0)
        throw invalid("Invalid decompressed image length or trailing data");
    } catch (DataFormatException e) {
      throw invalid("Invalid zlib stream");
    } finally {
      inflater.end();
    }
    long[][] sums = sha256 ? null : new long[8][9];
    int[][] counts = sha256 ? null : new int[8][9];
    var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < HEIGHT; y++) {
      int p = y * ROW;
      if (rows[p++] != 0) throw invalid("Invalid PNG row filter");
      for (int x = 0; x < WIDTH; x++) {
        int red = rows[p++] & 255, green = rows[p++] & 255, blue = rows[p++] & 255;
        image.setRGB(x, y, (red << 16) | (green << 8) | blue);
        if (!sha256) {
          int r = 8 * y / HEIGHT, c = 9 * x / WIDTH;
          sums[r][c] += 299L * red + 587L * green + 114L * blue;
          counts[r][c]++;
        }
      }
    }
    if (sha256) return image;
    long hash = 0;
    for (int r = 0; r < 8; r++) {
      for (int c = 0; c < 8; c++) {
        hash <<= 1;
        if (sums[r][c] * counts[r][c + 1] > sums[r][c + 1] * counts[r][c]) hash |= 1;
      }
    }
    if (!String.format("%016x", hash).equals(expectedHash))
      throw invalid("Render difference hash does not match image");
    return image;
  }

  private static Invalid invalid(String message) {
    return new Invalid(message, false);
  }

  private RenderPng() {}
}
