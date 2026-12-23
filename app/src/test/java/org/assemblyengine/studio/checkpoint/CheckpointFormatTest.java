package org.assemblyengine.studio.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the bytes of `manifest.json` and `state.json`, which tests and earlier Studio versions read
/// by name, and their round-trip through a reopen.
class CheckpointFormatTest {
  private static final String CELLS_PATH = ".ae/scene/cells/" + "cd".repeat(32) + ".json";
  private static final String CELLS =
      """
      {"region":{"max":[15,15,15],"min":[0,0,0]},"runs":[\
      {"block":"minecraft:stone","held":false,"in_place":false,"length":4,"owner":"floor",\
      "properties":{},"role":"write","x":0,"y":0,"z":0}]}
      """;
  // A quote and a control character, which the manifest must escape. A site path cannot hold a
  // backslash (SiteFiles.inside refuses one), so these are the escapes a path can need.
  private static final String ODD_DESIGN = "odd \"q\" \u0007.ae";

  @TempDir Path temp;
  private Path cache;
  private Path site;

  @BeforeEach
  void layOutASite() throws IOException {
    cache = temp.resolve("cache");
    site = temp.resolve("quay");
    write("site.ae", "site quay {\n  language = 1\n}\n");
    write("floor.ae", "block floor {\n  source = \"roads/curve.txt\"\n}\n");
    write("data/roads/curve.txt", "curve\n");
    write("data/loose.txt", "named by nothing\n");
    write(".ae/earthworks/state.bin", "store\n");
    write(CELLS_PATH, CELLS);
    Files.createDirectories(site.resolve("data/solved"));
  }

  private CheckpointStore open() throws IOException {
    return CheckpointStore.open(cache, site);
  }

  private void write(String path, String text) throws IOException {
    var file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  private static String text(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  @Test
  void aManifestReadsBackEqualThroughAReopenAndKeepsItsExactBytes() throws Exception {
    var store = open();
    store.setStorePaths(List.of(".ae/earthworks"));

    var taken = store.create(Optional.of(CELLS_PATH));

    assertEquals(List.of(".ae/earthworks"), taken.storePaths());
    assertEquals(Optional.of(List.of("data/solved")), taken.solveDirectories());
    assertTrue(taken.hasDesignCells());
    assertEquals(Optional.of(taken), open().current());
    var digests = taken.digests();
    assertEquals(
        "{\"format\":3,\"id\":1,\"created\":\""
            + taken.created()
            + "\",\"design\":[{\"path\":\"floor.ae\",\"sha256\":\""
            + digests.get("floor.ae")
            + "\"},{\"path\":\"site.ae\",\"sha256\":\""
            + digests.get("site.ae")
            + "\"}],\"data\":[{\"path\":\"data/roads/curve.txt\",\"sha256\":\""
            + digests.get("data/roads/curve.txt")
            + "\"}],\"known_data\":[\"data/loose.txt\",\"data/roads/curve.txt\"]"
            + ",\"store_paths\":[\".ae/earthworks\"]"
            + ",\"store\":[{\"path\":\".ae/earthworks/state.bin\",\"sha256\":\""
            + digests.get(".ae/earthworks/state.bin")
            + "\"}],\"solve_directories\":[\"data/solved\"],\"design_cells\":true}\n",
        text(taken.directory().resolve("manifest.json")));
  }

  @Test
  void aPathWithAQuoteAndAControlCharacterRoundTrips() throws Exception {
    write(ODD_DESIGN, "block odd {\n}\n");

    var taken = open().create(Optional.empty());

    assertTrue(taken.contains(ODD_DESIGN));
    var manifest = text(taken.directory().resolve("manifest.json"));
    assertTrue(manifest.contains("{\"path\":\"odd \\\"q\\\" \\u0007.ae\",\"sha256\":"), manifest);
    var reopened = open().current().orElseThrow();
    assertEquals(taken, reopened);
    assertEquals("block odd {\n}\n", reopened.text(ODD_DESIGN));
  }

  @Test
  void anUnknownManifestFormatIsRefused() throws Exception {
    var taken = open().create(Optional.empty());
    var manifest = taken.directory().resolve("manifest.json");
    Files.writeString(manifest, text(manifest).replace("\"format\":3", "\"format\":4"));

    var refused = assertThrows(IOException.class, this::open);

    assertTrue(refused.getMessage().startsWith("Unknown checkpoint format"), refused.getMessage());
  }

  /// Format 2 listed only the kits that a design named.
  @Test
  void aFormatTwoManifestStillReadsAndHoldsNoUnnamedKit() throws Exception {
    write("data/kits/Old-1.aekit", "# a kit no design names\n");
    var taken = open().create(Optional.empty());
    var manifest = taken.directory().resolve("manifest.json");
    var entry =
        "{\"path\":\"data/kits/Old-1.aekit\",\"sha256\":\""
            + taken.digests().get("data/kits/Old-1.aekit")
            + "\"},";
    var written = text(manifest);
    assertTrue(written.contains(entry), written);
    Files.writeString(manifest, written.replace(entry, "").replace("\"format\":3", "\"format\":2"));

    var read = open().current().orElseThrow();

    assertEquals(List.of("data/roads/curve.txt"), read.dataFiles());
    assertTrue(read.knownData().contains("data/kits/Old-1.aekit"));
  }

  @Test
  void aDuplicatePathEntryIsRefused() throws Exception {
    var taken = open().create(Optional.empty());
    var manifest = taken.directory().resolve("manifest.json");
    var original = text(manifest);
    var entry = "{\"path\":\"site.ae\",\"sha256\":\"" + taken.digests().get("site.ae") + "\"}";
    Files.writeString(manifest, original.replace(entry, entry + "," + entry));

    var refused = assertThrows(IOException.class, this::open);

    assertEquals("Invalid checkpoint file: site.ae", refused.getMessage());
  }

  @Test
  void aTentativeStateNamesItsRetainedCheckpointsAndKeepsThemAcrossAReopen() throws Exception {
    var store = open();
    var first = store.create(Optional.empty());
    write("floor.ae", "accepted\n");
    var second = store.accept(Optional.empty());

    var turn = store.createTentative(Optional.empty());

    assertEquals(
        "{\"current\":"
            + turn.id()
            + ",\"previous\":null,\"next\":"
            + (turn.id() + 1)
            + ",\"tentative\":true,\"retained_current\":"
            + second.id()
            + ",\"retained_previous\":"
            + first.id()
            + "}\n",
        text(store.directory().resolve("state.json")));
    var reopened = open();
    assertTrue(reopened.isTentative());
    reopened.discardTentative();
    assertEquals(Optional.of(second), reopened.current());
    assertEquals(Optional.of(first), reopened.previous());
    assertEquals(
        "{\"current\":"
            + second.id()
            + ",\"previous\":"
            + first.id()
            + ",\"next\":"
            + (turn.id() + 1)
            + ",\"tentative\":false,\"retained_current\":null,\"retained_previous\":null}\n",
        text(store.directory().resolve("state.json")));
  }

  @Test
  void aHeldReviewRoundTripsAcrossAReopen() throws Exception {
    var store = open();
    var before = store.create(Optional.empty());
    write("floor.ae", "accepted\n");
    var accepted = store.accept(Optional.empty());
    var replay = store.retainAcceptance(List.of("floor.ae"));

    store.replayReview(replay, false, null);

    var state = Json.object(Json.read(store.directory().resolve("state.json")));
    assertEquals(before.id(), state.get("current"));
    var held = Json.object(state.get("held_review"));
    assertEquals(accepted.id(), held.get("accepted"));
    assertEquals(List.of("floor.ae"), held.get("paths"));
    var reopened = open();
    assertEquals(Optional.of(replay), reopened.heldReview());
    assertEquals(Optional.of(before), reopened.current());
    assertTrue(reopened.previous().isEmpty());
  }
}
