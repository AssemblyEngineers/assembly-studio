package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The files a person who starts from a server meets: a `servers.json` that does not exist yet, the
/// site's `site.ae`, and the tiles a region cuts into.
class StartFromServerFilesTest {
  // A synthetic key, in the shape the schema gives a key.
  private static final String KEY = "bWFpbi1rZXktZm9yLXRlc3RzLW9ubHk=";

  @TempDir Path temp;

  @Test
  void aMissingServersFileIsEmptyUntilTheFirstServerIsWritten() throws Exception {
    var path = temp.resolve("config/servers.json");
    var file = ServersFile.openOrNew(path);
    assertTrue(file.absent());
    assertEquals(List.of(), file.configuration().servers());

    var plan =
        file.add(new Server("main", 25575, false, List.of("/sites/harbor"), new ServerKey(KEY)));
    assertTrue(plan.valid(), plan.problems().toString());
    assertFalse(Files.exists(path), "a plan writes nothing");
    assertFalse(plan.maskedAfter().contains(KEY), "the key never reaches the confirmation");
    assertTrue(plan.warnings().stream().anyMatch(w -> w.startsWith("This creates ")));

    plan.write();
    var written = ServersFile.open(path);
    assertEquals(List.of("/sites/harbor"), written.configuration().servers().get(0).sites());
    assertEquals(
        "rw-------",
        PosixFilePermissions.toString(Files.getPosixFilePermissions(path)),
        "a file of keys is readable by its owner only");
  }

  @Test
  void aFileThatAppearedAfterThePlanIsNotReplaced() throws Exception {
    var path = temp.resolve("servers.json");
    var plan =
        ServersFile.openOrNew(path)
            .add(new Server("main", 25575, false, List.of("/sites/harbor"), new ServerKey(KEY)));
    Files.writeString(path, "{}\n");
    assertThrows(ServersFile.ChangedException.class, plan::write);
    assertEquals("{}\n", Files.readString(path));
  }

  @Test
  void anExistingFileIsOpenedAsItIs() throws Exception {
    var path = temp.resolve("servers.json");
    Files.writeString(path, "{}\n");
    assertFalse(ServersFile.openOrNew(path).absent());
    Files.writeString(path, "not json");
    assertThrows(ServerConfiguration.ReadException.class, () -> ServersFile.openOrNew(path));
  }

  @Test
  void theFirstSiteFileIsTheLanguagesCanonicalSiteBlock() {
    assertEquals(
        """
        site harbor {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [255, 319, 255] }
        }
        """,
        SiteFile.starter("harbor"));
  }

  @Test
  void aFetchedRegionGivesTheSitesBoundsTheWholeHeightOverItsBlocks() {
    var text = SiteFile.forRegion("harbor", "minecraft:overworld", -64, 384, -2, 3, 4, 5);
    assertTrue(text.contains("min = [-32, -64, 48]"), text);
    assertTrue(text.contains("max = [31, 319, 127]"), text);
  }

  /// The last Engine that reads a `site.ae`, when this machine has it. NewWorldTest holds the files
  /// of a world to the pinned Engine's formatter.
  private static final Path REAL_AE = TestEngine.oldSiteRuntime().resolve("ae");

  @Test
  void theEnginesOwnFormatterAcceptsBothSiteFilesAndLeavesThemAsTheyAre() throws Exception {
    assumeTrue(
        Files.isExecutable(REAL_AE), "run :app:installOldSiteEngine, no Engine at " + REAL_AE);
    var texts =
        List.of(
            SiteFile.starter("harbor"),
            SiteFile.forRegion("harbor", "minecraft:the_nether", 0, 256, -3, 4, 20, 10));
    for (var text : texts) {
      var site = Files.createTempDirectory(temp, "site");
      Files.writeString(site.resolve("site.ae"), text);
      var process =
          new ProcessBuilder(REAL_AE.toString(), "--json", "fmt")
              .directory(site.toFile())
              .redirectErrorStream(true)
              .start();
      var output = new String(process.getInputStream().readAllBytes());
      assertEquals(0, process.waitFor(), output);
      assertTrue(output.contains("\"rewritten\":[]"), "canonical already: " + output);
      assertEquals(text, Files.readString(site.resolve("site.ae")));
    }
  }

  @Test
  void aBlockNameIsAlwaysANameAndNeverEmpty() {
    assertEquals("my_world", SiteFile.blockName("My World"));
    assertEquals("harbor_2", SiteFile.blockName("harbor-2"));
    assertEquals("site_9lives", SiteFile.blockName("9lives"));
    assertEquals("site", SiteFile.blockName("---"));
    assertEquals("site", SiteFile.blockName("日本"));
    for (var folder : List.of("My World", "a.b", "x", "Z_9", "übung")) {
      assertTrue(SiteFile.blockName(folder).matches("[a-z][a-z0-9_]*"), folder);
    }
  }

  @Test
  void aFolderNameIsOneSegmentThatIsNotHidden() {
    for (var good : List.of("my-world", "Harbor 2", "a")) {
      assertTrue(SiteFile.validFolderName(good), good);
    }
    for (var bad :
        new String[] {
          null, "", " ", " x", "x ", ".hidden", "a/b", "a\\b", "a:b", "x".repeat(101)
        }) {
      assertFalse(SiteFile.validFolderName(bad), String.valueOf(bad));
    }
  }

  @Test
  void creatingTheSiteMakesTheFolderAndTheFileAndTakesThemBack() throws Exception {
    var folder = temp.resolve("harbor");
    var text = SiteFile.starter("harbor");
    assertTrue(SiteFile.create(folder, text), "the folder was made here");
    assertEquals(text, Files.readString(folder.resolve("site.ae")));
    assertThrows(IOException.class, () -> SiteFile.create(folder, text), "it is not empty now");

    SiteFile.remove(folder, true);
    assertFalse(Files.exists(folder));

    Files.createDirectory(folder);
    assertFalse(SiteFile.create(folder, text), "an empty folder that was there is not made");
    SiteFile.remove(folder, false);
    assertTrue(Files.isDirectory(folder), "and is not taken back");
    assertFalse(Files.exists(folder.resolve("site.ae")));
  }

  @Test
  void aFolderWithSomethingInItIsLeftAlone() throws Exception {
    var folder = Files.createDirectory(temp.resolve("busy"));
    Files.writeString(folder.resolve("notes.txt"), "mine");
    assertThrows(IOException.class, () -> SiteFile.create(folder, SiteFile.starter("busy")));
    assertEquals("mine", Files.readString(folder.resolve("notes.txt")));
    assertFalse(Files.exists(folder.resolve("site.ae")));
  }

  @Test
  void tilesAreTheCellsOfTheGridOf32ChunksThatARegionCrosses() {
    // A region starting at the origin spans four tiles on each axis.
    assertEquals(16, TileGrid.tiles(0, 0, 100, 100));
    assertEquals(1, TileGrid.tiles(0, 0, 32, 32));
    assertEquals(4, TileGrid.tiles(31, 31, 2, 2), "two chunks that meet at a corner of four cells");
    assertEquals(1, TileGrid.tiles(-32, -32, 32, 32), "the cell (-1, -1) holds chunks -32 to -1");
    assertEquals(4, TileGrid.tiles(-1, -1, 2, 2));
    // The contract's own example: 16,16,2048,2048 crosses 65 cells on each side.
    assertEquals(4225, TileGrid.tiles(16, 16, 2048, 2048));
  }

  @Test
  void aRegionThatBreaksTheContractsRulesIsSaidSo() {
    assertEquals(List.of(), TileGrid.problems(0, 0, 100, 100));
    assertEquals(List.of(), TileGrid.problems(-1_875_000, -1_875_000, 10, 10));
    assertEquals(1, TileGrid.problems(0, 0, 0, 5).size());
    assertEquals(1, TileGrid.problems(0, 0, 5, -1).size());
    assertEquals(1, TileGrid.problems(1_875_001, 0, 1, 1).size());
    assertEquals(1, TileGrid.problems(1_874_999, 0, 3, 1).size(), "a chunk past the edge");
    assertEquals(1, TileGrid.problems(16, 16, 2048, 2048).size());
    assertEquals(List.of(), TileGrid.problems(0, 0, 2048, 2048), "4,096 tiles is the most");
    assertNotNull(TileGrid.problems(0, 0, 2049, 2048).get(0));
    assertEquals("-5,7,2,2", TileGrid.argument(-5, 7, 2, 2));
  }
}
