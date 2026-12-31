package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WizardArchiveHandoffTest {
  private static final String GAME = "1.20.1";

  @TempDir Path temp;
  private final List<StartHarness> wizards = new ArrayList<>();

  @AfterEach
  void close() throws Exception {
    for (var wizard : wizards) wizard.close();
  }

  @Test
  void theSecondSitesExplicitSkipReachesItsOpenedPreview() throws Exception {
    var first = startSite("harbor");
    var archive = FakeAe.archive(temp.resolve("my-archive.zip"), GAME);
    var original = Files.readAllBytes(archive);
    first.chosenFile = archive;
    first.click("startAssetsChoose");
    awaitArchive(first, archive);
    first.click("startNext");
    var harbor = fetchAndOpen(first);

    var second = startSite("ridge");
    awaitArchive(second, archive);
    second.click("startAssetsWithout");
    second.click("startBack");
    assertEquals("Continue without textures", second.wizardNextLabel());
    second.click("startNext");
    var ridge = fetchAndOpen(second);

    assertEquals(Optional.empty(), previewArchive(second, ridge));
    assertEquals(Optional.of(archive), previewArchive(first, harbor));
    assertEquals(Optional.of(archive), second.journey.games.known(GAME));
    assertTrue(archiveStore(second, ridge).removed());
    assertArrayEquals(original, Files.readAllBytes(archive));
  }

  @Test
  void buildsForTwoSitesAndARejectedReplacementKeepBothAcceptedArchives() throws Exception {
    var first = startSite("harbor");
    var firstMods = mods("harbor-mods", GAME);
    var firstArchive = build(first, firstMods);
    var firstBytes = Files.readAllBytes(firstMods.resolve("archive.zip"));
    first.click("startNext");
    var harbor = fetchAndOpen(first);

    var second = startSite("ridge");
    awaitArchive(second, firstArchive);
    var secondMods = mods("ridge-mods", GAME);
    var secondArchive = build(second, secondMods);
    assertNotEquals(firstArchive, secondArchive);
    assertEquals(Optional.of(firstArchive), second.journey.games.known(GAME));

    var rejected = prepareBuild(second, mods("wrong-game-mods", "1.19"));
    second.click("startRunAssets");
    second.await(
        "the failed validation", () -> second.shown("startAssetsProblem").contains("1.19"));
    assertEquals(secondArchive, second.journey.archive);
    assertEquals(Optional.of(firstArchive), second.journey.games.known(GAME));
    assertNotEquals(rejected, second.text("startAssetsPreview"), "a retry reviews a fresh output");
    try (var outputs = Files.list(second.journey.games.directory())) {
      assertEquals(
          Set.of(firstArchive.getParent(), secondArchive.getParent()),
          outputs.filter(Files::isDirectory).collect(Collectors.toSet()));
    }
    second.click("startNext");
    var ridge = fetchAndOpen(second);

    var reopened = previewArchive(first, harbor).orElseThrow();
    assertEquals(firstArchive, reopened);
    assertArrayEquals(firstBytes, Files.readAllBytes(reopened));
    assertEquals(Optional.of(secondArchive), previewArchive(second, ridge));
    assertArrayEquals(
        Files.readAllBytes(secondMods.resolve("archive.zip")), Files.readAllBytes(secondArchive));
    assertEquals(Optional.of(secondArchive), second.journey.games.known(GAME));
  }

  private StartHarness startSite(String name) throws Exception {
    var harness = new StartHarness(temp, true);
    wizards.add(harness);
    harness.click("startNext");
    harness.set("startSiteParent", harness.sites.toString());
    harness.set("startSiteName", name);
    harness.click("startNext");
    harness.goTo(4);
    return harness;
  }

  private static void awaitArchive(StartHarness harness, Path archive) throws Exception {
    harness.await("the selected archive", () -> archive.equals(harness.journey.archive));
    assertEquals("Use asset archive", harness.wizardNextLabel());
  }

  private Path build(StartHarness harness, Path mods) throws Exception {
    var reviewed = prepareBuild(harness, mods);
    harness.click("startRunAssets");
    harness.await(
        "the built archive", () -> harness.shown("startAssetsStatus").startsWith("Selected for"));
    var archive = harness.journey.archive;
    assertTrue(reviewed.contains(" --out " + archive), reviewed);
    assertTrue(harness.calls().getLast().endsWith(" --out " + archive));
    return archive;
  }

  private String prepareBuild(StartHarness harness, Path mods) throws Exception {
    var jar = Files.writeString(temp.resolve("client.jar"), "synthetic jar");
    harness.click("startAssetsBuild");
    harness.set("startAssetsClient", jar.toString());
    var before = harness.text("startAssetsPreview");
    harness.set("startAssetsMods", mods.toString());
    var reviewed = harness.text("startAssetsPreview");
    assertTrue(reviewed.contains(" --mods " + mods + " --out "), reviewed);
    assertEquals(
        before.substring(before.lastIndexOf(" --out ")),
        reviewed.substring(reviewed.lastIndexOf(" --out ")),
        "editing the input keeps the draft destination");
    return reviewed;
  }

  private Path mods(String name, String game) throws Exception {
    var folder = Files.createDirectory(temp.resolve(name));
    try (var zip = new ZipOutputStream(Files.newOutputStream(folder.resolve("archive.zip")))) {
      zip.putNextEntry(new ZipEntry("assembly-assets.json"));
      zip.write(("{\"game\":\"" + game + "\",\"sources\":[]}").getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("fixture.txt"));
      zip.write(name.getBytes(StandardCharsets.UTF_8));
    }
    return folder;
  }

  private static Path fetchAndOpen(StartHarness harness) throws Exception {
    assertEquals("Fetch world", harness.wizardNextLabel());
    harness.click("startNext");
    harness.await(
        "the site to be ready to open",
        () -> harness.wizard.primaryButton().getText().equals("Open the world"));
    harness.click("startNext");
    var site = harness.opened.getFirst();
    var registry = Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(registry.resolve(FakeAe.REGISTRY + ".json"), "{\"game\":\"" + GAME + "\"}");
    return site;
  }

  private static AssetArchiveStore archiveStore(StartHarness harness, Path site) {
    return AssetArchiveStore.forSite(harness.preferences, site, site.getFileName().toString());
  }

  /// Observe the archive that the opened site's preview actually gives to its tile streamer.
  private static Optional<Path> previewArchive(StartHarness harness, Path site) throws Exception {
    var started = new CompletableFuture<Optional<Path>>();
    Runnable close =
        StartHarness.onEdt(() -> {
          var server = previewServer();
          var switching = new SwitchingScene(null);
          var pane = new View3dPane(switching, ignored -> {});
          var streamers = LocalScene.Streamers.over(server);
          var preview =
              new LocalScene(
                  site,
                  server,
                  archiveStore(harness, site),
                  harness.journey.games,
                  pane,
                  switching,
                  (root, archive, snapshot) -> {
                    var streamer = streamers.open(root, archive, snapshot);
                    started.complete(archive);
                    return streamer;
                  },
                  20);
          return () -> {
            preview.close();
            pane.close();
          };
        });
    try {
      return started.get(5, TimeUnit.SECONDS);
    } finally {
      StartHarness.onEdt(close);
    }
  }

  private static LanguageServer previewServer() {
    var context =
        new LanguageContext(
            1,
            new LanguageContext.Input(FakeAe.MANIFEST, "client"),
            new LanguageContext.Input(FakeAe.REGISTRY, "client"));
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.PAUSED;
                  case "context" -> Optional.of(context);
                  case "elements" -> List.of();
                  case "elementsStale" -> false;
                  default -> InvocationHandler.invokeDefault(proxy, method, args);
                });
  }
}
