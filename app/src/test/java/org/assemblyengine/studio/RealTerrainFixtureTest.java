package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

/// What the real terrain tests say when a capture of a world is not on this machine.
class RealTerrainFixtureTest {
  private static final String ONE = "a".repeat(64);
  private static final String TWO = "b".repeat(64);

  @TempDir Path root;

  private static void write(Path file, String text) throws Exception {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  @Test
  void anEmptyFolderLacksTheSiteAndTheListOfSnapshotsOfTheRegion() {
    var site = root.resolve("region-site");
    assertEquals(
        List.of(
            site.resolve("site.ae"),
            site.resolve(".ae/manifests/" + RealTerrainFixture.REGION_SNAPSHOT + ".json")),
        RealTerrainFixture.missingRegionCapture(root));
  }

  @Test
  void theRegionLacksEachSnapshotItsListNamesThatIsNotThere() throws Exception {
    var site = root.resolve("region-site");
    write(site.resolve("site.ae"), "site real {}\n");
    write(
        site.resolve(".ae/manifests/" + RealTerrainFixture.REGION_SNAPSHOT + ".json"),
        "{\"tiles\":[{\"digest\":\"" + ONE + "\"},{\"digest\":\"" + TWO + "\"}]}");
    write(site.resolve(".ae/snapshots/" + ONE + ".json"), "{}");

    assertEquals(
        List.of(site.resolve(".ae/snapshots/" + TWO + ".json")),
        RealTerrainFixture.missingRegionCapture(root));

    write(site.resolve(".ae/snapshots/" + TWO + ".json"), "{}");
    assertEquals(List.of(), RealTerrainFixture.missingRegionCapture(root));
  }

  @Test
  void theSmallerSiteLacksItsSnapshotUntilItIsThere() throws Exception {
    var site = root.resolve("local-site");
    write(site.resolve("site.ae"), "site real {}\n");
    var snapshot = site.resolve(".ae/snapshots/" + RealTerrainFixture.LOCAL_SNAPSHOT + ".json");
    assertEquals(List.of(snapshot), RealTerrainFixture.missingLocalCapture(root));

    write(snapshot, "{}");
    assertEquals(List.of(), RealTerrainFixture.missingLocalCapture(root));
  }

  @Test
  void aTestThatNeedsAMissingCaptureFailsAndSaysWhatIsMissingAndTheTwoThingsToDo() {
    var missing = root.resolve("local-site/.ae/snapshots/" + ONE + ".json");
    var skips = root.resolve("skipped.txt");

    var failed =
        assertThrows(
            AssertionError.class,
            () -> RealTerrainFixture.require("local-site", List.of(missing), false, "T", skips));

    // A failure and not a skip, with the file by name, why the build did not make it, and both
    // ways out: the backup, and telling the build the fixture is absent.
    var said = failed.getMessage();
    assertTrue(said.contains(missing.toString()), said);
    assertTrue(said.contains("ae fetch snapshot"), said);
    assertTrue(said.contains("backup"), said);
    assertTrue(said.contains("./gradlew prepareRealTerrainTiles"), said);
    assertTrue(said.contains("-PrealTerrain=absent"), said);
    assertTrue(said.contains("AE_REAL_TERRAIN=absent"), said);
    assertTrue(said.contains("from a backup of the fixture into"), said);
    assertFalse(Files.exists(skips), "a failure is not written down as a skip");
  }

  @Test
  void whenTheBuildWasToldTheFixtureIsAbsentTheTestIsSkippedAndWrittenDownForTheEndOfTheRun()
      throws Exception {
    var missing = root.resolve("local-site/.ae/snapshots/" + ONE + ".json");
    var skips = root.resolve("made/skipped.txt");

    for (var test : List.of("a.FirstTest", "a.SecondTest")) {
      var skipped =
          assertThrows(
              TestAbortedException.class,
              () -> RealTerrainFixture.require("local-site", List.of(missing), true, test, skips));
      assertTrue(skipped.getMessage().contains(missing.toString()), skipped.getMessage());
      assertTrue(skipped.getMessage().contains("backup"), skipped.getMessage());
    }

    // A line a test class, with the reason after a tab, which is what the build reads.
    var lines = Files.readAllLines(skips);
    assertEquals(2, lines.size());
    assertTrue(lines.get(0).startsWith("a.FirstTest\tSkipped: "), lines.get(0));
    assertTrue(lines.get(1).startsWith("a.SecondTest\tSkipped: "), lines.get(1));
    assertTrue(lines.get(0).contains(missing.toString()), lines.get(0));
  }

  @Test
  void aTestWhoseCaptureIsThereRunsWhateverTheBuildWasTold() {
    var skips = root.resolve("skipped.txt");

    assertDoesNotThrow(
        () -> RealTerrainFixture.require("local-site", List.of(), false, "T", skips));
    assertDoesNotThrow(() -> RealTerrainFixture.require("local-site", List.of(), true, "T", skips));
    assertFalse(Files.exists(skips));
  }
}
