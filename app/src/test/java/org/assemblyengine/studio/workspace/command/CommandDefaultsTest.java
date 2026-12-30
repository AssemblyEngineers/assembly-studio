package org.assemblyengine.studio.workspace.command;

import static org.assemblyengine.studio.workspace.command.CommandFixture.PLAN_A;
import static org.assemblyengine.studio.workspace.command.CommandFixture.PLAN_B;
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
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.RecordFixtures;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandDefaultsTest {
  private static final String APPLIED_PLAN = "p-49bcd844612d72ac";
  private static final String OTHER_SNAPSHOT = "f".repeat(64);
  @TempDir Path temp;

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
  void digestLabelsUseTheSameEightHexDigitsWithOrWithoutTheAlgorithmPrefix() {
    for (var digest :
        List.of(
            "c3e95bd4fe92be1c34a6e44758d9e2d427d4e1b09da19fbe4e2303d82831d438",
            "c8f2f6877e7a8d1a3dbffd3a1917c545481e1a0bb70ab41d8d32354120d91409")) {
      var expected = digest.substring(0, 8);
      assertEquals(expected, CommandDefaults.shortId(digest));
      assertEquals(expected, CommandDefaults.shortId("sha256:" + digest));
    }
  }

  @Test
  void shortDigestSelectorsStayWholeAndMalformedValuesKeepTheGenericAbbreviation() {
    assertEquals("abcdef", CommandDefaults.shortId("sha256:abcdef"));
    assertEquals("sha256:", CommandDefaults.shortId("sha256:"));
    assertEquals("sha256:a", CommandDefaults.shortId("sha256:abcdef12g"));
    assertEquals("sha256:a", CommandDefaults.shortId("sha256:" + "a".repeat(65)));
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

    assertEquals(List.of(digest('c'), digest('b'), digest('a')), loaded.snapshots().ids());
    assertEquals(digest('c'), loaded.snapshots().preferred());
    assertEquals(List.of(digest('e'), digest('d')), loaded.registries().ids());
    assertEquals(digest('e'), loaded.registries().preferred());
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
    assertEquals(List.of(digest('b'), digest('c')), loaded.snapshots().ids());

    // The tile in use stays, so the chooser can show what the site has now.
    var inUse = new LanguageContext(1, new LanguageContext.Input(digest('a'), "client"), null);
    assertEquals(
        List.of(digest('b'), digest('a'), digest('c')),
        CommandDefaults.load(site, null, inUse, null, null, null).snapshots().ids());

    // So does the tile remembered as chosen for the site, while the engine uses another.
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteContext(site, digest('a'), null);
    assertEquals(
        List.of(digest('b'), digest('a'), digest('c')),
        CommandDefaults.load(site, preferences, null, null, null, null).snapshots().ids());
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
    var site = siteWithAppliedPlan();
    assertEquals(
        ReceiptStoreInspection.Status.RECORDED, ReceiptStoreInspection.inspect(site).status());
    var loaded = CommandDefaults.load(site, null, null, null, null, null);
    var label = loaded.planDetails().labels().get(APPLIED_PLAN);
    assertEquals(APPLIED_PLAN + " · Apply recorded locally", label.summary(APPLIED_PLAN));
    assertTrue(label.description().contains("r-000000000001\nServer: sandbox"));
    assertEquals(loaded.planDetails(), loaded.selected(APPLIED_PLAN, null).planDetails());
    // The plan was made from the fixture's snapshot. A site that uses that one adds nothing to the
    // label, and a site that has moved to another says so, since Apply still takes the plan.
    String made = "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
    var same = new LanguageContext(1, new LanguageContext.Input(made, "client"), null);
    assertEquals(
        loaded.planDetails(),
        CommandDefaults.load(site, null, same, null, null, null).planDetails());
    var moved = new LanguageContext(1, new LanguageContext.Input(OTHER_SNAPSHOT, "client"), null);
    assertEquals(
        "Another world snapshot",
        CommandDefaults.load(site, null, moved, null, null, null)
            .planDetails()
            .labels()
            .get(APPLIED_PLAN)
            .inputs());
  }

  @Test
  void rollBackIsRecordedEvenBeforeTheApplyReceiptIsUpdated() throws IOException {
    var site = siteWithReceiptStore("rolled-back");
    var original = site.resolve("receipts/r-000000000001/receipt.json");
    Files.writeString(
        original,
        Files.readString(original).replace("\"state\":\"rolled_back\"", "\"state\":\"done\""));
    var loaded = CommandDefaults.load(site, null, null, null, null, null);
    var label = loaded.planDetails().labels().get(APPLIED_PLAN);
    assertEquals("Roll back recorded locally", label.receipts().state());
    assertTrue(label.description().contains("Roll back recorded locally · r-000000000002"));
    assertTrue(label.description().contains("Rolls back r-000000000001"));
    assertTrue(loaded.receipts().rollbackIds().isEmpty());
  }

  @Test
  void incompleteAndUnreadableReceiptsAreDifferentFromMissingHistory() throws IOException {
    var site = siteWithReceiptStore("prepared");
    var prepared = CommandDefaults.load(site, null, null, null, null, null);
    assertEquals(
        "Apply completion unrecorded",
        prepared.planDetails().labels().get(APPLIED_PLAN).receipts().state());
    Files.writeString(site.resolve("receipts/r-000000000001/receipt.json"), "{");
    var unreadable = CommandDefaults.load(site, null, null, null, null, null);
    assertEquals(
        "Apply history unavailable",
        unreadable.planDetails().labels().get(APPLIED_PLAN).receipts().state());
  }

  @Test
  void legacyConfirmationDateMustCoverTheSavedManifest() throws IOException {
    var site = siteWithAppliedPlan();
    var written = SiteArtifacts.planModified(site, APPLIED_PLAN);
    var later = written.plusSeconds(60);
    var earlier = written.minusSeconds(60);
    assertPlanLabels(
        site,
        new SiteState.Planned(
            APPLIED_PLAN, digest('e'), later.toEpochMilli(), OTHER_SNAPSHOT, null),
        "Confirmed " + Dates.format(later),
        "");
    assertPlanLabels(
        site,
        new SiteState.Planned(
            APPLIED_PLAN, digest('e'), earlier.toEpochMilli(), OTHER_SNAPSHOT, null),
        "File modified " + Dates.format(written),
        "Another world snapshot");
  }

  @Test
  void currentConfirmationMustNameTheSavedManifestEvenWhenItsDateIsLater() throws IOException {
    var site = siteWithAppliedPlan();
    var written = SiteArtifacts.planModified(site, APPLIED_PLAN);
    var confirmed = written.plusSeconds(60);
    var version = PlanInspection.inspect(site, APPLIED_PLAN).version();
    assertPlanLabels(
        site,
        new SiteState.Planned(
            APPLIED_PLAN, null, confirmed.toEpochMilli(), OTHER_SNAPSHOT, null, version),
        "Confirmed " + Dates.format(confirmed),
        "");
    assertPlanLabels(
        site,
        new SiteState.Planned(
            APPLIED_PLAN,
            null,
            confirmed.toEpochMilli(),
            OTHER_SNAPSHOT,
            null,
            "sha256:" + digest('0')),
        "File modified " + Dates.format(written),
        "Another world snapshot");
  }

  private static void assertPlanLabels(
      Path site, SiteState.Planned confirmation, String date, String inputs) throws IOException {
    var moved = new LanguageContext(1, new LanguageContext.Input(OTHER_SNAPSHOT, "client"), null);
    var state = SiteState.empty().withPlanned(confirmation);
    var loaded = CommandDefaults.load(site, null, moved, null, null, state);
    var label = loaded.planDetails().labels().get(APPLIED_PLAN);
    assertEquals(date, label.date());
    assertEquals("Apply recorded locally", label.receipts().state());
    assertEquals(inputs, label.inputs());

    var catalog = SiteArtifacts.read(site);
    var dates =
        ArtifactDate.recorded(
            site, confirmation, new LocalCommandRuns(), new MutationRuns(), catalog, Map.of());
    assertEquals(
        date,
        ArtifactDate.label(dates, APPLIED_PLAN, SiteArtifacts.planModified(site, APPLIED_PLAN)));
  }

  private Path siteWithAppliedPlan() throws IOException {
    return siteWithReceiptStore("applied");
  }

  private Path siteWithReceiptStore(String store) throws IOException {
    var site = site().toRealPath();
    for (var source :
        List.of(
            Path.of("src/test/resources/contracts/plan-directory/one-box/.ae/plans"),
            Path.of("src/test/resources/contracts/receipt-store", store, "receipts"))) {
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
    return site;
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
    assertEquals(digest('b'), remembered.snapshots().preferred());
    assertEquals(List.of(digest('c'), digest('b'), digest('a')), remembered.snapshots().ids());

    var accepted = new LanguageContext(3, new LanguageContext.Input(digest('a'), "client"), null);
    var session = CommandDefaults.load(site, preferences, accepted, null, null, null);
    assertEquals(digest('a'), session.snapshots().preferred());
    assertEquals(List.of(digest('c'), digest('b'), digest('a')), session.snapshots().ids());

    var absent = new LanguageContext(3, new LanguageContext.Input(digest('f'), "client"), null);
    assertEquals(
        digest('b'),
        CommandDefaults.load(site, preferences, absent, null, null, null).snapshots().preferred());
  }

  @Test
  void selectedIdsKeepOrderingAndFallBackToTheNewest() {
    var base = CommandFixture.recorded(temp).build();
    var chosen = base.selected(PLAN_B, "r-000000000001");
    assertEquals(PLAN_B, chosen.plans().preferred());
    assertEquals("r-000000000001", chosen.receipts().all().preferred());
    assertEquals(base.plans().ids(), chosen.plans().ids());
    assertEquals(base.receipts().all().ids(), chosen.receipts().all().ids());
    var missing = base.selected("p-cccccccccccccccc", "r-999999999999");
    assertEquals(PLAN_A, missing.plans().preferred());
    assertEquals("r-000000000002", missing.receipts().all().preferred());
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
    var choices = ServerChoices.fromFile(site, file, null, null);
    assertEquals(List.of("alpha", "beta"), choices.matching());
    assertEquals("", choices.preferred());
    assertEquals("beta", ServerChoices.fromFile(site, file, "beta", "alpha").preferred());
    assertEquals("alpha", ServerChoices.fromFile(site, file, "gamma", "alpha").preferred());
    var noMatch = ServerChoices.fromFile(other.resolve("x"), file, "gamma", null);
    assertEquals(ServerChoices.Trouble.NOT_LISTED, noMatch.problem().kind());
    assertEquals(
        "No server in " + noMatch.configuration() + " lists this site.",
        noMatch.problem().message());
    assertEquals(file.toRealPath(), noMatch.configuration());
    assertEquals(List.of(), noMatch.matching());
    var single = servers("{" + entry("alpha", true, site.toString()) + "}");
    assertEquals("alpha", ServerChoices.fromFile(site, single, null, null).preferred());
    var missing = ServerChoices.fromFile(site, temp.resolve("absent.json"), "alpha", null);
    assertNull(missing.configuration());
    assertEquals(ServerChoices.Trouble.NO_FILE, missing.problem().kind());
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
    var chosen = ServerChoices.fromFile(site, alias.resolve("servers.json"), null, null);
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

    assertEquals(remembered, loaded.regions().current());
    assertEquals(archive.toAbsolutePath().normalize().toString(), loaded.files().archive());
    assertEquals(
        new SiteState.Region("minecraft:overworld", 0, 0, 1, 1),
        CommandDefaults.load(site, preferences, null, null, null, null).regions().current());
  }

  @Test
  void inspectorNameIsKeptOnlyWhenTheUserSavedIt() throws IOException {
    var store = new InspectorStore(temp.resolve("config/inspector.txt"));
    assertEquals("", store.read());
    String name = "site_lead-" + "2".repeat(54);
    store.save(name);
    assertEquals(name, store.read());
    assertThrows(IllegalArgumentException.class, () -> store.save("Fixture review"));
    assertEquals(name, store.read());
    Files.writeString(store.file(), "Fixture review\n");
    assertEquals("", store.read());
    assertEquals("", new InspectorStore(null).read());
  }

  @Test
  void worldCheckPickerUsesEffectiveHistoryWhileOtherWorkIsPending() throws IOException {
    var root = site().toRealPath();
    Files.createFile(root.resolve("world.ae"));
    Files.createFile(Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"));
    var store = Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var history = Files.createDirectory(store.resolve("history"));
    var original = RecordFixtures.apply(history, 1, 1).resolve("receipt.json");
    var saved = Files.readString(original);
    var reversal = RecordFixtures.rollback(history, 2, 1, 1).resolve("receipt.json");
    Files.writeString(original, saved);
    var another = RecordFixtures.apply(history, 3, 1).resolve("receipt.json");
    for (var file : List.of(original, reversal, another)) {
      var fields = new TreeMap<>(Json.object(Json.parse(Files.readString(file))));
      fields.put("format", 2L);
      fields.put("world", "hall");
      fields.put("assembly", "bay");
      Files.writeString(file, Json.encode(fields));
    }
    Files.move(history.resolve("receipts"), history.resolve("entries"));
    Files.createFile(Files.createDirectory(store.resolve("ownership")).resolve("pending.json"));
    var bounds = new WorldInspection.Point(0, 0, 0);
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", bounds, bounds),
            new WorldInspection.Pending(
                ".ae-world/ownership/pending.json", "index", "ae world settle"));
    var scope = new SiteScope(root, world);
    var defaults = CommandDefaults.load(scope, null, null, null, Set.of(CommandForm.CHECK), false);
    var reversed = RecordFixtures.id(1);
    assertEquals(ReceiptEligibility.CHECK_ROLLED_BACK, defaults.receipts().checkRefusal(reversed));
    assertEquals(
        ReceiptEligibility.CHECK_ROLLED_BACK,
        CommandForm.CHECK.readTarget(new CommandTarget(scope, reversed, null), defaults).refusal());
    assertEquals(RecordFixtures.id(3), defaults.receipts().forCheck().preferred());
    assertNull(CommandForm.CHECK.recheck(new CommandTarget(scope, RecordFixtures.id(3), null)));
  }

  @Test
  void worldDefaultsUseTheInspectedAssemblyAndWorldStore() throws IOException {
    var root = Files.createDirectory(temp.resolve("project")).toRealPath();
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"), "assembly bay {}");
    var store = Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var snapshot = "1".repeat(64);
    Files.writeString(
        Files.createDirectory(store.resolve("snapshots")).resolve(snapshot + ".json"), "{}");
    Files.writeString(
        Files.createDirectories(root.resolve(".ae/snapshots")).resolve("2".repeat(64) + ".json"),
        "{}");
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly(
                "bay",
                "minecraft:overworld",
                new WorldInspection.Point(-1, 0, 0),
                new WorldInspection.Point(16, 8, 15)),
            null);
    var defaults =
        CommandDefaults.load(new SiteScope(root, world), null, null, null, Set.of(), false);
    assertEquals(List.of(snapshot), defaults.snapshots().ids());
    assertEquals(
        new SiteState.Region("minecraft:overworld", -1, 0, 3, 1), defaults.regions().current());
  }
}
