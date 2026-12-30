package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldSnapshotFactsTest {
  private static final Map<String, Long> BOX =
      Map.of("cx", 0L, "cz", 0L, "count_x", 1L, "count_z", 1L);
  private static final String DIMENSION = "minecraft:overworld";
  @TempDir Path root;
  private WorldFormat world;

  @BeforeEach
  void prepare() throws IOException {
    root = root.toRealPath();
    Path store = Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    world = WorldFormat.read(root, "hall", "bay");
  }

  private String write(String folder, Map<String, ?> fields) throws IOException {
    Path directory = Files.createDirectories(root.resolve(".ae-world").resolve(folder));
    Path file = Files.writeString(directory.resolve("capture"), CanonicalJson.encode(fields));
    String id = SiteArtifacts.digest(RecordReader.fingerprint(file));
    Files.move(file, directory.resolve(id + ".json"));
    return id;
  }

  private String snapshot(long tick) throws IOException {
    var chunk = Map.of("chunk", List.of(0L, 0L), "status", "ungenerated");
    return write(
        "snapshots",
        Map.of(
            "box",
            BOX,
            "chunks",
            List.of(chunk),
            "dimension",
            DIMENSION,
            "height",
            16L,
            "min_y",
            -64L,
            "tick",
            tick));
  }

  @Test
  void readsWorldSnapshotsAndTiledManifestsByTheirOwnDigest() throws IOException {
    String id = snapshot(42);
    String manifest =
        write(
            "manifests",
            Map.of(
                "dimension",
                DIMENSION,
                "height",
                16L,
                "min_y",
                -64L,
                "tick",
                42L,
                "tiles",
                List.of(Map.of("box", BOX, "digest", id))));
    for (String digest : List.of(id, manifest)) {
      assertEquals(
          new SiteArtifacts.SnapshotFacts(42, DIMENSION),
          SiteArtifacts.snapshotFacts(world, digest));
      assertEquals(42L, SiteArtifacts.snapshotTick(world, digest));
      assertNull(SiteArtifacts.snapshotFacts(world, "sha256:" + digest));
      assertNull(SiteArtifacts.snapshotFacts(root, digest));
    }
    Files.writeString(root.resolve(".ae-world/manifests").resolve(manifest + ".json"), "{}");
    assertNull(SiteArtifacts.snapshotFacts(world, manifest));
    assertEquals(42L, SiteArtifacts.snapshotTick(world, id));
  }

  @Test
  void doesNotReuseFactsAcrossRootsOrFallBackToSiteFiles() throws IOException {
    String id = snapshot(43);
    assertEquals(43L, SiteArtifacts.snapshotTick(world, id));
    Path file = root.resolve(".ae-world/snapshots").resolve(id + ".json");
    Path old = Files.createDirectories(root.resolve(".ae/snapshots")).resolve(file.getFileName());
    Files.move(file, old);
    assertNull(SiteArtifacts.snapshotFacts(world, id));
    assertEquals(43L, SiteArtifacts.snapshotTick(root, id));
    assertNull(SiteArtifacts.snapshotFacts(world, id));
    Files.copy(old, file);
    Files.writeString(file, Files.readString(file).replace("43", "44"));
    assertNull(SiteArtifacts.snapshotFacts(world, id));
    Files.delete(file);
    Files.createSymbolicLink(file, old);
    assertNull(SiteArtifacts.snapshotFacts(world, id));
  }

  @Test
  void refusesAmbiguousLinkedAndInterruptedStores() throws IOException {
    String id = snapshot(44);
    Path duplicate =
        Files.createDirectories(root.resolve(".ae-world/manifests")).resolve(id + ".json");
    Files.createFile(duplicate);
    assertNull(SiteArtifacts.snapshotFacts(world, id));
    Files.delete(duplicate);
    Path folder = root.resolve(".ae-world/snapshots");
    Path outside = Files.move(folder, root.resolve("other"));
    Files.createSymbolicLink(folder, outside);
    assertNull(SiteArtifacts.snapshotFacts(world, id));
    Files.delete(folder);
    Files.move(outside, folder);
    Files.createFile(root.resolve(".ae-conversion"));
    assertNull(SiteArtifacts.snapshotFacts(world, id));
  }

  @Test
  void rejectsUnknownMembersBeforeReadingTheirValues() throws IOException {
    String digest = "a".repeat(64);
    var scope = ArtifactScope.world(world);
    for (Path directory : List.of(scope.snapshots(), scope.manifests())) {
      Files.createDirectory(directory);
      // Reading this value would exceed the nesting limit.
      Files.writeString(directory.resolve(digest + ".json"), "{\"extra\":" + "[".repeat(1000));
      var failure =
          assertThrows(
              IllegalArgumentException.class, () -> WorldSnapshotFacts.read(scope, digest));
      assertEquals("Unexpected snapshot member", failure.getMessage());
      Files.delete(directory.resolve(digest + ".json"));
    }
  }

  @Test
  void rejectsMalformedFactsEvenWithMatchingFileHashes() throws IOException {
    var tile = Map.of("box", BOX, "digest", "a".repeat(64));
    for (var fields :
        List.of(
            Map.of(
                "dimension",
                DIMENSION,
                "height",
                16L,
                "min_y",
                0L,
                "tick",
                -1L,
                "tiles",
                List.of(tile)),
            Map.of(
                "dimension",
                "invalid",
                "height",
                16L,
                "min_y",
                0L,
                "tick",
                42L,
                "tiles",
                List.of(tile)),
            Map.of(
                "dimension",
                DIMENSION,
                "height",
                17L,
                "min_y",
                0L,
                "tick",
                42L,
                "tiles",
                List.of(tile)),
            Map.of(
                "dimension",
                DIMENSION,
                "height",
                16L,
                "min_y",
                0L,
                "tick",
                42L,
                "tiles",
                List.of())))
      assertNull(SiteArtifacts.snapshotFacts(world, write("manifests", fields)));
  }
}
