package org.assemblyengine.studio.artifacts;

import java.awt.image.BufferedImage;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/// Checks the render contract before exposing its pixels to the interface.
final class RenderPng {
  static final int WIDTH = 1600;
  static final int HEIGHT = 900;
  private static final int ROW_BYTES = WIDTH * 3 + 1;

  static final class Invalid extends Exception {
    final boolean unsupported;

    Invalid(String message, boolean unsupported) {
      super(message);
      this.unsupported = unsupported;
    }

    static Invalid malformed(String message) {
      return new Invalid(message, false);
    }
  }

  static BufferedImage decode(byte[] bytes, String expectedHash) throws Invalid {
    RenderPngChunks.checkSignature(bytes);
    boolean exactHash = expectedHash != null && expectedHash.startsWith("sha256:");
    if (exactHash) checkByteHash(bytes, expectedHash);
    else if (expectedHash == null || !expectedHash.matches("[0-9a-f]{16}"))
      throw Invalid.malformed("Invalid render difference hash");

    byte[] rows = inflateRows(RenderPngChunks.readImageData(bytes));
    BufferedImage image = readPixels(rows);
    if (!exactHash && !expectedHash.equals(differenceHash(rows)))
      throw Invalid.malformed("Render difference hash does not match image");
    return image;
  }

  private static void checkByteHash(byte[] bytes, String expectedHash) throws Invalid {
    if (!ArtifactSha256.isFingerprint(expectedHash))
      throw Invalid.malformed("Invalid render SHA-256");
    if (!expectedHash.equals(ArtifactSha256.fingerprint(bytes)))
      throw Invalid.malformed("Render SHA-256 does not match image");
  }

  private static byte[] inflateRows(byte[] data) throws Invalid {
    if (data.length < 2 || (data[0] & 255) != 0x78 || (data[1] & 255) != 0xda)
      throw Invalid.malformed("Invalid zlib header");
    byte[] rows = new byte[ROW_BYTES * HEIGHT];
    var inflater = new Inflater();
    try {
      inflater.setInput(data);
      int offset = 0;
      while (offset < rows.length && !inflater.finished()) {
        int n = inflater.inflate(rows, offset, rows.length - offset);
        if (n == 0) throw Invalid.malformed("Incomplete zlib stream");
        offset += n;
      }
      // Finish consuming the checksum without allowing another decompressed byte.
      byte[] extra = new byte[1];
      if (offset != rows.length
          || inflater.inflate(extra) != 0
          || !inflater.finished()
          || inflater.getRemaining() != 0)
        throw Invalid.malformed("Invalid decompressed image length or trailing data");
      return rows;
    } catch (DataFormatException e) {
      throw Invalid.malformed("Invalid zlib stream");
    } finally {
      inflater.end();
    }
  }

  private static BufferedImage readPixels(byte[] rows) throws Invalid {
    var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    int[] pixels = new int[WIDTH];
    for (int y = 0; y < HEIGHT; y++) {
      int offset = y * ROW_BYTES;
      if (rows[offset++] != 0) throw Invalid.malformed("Invalid PNG row filter");
      for (int x = 0; x < WIDTH; x++) {
        int red = rows[offset++] & 255;
        int green = rows[offset++] & 255;
        int blue = rows[offset++] & 255;
        pixels[x] = (red << 16) | (green << 8) | blue;
      }
      image.getRaster().setDataElements(0, y, WIDTH, 1, pixels);
    }
    return image;
  }

  private static String differenceHash(byte[] rows) {
    long[][] sums = new long[8][9];
    int[][] counts = new int[8][9];
    for (int y = 0; y < HEIGHT; y++) {
      int row = 8 * y / HEIGHT;
      int offset = y * ROW_BYTES + 1;
      for (int x = 0; x < WIDTH; x++) {
        int column = 9 * x / WIDTH;
        sums[row][column] +=
            299L * (rows[offset++] & 255)
                + 587L * (rows[offset++] & 255)
                + 114L * (rows[offset++] & 255);
        counts[row][column]++;
      }
    }
    // Bin sizes can differ. Compare the averages without rounding.
    long hash = 0;
    for (int r = 0; r < 8; r++) {
      for (int c = 0; c < 8; c++) {
        hash <<= 1;
        if (sums[r][c] * counts[r][c + 1] > sums[r][c + 1] * counts[r][c]) hash |= 1;
      }
    }
    return String.format("%016x", hash);
  }

  private RenderPng() {}
}
