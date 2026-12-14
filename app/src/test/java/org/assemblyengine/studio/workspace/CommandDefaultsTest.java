package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.Dates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandDefaultsTest {
  private static final String PLAN_A = "p-aaaaaaaaaaaaaaaa";
  private static final String PLAN_B = "p-bbbbbbbbbbbbbbbb";
  @TempDir Path temp;

  static CommandDefaults defaults(Path site, Map<String, List<String>> renders) {
    return new CommandDefaults(
        site,
        List.of(),
        List.of(),
        List.of(PLAN_A, PLAN_B),
        List.of("r-000000000002", "r-000000000001"),
        List.of("r-000000000002"),
        Map.of(),
        renders,
        // Beside the site, never in it: a servers file holds keys.
        site.resolveSibling("servers.json"),
        List.of(),
        "",
        null,
        Map.of(),
        AssetArchiveStore.NONE,
        "",
        new InspectorStore(null),
        "",
        "",
        PLAN_A,
        "r-000000000002");
  }

  private static String digest(char c) {
    return String.valueOf(c).repeat(64);
  }

  private static void store(Path file, Instant modified) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, "{}");
    Files.setLastModifiedTime(file, FileTime.from(modified));
  }

  private Path site() throws IOException {
    return Files.createDirectories(temp.resolve("site"));
  }

  @Test
  void receiptSequenceNumbersStayWholeWhilePlanIdsUseTheirPrefix() {
    assertEquals("r-1", CommandDefaults.shortId("r-000000000001"));
    assertEquals("r-2", CommandDefaults.shortId("r-000000000002"));
    assertEquals("p-aaaaaaaa", CommandDefaults.shortId(PLAN_A));
  }

  @Test
  void wholeSiteManifestsComeBeforeSnapshotTilesAndEachKindIsNewestFirst() throws IOException {
    var site = site();
    var now = Instant.parse("2026-11-17T10:00:00Z");
    store(site.resolve(".ae/snapshots/" + digest('a') + ".json"), now.plusSeconds(500));
    store(site.resolve(".ae/manifests/" + digest('b') + ".json"), now);
    store(site.resolve(".ae/manifests/" + digest('c') + ".json"), now.plusSeconds(10));
    store(site.resolve(".ae/registry/" + digest('d') + ".json"), now);
    store(site.resolve(".ae/registry/" + digest('e') + ".json"), now.plusSeconds(1));

    var loaded = CommandDefaults.load(site, null, null, null, null, null);

    assertEquals(List.of(digest('c'), digest('b'), digest('a')), loaded.snapshots());
    assertEquals(digest('c'), loaded.snapshot());
    assertEquals(List.of(digest('e'), digest('d')), loaded.registries());
    assertEquals(digest('e'), loaded.registry());
    // Labels carry the one interface date, in the machine's own time zone, without a zone suffix.
    assertEquals(
        "File modified " + Dates.format(now.plusSeconds(10)) + " · Whole site · cccccccc",
        loaded.labels().get(digest('c')));
    assertEquals(
        "File modified " + Dates.format(now.plusSeconds(500)) + " · Tile · aaaaaaaa",
        loaded.labels().get(digest('a')));
    assertEquals(
        "File modified " + Dates.format(now.plusSeconds(1)) + " · eeeeeeee",
        loaded.labels().get(digest('e')));
  }

  @Test
  void aTileItsFetchManifestNamesIsOfferedOnceAsTheWholeSite() throws IOException {
    var site = site();
    var now = Instant.parse("2026-11-17T10:00:00Z");
    // One fetch writes its manifest and the tile it names in the same minute.
    store(site.resolve(".ae/snapshots/" + digest('a') + ".json"), now);
    var manifest = site.resolve(".ae/manifests/" + digest('b') + ".json");
    store(manifest, now);
    Files.writeString(
        manifest,
        "{\"tiles\":[{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},"
            + "\"digest\":\""
            + digest('a')
            + "\"}]}");
    // A tile no manifest names, as an older fetch left it, stays on offer.
    store(site.resolve(".ae/snapshots/" + digest('c') + ".json"), now.minusSeconds(60));

    var loaded = CommandDefaults.load(site, null, null, null, null, null);
    assertEquals(List.of(digest('b'), digest('c')), loaded.snapshots());

    // The tile in use stays, so the chooser can show what the site has now.
    var inUse = new LanguageContext(1, new LanguageContext.Input(digest('a'), "client"), null);
    assertEquals(
        List.of(digest('b'), digest('a'), digest('c')),
        CommandDefaults.load(site, null, inUse, null, null, null).snapshots());

    // So does the tile remembered as chosen for the site, while the engine uses another.
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteContext(site, digest('a'), null);
    assertEquals(
        List.of(digest('b'), digest('a'), digest('c')),
        CommandDefaults.load(site, preferences, null, null, null, null).snapshots());
    assertEquals(
        List.of(digest('a')),
        StoredInputs.choices(
                List.of(new StoredInputs.Stored(digest('a'), "snapshot", now, true)),
                null,
                digest('a'))
            .stream()
            .map(StoredInputs.Stored::digest)
            .toList());
  }

  @Test
  void planIdentityIncludesItsRecordedApplyState() throws IOException {
    var site = site().toRealPath();
    for (var source :
        List.of(
            Path.of("src/test/resources/contracts/plan-directory/one-box/.ae/plans"),
            Path.of("src/test/resources/contracts/receipt-store/applied/receipts"))) {
      Path destination =
          source.endsWith("plans") ? site.resolve(".ae/plans") : site.resolve("receipts");
      try (var files = Files.walk(source)) {
        for (var file : files.toList()) {
          var target = destination.resolve(source.relativize(file));
          if (Files.isDirectory(file)) Files.createDirectories(target);
          else Files.copy(file, target);
        }
      }
    }
    assertEquals(
        org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status.RECORDED,
        org.assemblyengine.studio.artifacts.ReceiptStoreInspection.inspect(site).status());
    var loaded = CommandDefaults.load(site, null, null, null, null, null);
    assertTrue(loaded.labels().get("p-49bcd844612d72ac").contains(" · p-49bcd844 · "));
    assertTrue(loaded.labels().get("p-49bcd844612d72ac").endsWith("Apply recorded"));
    assertEquals(loaded.labels(), loaded.selected("p-49bcd844612d72ac", null).labels());
    // The plan was made from the fixture's snapshot. A site that uses that one adds nothing to the
    // label, and a site that has moved to another says so, since Apply still takes the plan.
    String made = "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
    var same = new LanguageContext(1, new LanguageContext.Input(made, "client"), null);
    assertEquals(
        loaded.labels(), CommandDefaults.load(site, null, same, null, null, null).labels());
    var moved = new LanguageContext(1, new LanguageContext.Input("f".repeat(64), "client"), null);
    assertTrue(
        CommandDefaults.load(site, null, moved, null, null, null)
            .labels()
            .get("p-49bcd844612d72ac")
            .endsWith("Apply recorded · Another world snapshot"));
    var recorded = new SiteState.Planned("p-49bcd844612d72ac", "e".repeat(64), 1000);
    var confirmed =
        CommandDefaults.load(site, null, null, null, null, SiteState.empty().withPlanned(recorded));
    assertTrue(
        confirmed
            .labels()
            .get(recorded.planId())
            .startsWith("Confirmed " + Dates.format(Instant.ofEpochMilli(1000))));
    // Create plan gave the same plan for the snapshot the site moved to, so the label has nothing
    // to add. A confirmation older than the manifest says nothing of the plan as it is now.
    long written =
        Files.getLastModifiedTime(site.resolve(".ae/plans/p-49bcd844612d72ac/manifest.json"))
            .toMillis();
    var later =
        new SiteState.Planned(
            "p-49bcd844612d72ac", "e".repeat(64), written + 1, "f".repeat(64), null);
    assertTrue(
        CommandDefaults.load(site, null, moved, null, null, SiteState.empty().withPlanned(later))
            .labels()
            .get("p-49bcd844612d72ac")
            .endsWith("Apply recorded"));
    var earlier =
        new SiteState.Planned(
            "p-49bcd844612d72ac", "e".repeat(64), written - 1, "f".repeat(64), null);
    assertTrue(
        CommandDefaults.load(site, null, moved, null, null, SiteState.empty().withPlanned(earlier))
            .labels()
            .get("p-49bcd844612d72ac")
            .endsWith("Apply recorded · Another world snapshot"));
  }

  @Test
  void acceptedContextThenRememberedThenNewestSelectsWithoutReorderingTheList() throws IOException {
    var site = site();
    var now = Instant.parse("2026-11-17T10:00:00Z");
    for (char c : "abc".toCharArray())
      store(site.resolve(".ae/manifests/" + digest(c) + ".json"), now.plusSeconds(c - 'a'));
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteContext(site, digest('b'), null);

    var remembered = CommandDefaults.load(site, preferences, null, null, null, null);
    assertEquals(digest('b'), remembered.snapshot());
    assertEquals(List.of(digest('c'), digest('b'), digest('a')), remembered.snapshots());

    var accepted = new LanguageContext(3, new LanguageContext.Input(digest('a'), "client"), null);
    var session = CommandDefaults.load(site, preferences, accepted, null, null, null);
    assertEquals(digest('a'), session.snapshot());
    assertEquals(List.of(digest('c'), digest('b'), digest('a')), session.snapshots());

    var absent = new LanguageContext(3, new LanguageContext.Input(digest('f'), "client"), null);
    assertEquals(
        digest('b'), CommandDefaults.load(site, preferences, absent, null, null, null).snapshot());
  }

  @Test
  void selectedIdsKeepOrderingAndFallBackToTheNewest() {
    var base = defaults(temp, Map.of());
    var chosen = base.selected(PLAN_B, "r-000000000001");
    assertEquals(PLAN_B, chosen.plan());
    assertEquals("r-000000000001", chosen.receipt());
    assertEquals(base.plans(), chosen.plans());
    assertEquals(base.receipts(), chosen.receipts());
    var missing = base.selected("p-cccccccccccccccc", "r-999999999999");
    assertEquals(PLAN_A, missing.plan());
    assertEquals("r-000000000002", missing.receipt());
  }

  @Test
  void chooseKeepsListOrderAndPicksTheFirstAvailablePreference() {
    assertEquals("b", CommandDefaults.choose(List.of("c", "b", "a"), null, "x", "b", "a"));
    assertEquals("c", CommandDefaults.choose(List.of("c", "b", "a"), "x"));
    assertEquals("", CommandDefaults.choose(List.of()));
  }

  private Path servers(String body) throws IOException {
    var file = temp.resolve("servers.json");
    Files.writeString(file, body);
    return file;
  }

  private static String entry(String name, boolean sandbox, String... sites) {
    var paths = new StringBuilder();
    for (var site : sites)
      paths.append(paths.isEmpty() ? "" : ",").append('"').append(site).append('"');
    return "\""
        + name
        + "\":{\"key\":\"abc\",\"port\":25565,\"sandbox\":"
        + sandbox
        + ",\"sites\":["
        + paths
        + "]}";
  }

  @Test
  void serverChoiceMatchesTheSiteThenRememberedThenRequiresChoiceWhenAmbiguous()
      throws IOException {
    var site = site();
    var other = temp.resolve("other");
    var file =
        servers(
            "{"
                + entry("alpha", true, site.toString())
                + ","
                + entry("beta", false, site.toString(), other.toString())
                + ","
                + entry("gamma", true, other.toString())
                + "}");
    var choices = CommandDefaults.readServers(site, file, null, null);
    assertEquals(List.of("alpha", "beta"), choices.matching());
    assertEquals("", choices.preferred());
    assertEquals("beta", CommandDefaults.readServers(site, file, "beta", "alpha").preferred());
    assertEquals("alpha", CommandDefaults.readServers(site, file, "gamma", "alpha").preferred());
    var noMatch = CommandDefaults.readServers(other.resolve("x"), file, "gamma", null);
    assertEquals(CommandDefaults.Trouble.NOT_LISTED, noMatch.problem().kind());
    assertEquals(
        "No server in " + noMatch.configuration() + " lists this site.",
        noMatch.problem().message());
    assertEquals(file.toRealPath(), noMatch.configuration());
    assertEquals(List.of(), noMatch.matching());
    var single = servers("{" + entry("alpha", true, site.toString()) + "}");
    assertEquals("alpha", CommandDefaults.readServers(site, single, null, null).preferred());
    var missing = CommandDefaults.readServers(site, temp.resolve("absent.json"), "alpha", null);
    assertNull(missing.configuration());
    assertEquals(CommandDefaults.Trouble.NO_FILE, missing.problem().kind());
    assertEquals("No servers file found.", missing.problem().message());
  }

  @Test
  void chosenServersFileUsesRealPathAndReviewRefusesLaterLinkSwap() throws Exception {
    var root = temp.toRealPath();
    var site = Files.createDirectory(root.resolve("review-site"));
    var source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    try (var paths = Files.walk(source)) {
      for (var path : paths.toList()) {
        var target = site.resolve(".ae").resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    var directory = Files.createDirectory(root.resolve("config"));
    var file = directory.resolve("servers.json");
    Files.writeString(file, "{" + entry("alpha", true, site.toString()) + "}");
    var alias = Files.createSymbolicLink(root.resolve("alias"), directory);
    var chosen = CommandDefaults.readServers(site, alias.resolve("servers.json"), null, null);
    assertEquals(file, chosen.configuration());
    var exe = root.resolve("ae");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    var review =
        org.assemblyengine.studio.cli.MutationReview.capture(
            org.assemblyengine.studio.cli.MutationReview.Mode.APPLY,
            exe,
            site,
            chosen.configuration(),
            "alpha",
            "p-49bcd844612d72ac");
    assertEquals(file.toString(), review.arguments().get(4));
    var moved = root.resolve("old-config");
    Files.move(directory, moved);
    Files.createSymbolicLink(directory, moved);
    var error =
        assertThrows(
            org.assemblyengine.studio.cli.MutationReview.ReviewException.class,
            review::checkInputs);
    assertEquals(org.assemblyengine.studio.cli.MutationReview.Failure.LINK, error.reason());
    assertTrue(error.getMessage().contains(file.toString()));
    assertTrue(error.getMessage().contains("symbolic link"));
    assertTrue(error.getMessage().contains("Choose"));
  }

  @Test
  void theSiteDeclarationSuppliesTheCoveringChunkRegion() throws IOException {
    var site = site();
    Files.writeString(
        site.resolve("site.ae"),
        "site gate4_world {\n  language = 1\n  dimension = \"minecraft:overworld\"\n"
            + "  bounds = { min = [0, -64, 0] max = [1599, 319, 1599] }\n}\n");
    assertEquals(
        new SiteState.Region("minecraft:overworld", 0, 0, 100, 100),
        CommandDefaults.siteRegion(site));
    Files.writeString(
        site.resolve("site.ae"),
        "site s {\n  dimension = \"minecraft:the_nether\"\n"
            + "  bounds = { min = [-17, 0, -1] max = [15, 10, 16] }\n}\n");
    assertEquals(
        new SiteState.Region("minecraft:the_nether", -2, -1, 3, 3),
        CommandDefaults.siteRegion(site));
    Files.writeString(site.resolve("site.ae"), "site s {\n}\n");
    assertNull(CommandDefaults.siteRegion(site));
  }

  @Test
  void rememberedRegionBeatsTheSiteDeclarationAndArchiveComesFromTheStore() throws IOException {
    var site = site();
    Files.writeString(
        site.resolve("site.ae"),
        "site s {\n  dimension = \"minecraft:overworld\"\n"
            + "  bounds = { min = [0, 0, 0] max = [15, 10, 15] }\n}\n");
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    var archive = temp.resolve("assets.zip");
    AssetArchiveStore.forSite(preferences, site, "site").save(archive);
    var remembered = new SiteState.Region("minecraft:overworld", 4, 5, 6, 7);
    var state = SiteState.empty().withRegion(remembered).withServer("alpha");

    var loaded = CommandDefaults.load(site, preferences, null, null, null, state);

    assertEquals(remembered, loaded.region());
    assertEquals(archive.toAbsolutePath().normalize().toString(), loaded.archive());
    assertEquals(
        new SiteState.Region("minecraft:overworld", 0, 0, 1, 1),
        CommandDefaults.load(site, preferences, null, null, null, null).region());
  }

  @Test
  void inspectorNameIsKeptOnlyWhenTheUserSavedIt() throws IOException {
    var store = new InspectorStore(temp.resolve("config/inspector.txt"));
    assertEquals("", store.read());
    store.save("fynn");
    assertEquals("fynn", store.read());
    assertThrows(IllegalArgumentException.class, () -> store.save("Fynn Atoo"));
    assertEquals("fynn", store.read());
    assertEquals("", new InspectorStore(null).read());
  }
}
