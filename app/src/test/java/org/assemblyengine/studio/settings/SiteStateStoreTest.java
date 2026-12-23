package org.assemblyengine.studio.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.studio.contracts.DiskOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteStateStoreTest {
  @TempDir Path temp;

  private Path root() {
    return temp.resolve("config").resolve("sites");
  }

  private Path site(String name) throws IOException {
    var site = Files.createDirectories(temp.resolve(name));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    return site;
  }

  private static SiteState full() {
    var regions = new LinkedHashMap<String, SiteState.Region>();
    regions.put("spawn", new SiteState.Region("minecraft:overworld", -2, 3, 4, 5));
    regions.put("the nether hub", new SiteState.Region("minecraft:the_nether", 0, 0, 1, 1));
    return new SiteState(
        Path.of("/machine/servers.json").toAbsolutePath(),
        "main",
        new SiteState.ServerFacts(true, 25575),
        new SiteState.Region("minecraft:overworld", -1, 2, 3, 4),
        regions,
        new SiteState.View(
            new SiteState.Camera(14.5, -3.25, 1e7 + 0.125, 2.53, 0.5236, 32.0),
            SiteState.View.FRAMING_GENERATION,
            "ELEVATION",
            true,
            -12,
            new SiteState.Slice(
                72, new SiteState.SliceFrame(1, 15, -4, 4, 2, 8, true, 1.5, -3, 8, 21)),
            new SiteState.Slice(11, null),
            new SiteState.Selection("plots/yard.ae", "grade", "pads", 1, "level")),
        new SiteState.Layers(false, true, false, true, false),
        new SiteState.Tabs(
            List.of(
                new SiteState.OpenTab("site.ae", 1, 1),
                new SiteState.OpenTab("plots/yard.ae", 14, 3),
                new SiteState.OpenTab("plots/odd \"name\".ae", 2, 9)),
            "plots/yard.ae"),
        new SiteState.Planned(
            "p-0123456789abcdef", "a".repeat(64), 1794900000000L, "c".repeat(64), "d".repeat(64)),
        new SiteState.Window(
            new SiteState.Bounds(-1400, 60, 1300, 820), new SiteState.Bounds(-1440, 0, 1440, 900)),
        java.util.Map.of(
            "p-0123456789abcdef",
            new SiteState.Dated(1794900000000L, SiteState.DateSource.CONFIRMED, ""),
            // The run that made this plan found every cell of its elements in place.
            "p-0041afa87b000a31",
            new SiteState.Dated(1794900030000L, SiteState.DateSource.CONFIRMED, "", true),
            "r-000000000001",
            new SiteState.Dated(
                1794900060000L, SiteState.DateSource.SEEN, "p-0123456789abcdef apply")),
        Set.of("earthworks/kept-areas", "earthworks/work-limit"));
  }

  @Test
  void everyFieldRoundTrips() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    store.save(full());
    assertEquals(full(), SiteStateStore.open(root(), site("one")).load());
  }

  /// A confirmation saved before Studio kept what the run named, or of a run that named a file by a
  /// shorter selector, has no snapshot or block list.
  @Test
  void aPlanConfirmationWithoutItsInputsRoundTrips() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    var bare = new SiteState.Planned("p-0123456789abcdef", "a".repeat(64), 5);
    store.save(SiteState.empty().withPlanned(bare));
    var loaded = SiteStateStore.open(root(), site("one")).load().planned();
    assertEquals(bare, loaded);
    assertEquals(null, loaded.snapshot());
    assertEquals(null, loaded.registry());
  }

  @Test
  void eachStageChoiceRoundTripsWithItsOwnTimeAndManifest() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    var first = staged(0, "a", "b", "c");
    var recent = staged(5, "a", "b", "c").retaining(first);
    store.save(SiteState.empty().withPlanned(recent));
    var restored = store.load().planned();
    assertEquals(recent, restored);
    assertEquals(first, restored.confirmationOf(restored.alternatives().getFirst()));

    var text = Files.readString(store.file());
    Files.writeString(store.file(), text.replace(first.manifestFingerprint(), "unknown"));
    assertEquals(staged(5, "a", "b", "c"), store.load().planned());
  }

  @Test
  void unavailableStageEvidenceDoesNotLoadAsALegacyConfirmation() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    var unknown = staged(5, "a", "b", "c").withStage(SiteState.StageChoice.UNKNOWN, List.of());
    store.save(SiteState.empty().withPlanned(unknown));
    assertEquals(unknown, store.load().planned());
  }

  @Test
  void stageChoicesAreBoundedAndOnlyFollowTheSameExactInputs() {
    var current = staged(0, "a", "b", "c");
    int count = SiteState.Planned.MAX_ALTERNATIVES + 2;
    for (int limit = 1; limit <= count; limit++)
      current = staged(limit, "a", "b", "c").retaining(current);
    assertEquals(SiteState.Planned.MAX_ALTERNATIVES, current.alternatives().size());
    assertEquals(count - 1, current.alternatives().getFirst().stageLimit());
    assertEquals(2, current.alternatives().getLast().stageLimit());

    var older = current.confirmationOf(current.alternatives().getLast()).retaining(current);
    assertEquals(current.createdAt(), older.latestConfirmationAt());
    assertTrue(older.alreadyObserved(staged(count, "a", "b", "c")));
    assertTrue(staged(5, "d", "b", "c").retaining(current).alternatives().isEmpty());
    assertTrue(staged(5, "a", "d", "c").retaining(current).alternatives().isEmpty());
    assertTrue(staged(5, "a", "b", "d").retaining(current).alternatives().isEmpty());
  }

  private static SiteState.Planned staged(
      int limit, String design, String snapshot, String registry) {
    String id = "p-%016x".formatted(limit);
    return new SiteState.Planned(
            id,
            design.repeat(64),
            limit + 1L,
            snapshot.repeat(64),
            registry.repeat(64),
            "sha256:" + "%064x".formatted(limit))
        .withStage(new SiteState.StageChoice(limit), List.of());
  }

  @Test
  void onlyTheNewestDatesAreKept() {
    var many = new java.util.HashMap<String, SiteState.Dated>();
    for (int i = 0; i < SiteState.MAX_DATES + 10; i++)
      many.put("r-" + i, new SiteState.Dated(i, SiteState.DateSource.SEEN, "p apply"));
    var kept = SiteState.empty().withDates(many).dates();
    assertEquals(SiteState.MAX_DATES, kept.size());
    assertTrue(kept.containsKey("r-" + (SiteState.MAX_DATES + 9)));
    assertFalse(kept.containsKey("r-0"));
  }

  @Test
  void aViewWithNoCameraOrCutRoundTrips() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    var state =
        SiteState.empty()
            .withView(new SiteState.View(null, null, "SCENE", false, null, null, null, null));
    store.save(state);
    var read = store.load();
    assertEquals(state, read);
    assertNull(read.view().camera());
    assertNull(read.view().cutHeight());
    assertNull(read.view().framingGeneration());
    assertFalse(Files.readString(store.file()).contains("framingGeneration"));
  }

  @Test
  void cameraAndFramingGenerationAreWrittenTogether() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    store.save(full());
    var text = Files.readString(store.file());
    assertTrue(text.contains("\"framingGeneration\": " + SiteState.View.FRAMING_GENERATION));
    assertEquals(SiteState.View.FRAMING_GENERATION, store.load().view().framingGeneration());
  }

  @Test
  void theElementSeenThroughToIsSavedWithTheViewAndAbsentFromOlderFiles() throws Exception {
    var store =
        storeWith(
            """
            {"format": 1, "view": {"mode": "SCENE", "seeThrough": true}}
            """);
    assertNull(store.load().view().seeThroughElement());

    var view =
        new SiteState.View(null, null, "SCENE", false, null, null, null, null, null, "tunnel");
    store.save(SiteState.empty().withView(view));
    assertEquals(view, store.load().view());
    assertTrue(Files.readString(store.file()).contains("\"seeThroughElement\": \"tunnel\""));
  }

  @Test
  void anUnversionedCameraRemainsUnversionedUntilTheWindowFramesIt() throws Exception {
    var store =
        storeWith(
            """
            {"format": 1, "view": {
              "camera": {"x": 800.9, "y": 68, "z": 800.4, "yaw": 1, "pitch": 0.5, "distance": 19},
              "mode": "PLAN", "seeThrough": true, "cutHeight": 72}}
            """);
    var view = store.load().view();
    assertEquals(new SiteState.Camera(800.9, 68, 800.4, 1, 0.5, 19), view.camera());
    assertNull(view.framingGeneration());
    store.save(SiteState.empty().withView(view));
    assertEquals(view, store.load().view());
    assertFalse(Files.readString(store.file()).contains("framingGeneration"));
  }

  @Test
  void theServersFileIsRememberedByItsPathAndTheServerByItsName() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    var file = temp.resolve("machine/../machine/servers.json");
    store.save(SiteState.empty().withServers(file, "sandbox", null));
    var read = SiteStateStore.open(root(), site("one")).load();
    assertEquals(temp.resolve("machine/servers.json").toAbsolutePath(), read.serversFile());
    assertEquals("sandbox", read.server());
    assertNull(read.serverFacts(), "nothing was read from the file, so nothing is known of it");

    // What the file said of the server is kept beside its name, and goes when the name does.
    var facts = new SiteState.ServerFacts(true, 25575);
    store.save(read.withServers(file, "sandbox", facts));
    var known = SiteStateStore.open(root(), site("one")).load();
    assertEquals(facts, known.serverFacts());
    assertEquals(facts, known.withServer("sandbox").serverFacts());
    assertNull(known.withServer("live").serverFacts());
    assertNull(known.withServer(null).serverFacts());
    var text = Files.readString(store.file());
    assertTrue(text.contains("\"serverSandbox\": true"), text);
    assertTrue(text.contains("\"serverPort\": 25575"), text);
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalArgumentException.class,
        () ->
            new SiteState(
                Path.of("servers.json"), null, null, null, Map.of(), null, null, null, null, null));
  }

  @Test
  void nothingIsCreatedUntilTheFirstSave() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    assertEquals(SiteState.empty(), store.load());
    assertFalse(Files.exists(root()));
    assertFalse(Files.exists(store.directory()));
  }

  @Test
  void theFileCarriesAFormatNumberAndLeavesNoTemporaryFile() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));
    store.save(full());
    store.save(full().withServer("other"));
    var text = Files.readString(store.file());
    assertTrue(text.contains("\"format\": 1"), text);
    assertTrue(text.contains("\"server\": \"other\""), text);
    assertTrue(text.contains("\"serversFile\": "), text);
    try (Stream<Path> files = Files.list(store.directory())) {
      assertEquals(List.of("state.json"), files.map(p -> p.getFileName().toString()).toList());
    }
  }

  @Test
  void aFolderNameIsReadableAndKeyedByThePath() throws Exception {
    var store = SiteStateStore.open(root(), site("My Site!"));
    assertTrue(store.directory().getFileName().toString().matches("my-site-[0-9a-f]{32}"));
    assertEquals(root().toAbsolutePath().normalize(), store.directory().getParent());
  }

  @Test
  void twoSitesAreKeptApartEvenWithOneName() throws Exception {
    var first = site("a/site");
    var second = site("b/site");
    var one = SiteStateStore.open(root(), first);
    var two = SiteStateStore.open(root(), second);
    assertNotEquals(one.directory(), two.directory());
    one.save(SiteState.empty().withServer("alpha"));
    two.save(SiteState.empty().withServer("beta"));
    assertEquals("alpha", SiteStateStore.open(root(), first).load().server());
    assertEquals("beta", SiteStateStore.open(root(), second).load().server());
  }

  @Test
  void aSymlinkedSitePathSharesTheStore() throws Exception {
    var real = site("real");
    var link = temp.resolve("link");
    Files.createSymbolicLink(link, real);
    var byLink = SiteStateStore.open(root(), link);
    var byPath = SiteStateStore.open(root(), real);
    assertEquals(byPath.directory(), byLink.directory());
    assertEquals(real.toRealPath(), byLink.site());
    byLink.save(SiteState.empty().withServer("main"));
    assertEquals("main", byPath.load().server());
  }

  @Test
  void aSiteThatCannotBeResolvedIsKeyedByItsPath() {
    var gone = temp.resolve("gone");
    assertEquals(
        SiteStateStore.open(root(), gone).directory(),
        SiteStateStore.open(root(), gone.resolve("..").resolve("gone")).directory());
  }

  private SiteStateStore storeWith(String json) throws IOException {
    var store = SiteStateStore.open(root(), site("one"));
    Files.createDirectories(store.directory());
    Files.writeString(store.file(), json, StandardCharsets.UTF_8);
    return store;
  }

  @Test
  void unknownFieldsAreIgnoredAndTheRestIsKept() throws Exception {
    var store =
        storeWith(
            """
            {"format": 1, "future": {"a": [1, 2]}, "server": "main",
             "layers": {"world": false, "hologram": true},
             "tabs": {"open": [{"file": "site.ae", "line": 4, "column": 2, "pinned": true}],
                      "active": "site.ae", "split": "vertical"}}
            """);
    var read = store.load();
    assertEquals("main", read.server());
    assertEquals(new SiteState.Layers(false, true, true, true, true), read.layers());
    assertEquals(
        new SiteState.Tabs(List.of(new SiteState.OpenTab("site.ae", 4, 2)), "site.ae"),
        read.tabs());
  }

  @Test
  void aMalformedFieldIsSkippedWithoutLosingTheOthers() throws Exception {
    var store =
        storeWith(
            """
            {"format": 1,
             "serversFile": "relative/servers.json",
             "serverSandbox": true,
             "serverPort": 0,
             "server": "Not A Name",
             "region": {"dimension": "minecraft:overworld", "chunkX": 0, "chunkZ": 0,
                        "countX": 0, "countZ": 2},
             "regions": {"good": {"dimension": "minecraft:overworld", "chunkX": 1, "chunkZ": 2,
                                  "countX": 3, "countZ": 4},
                         "bad": {"dimension": 7},
                         "worse": "text"},
             "view": {"camera": {"x": 1, "y": 2, "z": "three", "yaw": 0, "pitch": 0, "distance": 9},
                      "mode": "PLAN", "seeThrough": "yes", "cutHeight": 1.5},
             "layers": {"world": "no", "design": false, "plan": 0, "findings": null},
             "tabs": {"open": ["site.ae",
                               {"file": "../outside.ae"},
                               {"file": "/etc/passwd"},
                               {"file": "a\\\\b.ae"},
                               {"file": "ok.ae", "line": 0, "column": "x"},
                               {"file": "ok.ae", "line": 7, "column": 1},
                               {"file": "plots/yard.ae", "line": 3, "column": 5}],
                      "active": "plots/missing.ae"}}
            """);
    var read = store.load();
    assertNull(read.serversFile());
    assertNull(read.serverFacts());
    assertNull(read.server());
    assertNull(read.region());
    assertEquals(
        Map.of("good", new SiteState.Region("minecraft:overworld", 1, 2, 3, 4)), read.regions());
    // The view keeps its mode though its camera does not read; both options fall back.
    assertEquals(
        new SiteState.View(null, null, "PLAN", false, null, null, null, null), read.view());
    assertEquals(new SiteState.Layers(true, false, true, true, true), read.layers());
    assertEquals(
        List.of(new SiteState.OpenTab("ok.ae", 7, 1), new SiteState.OpenTab("plots/yard.ae", 3, 5)),
        read.tabs().open());
    assertNull(read.tabs().active());
  }

  @Test
  void textThatIsNotJsonReadsAsNothingAndIsSetAsideBeforeTheNextSave() throws Exception {
    var store = storeWith("{ this is not json");
    assertEquals(SiteState.empty(), store.load());
    store.save(SiteState.empty().withServer("main"));
    assertEquals(
        "{ this is not json", Files.readString(store.directory().resolve("state.json.unreadable")));
    assertEquals("main", store.load().server());
  }

  @Test
  void anotherFormatNumberReadsAsNothingAndIsKept() throws Exception {
    var newer = "{\"format\": 2, \"server\": \"main\"}";
    var store = storeWith(newer);
    assertEquals(SiteState.empty(), store.load());
    store.save(SiteState.empty());
    assertEquals(newer, Files.readString(store.directory().resolve("state.json.unreadable")));
  }

  @Test
  void aTopLevelValueThatIsNotAnObjectReadsAsNothing() throws Exception {
    assertEquals(SiteState.empty(), storeWith("[1, 2]").load());
    assertEquals(SiteState.empty(), storeWith("").load());
  }

  @Test
  void aSaveWritesNothingOutsideItsOwnFolder() throws Exception {
    var site = site("one");
    var before = listing(temp);
    var store = SiteStateStore.open(root(), site);
    store.save(full());
    store.load();
    var after = listing(temp);
    var created = after.keySet().stream().filter(path -> !before.containsKey(path)).toList();
    assertFalse(created.isEmpty());
    var config = temp.resolve("config").toRealPath();
    for (var path : created) assertTrue(Path.of(path).startsWith(config), path);
    // What was there is as it was, the site included.
    before.forEach((path, content) -> assertEquals(content, after.get(path), path));
  }

  /// Every file under `directory` by real path, with its content, and every folder as null.
  private static Map<String, String> listing(Path directory) throws IOException {
    try (Stream<Path> all = Files.walk(directory)) {
      return all.collect(
          Collectors.toMap(
              path -> {
                try {
                  return path.toRealPath().toString();
                } catch (IOException e) {
                  throw new IllegalStateException(e);
                }
              },
              path -> {
                try {
                  return Files.isDirectory(path) ? "" : Files.readString(path);
                } catch (IOException e) {
                  throw new IllegalStateException(e);
                }
              }));
    }
  }

  @Test
  void theStatesDirectoryIsBesideThePreferences() {
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    assertEquals(
        temp.resolve("config").resolve("sites").toAbsolutePath().normalize(),
        preferences.siteStatesDirectory());
  }

  @Test
  void aSavedStateIsForcedBeforeItReplacesTheFileAndTheFolderAfter() throws Exception {
    var store = SiteStateStore.open(root(), site("one"));

    var order = DiskOrder.record(() -> store.save(full()));

    assertEquals(
        List.of("forced", "moved", "synced"),
        order.of(store.file()).stream().map(step -> step.split(" ")[0]).toList());
  }
}
