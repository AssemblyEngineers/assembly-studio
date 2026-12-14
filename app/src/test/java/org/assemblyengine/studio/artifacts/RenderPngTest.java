package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;

class RenderPngTest {
  @Test
  void checksIndependentHashVectorsAndCorruption() throws Exception {
    var image = new BufferedImage(1600, 900, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < 900; y++) {
      for (int x = 0; x < 1600; x++) {
        int value = 255 - (9 * x / 1600) * 20;
        image.setRGB(x, y, value * 0x010101);
      }
    }
    byte[] png = encode(image);
    assertEquals(
        image.getRGB(100, 100), RenderPng.decode(png, "ffffffffffffffff").getRGB(100, 100));
    assertThrows(RenderPng.Invalid.class, () -> RenderPng.decode(png, "0000000000000000"));
    png[29] ^= 1;
    assertThrows(RenderPng.Invalid.class, () -> RenderPng.decode(png, "ffffffffffffffff"));
  }

  @Test
  void checksPinnedContractFixtures() throws Exception {
    RenderPng.decode(fixture("valid-two-idat.png"), "55aa55aa33cc33cc");
    for (String name :
        new String[] {
          "invalid-extra-chunk.png",
          "invalid-ihdr-dimensions.png",
          "invalid-idat-chunk-size.png",
          "invalid-zlib-header.png",
          "invalid-row-filter.png"
        }) {
      byte[] png = fixture(name);
      var failure =
          assertThrows(
              RenderPng.Invalid.class, () -> RenderPng.decode(png, "55aa55aa33cc33cc"), name);
      String expected =
          switch (name) {
            case "invalid-extra-chunk.png" -> "Invalid PNG chunk order or type";
            case "invalid-ihdr-dimensions.png" -> "Render image is not 1600 by 900 RGB8 PNG";
            case "invalid-idat-chunk-size.png" -> "Invalid PNG data chunk length";
            case "invalid-zlib-header.png" -> "Invalid zlib header";
            case "invalid-row-filter.png" -> "Invalid PNG row filter";
            default -> throw new AssertionError(name);
          };
      assertEquals(expected, failure.getMessage(), name);
    }
    for (String name :
        new String[] {"three-bits", "four-bits", "five-bits", "same-hash-other-bytes"}) {
      String other =
          switch (name) {
            case "three-bits" -> "da3c96e0f00f33cd";
            case "four-bits" -> "da3c96e0f00e33cd";
            case "five-bits" -> "da3c96e0f00e32cd";
            default -> "5a3c96e1f00f33cc";
          };
      RenderPng.decode(fixture("comparison-" + name + "-a.png"), "5a3c96e1f00f33cc");
      RenderPng.decode(fixture("comparison-" + name + "-b.png"), other);
    }
  }

  @Test
  void sha256DoesNotBypassTheStrictPngEncodingContract() throws Exception {
    byte[] valid = fixture("valid-two-idat.png");
    RenderPng.decode(valid, sha256(valid));
    assertThrows(
        RenderPng.Invalid.class, () -> RenderPng.decode(valid, "sha256:" + "0".repeat(64)));
    for (String name :
        new String[] {
          "invalid-extra-chunk.png",
          "invalid-ihdr-dimensions.png",
          "invalid-idat-chunk-size.png",
          "invalid-zlib-header.png",
          "invalid-row-filter.png"
        }) {
      byte[] invalid = fixture(name);
      assertThrows(RenderPng.Invalid.class, () -> RenderPng.decode(invalid, sha256(invalid)), name);
    }
  }

  private static String sha256(byte[] bytes) throws Exception {
    return "sha256:"
        + java.util.HexFormat.of()
            .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  @Test
  void rejectsTruncationTrailingDataAndCorruptAdler() throws Exception {
    byte[] png = fixture("valid-two-idat.png");
    assertInvalid(java.util.Arrays.copyOf(png, 7));
    assertInvalid(java.util.Arrays.copyOf(png, 25));
    assertInvalid(java.util.Arrays.copyOf(png, png.length - 1));
    byte[] trailingPng = java.util.Arrays.copyOf(png, png.length + 1);
    assertInvalid(trailingPng);

    byte[] compressed = idatData(png);
    byte[] truncated = java.util.Arrays.copyOf(compressed, compressed.length - 1);
    assertInvalid(pngWithData(truncated, 65536));
    byte[] badAdler = compressed.clone();
    badAdler[badAdler.length - 1] ^= 1;
    assertInvalid(pngWithData(badAdler, 65536));
    byte[] trailingZlib = java.util.Arrays.copyOf(compressed, compressed.length + 1);
    assertInvalid(pngWithData(trailingZlib, 65536));
  }

  @Test
  void rejectsExcessInflationAndInvalidDataChunkLengths() throws Exception {
    byte[] rows = new byte[900 * 4801 + 1];
    var deflater = new Deflater(9);
    deflater.setInput(rows);
    deflater.finish();
    var data = new ByteArrayOutputStream();
    byte[] buffer = new byte[65536];
    while (!deflater.finished()) data.write(buffer, 0, deflater.deflate(buffer));
    deflater.end();
    assertInvalid(pngWithData(data.toByteArray(), 65536));

    byte[] compressed = idatData(fixture("valid-two-idat.png"));
    assertInvalid(pngWithData(compressed, 1));
    assertInvalid(pngWithData(compressed, 65537));
    var empty = new ByteArrayOutputStream();
    var out = new DataOutputStream(empty);
    writeHeader(out);
    chunk(out, "IDAT", new byte[0]);
    chunk(out, "IDAT", compressed);
    chunk(out, "IEND", new byte[0]);
    assertInvalid(empty.toByteArray());
  }

  private static void assertInvalid(byte[] bytes) {
    assertThrows(RenderPng.Invalid.class, () -> RenderPng.decode(bytes, "55aa55aa33cc33cc"));
  }

  private static byte[] idatData(byte[] png) throws Exception {
    var input = java.nio.ByteBuffer.wrap(png);
    var data = new ByteArrayOutputStream();
    for (int p = 8; p < png.length; ) {
      int length = input.getInt(p);
      if (input.getInt(p + 4) == 0x49444154) data.write(png, p + 8, length);
      p += length + 12;
    }
    return data.toByteArray();
  }

  private static byte[] pngWithData(byte[] data, int chunkSize) throws Exception {
    var output = new ByteArrayOutputStream();
    var out = new DataOutputStream(output);
    writeHeader(out);
    for (int i = 0; i < data.length; i += chunkSize)
      chunk(
          out, "IDAT", java.util.Arrays.copyOfRange(data, i, Math.min(i + chunkSize, data.length)));
    chunk(out, "IEND", new byte[0]);
    return output.toByteArray();
  }

  private static void writeHeader(DataOutputStream out) throws Exception {
    out.write(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});
    var header = new ByteArrayOutputStream();
    var h = new DataOutputStream(header);
    h.writeInt(1600);
    h.writeInt(900);
    h.write(new byte[] {8, 2, 0, 0, 0});
    chunk(out, "IHDR", header.toByteArray());
  }

  private static byte[] fixture(String name) throws Exception {
    try (var input = RenderPngTest.class.getResourceAsStream("/contracts/render-png/" + name)) {
      return java.util.Objects.requireNonNull(input).readAllBytes();
    }
  }

  static byte[] encode(BufferedImage image) throws Exception {
    var rows = new ByteArrayOutputStream();
    for (int y = 0; y < 900; y++) {
      rows.write(0);
      for (int x = 0; x < 1600; x++) {
        int rgb = image.getRGB(x, y);
        rows.write(rgb >> 16 & 255);
        rows.write(rgb >> 8 & 255);
        rows.write(rgb & 255);
      }
    }
    var deflater = new Deflater(9);
    deflater.setInput(rows.toByteArray());
    deflater.finish();
    var compressed = new ByteArrayOutputStream();
    byte[] buffer = new byte[65536];
    while (!deflater.finished()) compressed.write(buffer, 0, deflater.deflate(buffer));
    deflater.end();
    var output = new ByteArrayOutputStream();
    var out = new DataOutputStream(output);
    out.write(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});
    var header = new ByteArrayOutputStream();
    var h = new DataOutputStream(header);
    h.writeInt(1600);
    h.writeInt(900);
    h.write(new byte[] {8, 2, 0, 0, 0});
    chunk(out, "IHDR", header.toByteArray());
    byte[] data = compressed.toByteArray();
    for (int i = 0; i < data.length; i += 65536)
      chunk(out, "IDAT", java.util.Arrays.copyOfRange(data, i, Math.min(i + 65536, data.length)));
    chunk(out, "IEND", new byte[0]);
    return output.toByteArray();
  }

  private static void chunk(DataOutputStream out, String type, byte[] data) throws Exception {
    byte[] name = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    var crc = new CRC32();
    crc.update(name);
    crc.update(data);
    out.writeInt(data.length);
    out.write(name);
    out.write(data);
    out.writeInt((int) crc.getValue());
  }
}
