package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class TileReaderCaptureTest {
  @Test
  void escapedQuotesAndBracketsInTextureNamesSurviveBufferBoundaries() throws IOException {
    String texture = "minecraft:block/]}\"{[\\雪";
    var tile =
        """
        {"assets":null,"count":0,"detail":0,"layer":"world",
         "quads":{"marks":[],"shades":[],"textures":[],"tints":[],"translucent":[],"vertices":[]},
         "textures":%s,"tx":-1,"tz":0,"unit":64,"unknown":0}
        """
            .formatted(Json.encode(List.of(texture)));
    var input =
        new ByteArrayInputStream(tile.getBytes(StandardCharsets.UTF_8)) {
          @Override
          public synchronized int read(byte[] bytes, int offset, int length) {
            return super.read(bytes, offset, Math.min(length, 1));
          }
        };

    var head = new TileReader(input).parse().head();
    assertEquals(List.of(texture), head.get("textures"));
    assertEquals(-1L, head.get("tx"));
  }

  @Test
  void aTruncatedStringRetainsTheDiagnosticOfItsCaptureScope() {
    assertTruncated("{\"layer\":\"world", "a closing quote");
    assertTruncated("{\"textures\":[\"world", "the end of a value");
  }

  private static void assertTruncated(String text, String expected) {
    var reader = new TileReader(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    assertEquals(
        "JSON: expected " + expected + " at byte " + text.length(),
        assertThrows(IllegalArgumentException.class, reader::parse).getMessage());
  }
}
