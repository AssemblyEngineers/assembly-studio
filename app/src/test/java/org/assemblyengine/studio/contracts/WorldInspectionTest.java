package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class WorldInspectionTest {
  private static final String FORMAT =
      """
      {"features":[],"format":2,"world":"hall"}\
      """;
  private static final String ENGINE =
      """
      "engine":{"features":[],"read":[2],"write":[2]},"features":[]\
      """;
  private static final String WORLD =
      """
      {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],\
      """
          + ENGINE
          + """
          ,"kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
          """;
  private static final String INVALID =
      """
      {"assemblies":[],\
      """
          + ENGINE
          + """
          ,"kind":"invalid","operation":null,"path":".ae-world/format.json","reason":"Invalid declaration.","settlement":null,"world":null}
          """;

  @TempDir Path root;

  private Path createWorld() throws IOException {
    // On macOS the temporary directory can be under the /var symlink.
    root = root.toRealPath();
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    var assembly = Files.createDirectory(root.resolve("bay"));
    Files.writeString(
        assembly.resolve("assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,-1,0] max = [15,15,15] } }");
    return Files.writeString(
        Files.createDirectory(root.resolve(".ae-world")).resolve("format.json"), FORMAT);
  }

  private static WorldInspection.Result read(Path selected, String text) throws IOException {
    return WorldInspection.read(selected, text.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void theRootAndTheAssemblyOpenTheSameScopeButLegacyWritersStillRefuse() throws IOException {
    createWorld();
    var before = TreeSnapshot.of(root);
    var bay = root.resolve("bay");
    var fromRoot = assertInstanceOf(WorldInspection.World.class, read(root, WORLD));
    var fromAssembly = assertInstanceOf(WorldInspection.World.class, read(bay, WORLD));
    assertTrue(fromRoot.format().sameScope(fromAssembly.format()));
    assertEquals(root, fromAssembly.format().root());
    assertEquals("hall", fromRoot.format().world());
    assertEquals("bay", fromRoot.format().assembly());
    assertEquals(new WorldInspection.Point(0, -1, 0), fromRoot.assembly().min());
    for (var selected : List.of(root, bay)) {
      assertEquals(root, NewerWorld.inspectionRoot(selected).orElseThrow());
      assertThrows(NewerWorld.Refused.class, () -> NewerWorld.requireOlderForm(selected));
    }
    assertTrue(NewerWorld.holds(bay.resolve("data/new")));
    assertEquals(before, TreeSnapshot.of(root));
  }

  @Test
  void aPendingOperationSurvivesInspectionAndAnInterruptionKeepsTheRootClosed() throws IOException {
    createWorld();
    var index = ".ae-world/ownership/pending.json";
    var publish = ".ae-world/.publish-pending";
    var receipt = ".ae-world/history/entries/r-000000000001/receipt.json";
    for (var operation : List.of("index", "publish", "apply", "rollback")) {
      String path =
          switch (operation) {
            case "index" -> index;
            case "publish" -> publish;
            default -> receipt;
          };
      var pending =
          WORLD
              .replace("world.ae", path)
              .replace("\"operation\":null", "\"operation\":\"" + operation + "\"")
              .replace("\"settlement\":null", "\"settlement\":\"ae world settle\"");
      var world = assertInstanceOf(WorldInspection.World.class, read(root, pending));
      assertEquals(
          new WorldInspection.Pending(path, operation, "ae world settle"), world.pending());
      for (String wrong :
          List.of(
              index,
              publish,
              receipt,
              ".ae-world/format.json",
              receipt.replace("000000000001", "1"))) {
        if (!wrong.equals(path))
          assertThrows(IOException.class, () -> read(root, pending.replace(path, wrong)));
      }
    }

    Files.createFile(root.resolve(".ae-conversion"));
    var interrupted =
        INVALID
            .replace("invalid", "interrupted")
            .replace(".ae-world/format.json", ".ae-conversion")
            .replace("\"settlement\":null", "\"settlement\":\"ae world recover\"");
    for (String direction : List.of("null", "\"convert\"", "\"undo\"")) {
      var result =
          assertInstanceOf(
              WorldInspection.Interrupted.class,
              read(root, interrupted.replace("\"operation\":null", "\"operation\":" + direction)));
      assertEquals("ae world recover", result.recovery());
    }
    assertThrows(IOException.class, () -> read(root, WORLD));
  }

  @Test
  void anOriginalSiteMayContainDesignsWithEitherHeaderName() throws IOException {
    Files.writeString(root.resolve("site.ae"), SiteFile.starter("hall"));
    var original =
        INVALID
            .replace("invalid", "convertible")
            .replace(".ae-world/format.json", "site.ae")
            .replace("\"world\":null", "\"world\":\"hall\"");
    assertEquals(
        "hall", assertInstanceOf(WorldInspection.Convertible.class, read(root, original)).name());
    Files.writeString(root.resolve("world.ae"), "solid front {}");
    Files.writeString(root.resolve("assembly.ae"), "solid back {}");
    assertTrue(NewerWorld.inspectionRoot(root).isEmpty());
    assertFalse(NewerWorld.holds(root.resolve("data/new")));
    Files.createDirectory(root.resolve(".ae-world"));
    assertTrue(NewerWorld.at(root));
    assertTrue(NewerWorld.holds(root.resolve("data/new")));
    assertThrows(IOException.class, () -> read(root, original));
  }

  @Test
  void unsupportedDeclarationsAndDamageStayDistinctAndClosed() throws IOException {
    var format = createWorld();
    for (String newer : List.of(FORMAT.replace("2", "3"), FORMAT.replace("[]", "[\"future\"]"))) {
      Files.writeString(format, newer);
      assertInstanceOf(WorldInspection.Newer.class, read(root, INVALID));
      assertThrows(IOException.class, () -> read(root, WORLD));
    }
    for (String damaged :
        List.of(
            "{}",
            FORMAT + "\n",
            FORMAT.replace("2", "1"),
            FORMAT.replace("[]", "[\"future\",\"future\"]"))) {
      Files.writeString(format, damaged);
      assertInstanceOf(WorldInspection.Invalid.class, read(root, INVALID));
      assertThrows(IOException.class, () -> read(root, WORLD));
    }
    Files.delete(root.resolve("world.ae"));
    assertTrue(NewerWorld.at(root));
    assertThrows(NewerWorld.Refused.class, () -> NewerWorld.requireOlderForm(root));
  }

  @Test
  void reservedAssemblyNamesAreRejectedEvenWhenTheDirectoryExists() throws IOException {
    createWorld();
    for (var name : List.of("shared", "index", "receipts")) {
      Files.move(root.resolve("bay"), root.resolve(name));
      assertThrows(IOException.class, () -> read(root, WORLD.replace("bay", name)));
      Files.move(root.resolve(name), root.resolve("bay"));
    }
  }

  @Test
  void aStaleInspectionCannotOpenAnotherAssemblyOrAMissingHeader() throws IOException {
    createWorld();
    assertThrows(IOException.class, () -> read(Files.createDirectory(root.resolve("east")), WORLD));
    assertThrows(IOException.class, () -> read(root, WORLD.replace("hall", "other")));
    Files.delete(root.resolve("bay/assembly.ae"));
    assertThrows(IOException.class, () -> read(root, WORLD));
    Files.createSymbolicLink(root.resolve("bay/assembly.ae"), root.resolve("world.ae"));
    assertThrows(IOException.class, () -> read(root, WORLD));
    Files.writeString(root.resolve("site.ae"), SiteFile.starter("hall"));
    assertThrows(IOException.class, () -> read(root, WORLD));
  }

  @Test
  void rejectsAnOldEngineAndMalformedOrContradictoryReplies() throws IOException {
    createWorld();
    for (String reply :
        List.of(
            "",
            WORLD + WORLD,
            WORLD.strip(),
            WORLD.replace(":", ": "),
            WORLD.replace("\"read\":[2]", "\"read\":[1]"),
            WORLD.replace("\"write\":[2]", "\"write\":[]"),
            WORLD.replace("\"kind\":", "\"extra\":null,\"kind\":"),
            WORLD.replace("\"kind\":", "\"kind\":\"world\",\"kind\":"),
            WORLD.replace("\"reason\":null,", ""),
            WORLD.replace("\"operation\":null", "\"operation\":\"apply\""),
            WORLD.replace("[0,-1,0]", "[0,16,0]"),
            WORLD.replace("[0,-1,0]", "[0,1]"),
            WORLD.replace("minecraft:overworld", "bad"),
            WORLD.replace("bay", "../bay"),
            WORLD.replace("}]", "},{}]"),
            INVALID.replace("\"world\":null", "\"world\":\"hall\""))) {
      assertThrows(IOException.class, () -> read(root, reply), reply);
    }
  }
}
