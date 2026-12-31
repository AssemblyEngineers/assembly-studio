package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Taken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The pinned Engine reports the cells a later element takes from an earlier one in the same file.
class RealTakenCellsTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  private static final Path WALL = Path.of("wall.ae");
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, 0, 0] max = [15, 15, 15] }
      }
      """;
  private static final String WALL_TEXT =
      """
      cells wall { box = { min = [2, 0, 4] max = [9, 0, 4] } block = "minecraft:stone" }
      cells doorway { box = { min = [5, 0, 4] max = [6, 0, 4] } block = "minecraft:air" }
      """;
  // The world snapshot and block registry a site needs before its elements lower.
  private static final String SNAPSHOT_DIGEST =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String REGISTRY_DIGEST =
      "9e134178abf5e090afd0c2c90c098a7ca2ed5307df56df6b69ba9364ffee5e15";
  private static final Path SNAPSHOTS =
      Path.of("app/src/test/resources/contracts/plan-directory/one-box/.ae/snapshots");
  private static final Path REGISTRY =
      Path.of("app/src/test/resources/lsp/taken-cells/.ae/registry");
  @TempDir Path temp;

  @Test
  void anEarlierElementReportsTheCellsALaterOneTook() throws Exception {
    assumeTrue(Files.isExecutable(AE), "runtime candidate not present at " + AE);
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(
        site.resolve("ae.lock"), "{\n  \"components\": {},\n  \"libraries\": {}\n}\n");
    copyEngineState(site);
    Files.writeString(site.resolve("site.ae"), SITE);
    Files.writeString(site.resolve(WALL), WALL_TEXT);
    try (var server = WorldServeFixture.connect(AE, WorldServeFixture.convert(AE, site))) {
      EngineWaits.awaitReady(server);
      // Elements lower only against a chosen world snapshot and block list.
      server
          .setContext(
              LanguageContext.Change.select(SNAPSHOT_DIGEST),
              LanguageContext.Change.select(REGISTRY_DIGEST))
          .get(30, java.util.concurrent.TimeUnit.SECONDS);
      server.openDocument(Path.of("bay").resolve(WALL), WALL_TEXT);
      EngineWaits.await(
          server,
          () -> server.elements().stream().anyMatch(element -> !element.taken().isEmpty()),
          java.time.Duration.ofSeconds(20),
          () -> "no element lost cells: " + server.elements() + " " + server.diagnostics());

      var wall = named(server, "bay.wall");
      assertEquals(List.of(new Taken("bay.doorway", 2)), wall.taken());
      assertTrue(named(server, "bay.doorway").taken().isEmpty());
      assertEquals(
          "Lost 2 cells to bay.doorway, a later element in this file.", TakenText.sentence(wall));

      EngineWaits.await(
          server, () -> server.elementCells("bay.wall").isPresent(), "the cells of wall");
      var runs = server.elementCells("bay.wall").orElseThrow().runs();
      assertEquals(
          2,
          runs.stream()
              .filter(run -> "bay.doorway".equals(run.takenBy()))
              .mapToInt(LanguageServer.Run::length)
              .sum());
      assertTrue(
          runs.stream()
              .filter(run -> run.takenBy() == null)
              .allMatch(run -> run.x() < 5 || run.x() > 6));
      EngineWaits.await(
          server, () -> server.elementCells("bay.doorway").isPresent(), "the cells of doorway");
      assertTrue(
          server.elementCells("bay.doorway").orElseThrow().runs().stream()
              .allMatch(run -> run.takenBy() == null));
      assertNull(named(server, "bay.doorway").taken().stream().findAny().orElse(null));
    }
  }

  private static void copyEngineState(Path site) throws java.io.IOException {
    var root = TestEngine.projectRoot();
    copyFolder(root.resolve(SNAPSHOTS), site.resolve(".ae/snapshots"));
    copyFolder(root.resolve(REGISTRY), site.resolve(".ae/registry"));
  }

  private static void copyFolder(Path from, Path to) throws java.io.IOException {
    Files.createDirectories(to);
    try (var files = Files.list(from)) {
      for (var file : files.toList()) Files.copy(file, to.resolve(file.getFileName()));
    }
  }

  private static Element named(LanguageServer server, String name) {
    return server.elements().stream()
        .filter(element -> element.name().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
