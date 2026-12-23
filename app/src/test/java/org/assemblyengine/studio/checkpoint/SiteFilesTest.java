package org.assemblyengine.studio.checkpoint;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteFilesTest {
  @TempDir Path site;

  @Test
  void canonicalCheckpointStoresAreSubdirectoriesOfAeAndNeverComponents() {
    assertEquals(".ae/earthworks", SiteFiles.checkpointStorePath(".ae/earthworks"));
    assertEquals(
        ".ae/earthworks/intact-ground_1.0",
        SiteFiles.checkpointStorePath(".ae/earthworks/intact-ground_1.0"));
    for (var path :
        new String[] {
          null,
          "",
          ".ae",
          ".ae/",
          "/.ae/earthworks",
          "earthworks",
          ".ae/earthworks/",
          ".ae//earthworks",
          ".ae/./earthworks",
          ".ae/earthworks/..",
          ".ae/earthworks/../other",
          ".ae\\earthworks",
          ".ae/components",
          ".ae/components/nested",
          ".ae/Components/nested",
          ".ae/components./nested",
          ".ae/components /nested"
        }) {
      assertThrows(IllegalArgumentException.class, () -> SiteFiles.checkpointStorePath(path), path);
    }
  }

  @Test
  void onlyDesignFilesAndDataNamedBeforeAnExistingFileChangesAreCovered() throws IOException {
    Files.writeString(site.resolve("site.ae"), "site test { source = \"named.bin\" }\n");
    Files.createDirectory(site.resolve("data"));
    Files.writeString(site.resolve("data/named.bin"), "old");
    Files.writeString(site.resolve("data/orphan.bin"), "orphan");
    assertDoesNotThrow(() ->
        SiteFiles.requireCheckpointCoverage(
            site, Map.of("data/named.bin", "new", "nested/created.ae", "block new {}")));
    assertThrows(
        IOException.class,
        () -> SiteFiles.requireCheckpointCoverage(site, Map.of("data/orphan.bin", "changed")));
    assertThrows(
        IOException.class,
        () -> SiteFiles.requireCheckpointCoverage(site, Map.of("notes.txt", "changed")));
    assertThrows(
        IOException.class,
        () -> SiteFiles.requireCheckpointCoverage(site, Map.of(".ae/private.ae", "changed")));
    assertThrows(
        IOException.class,
        () ->
            SiteFiles.requireCheckpointCoverage(
                site, Map.of(".ae/earthworks/state.ae", "changed")));
  }

  @Test
  void newDataMustBeNamedByTheProspectiveDesignRatherThanAListOrNestedRecord() throws IOException {
    Files.writeString(site.resolve("site.ae"), "site test {}\n");
    assertDoesNotThrow(() ->
        SiteFiles.requireCheckpointCoverage(
            site, Map.of("site.ae", "site test { source = \"new.bin\" }", "data/new.bin", "new")));
    for (var text :
        new String[] {
          "site test { sources = [\"new.bin\"] }",
          "site test { nested = { source = \"new.bin\" } }",
          "site test { # source = \"new.bin\"\n }"
        }) {
      assertThrows(
          IOException.class,
          () ->
              SiteFiles.requireCheckpointCoverage(
                  site, Map.of("site.ae", text, "data/new.bin", "new")));
    }
  }

  @Test
  void deletingAReferencingDesignDoesNotHideItsOriginalDataFromReject() throws IOException {
    Files.writeString(site.resolve("site.ae"), "site test { source = \"old.bin\" }");
    Files.createDirectory(site.resolve("data"));
    Files.writeString(site.resolve("data/old.bin"), "old");
    var changes = new LinkedHashMap<String, String>();
    changes.put("site.ae", null);
    changes.put("data/old.bin", null);
    assertDoesNotThrow(() -> SiteFiles.requireCheckpointCoverage(site, changes));
  }

  /// Claude Code leaves `.claude/.cc-writes` folders where an agent's shell has been, in the site
  /// and in its plans. What they hold is never a design file, so it never counts as a design
  /// change.
  @Test
  void aToolFolderOfTheAgentHoldsNoDesignFile() throws IOException {
    Files.writeString(site.resolve("site.ae"), "site s {}\n");
    Files.createDirectories(site.resolve(".claude/.cc-writes"));
    Files.writeString(site.resolve(".claude/.cc-writes/site.ae.tmp.1.ae"), "site s {}\n");
    Files.createDirectories(site.resolve(".ae/plans/p-0000000000000000/.claude/.cc-writes"));
    assertEquals(java.util.List.of("site.ae"), SiteFiles.designFiles(site).stream().toList());
    assertFalse(SiteFiles.designPath(".claude/.cc-writes/site.ae.tmp.1.ae"));
  }

  @Test
  void moreKitsThanACheckpointTakesInAreRefusedRatherThanLeftOut() throws Exception {
    var kits =
        IntStream.range(0, SiteFiles.MAX_KITS)
            .mapToObj(number -> "data/kits/" + number + ".aekit")
            .collect(Collectors.toList());
    assertEquals(SiteFiles.MAX_KITS, SiteFiles.kitFiles(kits).size());
    kits.add("data/kits/one-more.aekit");

    var refused = assertThrows(IOException.class, () -> SiteFiles.kitFiles(kits));

    assertEquals(
        "data holds more than 10,000 kit files, too many for a checkpoint to take in.",
        refused.getMessage());
  }
}
