package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SceneClientTest {
  private static final String COMPILE = "0123456789abcdef".repeat(4);
  private static final String TILE =
      ".ae/scene/tiles/b427550bfcd0b3c0509d147bd023af44f7434766b8bd85a63de3e4c6528ac2cb.json";
  private final RecordedServe serve = StubChannel.recordings();
  private final SceneClient client = new SceneClient(serve);
  @TempDir Path temp;

  private static <T> T get(CompletableFuture<T> future) throws Exception {
    return future.get(5, TimeUnit.SECONDS);
  }

  private static Throwable failure(CompletableFuture<?> future) {
    return assertThrows(ExecutionException.class, () -> get(future)).getCause();
  }

  private static TilesRequest worldRequest() {
    return new TilesRequest(
        Optional.of("assets.zip"),
        Optional.empty(),
        0,
        List.of(SceneTile.Layer.WORLD),
        new Span(new Point(0, 0, 0), new Point(63, 15, 63)),
        Optional.empty(),
        "1730850");
  }

  @Test
  void tilesListEachTileWithItsPathAndQuadCount() throws Exception {
    var tiles = get(client.tiles(worldRequest()));

    assertTrue(tiles.assets().orElseThrow().startsWith("sha256:"));
    assertTrue(tiles.compile().isEmpty());
    assertFalse(tiles.stale());
    assertEquals(Map.of(), tiles.versions());
    assertEquals(1, tiles.tiles().size());
    var tile = tiles.tiles().get(0);
    assertTrue(tile.built());
    assertEquals(SceneTile.Layer.WORLD, tile.layer());
    assertEquals(TILE, tile.path());
    assertEquals(6, tile.quads());
    assertEquals(0, tile.tx());
    assertEquals(0, tile.tz());
  }

  @Test
  void aTileIsReadFromItsPathWhenAskedFor() throws Exception {
    var tile = get(get(client.tiles(worldRequest())).tiles().get(0).load(serve.siteRoot()));

    assertEquals(SceneTile.Layer.WORLD, tile.layer());
    assertEquals(6, tile.quads().count());
    assertEquals(List.of("minecraft:block/stone"), tile.textures().stream().map(t -> t).toList());
    assertEquals(0, tile.quads().texture(0));
    assertEquals(-1, tile.quads().tint(0));
    assertEquals(1, tile.quads().shade(0));
    assertEquals(64, tile.quads().vertex(0, 0));
    assertEquals(128, tile.quads().vertex(0, 2));
    assertThrows(IndexOutOfBoundsException.class, () -> tile.quads().vertex(0, 20));
  }

  @Test
  void designCellsGiveThePathAndTheRunCount() throws Exception {
    var cells = get(client.designCells(COMPILE, new Span(new Point(2, 0, 0), new Point(20, 2, 5))));

    assertTrue(cells.built());
    assertEquals(16, cells.runs());
    assertEquals(COMPILE, cells.compile());
    assertTrue(cells.path().startsWith(".ae/scene/cells/"));
    assertFalse(cells.stale());
  }

  @Test
  void worldTilesUseTheSameBoundedFileReader() throws IOException {
    var good = Json.object(StubChannel.recorded("scene.jsonl", "ae/scene/tiles", requestParams()));
    var tile = new LinkedHashMap<>(Json.object(Json.array(good.get("tiles")).get(0)));
    var path = ".ae-world/scene/tiles/" + HEX + ".json";
    tile.put("path", path);
    var reply = new LinkedHashMap<>(good);
    reply.put("tiles", List.of(tile));
    var tiles = new SceneClient(StubChannel.answering(reply)).tiles(worldRequest()).join();
    Files.createDirectories(temp.resolve(path).getParent());
    Files.writeString(temp.resolve(path), good());
    assertEquals(6, tiles.tiles().getFirst().load(temp).join().quads().count());
  }

  @Test
  void aTilesReplyWithAnotherShapeIsMalformed() {
    var good = Json.object(StubChannel.recorded("scene.jsonl", "ae/scene/tiles", requestParams()));
    var tile = new LinkedHashMap<>(Json.object(Json.array(good.get("tiles")).get(0)));
    tile.put("path", "../../etc/passwd");
    var bad = new LinkedHashMap<>(good);
    bad.put("tiles", List.of(tile));

    assertInstanceOf(
        MalformedReply.class,
        failure(new SceneClient(StubChannel.answering(bad)).tiles(worldRequest())));

    tile.put("path", TILE);
    tile.put("detail", 2L);
    assertInstanceOf(
        MalformedReply.class,
        failure(new SceneClient(StubChannel.answering(bad)).tiles(worldRequest())));
  }

  private static Map<String, Object> requestParams() {
    return Json.object(
        Json.parse(
            "{\"assets\":\"assets.zip\",\"compile\":null,\"detail\":0,\"layers\":[\"world\"],"
                + "\"region\":{\"max\":[63,15,63],\"min\":[0,0,0]},\"registry\":null,"
                + "\"snapshot\":\"1730850\"}"));
  }

  @Test
  void theRequestCarriesEveryMemberTheContractRequires() {
    var stub = StubChannel.answering(null);
    new SceneClient(stub).tiles(worldRequest());

    assertEquals(requestParams(), stub.requests.get(0).params());
  }

  private Path write(String name, String text) throws IOException {
    var file = temp.resolve(".ae/scene/tiles").resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
    return file;
  }

  private String good() throws IOException {
    return Files.readString(
        StubChannel.root().resolve("demo/serve/scene").resolve(TILE), StandardCharsets.UTF_8);
  }

  private static final String HEX = "a".repeat(64);

  @Test
  void aTileWhoseArraysDoNotHaveTheLengthOfItsCountIsRejected() throws Exception {
    write(HEX + ".json", good().replace("\"count\":6", "\"count\":7"));
    assertInstanceOf(
        MalformedReply.class,
        assertThrows(
            IOException.class, () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json")));
  }

  @Test
  void aTileWithATextureIndexItLacksOrNoColorIsRejected() throws Exception {
    write(
        HEX + ".json", good().replace("\"textures\":[0,0,0,0,0,0]", "\"textures\":[0,0,0,0,0,1]"));
    assertThrows(
        MalformedReply.class, () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json"));

    write(
        HEX + ".json",
        good()
            .replace("\"textures\":[0,0,0,0,0,0]", "\"textures\":[-1,0,0,0,0,0]")
            .replace("\"tints\":[-1,", "\"tints\":[-1,"));
    var failure =
        assertThrows(
            MalformedReply.class, () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json"));
    assertTrue(failure.getMessage().contains("no texture and no color"), failure.getMessage());
  }

  @Test
  void aFileThatIsNotATileOrNotJsonIsRejected() throws Exception {
    write(HEX + ".json", "{\"count\":0}");
    assertThrows(
        MalformedReply.class, () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json"));
    write(HEX + ".json", "not json");
    assertThrows(
        MalformedReply.class, () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json"));
    Files.write(temp.resolve(".ae/scene/tiles/" + HEX + ".json"), new byte[] {(byte) 0xff, 0x7b});
    assertThrows(
        MalformedReply.class, () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json"));
  }

  @Test
  void aFileOverTheByteBoundIsRefusedBeforeItIsParsed() throws Exception {
    write(HEX + ".json", good());
    var size = Files.size(temp.resolve(".ae/scene/tiles/" + HEX + ".json"));

    assertThrows(
        SceneTile.TooLarge.class,
        () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json", size - 1));
    assertEquals(6, SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json", size).quads().count());
  }

  @Test
  void onlyAPathOfTheSceneStoreIsRead() throws Exception {
    write("notes.json", good());
    assertThrows(IOException.class, () -> SceneTile.read(temp, ".ae/scene/tiles/notes.json"));
    assertThrows(
        IOException.class, () -> SceneTile.read(temp, "../x/.ae/scene/tiles/" + HEX + ".json"));
    assertThrows(IOException.class, () -> SceneTile.read(temp, "/etc/passwd"));
    assertThrows(
        NoSuchFileException(),
        () -> SceneTile.read(temp, ".ae/scene/tiles/" + "b".repeat(64) + ".json"));
  }

  @Test
  void aTileThroughASymbolicLinkIsNotFollowed() throws Exception {
    var real = write("real.json", good());
    var link = temp.resolve(".ae/scene/tiles/" + HEX + ".json");
    try {
      Files.createSymbolicLink(link, real);
    } catch (UnsupportedOperationException | IOException cannot) {
      return;
    }
    assertThrows(IOException.class, () -> SceneTile.read(temp, ".ae/scene/tiles/" + HEX + ".json"));
  }

  private static Class<java.nio.file.NoSuchFileException> NoSuchFileException() {
    return java.nio.file.NoSuchFileException.class;
  }
}
