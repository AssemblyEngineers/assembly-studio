package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.NumberFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.accessibility.AccessibleRole;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.workspace.StandInServe;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The guided way from a server to a site, end to end against a stand-in `ae`.
class StartFromServerTest {
  @TempDir Path temp;
  private StartHarness harness;

  private StartHarness start() throws Exception {
    return start(true, false);
  }

  private StartHarness start(boolean withServer, boolean listsSite) throws Exception {
    harness = new StartHarness(temp, withServer, listsSite);
    return harness;
  }

  @AfterEach
  void closeWizard() throws Exception {
    if (harness != null) harness.close();
  }

  private static SiteState state(StartHarness h) throws Exception {
    SiteStateStore.flushWrites().get(20, TimeUnit.SECONDS);
    return SiteStateStore.open(h.worldSettings(), h.site()).load();
  }

  private static String commands(List<String> calls) {
    return String.join("\n", calls);
  }

  @Test
  void theEngineFoundForTheServerFlowIsRememberedForLaterWorkspaces() throws Exception {
    var h = start();
    h.preferences.flushWrites().get(20, TimeUnit.SECONDS);
    var reopened = new StudioPreferences(h.config.resolve("preferences.properties"));
    assertEquals(h.ae.executable().toRealPath(), reopened.enginePath().orElseThrow());
    assertTrue(h.calls().isEmpty());
  }

  @Test
  void theWizardShowsCopiesAndRunsTheSameArgumentVector() throws Exception {
    var h = start();
    var runtime = Files.createDirectories(temp.resolve("Builder's $runtime"));
    var executable = runtime.resolve("ae");
    Files.writeString(
        executable,
        """
        #!/bin/sh
        printf '%s\\0' "$0" "$@" > "$0.argv"
        exec "$(dirname "$0")/../bin/ae" "$@"
        """);
    Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
    var engine = Engine.of(executable);
    var copied = new AtomicReference<String>();
    StartHarness.onEdt(() -> h.journey.engine = engine);
    h.goTo(2);
    StartHarness.onEdt(() -> {
      var preview = h.find(JTextArea.class, "startInfoPreview");
      var command = (CommandBlock) SwingUtilities.getAncestorOfClass(CommandBlock.class, preview);
      command.copier(copied::set);
      command.copyButton().doClick();
      assertEquals(copied.get(), preview.getText().split("\n\n", 2)[0]);
    });

    h.click("startRunInfo");
    h.await("the dimensions", () -> h.journey.dimension != null);
    byte[] executed = Files.readAllBytes(runtime.resolve("ae.argv"));
    var shell =
        new ProcessBuilder("/bin/sh", "-c", "set -- " + copied.get() + "\nprintf '%s\\0' \"$@\"")
            .start();
    byte[] parsed = shell.getInputStream().readAllBytes();
    assertEquals(0, shell.waitFor(), "the copied command is valid shell syntax");
    Assertions.assertArrayEquals(executed, parsed);
    assertTrue(new String(executed, StandardCharsets.UTF_8).startsWith(engine.executable() + "\0"));
  }

  @Test
  void aServerBecomesASiteThatOpensOnItsWorldWithEveryCommandShownFirst() throws Exception {
    var h = start();
    selectServerAndConfirmSite(h);
    inspectServerAndSaveRegion(h);
    var archive = buildOfferedArchive(h);
    fetchConfirmedWorld(h);
    assertSavedSite(h, archive);

    assertEquals("Open the world", h.wizardNextLabel());
    assertTrue(h.opened.isEmpty());
    h.click("startNext");
    assertEquals(List.of(h.site()), h.opened);
    assertTrue(h.closed);
  }

  /// A step that cannot go on yet keeps its button where a keyboard user reaches it, says why, and
  /// does nothing when it is pressed.
  @Test
  void aStepThatCannotGoOnSaysWhyOnItsButton() throws Exception {
    var h = start();
    StartHarness.onEdt(() -> h.list("startServers").clearSelection());
    assertBlocked(h, "Choose a server in the list.");
    StartHarness.onEdt(() -> h.find(JButton.class, "startNext").doClick());
    assertEquals(0, h.step(), "a blocked button does not go on");
    StartHarness.onEdt(() -> h.list("startServers").setSelectedIndex(0));
    assertTrue(h.enabled("startNext"));
    h.goTo(2);
    assertBlocked(h, "Run ae info to list the server’s dimensions.");
    h.goTo(3);
    h.set("startRegionCountX", "many");
    assertBlocked(h, h.text("startRegionProblem"));
  }

  private static void assertBlocked(StartHarness h, String reason) throws Exception {
    StartHarness.onEdt(() -> {
      var next = h.find(JButton.class, "startNext");
      assertTrue(next.isEnabled() && next.isFocusable(), "a keyboard user reaches it");
      assertTrue(Buttons.isBlocked(next), "it does not act");
      assertEquals(reason, next.getAccessibleContext().getAccessibleDescription());
    });
    assertFalse(h.enabled("startNext"));
  }

  private void selectServerAndConfirmSite(StartHarness h) throws Exception {
    var before = Files.readString(h.servers);
    // Step 1: the servers file is the one in Studio's folder, and the server it lists is chosen.
    assertEquals(0, h.step());
    assertEquals(h.servers, h.journey.serversPath);
    assertEquals("", h.text("startServersAbsent"), "a file that is there needs no note");
    assertTrue(h.enabled("startNext"));
    assertEquals("Use selected server", h.wizardNextLabel());
    StartHarness.onEdt(() -> h.list("startServers").clearSelection());
    assertEquals("Continue", h.wizardNextLabel());
    assertFalse(h.enabled("startNext"));
    StartHarness.onEdt(() -> h.list("startServers").setSelectedIndex(0));
    h.click("startNext");

    // Step 2: the site's folder and name. Nothing exists until the change to servers.json is
    // confirmed, and the confirmation is shown the site's folder.
    h.set("startSiteParent", h.sites.toString());
    h.set("startSiteName", "harbor");
    assertFalse(Files.exists(h.site()));
    assertTrue(h.text("startSiteSummary").contains("assembly main"));
    h.click("startNext");
    assertEquals(List.of("ADD_WORLD " + h.site()), h.edits);
    assertEquals(2, h.step());

    // The server lists an empty folder until the region has been confirmed.
    assertTrue(Files.notExists(h.site().resolve("world.ae")));
    var listed = ServersFile.open(h.servers).configuration().servers().get(0).sites();
    assertTrue(listed.contains(h.site().toString()), listed.toString());
    assertTrue(listed.contains(temp.resolve("elsewhere").toAbsolutePath().toString()));
    assertFalse(Files.readString(h.servers).equals(before));
  }

  private static void inspectServerAndSaveRegion(StartHarness h) throws Exception {
    // Step 3: ae info is shown first, and runs only when asked.
    assertTrue(
        h.text("startInfoPreview").contains("info --servers " + h.servers + " --server main"));
    assertEquals(List.of(), h.calls());
    h.click("startRunInfo");
    h.await("the dimensions", () -> h.journey.dimension != null);
    assertEquals("minecraft:overworld", h.journey.dimension.id());
    assertEquals(1, h.calls().size());
    assertTrue(h.text("startInfoSummary").contains("Game 1.20.1"));
    h.click("startNext");

    // Step 4: a region by chunk coordinates, with its size and an estimate of tiles.
    h.set("startRegionX", "5");
    h.set("startRegionZ", "-3");
    h.set("startRegionCountX", "20");
    h.set("startRegionCountZ", "10");
    assertEquals(
        "200 chunks (20 by 10), cut into 2 tiles. That is 320 by 160 blocks on the ground.",
        h.text("startRegionSize"));
    h.set("startRegionName", "docks");
    h.click("startRegionSave");
    h.click("startNext");
  }

  private Path buildOfferedArchive(StartHarness h) throws Exception {
    // Step 5: no archive is known for 1.20.1, so Studio offers to build one, shown first.
    assertEquals("Continue without textures", h.wizardNextLabel());
    var jar = Files.writeString(temp.resolve("client.jar"), "jar");
    h.click("startAssetsBuild");
    // The form says where the official launcher keeps the jar for the server's version.
    assertTrue(
        h.text("startAssetsClientHint")
            .matches(
                "The official launcher keeps it at .*1\\.20\\.1\\.jar once that version has been played\\."),
        h.text("startAssetsClientHint"));
    h.set("startAssetsClient", "client.jar");
    assertFalse(h.enabled("startRunAssets"));
    assertTrue(h.text("startAssetsPreview").contains("full path to the client jar"));
    h.set("startAssetsClient", jar.toString());
    h.set("startAssetsMods", "mods");
    assertFalse(h.enabled("startRunAssets"));
    assertTrue(h.text("startAssetsPreview").contains("full path to the mods folder"));
    h.set("startAssetsMods", "");
    var reviewed = h.text("startAssetsPreview");
    assertTrue(
        reviewed.contains("assets build --game 1.20.1 --client " + jar + " --out "), reviewed);
    assertEquals(1, h.calls().size(), "the build has not run");
    h.click("startRunAssets");
    h.await("the archive", () -> h.journey.archive != null);
    var archive = h.journey.archive;
    assertTrue(reviewed.contains(" --out " + archive), reviewed);
    h.click("startNext");
    return archive;
  }

  private static void fetchConfirmedWorld(StartHarness h) throws Exception {
    // Step 6: both fetches are shown first, then run in order with the Run pane's progress.
    var shown = h.text("startFetchPreview");
    assertTrue(
        shown.contains(
            "fetch snapshot --servers "
                + h.servers
                + " --server main --dimension minecraft:overworld --region 5,-3,20,10"),
        shown);
    assertTrue(shown.contains("fetch registry --servers " + h.servers + " --server main"), shown);
    assertEquals(
        "Studio will create world harbor with assembly main, then read 20 by 10 chunks of minecraft:overworld from main, starting at chunk 5,"
            + " -3, then the server’s block list.",
        h.text("startFetchEffect"),
        "the sentence names what the folded command holds");
    assertEquals(2, h.calls().size(), "the fetches have not run");
    assertEquals("Fetch world", h.wizardNextLabel());
    h.click("startNext");
    h.await("the fetch", () -> h.journey.registry != null && !h.journey.running());
    // After the fetch the box still shows both commands it ran, not only the last.
    assertEquals(shown, h.text("startFetchPreview"));

    var calls = h.calls();
    assertEquals(4, calls.size(), commands(calls));
    assertEquals(
        List.of(
            h.site()
                + " world create harbor --assembly main --dimension minecraft:overworld"
                + " --min 80,-64,-48 --max 399,319,111 --json"),
        h.ae.worldCalls().stream().filter(call -> call.contains("world create")).toList());
    var site = h.site().toString();
    assertTrue(calls.get(0).startsWith(site + " --json info "), calls.get(0));
    assertTrue(calls.get(1).startsWith(site + " --json assets build "), calls.get(1));
    assertTrue(calls.get(2).startsWith(site + " --json fetch snapshot "), calls.get(2));
    assertTrue(calls.get(2).endsWith("--region 5,-3,20,10"), calls.get(2));
    assertTrue(calls.get(3).startsWith(site + " --json fetch registry "), calls.get(3));
    var titles = h.journey.log.runs().stream().map(RunLog.Run::title).toList();
    assertEquals(
        List.of(
            "Fetch block list",
            "Fetch world snapshot",
            "Creating the world",
            "Asset archive",
            "Server info"),
        titles);
    assertTrue(h.journey.log.runs().get(1).command().contains("--region"));
  }

  private void assertSavedSite(StartHarness h, Path archive) throws Exception {
    // What the site keeps: the region's bounds in site.ae, and what the window opens on.
    assertFalse(Files.exists(h.site().resolve("site.ae")));
    assertTrue(Files.isRegularFile(h.site().resolve("world.ae")));
    var siteFile = Files.readString(h.site().resolve("main/assembly.ae"));
    assertTrue(siteFile.contains("min = [80, -64, -48]"), siteFile);
    assertTrue(siteFile.contains("max = [399, 319, 111]"), siteFile);
    var remembered = state(h);
    assertEquals("main", remembered.server());
    // The servers file is remembered with the server, so every later command starts from it.
    assertEquals(h.servers.toRealPath(), remembered.serversFile().toRealPath());
    assertEquals(new SiteState.Region("minecraft:overworld", 5, -3, 20, 10), remembered.region());
    assertEquals(
        new SiteState.Region("minecraft:overworld", 5, -3, 20, 10),
        remembered.regions().get("docks"));
    // The fetched manifest and dump are not remembered as the site's choice. They once were, and
    // then a later Fetch world in the site kept showing the first fetch, since a remembered choice
    // is kept. Only a choice the user makes is remembered; the window opens on these as the only,
    // so newest, stored files.
    assertTrue(h.preferences.siteContext(h.site()).isEmpty());
    assertEquals(
        Optional.of(archive), AssetArchiveStore.forSite(h.preferences, h.site(), "harbor").read());
    assertEquals(Optional.of(archive), h.journey.games.known("1.20.1"));
    assertEquals(
        StudioPreferences.SiteTrust.TRUSTED,
        h.preferences.siteTrust(h.site()),
        "the folder Studio made is trusted once it is finished");
  }

  @Test
  void decliningTheConfirmationLeavesTheFilesAsTheyWere() throws Exception {
    var h = start();
    h.confirm = false;
    var before = Files.readString(h.servers);
    h.click("startNext");
    h.set("startSiteParent", h.sites.toString());
    h.set("startSiteName", "harbor");
    h.click("startNext");
    assertEquals(1, h.edits.size());
    assertEquals(1, h.step(), "still choosing the site");
    assertEquals(before, Files.readString(h.servers));
    assertFalse(Files.exists(h.site()));
    assertTrue(h.enabled("startNext"), "the person can try again");

    h.confirm = true;
    h.click("startNext");
    assertEquals(2, h.step());
    assertTrue(Files.isDirectory(h.site()));
    assertTrue(Files.notExists(h.site().resolve("world.ae")));
  }

  /// What is on disk under the test's folder, other than the stand-in's own files.
  private static List<String> files(Path root) throws Exception {
    try (Stream<Path> walk = Files.walk(root)) {
      return walk.filter(p -> !p.startsWith(root.resolve("bin")))
          .filter(p -> !p.equals(root))
          .map(p -> root.relativize(p).toString())
          .sorted()
          .toList();
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 2, 3, 4, 5})
  void cancellingAtAnyStepLeavesExactlyWhatWasConfirmed(int step) throws Exception {
    var h = start();
    h.goTo(step);
    assertEquals(step, h.step());
    var servers = Files.readString(h.servers);
    h.close();

    assertTrue(h.closed);
    assertTrue(h.opened.isEmpty(), "nothing was opened");
    assertTrue(h.preferences.siteContext(h.site()).isEmpty());
    assertEquals(
        StudioPreferences.SiteTrust.UNASKED,
        h.preferences.siteTrust(h.site()),
        "a site left unfinished is asked about when it opens");
    assertFalse(Files.exists(h.preferences.siteStatesDirectory()), "no state was saved");
    assertEquals(
        Optional.empty(), AssetArchiveStore.forSite(h.preferences, h.site(), "harbor").read());
    assertEquals(confirmedFiles(step, h.journey.archive), files(temp));
    assertEquals(servers, Files.readString(h.servers));
    if (step < 2) {
      assertTrue(servers.contains("elsewhere") && !servers.contains("harbor"));
    } else {
      assertTrue(servers.contains("harbor"));
      assertTrue(Files.notExists(h.site().resolve("world.ae")));
    }
  }

  private List<String> confirmedFiles(int step, Path archive) {
    var expected =
        new ArrayList<>(
            List.of("config", "config/preferences.properties", "config/servers.json", "sites"));
    if (step >= 2) expected.addAll(List.of("sites/harbor"));
    if (step >= 5) {
      var output = temp.relativize(archive);
      var games = Path.of("config/asset-archives/games");
      assertEquals(games, output.getParent().getParent());
      expected.addAll(
          List.of(
              "client.jar",
              "config/asset-archives",
              games.toString(),
              output.getParent().toString(),
              output.toString()));
    }
    return expected.stream().sorted().toList();
  }

  @Test
  void cancellingWhileTheFetchRunsStopsItAndKeepsWhatIsStored() throws Exception {
    var h = start();
    h.goTo(5);
    h.ae.slow("snapshot", 30);
    h.click("startNext");
    h.await("the fetch to start", () -> h.journey.running());
    assertFalse(h.enabled("startNext"), "one command at a time");
    var started = System.nanoTime();
    StartHarness.onEdt(h.wizard::close);
    assertTrue(h.closed);
    h.await("the process to end", () -> !h.journey.running());
    assertTrue(
        System.nanoTime() - started < 20_000_000_000L, "cancelling does not wait the 30 seconds");
    assertFalse(Files.exists(h.site().resolve(".ae")), "nothing was stored");
    assertTrue(
        h.calls().stream().noneMatch(call -> call.contains("fetch registry")),
        "the registry was not asked for");
    assertTrue(h.opened.isEmpty());
  }

  @Test
  void aRegionIsCheckedAgainstTheEnginesRulesBeforeAnythingRuns() throws Exception {
    var h = start();
    h.goTo(3);
    var number = NumberFormat.getIntegerInstance();
    assertTrue(h.enabled("startNext"), "the first region is 16 by 16 chunks from the origin");
    assertEquals(
        "256 chunks (16 by 16), cut into 1 tile. That is 256 by 256 blocks on the ground.",
        h.text("startRegionSize"));

    h.set("startRegionCountX", "100");
    h.set("startRegionCountZ", "100");
    assertEquals(
        number.format(10_000)
            + " chunks (100 by 100), cut into 16 tiles. That is "
            + number.format(1600)
            + " by "
            + number.format(1600)
            + " blocks on the ground.",
        h.text("startRegionSize"));
    assertTrue(h.enabled("startNext"));

    for (var bad :
        List.of(
            new String[] {"startRegionCountX", "0", "at least one chunk"},
            new String[] {"startRegionCountX", "-4", "at least one chunk"},
            new String[] {"startRegionCountX", "many", "whole number"},
            new String[] {"startRegionX", "1875001", "1,875,000"},
            new String[] {"startRegionX", "", "whole number"})) {
      h.set("startRegionCountX", "100");
      h.set("startRegionCountZ", "100");
      h.set("startRegionX", "0");
      h.set(bad[0], bad[1]);
      assertFalse(h.enabled("startNext"), bad[1]);
      assertTrue(h.text("startRegionProblem").contains(bad[2]), h.text("startRegionProblem"));
      assertEquals("", h.text("startRegionSize"));
    }
    // 2,049 by 2,048 chunks cross 65 by 64 cells of the grid, which is 4,160 tiles.
    h.set("startRegionX", "0");
    h.set("startRegionCountX", "2049");
    h.set("startRegionCountZ", "2048");
    assertFalse(h.enabled("startNext"));
    assertTrue(h.text("startRegionProblem").contains("4,160 tiles"), h.text("startRegionProblem"));
    h.set("startRegionCountX", "2048");
    assertTrue(h.enabled("startNext"), "4,096 tiles is the most");
    assertEquals(1, h.calls().size(), "only ae info has run");
  }

  @Test
  void aRegionIsSavedByNameWithTheSiteAndChosenAgainFromTheList() throws Exception {
    var h = start();
    h.goTo(3);
    h.set("startRegionX", "5");
    h.set("startRegionZ", "6");
    h.set("startRegionCountX", "7");
    h.set("startRegionCountZ", "8");
    h.set("startRegionName", "harbor mouth");
    h.click("startRegionSave");

    h.set("startRegionX", "0");
    h.set("startRegionCountX", "2");
    StartHarness.onEdt(() -> {
      @SuppressWarnings("unchecked")
      var combo = (JComboBox<String>) h.find(JComboBox.class, "startRegionSaved");
      assertEquals(List.of("Choose a saved region", "harbor mouth"), items(combo));
      combo.setSelectedItem("harbor mouth");
    });
    assertEquals("5", h.text("startRegionX"));
    assertEquals("7", h.text("startRegionCountX"));

    h.set("startRegionName", "");
    h.click("startRegionSave");
    assertTrue(h.text("startRegionSaveNote").contains("one to 64 characters"));

    // The name is written with the site's state in Studio's folder, before any fetch.
    h.close();
    var saved = state(h).regions();
    assertEquals(List.of("harbor mouth"), List.copyOf(saved.keySet()));
    assertEquals(
        new SiteState.Region("minecraft:overworld", 5, 6, 7, 8), saved.get("harbor mouth"));
    assertFalse(Files.exists(h.site().resolve(".ae")), "and nothing is written in the site");
  }

  private static List<String> items(JComboBox<String> combo) {
    var items = new ArrayList<String>();
    for (int i = 0; i < combo.getItemCount(); i++) items.add(combo.getItemAt(i));
    return items;
  }

  @Test
  void aSyncModThatIsTooOldIsSaidPlainlyWithHowToUpdateIt() throws Exception {
    var h = start();
    h.ae.refuse(
        "info",
        "info",
        "AE6018",
        "too_old",
        "The sync mod does not speak the protocol of this engine: too_old.");
    h.goTo(2);
    h.click("startRunInfo");
    h.await("the answer", () -> !h.shown("startTooOld").isEmpty());
    var text = h.text("startTooOld");
    assertTrue(text.contains("too old"), text);
    assertTrue(
        text.contains(
            "Update the sync mod on the server to the version that ships with this engine"),
        text);
    assertTrue(text.contains("Restart the server"), text);
    assertFalse(text.contains("AE6018"), text);
    h.click("startInfoDetails");
    assertTrue(h.text("startInfoDetailsOutput").contains("ae explain AE6018"));
    assertEquals("", h.text("startInfoProblem"));
    assertFalse(h.enabled("startNext"), "there is nothing to choose");
    assertNull(h.journey.dimension);

    // Once the mod is updated the same step runs again and clears the notice.
    h.ae.info("minecraft:overworld", "1.20.1");
    h.click("startRunInfo");
    h.await("the dimensions", () -> h.journey.dimension != null);
    assertEquals("", h.text("startTooOld"));
  }

  @Test
  void aFetchThatTheEngineRefusesForAnOldModStoresNothingAndSaysHowToUpdate() throws Exception {
    var h = start();
    h.goTo(5);
    h.ae.refuse(
        "snapshot",
        "fetch snapshot",
        "AE6018",
        "too_old",
        "The sync mod does not speak the protocol of this engine: too_old.");
    h.click("startNext");
    h.await("the answer", () -> !h.shown("startFetchTooOld").isEmpty() && !h.journey.running());
    assertTrue(h.text("startFetchTooOld").contains("Update the sync mod on the server"));
    assertEquals(3, h.calls().size(), "the registry is not fetched after a refusal");
    assertFalse(Files.exists(h.site().resolve(".ae")));
    assertTrue(h.preferences.siteContext(h.site()).isEmpty());
    assertEquals(
        "Fetch world", h.wizardNextLabel(), "the person can run it again once the mod is updated");
    assertTrue(h.enabled("startNext"));
  }

  @Test
  void aSiteMadeFromAServerOpensOnItsFetchAndFollowsALaterFetchWorld() throws Exception {
    var h = start();
    h.goTo(5);
    h.click("startNext");
    h.await("the fetch", () -> h.journey.registry != null && !h.journey.running());
    // The stand-in reports what it stored without storing it, so store it as the engine does: the
    // tiles first, then the manifest that lists them.
    var site = h.site();
    store(site, ".ae-world/snapshots/" + "6".repeat(64) + ".json", 100);
    store(site, ".ae-world/manifests/" + FakeAe.MANIFEST + ".json", 200);
    store(site, ".ae-world/registry/" + FakeAe.REGISTRY + ".json", 200);
    h.preferences.setSiteTrust(site, true);

    var engine = StandInServe.install(temp.resolve("serve"), temp, temp.resolve("received.jsonl"));
    var script = Files.readString(engine.executable());
    var end = script.indexOf('\n') + 1;
    Files.writeString(
        engine.executable(),
        script.substring(0, end)
            + "if [ \"$1\" = world ]; then exec \""
            + h.ae.executable()
            + "\" \"$@\"; fi\n"
            + script.substring(end));
    var foreground = Executors.newSingleThreadExecutor();
    var session = new LanguageServerSession();
    var startup =
        EngineTestHooks.startup(
            site,
            session,
            h.preferences,
            WorkspaceEngine.fixed(engine),
            (path, reply) -> {
              throw new AssertionError("a trusted site is not asked");
            },
            Runnable::run,
            foreground,
            ignored -> {});
    try {
      startup.bindWorld(new SiteScope(site, h.journey.world), () -> true);
      foreground.submit(startup::begin).get();
      h.await("the first fetch shown", () -> selected(session, FakeAe.MANIFEST));

      // Fetch world in the open site stores a newer manifest of the same region.
      var later = "7".repeat(64);
      store(site, ".ae-world/manifests/" + later + ".json", 300);
      foreground.submit(() -> startup.fetched(later, null)).get();

      h.await("the later fetch shown", () -> selected(session, later));
      assertEquals(LocalScene.Kind.READY, PreviewTestHooks.gate(session, Optional.empty()).kind());
      foreground.submit(() -> {}).get();
      assertTrue(h.preferences.siteContext(site).isEmpty());
    } finally {
      foreground.submit(startup::close).get();
      session.close();
      foreground.shutdown();
    }
  }

  private static boolean selected(LanguageServerSession session, String snapshot) {
    return session
        .context()
        .map(
            context -> context.snapshot() != null && snapshot.equals(context.snapshot().selector()))
        .orElse(false);
  }

  private static void store(Path site, String file, long modifiedSeconds) throws Exception {
    var path = site.resolve(file);
    Files.createDirectories(path.getParent());
    Files.writeString(path, "{}");
    Files.setLastModifiedTime(path, FileTime.fromMillis(modifiedSeconds * 1000));
  }

  @Test
  void aServerThatCannotBeReachedIsSaidSoWithWhatToCheck() throws Exception {
    var h = start();
    h.ae.unreachable("info", "info");
    h.goTo(2);
    h.click("startRunInfo");
    h.await("the answer", () -> !h.shown("startInfoProblem").isEmpty());
    var text = h.text("startInfoProblem");
    assertFalse(text.contains("ConnectException"), text);
    assertTrue(text.contains("Check that the server is running"), text);
    h.click("startInfoDetails");
    assertTrue(h.text("startInfoDetailsOutput").contains("ConnectException"));
    assertFalse(h.enabled("startNext"));
  }

  @Test
  void aFetchThatEndsEarlyKeepsItsTilesAndOffersAnotherTry() throws Exception {
    var h = start();
    h.goTo(5);
    h.ae.refuse(
        "snapshot",
        "fetch snapshot",
        "AE6017",
        "unfinished",
        "The stream of the server did not finish as asked: unfinished.");
    h.click("startNext");
    h.await("the answer", () -> !h.shown("startFetchProblem").isEmpty() && !h.journey.running());
    assertFalse(h.text("startFetchProblem").contains("AE6017"));
    h.click("startFetchDetails");
    assertTrue(h.text("startFetchDetailsOutput").contains("AE6017 unfinished"));
    assertTrue(h.text("startFetchProblem").contains("The world and saved tiles stay on disk"));
    assertEquals("Retry fetch", h.wizardNextLabel());
    assertTrue(h.opened.isEmpty());

    h.ae.snapshot(2);
    h.click("startNext");
    h.await("the registry", () -> h.journey.registry != null && !h.journey.running());
    assertEquals("Open the world", h.wizardNextLabel());
    assertEquals("", h.text("startFetchProblem"));
  }

  @Test
  void theLauncherKeepsAVersionsClientJarInItsVersionsFolder() {
    var home = Path.of(System.getProperty("user.home"));
    assertEquals(
        home.resolve("Library/Application Support/minecraft/versions/1.20.1/1.20.1.jar"),
        AssetsStep.launcherJar("1.20.1", "Mac OS X", null));
    assertEquals(
        Path.of("C:/Users/a/AppData/Roaming").resolve(".minecraft/versions/1.20.1/1.20.1.jar"),
        AssetsStep.launcherJar("1.20.1", "Windows 11", "C:/Users/a/AppData/Roaming"));
    assertEquals(
        home.resolve(".minecraft/versions/1.20.1/1.20.1.jar"),
        AssetsStep.launcherJar("1.20.1", "Linux", null));
    // A version that is not a plain name names no path at all.
    for (var odd : new String[] {"..", "../../x", "1.20/../..", "a\\b", "", ".hidden"})
      assertNull(AssetsStep.launcherJar(odd, "Linux", null), odd);
  }

  @Test
  void aPersonWithNoServersFileGetsOneAfterConfirmingTheirFirstServer() throws Exception {
    var h = start(false, false);
    assertFalse(Files.exists(h.servers));
    assertEquals(h.servers.toString(), h.journey.serversPath.toString());
    assertEquals(1, h.list("startServers").getModel().getSize());
    assertTrue(h.journey.newServer, "the only row adds a server");
    // The page says the file is not there yet, not only an empty list under its path.
    assertEquals(
        "There is no servers file here yet. Adding a server creates it, or choose another file.",
        h.text("startServersAbsent"));
    assertTrue(h.enabled("startNext"));
    h.click("startNext");
    h.set("startSiteParent", h.sites.toString());
    h.set("startSiteName", "harbor");
    assertFalse(Files.exists(h.servers));
    h.click("startNext");

    assertEquals(List.of("ADD_SERVER " + h.site()), h.edits);
    assertTrue(Files.isRegularFile(h.servers));
    assertEquals(
        "rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(h.servers)));
    assertEquals("main", h.journey.serverName);
    assertFalse(h.journey.newServer);
    h.click("startRunInfo");
    h.await("the dimensions", () -> h.journey.dimension != null);
    assertTrue(h.calls().get(0).contains("--server main"));
  }

  @Test
  void aSiteTheServerAlreadyListsIsNotListedAgain() throws Exception {
    var h = start(true, true);
    var before = Files.readString(h.servers);
    h.click("startNext");
    h.set("startSiteParent", h.sites.toString());
    h.set("startSiteName", "harbor");
    assertEquals("Use world folder", h.wizardNextLabel());
    h.click("startNext");
    assertEquals(List.of(), h.edits);
    assertEquals(before, Files.readString(h.servers));
    assertEquals(2, h.step());
    assertTrue(Files.isDirectory(h.site()));
    assertTrue(Files.notExists(h.site().resolve("world.ae")));
  }

  @Test
  void aFolderThatIsNotUsableIsSaidSoBeforeAnythingIsAsked() throws Exception {
    var h = start();
    h.click("startNext");
    Files.createDirectories(h.sites.resolve("taken"));
    Files.writeString(h.sites.resolve("taken/x.txt"), "x");
    for (var bad :
        List.of(
            new String[] {"taken", "not an empty folder"},
            new String[] {"a/b", "one folder name"},
            new String[] {".hidden", "one folder name"},
            new String[] {"", "one folder name"})) {
      h.set("startSiteParent", h.sites.toString());
      h.set("startSiteName", bad[0]);
      assertFalse(h.enabled("startNext"), bad[0]);
      assertTrue(h.text("startSiteProblem").contains(bad[1]), h.text("startSiteProblem"));
    }
    h.set("startSiteName", "ok");
    h.set("startSiteParent", h.sites.resolve("missing").toString());
    assertFalse(h.enabled("startNext"));
    assertTrue(h.text("startSiteProblem").contains("is not a folder"));
    assertEquals(List.of(), h.edits);
  }

  @Test
  void anArchiveKnownForTheGameIsUsedWithoutBuildingOne() throws Exception {
    var h = start();
    var archive = FakeAe.archive(temp.resolve("assets-1.20.1.zip"), "1.20.1");
    h.journey.games.remember("1.20.1", archive);
    h.goTo(4);
    awaitRememberedArchive(h, archive);
    assertTrue(h.enabled("startNext"));
    assertEquals("Use asset archive", h.wizardNextLabel());
    h.click("startNext");
    assertEquals(1, h.calls().size(), "only ae info ran");
    assertEquals(archive, h.journey.archive);
  }

  /// The remembered path names a file anyone can replace: an archive built for another version is
  /// not taken for this one, whatever it is remembered as.
  @Test
  void anArchiveRememberedForTheGameButBuiltForAnotherIsNotUsed() throws Exception {
    var h = start();
    var archive = FakeAe.archive(temp.resolve("assets-1.20.1.zip"), "1.19");
    h.journey.games.remember("1.20.1", archive);
    h.goTo(4);
    awaitNoArchive(h);
    assertEquals("Continue without textures", h.wizardNextLabel());
    assertNull(h.journey.archive);
  }

  @Test
  void aSecondGameVersionDoesNotBorrowTheArchiveOfTheFirst() throws Exception {
    var h = start();
    var archive = FakeAe.archive(temp.resolve("assets-1.19.zip"), "1.19");
    h.journey.games.remember("1.19", archive);
    h.goTo(4);
    awaitNoArchive(h);
    assertTrue(h.enabled("startNext"));
    assertNull(h.journey.archive);
  }

  @Test
  void theKeyboardCanContinueWithoutTexturesDirectlyToFetchReview() throws Exception {
    var h = start();
    h.goTo(4);
    assertTrue(StartHarness.onEdt(h.wizard::headingText).startsWith("Preview textures (optional)"));
    String explanation = h.text("startStepExplanation");
    assertTrue(explanation.contains("plain colors"));
    assertTrue(explanation.contains("Render needs a matching archive"));
    StartHarness.onEdt(() -> {
      var next = h.wizard.primaryButton();
      assertFalse(h.find(JButton.class, "startAssetsWithout").isVisible());
      assertTrue(next.isVisible() && Buttons.acts(next) && next.isFocusable());
      assertEquals(AccessibleRole.PUSH_BUTTON, next.getAccessibleContext().getAccessibleRole());
      assertEquals("Continue without textures", next.getAccessibleContext().getAccessibleName());
      assertNull(h.wizard.defaultButton());
      pressSpace(next);
    });
    assertFetchReview(h);
    assertNull(h.journey.archive);
  }

  @Test
  void anArchiveCanBeChosenOrSkippedAndTheFetchStillRuns() throws Exception {
    var h = start();
    h.goTo(4);
    var chosen = FakeAe.archive(temp.resolve("mine.zip"), "1.20.1");
    h.chosenFile = chosen;
    h.click("startAssetsChoose");
    h.await("the chosen archive", () -> chosen.equals(h.journey.archive));
    assertEquals(chosen, h.journey.archive);
    assertEquals("Use asset archive", h.wizardNextLabel());

    h.chosenFile = null;
    h.click("startAssetsChoose");
    assertEquals(chosen, h.journey.archive, "dismissing the picker keeps the checked choice");
    StartHarness.onEdt(() -> {
      var without = h.find(JButton.class, "startAssetsWithout");
      assertTrue(without.isVisible() && without.isFocusable() && Buttons.acts(without));
      pressSpace(without);
    });
    assertFetchReview(h);
    h.click("startNext");
    h.await("the fetch", () -> h.journey.registry != null && !h.journey.running());
    assertEquals(
        Optional.empty(),
        AssetArchiveStore.forSite(h.preferences, h.site(), "harbor").read(),
        "nothing is remembered that was not chosen");
  }

  private static void pressSpace(JButton button) {
    assertTrue(sendSpace(button));
  }

  private static boolean sendSpace(JButton button) {
    var press = new KeyEvent(button, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_SPACE, ' ');
    var release = new KeyEvent(button, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_SPACE, ' ');
    boolean pressed = SwingUtilities.processKeyBindings(press);
    boolean released = SwingUtilities.processKeyBindings(release);
    return pressed && released;
  }

  private static void assertFetchReview(StartHarness h) throws Exception {
    assertEquals(5, h.step());
    assertEquals("Fetch world", h.wizardNextLabel());
    assertTrue(h.text("startFetchPreview").contains("fetch snapshot"));
    assertTrue(h.text("startFetchPreview").contains("fetch registry"));
    assertEquals(1, h.calls().size(), "only ae info ran");
  }

  private static void awaitRememberedArchive(StartHarness h, Path archive) throws Exception {
    h.await(
        "the remembered archive", () -> h.shown("startAssetsStatus").contains(archive.toString()));
  }

  private static void awaitNoArchive(StartHarness h) throws Exception {
    h.await(
        "the archive lookup to finish",
        () ->
            h.shown("startAssetsStatus")
                .contains("No asset archive is selected for game version 1.20.1"));
  }

  @Test
  void optingOutOfARememberedArchiveSurvivesGoingBack() throws Exception {
    var h = start();
    var remembered = FakeAe.archive(temp.resolve("remembered.zip"), "1.20.1");
    h.journey.games.remember("1.20.1", remembered);
    h.goTo(4);
    awaitRememberedArchive(h, remembered);
    assertEquals(remembered, h.journey.archive);
    h.click("startAssetsWithout");
    assertFetchReview(h);
    h.click("startBack");
    assertEquals("Continue without textures", h.wizardNextLabel());
    assertNull(h.journey.archive);
    assertEquals(Optional.of(remembered), h.journey.games.known("1.20.1"));
    h.chosenFile = remembered;
    h.click("startAssetsChoose");
    h.await("archive selected again", () -> remembered.equals(h.journey.archive));
    assertEquals("Use asset archive", h.wizardNextLabel());
  }

  @Test
  void chosenArchivesMustRecordTheServerGame() throws Exception {
    var h = start();
    h.goTo(4);
    h.chosenFile = Files.writeString(temp.resolve("not-an-archive.zip"), "zip");
    h.click("startAssetsChoose");
    h.await("unreadable archive", () -> !h.shown("startAssetsProblem").isEmpty());
    assertTrue(h.text("startAssetsProblem").contains("couldn’t read the game version"));
    assertNull(h.journey.archive);
    assertEquals("Continue without textures", h.wizardNextLabel());
    assertTrue(h.enabled("startNext"));

    h.chosenFile = FakeAe.archive(temp.resolve("wrong-game.zip"), "1.19");
    h.click("startAssetsChoose");
    h.await("wrong game", () -> h.shown("startAssetsProblem").contains("1.19"));
    assertTrue(h.text("startAssetsProblem").contains("1.20.1"));
    assertNull(h.journey.archive);
    assertEquals("Continue without textures", h.wizardNextLabel());
    assertTrue(h.enabled("startNext"));

    h.click("startNext");
    assertFetchReview(h);
    h.click("startBack");
    assertTrue(h.text("startAssetsProblem").isEmpty());
    assertEquals("Continue without textures", h.wizardNextLabel());
  }

  @Test
  void cancellingOrFailingAReplacementKeepsTheCheckedArchive() throws Exception {
    var h = start();
    var remembered = FakeAe.archive(temp.resolve("remembered.zip"), "1.20.1");
    h.journey.games.remember("1.20.1", remembered);
    h.goTo(4);
    awaitRememberedArchive(h, remembered);
    var replacement = FakeAe.archive(temp.resolve("replacement.zip"), "1.20.1");
    h.chosenFile = replacement;
    StartHarness.onEdt(() -> {
      // Both actions run before the background read can deliver its result.
      h.find(JButton.class, "startAssetsChoose").doClick(0);
      var cancel = h.find(JButton.class, "startAssetsCancelCheck");
      assertTrue(cancel.isVisible() && Buttons.acts(cancel) && cancel.isFocusable());
      assertEquals("Cancel archive check", cancel.getAccessibleContext().getAccessibleName());
      assertEquals("Checking replacement.zip…", h.shown("startAssetsStatus"));
      assertTrue(Buttons.isBlocked(h.wizard.primaryButton()));
      assertEquals(
          "Wait for the archive check to finish.",
          h.wizard.primaryButton().getAccessibleContext().getAccessibleDescription());
      pressSpace(cancel);
      assertFalse(cancel.isVisible());
      assertEquals(remembered, h.journey.archive);
    });

    h.chosenFile = FakeAe.archive(temp.resolve("wrong-game.zip"), "1.19");
    h.click("startAssetsChoose");
    h.await("replacement rejected", () -> h.shown("startAssetsProblem").contains("1.19"));
    assertEquals(remembered, h.journey.archive);
    assertTrue(h.text("startAssetsStatus").contains(remembered.toString()));
    assertEquals("Use asset archive", h.wizardNextLabel());
    h.click("startNext");
    assertFetchReview(h);
    assertEquals(remembered, h.journey.archive);
  }

  @Test
  void recheckingTheSameArchiveDropsAFileThatNoLongerMatches() throws Exception {
    var h = start();
    var archive = FakeAe.archive(temp.resolve("assets.zip"), "1.20.1");
    h.journey.games.remember("1.20.1", archive);
    h.goTo(4);
    awaitRememberedArchive(h, archive);
    assertEquals(archive, h.journey.archive);
    h.chosenFile = FakeAe.archive(archive, "1.19");
    h.click("startAssetsChoose");
    h.await(
        "the changed archive to be rejected", () -> h.shown("startAssetsProblem").contains("1.19"));
    assertNull(h.journey.archive);
    assertEquals("Continue without textures", h.wizardNextLabel());
  }

  @Test
  void goingBackDuringACheckLeavesTheLastCheckedArchiveInPlace() throws Exception {
    var h = start();
    var remembered = FakeAe.archive(temp.resolve("remembered.zip"), "1.20.1");
    h.journey.games.remember("1.20.1", remembered);
    h.goTo(4);
    awaitRememberedArchive(h, remembered);
    h.chosenFile = FakeAe.archive(temp.resolve("another.zip"), "1.20.1");
    StartHarness.onEdt(() -> {
      h.find(JButton.class, "startAssetsChoose").doClick(0);
      h.find(JButton.class, "startBack").doClick(0);
      assertEquals(3, h.wizard.index());
      h.wizard.primaryButton().doClick(0);
      assertEquals(4, h.wizard.index());
      assertFalse(h.find(JButton.class, "startAssetsCancelCheck").isVisible());
      assertEquals("Use asset archive", h.wizard.primaryButton().getText());
    });
    h.click("startNext");
    assertFetchReview(h);
    assertEquals(remembered, h.journey.archive);
  }

  @Test
  void aDifferentServerGameClearsThePreviousChoiceAndBuildDraft() throws Exception {
    var h = start();
    var previous = FakeAe.archive(temp.resolve("previous.zip"), "1.20.1");
    var current = FakeAe.archive(temp.resolve("current.zip"), "1.19");
    h.journey.games.remember("1.20.1", previous);
    h.journey.games.remember("1.19", current);
    h.goTo(4);
    awaitRememberedArchive(h, previous);
    assertEquals(previous, h.journey.archive);
    h.click("startAssetsBuild");
    h.set("startAssetsClient", "old-client.jar");
    h.set("startAssetsMods", "old-mods");
    h.click("startBack");
    h.click("startBack");
    h.ae.info("minecraft:overworld", "1.19");
    h.click("startRunInfo");
    h.await("the new game version", () -> h.journey.info.game().equals("1.19"));
    h.click("startNext");
    h.click("startNext");
    awaitRememberedArchive(h, current);
    assertEquals(current, h.journey.archive);
    h.click("startAssetsBuild");
    assertFalse(h.text("startAssetsClient").contains("old-client.jar"));
    assertEquals("", h.text("startAssetsMods"));
  }

  @Test
  void aBuildDoesNotAcceptAnUnreadableResult() throws Exception {
    var h = start();
    h.goTo(4);
    Files.writeString(temp.resolve("bin/archive-1.20.1.zip"), "not a zip");
    var jar = Files.writeString(temp.resolve("client.jar"), "jar");
    h.click("startAssetsBuild");
    h.set("startAssetsClient", jar.toString());
    h.click("startRunAssets");
    h.await("unreadable build result", () -> !h.shown("startAssetsProblem").isEmpty());
    assertTrue(h.text("startAssetsProblem").contains("couldn’t read the game version"));
    assertNull(h.journey.archive);
    assertEquals("Continue without textures", h.wizardNextLabel());
    assertTrue(h.enabled("startNext"));
  }

  @Test
  void skippingTexturesWhileBuildingKeepsTheExplicitChoice() throws Exception {
    var h = start();
    h.goTo(4);
    h.ae.slow("assets", 1);
    var jar = Files.writeString(temp.resolve("client.jar"), "jar");
    h.click("startAssetsBuild");
    h.set("startAssetsClient", jar.toString());
    h.click("startRunAssets");
    assertEquals("Building archive…", h.wizardNextLabel());
    assertFalse(h.enabled("startNext"));
    h.click("startAssetsWithout");
    h.await("the build to finish and the fetch review to open", () -> h.wizard.index() == 5);
    assertNull(h.journey.archive);
    assertTrue(h.enabled("startNext"));
    assertEquals("Fetch world", h.wizardNextLabel());
    assertEquals(2, h.calls().size(), "only ae info and the requested build ran");
    h.click("startBack");
    assertEquals("Continue without textures", h.wizardNextLabel());
  }

  @Test
  void regionShowsInclusiveBlockBoundsForNegativeChunks() throws Exception {
    var h = start();
    h.goTo(3);
    h.set("startRegionX", "-1");
    h.set("startRegionZ", "0");
    h.set("startRegionCountX", "1");
    h.set("startRegionCountZ", "1");
    assertEquals("Blocks from X -16 to -1, Z 0 to 15.", h.text("startRegionBounds"));
    h.set("startRegionCountX", "0");
    assertEquals("", h.text("startRegionBounds"));
  }

  @ParameterizedTest
  @ValueSource(longs = {63, 69})
  void aFetchedSiteFitsTheNamedExampleToGroundWithoutAnyNewServerCalls(long groundY)
      throws Exception {
    var h = start();
    var queried = new AtomicReference<Query>();
    var probedSite = new AtomicReference<Path>();
    var readOnEdt = new AtomicBoolean();
    StartHarness.onEdt(() ->
        h.journey.starterProbe =
            (engine, site, query) -> {
              queried.set(query);
              probedSite.set(site);
              readOnEdt.set(SwingUtilities.isEventDispatchThread());
              var jobs = Files.createDirectories(site.resolve(".ae-world/jobs"));
              Files.createFile(jobs.resolve("serve-1"));
              return StarterExampleTest.flatGround(query, groundY);
            });
    fetchForExample(h);
    var calls = h.calls().size();
    assertNull(queried.get());
    assertTrue(Files.notExists(h.site().resolve("main/plots")));
    assertTrue(h.text("startExampleNote").contains("main/plots/post.ae and main/plots/east.ae"));
    h.click("startAddExample");
    h.await("example", () -> h.shown("startExampleNote").contains("Added main/plots/post.ae"));
    assertEquals(calls, h.calls().size());
    assertFalse(readOnEdt.get());
    assertEquals(h.site(), probedSite.get());
    assertEquals("sha256:" + FakeAe.MANIFEST, queried.get().snapshot());
    assertEquals("sha256:" + FakeAe.REGISTRY, queried.get().registry());
    assertTrue(Files.isRegularFile(h.site().resolve(".ae-world/jobs/serve-1")));
    long base = groundY + 1;
    var post = Files.readString(h.site().resolve("main/plots/post.ae"));
    var canopy = Files.readString(h.site().resolve("main/plots/east.ae"));
    assertTrue(post.contains("min = [13, %d, 13] max = [13, 87, 13]".formatted(base)));
    assertTrue(canopy.contains("min = [13, 88, 13] max = [15, 88, 15]"));
    assertTrue(h.text("startExampleNote").contains("from Y %d through Y 87".formatted(base)));
    h.click("startNext");
    assertEquals(List.of(h.site()), h.opened);
    var opened = state(h);
    assertEquals("main/plots/post.ae", opened.tabs().active());
    assertEquals(
        List.of("main/plots/post.ae", "main/plots/east.ae"),
        opened.tabs().open().stream().map(SiteState.OpenTab::file).toList());
    assertEquals("main.post", opened.view().selection().element());
    assertEquals("SCENE", opened.view().mode());
    assertEquals(14.5, opened.view().camera().x());
    assertEquals((base + 89) / 2.0, opened.view().camera().y());
    assertEquals(14.5, opened.view().camera().z());
    assertEquals("main", opened.server());
  }

  @Test
  void changedSiteSettingsStopExampleCreation() throws Exception {
    var h = fetchForExample();
    var probeCalled = new AtomicBoolean();
    StartHarness.onEdt(() ->
        h.journey.starterProbe =
            (engine, site, query) -> {
              probeCalled.set(true);
              return StarterExampleTest.flatGround(query, 63);
            });
    Files.writeString(h.site().resolve("main/assembly.ae"), "# changed elsewhere\n");
    h.click("startAddExample");
    h.await("world changed", () -> h.shown("startExampleNote").contains("world changed"));
    assertFalse(probeCalled.get());
    assertTrue(Files.notExists(h.site().resolve("main/plots")));
  }

  @Test
  void anOlderEngineOffersTheOriginalHeightAsASeparateChoice() throws Exception {
    var h = fetchForExample();
    offerExampleWithOlderEngine(h);
    assertTrue(Files.notExists(h.site().resolve("main/plots")));
    assertEquals("Open the world", h.wizardNextLabel());
    assertEquals(
        "Add example at Y 70",
        StartHarness.onEdt(() -> h.find(JButton.class, "startAddExample").getText()));
    h.click("startAddExample");
    h.await("example", () -> h.shown("startExampleNote").contains("Added main/plots/post.ae"));
    assertTrue(Files.readString(h.site().resolve("main/plots/post.ae")).contains("[13, 70, 13]"));
  }

  @Test
  void anOpenCheckRejectsExampleActivationAndLeavesServerReviewAvailable() throws Exception {
    var h = fetchForExample();
    var probe = new HeldExampleProbe();
    StartHarness.onEdt(() -> h.journey.starterProbe = probe);
    changeServerPort(h);

    boolean enabledDuringOpen;
    boolean reviewReady;
    Thread admitted = null;
    try {
      enabledDuringOpen =
          StartHarness.onEdt(() -> {
            var example = h.find(JButton.class, "startAddExample");
            pressSpace(h.wizard.primaryButton());
            // The server check cannot deliver its result until this turn on the EDT returns.
            assertTrue(h.journey.checkingServer());
            boolean enabled = example.isEnabled();
            sendSpace(example);
            deliverExampleClick(example);
            return enabled;
          });
      h.await("the rejected Open check", () -> !h.journey.checkingServer());
      assertEquals("Review server again", h.wizardNextLabel());
      reviewReady = h.enabled("startNext");
      StartHarness.onEdt(() -> deliverExampleClick(h.find(JButton.class, "startAddExample")));
      if (!reviewReady) admitted = probe.worker.get(10, TimeUnit.SECONDS);
    } finally {
      probe.release.complete(null);
    }
    if (admitted != null) assertTrue(admitted.join(Duration.ofSeconds(10)));
    assertAll(
        () -> assertFalse(enabledDuringOpen, "Add example is disabled during Open"),
        () -> assertTrue(reviewReady, "server review is available while the probe is held"),
        () -> assertFalse(probe.worker.isDone(), "neither activation starts a probe"),
        () ->
            assertTrue(
                Files.notExists(h.site().resolve("main/plots")), "no design files were written"));
    assertTrue(h.opened.isEmpty());
    h.click("startNext");
    assertEquals(2, h.step());
  }

  private static void deliverExampleClick(JButton button) {
    // A delayed action can reach the listener even after the button becomes disabled or hidden.
    var click = new ActionEvent(button, ActionEvent.ACTION_PERFORMED, button.getActionCommand());
    for (var listener : button.getActionListeners()) listener.actionPerformed(click);
  }

  private enum ProbeHistory {
    UNRELATED_JOBS,
    WIZARD_PROBE,
    WIZARD_PROBE_WITH_TRUST_CLEARED
  }

  @ParameterizedTest
  @EnumSource(ProbeHistory.class)
  void refetchUsesStoredTrustAndOnlyAcceptsJobsAfterItsOwnProbe(ProbeHistory history)
      throws Exception {
    var h = fetchForExample();
    var site = h.site();
    if (history == ProbeHistory.UNRELATED_JOBS)
      Files.createDirectories(site.resolve(".ae-world/jobs"));
    else offerExampleWithOlderEngine(h);
    assertTrue(Files.isDirectory(site.resolve(".ae-world/jobs")));
    assertTrue(Files.notExists(site.resolve("main/plots")));
    var trust = SiteTrust.TRUSTED;
    if (history == ProbeHistory.WIZARD_PROBE_WITH_TRUST_CLEARED) {
      h.preferences.forgetSiteTrust(site);
      trust = SiteTrust.UNASKED;
    }

    changeServerPort(h);
    h.click("startNext");
    assertEquals("Review server again", h.wizardNextLabel());
    h.click("startNext");
    h.click("startRunInfo");
    h.goTo(5);
    var newManifest = "e".repeat(64);
    h.ae.snapshot(1, newManifest);
    h.click("startNext");
    h.await("the new fetch", () -> h.journey.registry != null && !h.journey.running());

    assertEquals(trust, h.preferences.siteTrust(site));
    boolean asks = trust == SiteTrust.UNASKED;
    boolean offersExample = history == ProbeHistory.WIZARD_PROBE;
    assertAll(
        () ->
            assertEquals(
                asks, h.text("startFetchResult").contains("asks whether to run the engine")),
        () ->
            assertEquals(
                offersExample,
                StartHarness.onEdt(() -> h.find(JButton.class, "startAddExample").isVisible())));
    if (offersExample) checkExampleUsesNewSnapshot(h, newManifest);
    else assertTrue(Files.notExists(site.resolve("main/plots")));
  }

  private static void checkExampleUsesNewSnapshot(StartHarness h, String manifest)
      throws Exception {
    var queried = new AtomicReference<Query>();
    StartHarness.onEdt(() ->
        h.journey.starterProbe =
            (engine, site, query) -> {
              queried.set(query);
              return StarterExampleTest.flatGround(query, 63);
            });
    h.click("startAddExample");
    h.await(
        "the fitted example",
        () -> h.shown("startExampleNote").contains("Added main/plots/post.ae"));
    assertEquals("sha256:" + manifest, queried.get().snapshot());
    assertTrue(Files.isRegularFile(h.site().resolve("main/plots/east.ae")));
  }

  private static void changeServerPort(StartHarness h) throws IOException {
    Files.writeString(h.servers, Files.readString(h.servers).replace("25575", "25576"));
  }

  @Test
  void theFixedHeightChoiceRechecksFilesAfterTheOffer() throws Exception {
    var h = fetchForExample();
    offerExampleWithOlderEngine(h);
    Files.createFile(h.site().resolve(".ae-world/jobs/other"));
    h.click("startAddExample");
    h.await("world changed", () -> h.shown("startExampleNote").contains("world changed"));
    assertTrue(Files.notExists(h.site().resolve("main/plots")));
    assertTrue(h.enabled("startNext"));
  }

  private static void offerExampleWithOlderEngine(StartHarness h) throws Exception {
    StartHarness.onEdt(() ->
        h.journey.starterProbe =
            (engine, site, query) -> {
              Files.createDirectories(site.resolve(".ae-world/jobs"));
              throw ServeError.of(-32601, "Method not found", Map.of());
            });
    h.click("startAddExample");
    h.await(
        "support limitation", () -> h.shown("startExampleNote").contains("cannot check support"));
  }

  @Test
  void aFailedReadLeavesOnlyTheOptionToOpenTheSite() throws Exception {
    var h = fetchForExample();
    StartHarness.onEdt(() ->
        h.journey.starterProbe =
            (engine, site, query) -> {
              throw new IOException("Missing snapshot");
            });
    h.click("startAddExample");
    h.await(
        "read failure", () -> h.shown("startExampleNote").contains("couldn’t check the fetched"));
    assertFalse(StartHarness.onEdt(() -> h.find(JButton.class, "startAddExample").isVisible()));
    assertTrue(Files.notExists(h.site().resolve("main/plots")));
    h.click("startNext");
    assertEquals(List.of(h.site()), h.opened);
    assertTrue(state(h).tabs().open().isEmpty());
  }

  @Test
  void aReplacedSiteCannotReceiveTheExampleFromAnEarlierRead() throws Exception {
    var h = fetchForExample();
    var probe = new HeldExampleProbe();
    StartHarness.onEdt(() -> h.journey.starterProbe = probe);
    var original = h.sites.resolve("harbor-original");
    var site = h.site();
    try {
      h.click("startAddExample");
      probe.worker.get(10, TimeUnit.SECONDS);
      Files.move(site, original);
      Files.createDirectory(site);
      Files.copy(original.resolve("world.ae"), site.resolve("world.ae"));
    } finally {
      probe.release.complete(null);
    }
    h.await("world changed", () -> h.shown("startExampleNote").contains("world changed"));
    assertTrue(Files.notExists(site.resolve("main/plots")));
    assertTrue(Files.notExists(original.resolve("main/plots")));
  }

  @Test
  void dismissalInterruptsTheReadAndDiscardsEvenALateAnswer() throws Exception {
    var h = fetchForExample();
    var probe = new HeldExampleProbe();
    StartHarness.onEdt(() -> h.journey.starterProbe = probe);
    Thread worker;
    try {
      h.click("startAddExample");
      worker = probe.worker.get(10, TimeUnit.SECONDS);
      assertFalse(h.enabled("startNext"));
      h.click("startCancel");
      probe.interrupted.get(5, TimeUnit.SECONDS);
    } finally {
      probe.release.complete(null);
    }
    assertTrue(worker.join(Duration.ofSeconds(10)));
    assertTrue(h.closed);
    assertTrue(Files.notExists(h.site().resolve("main/plots")));
    assertTrue(state(h).tabs().open().isEmpty());
  }

  private StartHarness fetchForExample() throws Exception {
    var h = start();
    fetchForExample(h);
    return h;
  }

  private static void fetchForExample(StartHarness h) throws Exception {
    h.goTo(3);
    h.set("startRegionCountX", "1");
    h.set("startRegionCountZ", "1");
    h.click("startNext");
    h.click("startNext");
    h.click("startNext");
    h.await("fetch completion", () -> h.journey.registry != null && !h.journey.running());
  }

  private static final class HeldExampleProbe implements StarterProbe {
    private final CompletableFuture<Thread> worker = new CompletableFuture<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private final CompletableFuture<Void> interrupted = new CompletableFuture<>();

    @Override
    public Result read(Engine engine, Path site, Query query) throws IOException {
      worker.complete(Thread.currentThread());
      try {
        release.get();
      } catch (InterruptedException cancellation) {
        interrupted.complete(null);
        // Simulate an answer that was already on its way when the wizard cancelled the read.
        release.join();
        Thread.currentThread().interrupt();
      } catch (ExecutionException failure) {
        throw new IOException(failure);
      }
      return StarterExampleTest.flatGround(query, 63);
    }
  }

  @Test
  void aBuildThatTheEngineRefusesSaysWhyAndLeavesTheStepOpen() throws Exception {
    var h = start();
    h.ae.refuse(
        "assets",
        "assets build",
        "AE7020",
        "wrong_game",
        "The asset input client.jar cannot be used: wrong_game.");
    h.goTo(4);
    var jar = Files.writeString(temp.resolve("client.jar"), "jar");
    h.click("startAssetsBuild");
    h.set("startAssetsClient", jar.toString());
    h.click("startRunAssets");
    h.await("the answer", () -> !h.shown("startAssetsProblem").isEmpty());
    assertFalse(h.text("startAssetsProblem").contains("AE7020"));
    h.click("startAssetsDetails");
    assertTrue(h.text("startAssetsDetailsOutput").contains("AE7020 wrong_game"));
    assertEquals("Continue without textures", h.wizardNextLabel());
    assertTrue(h.enabled("startNext"));
    assertNull(h.journey.archive);
  }

  @Test
  void theWizardNeverWritesAKeyAnywhereItShows() throws Exception {
    var h = start();
    h.goTo(5);
    var everything = new StringBuilder();
    for (var name :
        List.of(
            "startSiteSummary",
            "startInfoPreview",
            "startInfoSummary",
            "startRegionSize",
            "startAssetsStatus",
            "startFetchPreview")) {
      everything.append(h.text(name)).append('\n');
    }
    h.journey.log.runs().forEach(run -> everything.append(run.command()).append('\n'));
    assertFalse(everything.toString().contains(StartHarness.KEY));
    assertFalse(String.join("\n", h.calls()).contains(StartHarness.KEY));
  }
}
