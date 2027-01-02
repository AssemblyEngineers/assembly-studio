package org.assemblyengine.studio;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

class FixtureSiteTest {
  private static final String SHA256 =
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
  private static final String JAR = "components/" + SHA256 + ".jar";

  @TempDir Path temporary;

  @Test
  void aWorldIsTurnedBackIntoASiteFolder() throws IOException {
    var world = world("bay");

    var site = FixtureSite.copy(world, temporary.resolve("site"), FixtureSite::travels);

    assertEquals(
        List.of(
            ".ae/" + JAR,
            ".ae/registry/one.json",
            ".ae/snapshots/one.json",
            ".marker",
            "ae.lock",
            "data/solved/design.solved",
            "design.ae",
            "site.ae"),
        List.copyOf(files(site).keySet()));
    assertEquals(
        """
        site sample_gate {
          language = 1
          uses = ["sample"]
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [15, 8, 15] }
        }
        """,
        Files.readString(site.resolve("site.ae")));
    assertEquals(
        Files.readString(world.resolve("world.lock")), Files.readString(site.resolve("ae.lock")));
  }

  @Test
  void aWorldCopiedAsBuiltIsFilteredByThePathsASiteGivesItsFiles() throws IOException {
    var world = world("bay");

    var copy =
        FixtureSite.copyAsBuilt(
            world,
            temporary.resolve("copy"),
            name -> FixtureSite.travels(name) && !name.startsWith("data/solved"));

    var expected = files(world);
    expected.remove(".ae-world/jobs/one.json");
    expected.remove("bay/data/solved/design.solved");
    assertEquals(expected, files(copy));
  }

  @Test
  void aDesignFileIsInTheAssemblyOfAWorldAndAtTheRootOfASite() throws IOException {
    var world = world("bay");
    var site = FixtureSite.copy(world, temporary.resolve("site"), FixtureSite::travels);

    assertEquals(world.resolve("bay/design.ae"), FixtureSite.inAssembly(world, "design.ae"));
    assertEquals(site.resolve("design.ae"), FixtureSite.inAssembly(site, "design.ae"));
  }

  @Test
  void aWorldWithoutAnAssemblyFolderIsRefused() throws IOException {
    var world = world("bay");
    Files.delete(world.resolve("bay/assembly.ae"));

    refused(world, "has no assembly folder");
  }

  @Test
  void aWorldWithTwoAssemblyFoldersIsRefused() throws IOException {
    var world = world("bay");
    write(world.resolve("annex/assembly.ae"), "assembly annex {\n}\n");

    refused(world, "has the assembly folders annex, bay");
  }

  private void refused(Path world, String wrong) {
    var copy = temporary.resolve("copy");
    for (var failure :
        List.of(
            assertThrows(IOException.class, () -> FixtureSite.copy(world, copy, name -> true)),
            assertThrows(
                IOException.class, () -> FixtureSite.copyAsBuilt(world, copy, name -> true)),
            assertThrows(IOException.class, () -> FixtureSite.inAssembly(world, "design.ae")))) {
      assertTrue(failure.getMessage().contains(wrong), failure.getMessage());
      assertTrue(failure.getMessage().contains("Build it again"), failure.getMessage());
    }
  }

  @Test
  void theComponentOfAWorldIsCheckedAgainstItsLock() throws IOException {
    var world = world("bay");
    var fixture = new FixtureSite("sample", "AE_SAMPLE_FIXTURE", temporary, null);

    assertEquals(SHA256, fixture.pinned(world, true).orElseThrow().sha256());

    Files.writeString(world.resolve(".ae-world/" + JAR), "different bytes");
    var mismatch = assertThrows(IOException.class, () -> fixture.pinned(world, false));
    assertTrue(
        mismatch.getMessage().contains("SHA-256 does not match world.lock"), mismatch.getMessage());
  }

  @Test
  void aWorldCountsAsBuiltOnceItHasItsLock() throws IOException {
    var world = world("bay");
    var fixture = new FixtureSite("sample", "AE_SAMPLE_FIXTURE", temporary, null);

    // An abort here would only skip the test, and a skip hides the fault it is looking for.
    var built = assertDoesNotThrow(() -> fixture.built(false));
    assertEquals(world, built.toRealPath());

    Files.delete(world.resolve("world.lock"));
    assertThrows(TestAbortedException.class, () -> fixture.built(false));
  }

  /// The tests that want a site get one by turning a world back. That stands in for the world only
  /// while converting it again gives what the extension built.
  @Test
  void theEarthworksWorldTurnedBackConvertsToTheWorldAsBuilt() throws Exception {
    assertConvertsBack(
        FixtureSite.sibling("earthworks", "AE_EARTHWORKS_FIXTURE", "assembly-earthworks"),
        TestEngine.earthworksRuntime());
  }

  @Test
  void theUrbanInfrastructureWorldTurnedBackConvertsToTheWorldAsBuilt() throws Exception {
    assertConvertsBack(
        FixtureSite.sibling(
            "urban_infrastructure",
            "AE_URBAN_INFRASTRUCTURE_FIXTURE",
            "assembly-urban-infrastructure"),
        TestEngine.runtime());
  }

  private void assertConvertsBack(FixtureSite fixture, Path runtime) throws IOException {
    var source = fixture.built(false);
    assumeTrue(
        Files.exists(source.resolve("world.ae")),
        "The " + fixture.component() + " fixture is a site.ae folder: nothing to compare");
    var ae = runtime.resolve("ae");
    assumeTrue(Files.isExecutable(ae), "Build the pinned Engine runtime at " + ae);

    var built = FixtureSite.copyAsBuilt(source, temporary.resolve("built"), FixtureSite::travels);
    var again = FixtureSite.copy(source, temporary.resolve("again"), FixtureSite::travels);
    WorldServeFixture.convert(ae, again, FixtureSite.assembly(source).toString());

    assertEquals(declared(built), declared(again));
    assertEquals(components(built), components(again));
  }

  /// The declarations, design files and data of a world: all but its lock and the stores that the
  /// Engine keeps for itself.
  private static Map<String, String> declared(Path world) throws IOException {
    var files = files(world);
    files
        .keySet()
        .removeIf(name ->
            name.startsWith(".ae-world/") || name.startsWith(".ae/") || name.equals("world.lock"));
    return files;
  }

  private static Object components(Path world) throws IOException {
    var lock = (Map<?, ?>) Json.parse(Files.readString(world.resolve("world.lock")));
    return lock.get("components");
  }

  private static Map<String, String> files(Path root) throws IOException {
    var files = new TreeMap<String, String>();
    try (var walk = Files.walk(root)) {
      for (var file : walk.filter(Files::isRegularFile).toList())
        files.put(root.relativize(file).toString(), Files.readString(file, ISO_8859_1));
    }
    return files;
  }

  /// A world as a sibling checkout builds one, with a run history and stores a site does not have.
  private Path world(String assembly) throws IOException {
    var world = Files.createDirectories(temporary.resolve("fixture")).toRealPath();
    write(
        world.resolve("world.ae"),
        """
        world sample_gate {
          format = 2
          language = 1
          uses = ["sample"]
        }
        """);
    write(
        world.resolve("world.lock"),
        """
        {"components":{"sample":"sha256:%s"},"libraries":{}}
        """
            .formatted(SHA256));
    write(
        world.resolve(assembly).resolve("assembly.ae"),
        """
        assembly %s {
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [15, 8, 15] }
        }
        """
            .formatted(assembly));
    write(world.resolve(assembly).resolve("design.ae"), "design\n");
    write(world.resolve(assembly).resolve("data/solved/design.solved"), "solved\n");
    write(world.resolve(".marker"), "");
    write(world.resolve(".ae-world/" + JAR), "abc");
    write(world.resolve(".ae-world/registry/one.json"), "{}");
    write(world.resolve(".ae-world/snapshots/one.json"), "{}");
    write(world.resolve(".ae-world/jobs/one.json"), "{}");
    write(world.resolve(".ae-world/format.json"), "{}");
    return world;
  }

  private static void write(Path target, String text) throws IOException {
    Files.createDirectories(target.getParent());
    Files.writeString(target, text);
  }
}
