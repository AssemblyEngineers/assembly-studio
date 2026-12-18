package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotExtentTest {
  @TempDir Path temp;

  @Test
  void theBoxAtTheStartOfASnapshotGivesItsArea() {
    var head =
        "{\"box\":{\"count_x\":32,\"count_z\":16,\"cx\":64,\"cz\":-2},\"chunks\":[{\"biomes\":{}}";
    var extent = SnapshotExtent.parse(head).orElseThrow();
    assertEquals(new SnapshotExtent(1024, -32, 1536, 224), extent);
    assertEquals(1280, extent.centerX());
    assertEquals(96, extent.centerZ());
    assertEquals(512, extent.span());
  }

  @Test
  void aSnapshotWithoutAUsableBoxHasNoExtent() {
    assertEquals(Optional.empty(), SnapshotExtent.parse(""));
    assertEquals(Optional.empty(), SnapshotExtent.parse("{\"chunks\":[],\"box\":{}}"));
    assertEquals(
        Optional.empty(),
        SnapshotExtent.parse("{\"box\":{\"count_x\":0,\"count_z\":4,\"cx\":1,\"cz\":1}}"));
    assertEquals(
        Optional.empty(),
        SnapshotExtent.parse("{\"box\":{\"count_x\":\"4\",\"count_z\":4,\"cx\":1,\"cz\":1}}"));
    assertEquals(Optional.empty(), SnapshotExtent.parse("{\"box\":{\"count_x\":4,"));
  }

  @Test
  void theFileIsReadByTheSelectorTheServiceResolvedAndOnlyItsHead() throws Exception {
    var snapshots = Files.createDirectories(temp.resolve(".ae/snapshots"));
    var body =
        "{\"box\":{\"count_x\":2,\"count_z\":2,\"cx\":0,\"cz\":0},\"chunks\":["
            + "0,".repeat(100_000)
            + "0]}";
    Files.writeString(snapshots.resolve("ab12.json"), body);
    var expected = Optional.of(new SnapshotExtent(0, 0, 32, 32));
    assertEquals(expected, SnapshotExtent.read(temp, "ab12"));
    assertEquals(expected, SnapshotExtent.read(temp, "sha256:ab12"));
    assertEquals(Optional.empty(), SnapshotExtent.read(temp, "cd34"));
    assertEquals(Optional.empty(), SnapshotExtent.read(temp, "../../etc/passwd"));
  }

  @Test
  void aManifestGivesTheAreaOfAllItsTiles() throws Exception {
    var manifests = Files.createDirectories(temp.resolve(".ae/manifests"));
    var tile = "{\"box\":{\"count_x\":%d,\"count_z\":%d,\"cx\":%d,\"cz\":%d},\"digest\":\"%s\"}";
    var digest = "e".repeat(64);
    Files.writeString(
        manifests.resolve("ff00.json"),
        "{\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,\"tick\":9,\"tiles\":["
            + tile.formatted(32, 32, -32, 0, digest)
            + ","
            + tile.formatted(16, 4, 0, 32, digest)
            + "]}");
    assertEquals(
        Optional.of(new SnapshotExtent(-512, 0, 256, 576)), SnapshotExtent.read(temp, "ff00"));
    assertEquals(Optional.empty(), SnapshotExtent.read(temp, "ff11"));
    assertEquals(Optional.empty(), SnapshotExtent.parseManifest("{\"tiles\":[]}"));
    assertEquals(Optional.empty(), SnapshotExtent.parseManifest("{\"tiles\":[{\"box\":{}}]}"));
    assertEquals(Optional.empty(), SnapshotExtent.parseManifest("[1]"));
  }

  @Test
  void aSnapshotIsReadBeforeAManifestOfTheSameName() throws Exception {
    Files.createDirectories(temp.resolve(".ae/snapshots"));
    Files.createDirectories(temp.resolve(".ae/manifests"));
    Files.writeString(
        temp.resolve(".ae/snapshots/ab12.json"),
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0}}");
    Files.writeString(
        temp.resolve(".ae/manifests/ab12.json"),
        "{\"tiles\":[{\"box\":{\"count_x\":9,\"count_z\":9,\"cx\":5,\"cz\":5}}]}");
    assertEquals(Optional.of(new SnapshotExtent(0, 0, 16, 16)), SnapshotExtent.read(temp, "ab12"));
  }

  @Test
  void designExtentUnionsEveryUsableBoxAndIncludesNearbyTerrain() {
    var elements =
        List.of(
            new LanguageServer.Element(
                "west",
                "box",
                "core",
                "a.ae",
                0,
                1,
                new LanguageServer.Box(-100, 60, 30, -91, 90, 39)),
            new LanguageServer.Element(
                "east", "box", "core", "b.ae", 0, 1, new LanguageServer.Box(0, 10, 50, 9, 70, 59)),
            new LanguageServer.Element("refused", "box", "core", "c.ae", 0, 1, null));
    assertEquals(Optional.of(new SnapshotExtent(-122, 8, 32, 82)), SnapshotExtent.design(elements));
    assertEquals(Optional.empty(), SnapshotExtent.design(List.of()));
  }

  @Test
  void initialExtentUsesSnapshotBeforeSiteBoundsAndSiteBoundsWhenCaptureIsUnusable()
      throws Exception {
    Files.writeString(
        temp.resolve("site.ae"),
        SiteFile.text(
            "test",
            "minecraft:overworld",
            new long[] {-400, -64, -800},
            new long[] {399, 319, 799}));
    assertEquals(
        Optional.of(new SnapshotExtent(-400, -800, 400, 800)),
        SnapshotExtent.initial(temp, "ab12"));
    var snapshots = Files.createDirectories(temp.resolve(".ae/snapshots"));
    Files.writeString(
        snapshots.resolve("ab12.json"),
        "{\"box\":{\"count_x\":1,\"count_z\":2,\"cx\":4,\"cz\":-2}}");
    assertEquals(
        Optional.of(new SnapshotExtent(64, -32, 80, 0)), SnapshotExtent.initial(temp, "ab12"));
    Files.writeString(snapshots.resolve("ab12.json"), "{}");
    assertEquals(
        Optional.of(new SnapshotExtent(-400, -800, 400, 800)),
        SnapshotExtent.initial(temp, "ab12"));
  }

  @Test
  void siteBoundsIgnoreCommentsAndRefuseMissingOrInvertedCorners() throws Exception {
    Files.writeString(
        temp.resolve("site.ae"),
        "// bounds = { min = [1, 2, 3] max = [4, 5, 6] }\n"
            + "# bounds = { min = [10, 20, 30] max = [40, 50, 60] }\nsite test {}");
    assertEquals(Optional.empty(), SnapshotExtent.readSite(temp));
    Files.writeString(
        temp.resolve("site.ae"),
        "site test { bounds = { max = [9, 90, 19] min = [-10, -64, -20] } }");
    assertEquals(Optional.of(new SnapshotExtent(-10, -20, 10, 20)), SnapshotExtent.readSite(temp));
    Files.writeString(
        temp.resolve("site.ae"), "site test { bounds = { min = [10, 0, 0] max = [0, 90, 19] } }");
    assertEquals(Optional.empty(), SnapshotExtent.readSite(temp));
  }

  @Test
  void perSiteFilesAreNamedByTheSiteAndItsPath() {
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    var one = AssetArchiveStore.forSite(preferences, Path.of("/sites/a/east"), "East");
    var two = AssetArchiveStore.forSite(preferences, Path.of("/sites/b/east"), "East");
    assertNotEquals(one.file(), two.file(), "two sites with one name keep their own choice");
    assertEquals(
        temp.resolve("config/asset-archives"), one.file().getParent().toAbsolutePath().normalize());
    assertTrue(one.file().getFileName().toString().startsWith("east-"));
    assertEquals(
        CommandTestHooks.NO_ARCHIVE_STORE,
        AssetArchiveStore.forSite(null, Path.of("/sites/a"), "x"));
  }
}
