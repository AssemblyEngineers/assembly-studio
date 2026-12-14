package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The streaming reader of tile files, which has no byte cap that a legal tile can exceed.
class TileReaderTest {
  private static final String HEX = "c".repeat(64);
  private static final String PATH = ".ae/scene/tiles/" + HEX + ".json";
  @TempDir Path temp;

  private static final String ASSETS = "sha256:" + "5".repeat(64);

  /// Writes a tile of `quads` flat quads, as the engine's canonical JSON has it.
  private void writeTile(int quads, int declared) throws IOException {
    Path file = temp.resolve(PATH);
    Files.createDirectories(file.getParent());
    try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      out.write("{\"assets\":\"" + ASSETS + "\",\"count\":" + declared);
      out.write(",\"detail\":0,\"layer\":\"world\",\"quads\":{\"marks\":[");
      repeat(out, quads, "0");
      out.write("],\"shades\":[");
      repeat(out, quads, "1");
      out.write("],\"textures\":[");
      repeat(out, quads, "0");
      out.write("],\"tints\":[");
      repeat(out, quads, "-1");
      out.write("],\"translucent\":[");
      repeat(out, quads, "0");
      out.write("],\"vertices\":[");
      repeat(
          out,
          quads,
          "1024,2048,3072,1024,512,1024,2048,3072,1024,512,1024,2048,3072,1024,512,1024,2048,3072,1024,512");
      out.write(
          "]},\"textures\":[\"minecraft:block/stone\"],\"tx\":0,\"tz\":0,\"unit\":64,\"unknown\":0}");
    }
  }

  private static void repeat(BufferedWriter out, int times, String text) throws IOException {
    for (int i = 0; i < times; i++) {
      if (i > 0) out.write(',');
      out.write(text);
    }
  }

  @Test
  void aLegalTileLargerThanTheOldThirtyTwoMebibyteBoundIsRead() throws Exception {
    // 400,000 quads is a legal tile and, at this width, more than 32 MiB of text.
    writeTile(400_000, 400_000);
    assertTrue(Files.size(temp.resolve(PATH)) > 32L * 1024 * 1024);

    var tile = SceneTile.read(temp, PATH);

    assertEquals(400_000, tile.quads().count());
    assertEquals(1024, tile.quads().vertex(399_999, 0));
    assertEquals(512, tile.quads().vertex(399_999, 19));
    assertEquals(0, tile.quads().texture(200_000));
  }

  @Test
  void aCountPastTheContractsLimitIsRefused() throws Exception {
    writeTile(3, TileReader.MAX_QUADS + 1);
    assertThrows(MalformedReply.class, () -> SceneTile.read(temp, PATH));
  }

  @Test
  void anArrayLongerThanCountIsStoppedBeforeItIsHeld() throws Exception {
    writeTile(40_000, 3);
    var failure = assertThrows(MalformedReply.class, () -> SceneTile.read(temp, PATH));
    assertTrue(failure.getMessage().contains("count allows"), failure.getMessage());
  }

  @Test
  void anArrayShorterThanCountIsRefused() throws Exception {
    writeTile(3, 4);
    assertThrows(MalformedReply.class, () -> SceneTile.read(temp, PATH));
  }

  @Test
  void aNumberOutsideTheSchemasRangeIsRefusedWhereItIsRead() throws Exception {
    writeTile(2, 2);
    var file = temp.resolve(PATH);
    var good = Files.readString(file);
    for (var bad :
        List.of(
            good.replace("\"marks\":[0,0]", "\"marks\":[0,6]"),
            good.replace("\"shades\":[1,1]", "\"shades\":[1,2]"),
            good.replace("\"tints\":[-1,-1]", "\"tints\":[-1,16777216]"),
            good.replace("\"textures\":[0,0],\"tints\"", "\"textures\":[0,-2],\"tints\""),
            good.replace("\"marks\":[0,0]", "\"marks\":[0,1.0]"),
            good.replace("\"marks\":[0,0]", "\"marks\":[0,01]"),
            good.replace("\"marks\":[0,0]", "\"marks\":[0,1e0]"))) {
      Files.writeString(file, bad);
      assertThrows(MalformedReply.class, () -> SceneTile.read(temp, PATH), bad.substring(0, 160));
    }
    Files.writeString(file, good);
    assertEquals(2, SceneTile.read(temp, PATH).quads().count());
  }

  @Test
  void theTranslucentMemberIsReadAndItsAbsenceIsATileOfFormatTwoThatTheSchemaRefuses()
      throws Exception {
    writeTile(2, 2);
    var file = temp.resolve(PATH);
    var good = Files.readString(file);
    var current = SceneTile.read(temp, PATH);
    assertTrue(current.quads().hasTranslucent());
    assertEquals(0, current.quads().translucent(1));

    Files.writeString(file, good.replace("\"translucent\":[0,0],", ""));
    assertThrows(MalformedReply.class, () -> SceneTile.read(temp, PATH));

    var withMember = good.replace("\"translucent\":[0,0]", "\"translucent\":[0,1]");
    Files.writeString(file, withMember);
    var tile = SceneTile.read(temp, PATH);
    assertTrue(tile.quads().hasTranslucent());
    assertEquals(0, tile.quads().translucent(0));
    assertEquals(1, tile.quads().translucent(1));
  }

  @Test
  void aTranslucentMemberOfTheWrongLengthOrRangeIsRefused() throws Exception {
    writeTile(2, 2);
    var file = temp.resolve(PATH);
    var good = Files.readString(file);
    for (var bad :
        List.of(
            good.replace("\"translucent\":[0,0]", "\"translucent\":[0]"),
            good.replace("\"translucent\":[0,0]", "\"translucent\":[]"),
            good.replace("\"translucent\":[0,0]", "\"translucent\":[0,0,1]"),
            good.replace("\"translucent\":[0,0]", "\"translucent\":[0,2]"),
            good.replace("\"translucent\":[0,0]", "\"translucent\":[0,-1]"))) {
      Files.writeString(file, bad);
      assertThrows(MalformedReply.class, () -> SceneTile.read(temp, PATH), bad.substring(0, 200));
    }
  }

  @Test
  void aTileWithMembersOutOfOrderOrWithSpacesIsStillRead() throws Exception {
    writeTile(2, 2);
    var file = temp.resolve(PATH);
    var good = Files.readString(file);
    Files.writeString(
        file,
        good.replace("{\"assets\"", "{ \"unit\" : 64 , \"assets\"").replace(",\"unit\":64", ""));
    assertEquals(2, SceneTile.read(temp, PATH).quads().count());
  }

  @Test
  void aRepeatedMemberAnUnknownMemberAndTextAfterTheTileAreRefused() throws Exception {
    writeTile(1, 1);
    var file = temp.resolve(PATH);
    var good = Files.readString(file);
    for (var bad :
        List.of(
            good.replace("\"detail\":0", "\"detail\":0,\"detail\":0"),
            good.replace("\"unit\":64", "\"unit\":64,\"extra\":1"),
            good.replace("\"marks\":[0]", "\"marks\":[0],\"marks\":[0]"),
            good.replace("\"marks\":[0]", "\"marks\":[0],\"extra\":[0]"),
            good + " 1",
            good.substring(0, good.length() - 1))) {
      Files.writeString(file, bad);
      assertThrows(MalformedReply.class, () -> SceneTile.read(temp, PATH));
    }
  }

  @Test
  void theRangesTheReaderChecksAreTheOnesTheVendoredSchemaStates() throws Exception {
    Map<String, Object> schema;
    try (InputStream in =
        TileReaderTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/serve/schemas/scene-tile.schema.json")) {
      schema = Json.object(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
    }
    var quads =
        Json.object(
            Json.object(Json.object(schema.get("properties")).get("quads")).get("properties"));
    assertRange(TileReader.MARKS, quads, "marks");
    assertRange(TileReader.SHADES, quads, "shades");
    assertRange(TileReader.TEXTURES, quads, "textures");
    assertRange(TileReader.TINTS, quads, "tints");
    assertRange(TileReader.TRANSLUCENT, quads, "translucent");
    assertRange(TileReader.VERTICES, quads, "vertices");
    var count = Json.object(Json.object(schema.get("properties")).get("count"));
    assertEquals((long) TileReader.MAX_QUADS, count.get("maximum"));
  }

  private static void assertRange(long[] range, Map<String, Object> quads, String member) {
    var items = Json.object(Json.object(quads.get(member)).get("items"));
    long min = Integer.MIN_VALUE;
    long max = Integer.MAX_VALUE;
    if (items.get("enum") instanceof List<?> values) {
      min = values.stream().mapToLong(v -> (Long) v).min().orElseThrow();
      max = values.stream().mapToLong(v -> (Long) v).max().orElseThrow();
    }
    if (items.get("minimum") instanceof Long m) min = m;
    if (items.get("maximum") instanceof Long m) max = m;
    assertEquals(min, range[0], member);
    assertEquals(max, range[1], member);
  }
}
