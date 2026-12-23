package org.assemblyengine.studio.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class StudioPreferencesTest {
  @TempDir Path temporaryDirectory;

  @Test
  void queuedWritesNeverDelayTheEventThreadOrLoseEditsDuringHydration() throws Exception {
    var file = preferencesFile();
    new StudioPreferences(file).recordSuccessfulOpen(temporaryDirectory.resolve("remembered"));
    var queued = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
    var preferences = new StudioPreferences(file, queued::add, true);
    var edited = new java.util.concurrent.CompletableFuture<Void>();
    javax.swing.SwingUtilities.invokeLater(() -> {
      try {
        preferences.setSelectedTheme("light");
        assertEquals("light", preferences.selectedTheme().orElseThrow());
        assertTrue(preferences.recentSites().isEmpty());
        edited.complete(null);
      } catch (Throwable failure) {
        edited.completeExceptionally(failure);
      }
    });
    edited.get(2, java.util.concurrent.TimeUnit.SECONDS);
    var pending = StudioPreferences.flushPendingWrites();
    assertFalse(pending.isDone());
    assertTrue(new StudioPreferences(file).selectedTheme().isEmpty());
    queued.remove().run(); // Hydrate, merging the edit already published in memory.
    queued.remove().run(); // Persist the merged snapshot.
    pending.get(2, java.util.concurrent.TimeUnit.SECONDS);
    assertEquals("light", new StudioPreferences(file).selectedTheme().orElseThrow());
    assertEquals(1, preferences.recentSites().size());
  }

  @Test
  void reduceMotionIsOffUntilChosenAndSurvivesARestart() throws Exception {
    var file = temporaryDirectory.resolve("motion/preferences.properties");
    var preferences = new StudioPreferences(file);
    assertFalse(preferences.reduceMotion());
    preferences.setReduceMotion(true);
    assertTrue(preferences.reduceMotion(), "the running Studio sees the choice before it is saved");
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertTrue(new StudioPreferences(file).reduceMotion());
    preferences.setReduceMotion(false);
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertFalse(new StudioPreferences(file).reduceMotion());
  }

  @Test
  void theSolvePreviewStaysUntilTurnedOffAndTheChoiceSurvivesARestart() throws Exception {
    var file = temporaryDirectory.resolve("solve/preferences.properties");
    var preferences = new StudioPreferences(file);
    assertFalse(preferences.skipSolvePreview());
    preferences.setSkipSolvePreview(true);
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertTrue(new StudioPreferences(file).skipSolvePreview());
    preferences.setSkipSolvePreview(false);
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertFalse(new StudioPreferences(file).skipSolvePreview());
  }

  @Test
  void anAgentsChoicesAreRememberedPerOptionNewestFirstAndAtMostFive() throws Exception {
    var file = temporaryDirectory.resolve("agent/preferences.properties");
    var preferences = new StudioPreferences(file);
    assertEquals(List.of(), preferences.agentChoices("omp", "model"));
    for (var model : List.of("a/1", "a/2", "a/3", "a/4", "a/5", "a/6", "a/3"))
      preferences.rememberAgentChoice("omp", "model", model);
    preferences.rememberAgentChoice("omp", "thinking", "high");
    preferences.rememberAgentChoice("claude", "model", "opus");
    assertEquals(
        List.of("a/3", "a/6", "a/5", "a/4", "a/2"),
        preferences.agentChoices("omp", "model"),
        "a repeat moves to the front, and the oldest falls off");
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    var reloaded = new StudioPreferences(file);
    assertEquals(List.of("a/3", "a/6", "a/5", "a/4", "a/2"), reloaded.agentChoices("omp", "model"));
    assertEquals(List.of("high"), reloaded.agentChoices("omp", "thinking"));
    assertEquals(List.of("opus"), reloaded.agentChoices("claude", "model"));
    assertEquals(List.of(), reloaded.agentChoices("claude", "thinking"));
    reloaded.setSelectedTheme("light");
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertEquals(
        List.of("high"),
        new StudioPreferences(file).agentChoices("omp", "thinking"),
        "other edits keep them");
  }

  @Test
  void usingTheViewControlsIsRememberedAcrossLaunchesAndOtherEdits() throws Exception {
    var file = temporaryDirectory.resolve("hint/preferences.properties");
    var preferences = new StudioPreferences(file);
    assertFalse(preferences.viewControlsUsed(), "a new installation has not used them");
    preferences.markViewControlsUsed();
    assertTrue(preferences.viewControlsUsed(), "the answer does not wait for the file");
    preferences.setSelectedTheme("light");
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    var reloaded = new StudioPreferences(file);
    assertTrue(reloaded.viewControlsUsed());
    assertEquals("light", reloaded.selectedTheme().orElseThrow());
    assertFalse(
        new StudioPreferences(temporaryDirectory.resolve("other/preferences.properties"))
            .viewControlsUsed());
  }

  @Test
  void observedWriteKeepsTheChoiceAfterFailureAndRetryPersistsTheLatestChoices() throws Exception {
    var parent = temporaryDirectory.resolve("settings");
    Files.writeString(parent, "blocks directory creation");
    var file = parent.resolve("preferences.properties");
    var preferences = new StudioPreferences(file);
    var site = temporaryDirectory.resolve("site");
    var engine = temporaryDirectory.resolve("ae");

    assertThrows(CompletionException.class, () -> preferences.setEnginePathObserved(engine).join());
    assertThrows(
        CompletionException.class, () -> preferences.setSiteTrustObserved(site, true).join());
    assertThrows(
        CompletionException.class,
        () -> preferences.setSiteContextObserved(site, SNAPSHOT, REGISTRY).join());
    assertEquals(engine, preferences.enginePath().orElseThrow());
    assertEquals(StudioPreferences.SiteTrust.TRUSTED, preferences.siteTrust(site));

    Files.delete(parent);
    preferences.retryPersist().get(5, TimeUnit.SECONDS);
    var reloaded = new StudioPreferences(file);
    assertEquals(engine, reloaded.enginePath().orElseThrow());
    assertEquals(StudioPreferences.SiteTrust.TRUSTED, reloaded.siteTrust(site));
    assertEquals(
        new StudioPreferences.SiteContext(SNAPSHOT, REGISTRY),
        reloaded.siteContext(site).orElseThrow());

    preferences.forgetSiteTrustObserved(site).get(5, TimeUnit.SECONDS);
    assertEquals(StudioPreferences.SiteTrust.UNASKED, new StudioPreferences(file).siteTrust(site));
  }

  @Test
  void missingAndMalformedFilesUseDefaults() throws IOException {
    var file = temporaryDirectory.resolve("preferences.properties");
    var missing = new StudioPreferences(file);
    assertTrue(missing.recentSites().isEmpty());
    assertTrue(missing.selectedTheme().isEmpty());

    Files.writeString(file, "version=1\nrecent.count=not-a-number\n");
    var malformed = new StudioPreferences(file);
    assertTrue(malformed.recentSites().isEmpty());
    assertTrue(malformed.selectedTheme().isEmpty());
  }

  @Test
  void sourceSoftWrapDefaultsOffAndRemembersEachSite() throws IOException {
    var file = preferencesFile();
    var preferences = new StudioPreferences(file);
    var site = temporaryDirectory.resolve("first");
    var another = temporaryDirectory.resolve("second");
    assertFalse(preferences.sourceSoftWrap(site));
    preferences.setSourceSoftWrap(site, true);
    preferences.setSelectedTheme("light");
    var restarted = new StudioPreferences(file);
    assertTrue(restarted.sourceSoftWrap(site));
    assertFalse(restarted.sourceSoftWrap(another));
    restarted.setSiteTrust(site, true);
    assertTrue(restarted.sourceSoftWrap(site));
    restarted.setSourceSoftWrap(site, false);
    assertFalse(new StudioPreferences(file).sourceSoftWrap(site));
  }

  @Test
  void recordsNormalizedSitesInMostRecentOrderAndDeduplicates() throws IOException {
    var preferences = new StudioPreferences(temporaryDirectory.resolve("preferences.properties"));
    var first = temporaryDirectory.resolve("first");
    var second = temporaryDirectory.resolve("second");

    preferences.recordSuccessfulOpen(first.resolve("child").resolve(".."));
    preferences.recordSuccessfulOpen(second);
    preferences.recordSuccessfulOpen(first);

    assertEquals(List.of(first.normalize(), second.normalize()), recentPaths(preferences));
    assertNotNull(preferences.recentSites().getFirst().lastOpened());
    assertEquals(preferences.recentSites(), new StudioPreferences(preferencesFile()).recentSites());
  }

  @Test
  void keepsRecentHistoryAtLimitAcrossRestartAndPreservesOtherPreferences() throws IOException {
    var file = preferencesFile();
    var sites = sitesAtLimit();
    writePreferences(file, sites, "dark", temporaryDirectory.resolve("servers.json"), "main");

    var preferences = new StudioPreferences(file);
    var newest = temporaryDirectory.resolve("newest-site");
    preferences.recordSuccessfulOpen(newest);

    var reloaded = new StudioPreferences(file);
    var paths = recentPaths(reloaded);
    assertEquals(1000, paths.size());
    assertEquals(newest, paths.getFirst());
    assertEquals(sites.subList(0, 999), paths.subList(1, 1000));
    assertFalse(paths.contains(sites.getLast()));
    assertEquals("dark", reloaded.selectedTheme().orElseThrow());
    assertEquals(
        new StudioPreferences.ServerSelection(temporaryDirectory.resolve("servers.json"), "main"),
        reloaded.serverSelection().orElseThrow());
  }

  @Test
  void movingExistingSiteToFrontAtLimitDoesNotDuplicateIt() throws IOException {
    var file = preferencesFile();
    var sites = sitesAtLimit();
    writePreferences(file, sites, null, null, null);

    var preferences = new StudioPreferences(file);
    preferences.recordSuccessfulOpen(sites.get(500).resolve("."));

    var reloaded = new StudioPreferences(file);
    var paths = recentPaths(reloaded);
    assertEquals(1000, paths.size());
    assertEquals(sites.get(500), paths.getFirst());
    assertEquals(1, paths.stream().filter(sites.get(500)::equals).count());
    assertEquals(sites.subList(0, 500), paths.subList(1, 501));
    assertEquals(sites.subList(501, 1000), paths.subList(501, 1000));
  }

  @Test
  void keepsUnavailablePathsUntilAReplacementSuccessfullyOpens() throws IOException {
    var preferences = new StudioPreferences(preferencesFile());
    var unavailable = temporaryDirectory.resolve("deleted-site");
    var newLocation = temporaryDirectory.resolve("moved-site");
    var opened = Instant.parse("2026-11-18T12:45:24Z");
    preferences.recordSuccessfulOpen(unavailable, opened.minusSeconds(60), true, null);

    assertFalse(Files.exists(unavailable));
    assertEquals(List.of(unavailable), recentPaths(new StudioPreferences(preferencesFile())));

    preferences.recordSuccessfulOpen(newLocation, opened, false, unavailable.resolve("."));
    assertEquals(
        List.of(new RecentSite(newLocation, opened, false)),
        new StudioPreferences(preferencesFile()).recentSites());
  }

  @Test
  void switchingThemesKeepsRecentOpenTimesAndDemoMode() throws IOException {
    var preferences = new StudioPreferences(preferencesFile());
    var site = temporaryDirectory.resolve("demo");
    var moment = Instant.parse("2026-11-18T12:14:13.123456789Z");
    preferences.recordSuccessfulOpen(site, moment, true, null);
    preferences.setSelectedTheme("light");
    assertEquals(
        List.of(new RecentSite(site, moment, true)),
        new StudioPreferences(preferencesFile()).recentSites());
  }

  @Test
  void oldOrMalformedRecentDatesStayUnknownWithoutLosingTheSites() throws IOException {
    var recent = temporaryDirectory.resolve("recent");
    var older = temporaryDirectory.resolve("older");
    Files.writeString(
        preferencesFile(),
        "version=1\nrecent.count=2\nrecent.0="
            + recent
            + "\nrecent.0.opened=not a timestamp\nrecent.1="
            + older
            + "\n");
    var preferences = new StudioPreferences(preferencesFile());
    assertEquals(List.of(recent, older), recentPaths(preferences));
    assertNull(preferences.recentSites().getFirst().lastOpened());
    assertNull(preferences.recentSites().getLast().lastOpened());
    assertFalse(preferences.recentSites().getFirst().demo());
    preferences.recordSuccessfulOpen(older);
    var reopened = new StudioPreferences(preferencesFile()).recentSites();
    assertEquals(older, reopened.getFirst().path());
    assertNotNull(reopened.getFirst().lastOpened());
    assertNull(reopened.getLast().lastOpened(), "Do not invent dates for unopened legacy rows");
  }

  @Test
  void persistsThemeAndCanClearIt() throws IOException {
    var preferences = new StudioPreferences(temporaryDirectory.resolve("preferences.properties"));
    preferences.setSelectedTheme("dark");
    assertEquals("dark", new StudioPreferences(preferencesFile()).selectedTheme().orElseThrow());

    preferences.setSelectedTheme(null);
    assertTrue(new StudioPreferences(preferencesFile()).selectedTheme().isEmpty());
  }

  @Test
  void persistsServerSelectionAcrossPreferenceWritesAndRestart() throws IOException {
    var preferences = new StudioPreferences(preferencesFile());
    var configuration = temporaryDirectory.resolve("engine").resolve("servers.json");
    var expected =
        new StudioPreferences.ServerSelection(configuration.toAbsolutePath().normalize(), "main-1");

    preferences.recordSuccessfulOpen(temporaryDirectory.resolve("site"));
    preferences.setSelectedTheme("dark");
    preferences.setServerSelection(configuration.resolve("nested").resolve(".."), "main-1");
    preferences.setSelectedTheme("light");

    var reloaded = new StudioPreferences(preferencesFile());
    assertEquals(expected, reloaded.serverSelection().orElseThrow());
    assertEquals("light", reloaded.selectedTheme().orElseThrow());
    assertEquals(List.of(temporaryDirectory.resolve("site")), recentPaths(reloaded));
  }

  @Test
  void clearsServerSelectionWithoutLosingOtherPreferences() throws IOException {
    var preferences = new StudioPreferences(preferencesFile());
    var site = temporaryDirectory.resolve("site");
    preferences.recordSuccessfulOpen(site);
    preferences.setSelectedTheme("dark");
    preferences.setServerSelection(temporaryDirectory.resolve("servers.json"), "local");

    preferences.clearServerSelection();

    var reloaded = new StudioPreferences(preferencesFile());
    assertTrue(reloaded.serverSelection().isEmpty());
    assertEquals("dark", reloaded.selectedTheme().orElseThrow());
    assertEquals(List.of(site), recentPaths(reloaded));
  }

  @Test
  void acceptsOldPreferencesAndDiscardsOnlyMalformedServerSelection() throws IOException {
    Files.writeString(
        preferencesFile(),
        "version=1\nrecent.count=1\nrecent.0="
            + temporaryDirectory.resolve("site")
            + "\ntheme=dark\nserver.configuration=relative/path\nserver.name=local\n");

    var preferences = new StudioPreferences(preferencesFile());

    assertEquals(List.of(temporaryDirectory.resolve("site")), recentPaths(preferences));
    assertEquals("dark", preferences.selectedTheme().orElseThrow());
    assertTrue(preferences.serverSelection().isEmpty());
  }

  @Test
  void rejectsInvalidServerSelectionInput() throws IOException {
    var preferences = new StudioPreferences(preferencesFile());
    assertThrows(
        IllegalArgumentException.class,
        () -> preferences.setServerSelection(temporaryDirectory.resolve("servers.json"), "Main"));
    assertThrows(
        IllegalArgumentException.class,
        () -> preferences.setServerSelection(temporaryDirectory.resolve("servers.json"), ""));
    assertThrows(
        IllegalArgumentException.class, () -> preferences.setServerSelection(null, "main"));
    assertTrue(preferences.serverSelection().isEmpty());
  }

  @Test
  void writeFailureIsReportedWithoutChangingInMemoryState() throws IOException {
    var blocker = temporaryDirectory.resolve("file");
    Files.writeString(blocker, "not a directory");
    var preferences = new StudioPreferences(blocker.resolve("preferences.properties"));
    var site = temporaryDirectory.resolve("site");

    assertThrows(IOException.class, () -> preferences.recordSuccessfulOpen(site));
    assertTrue(preferences.recentSites().isEmpty());
    assertThrows(IOException.class, () -> preferences.setSelectedTheme("dark"));
    assertTrue(preferences.selectedTheme().isEmpty());
    assertThrows(
        IOException.class,
        () -> preferences.setServerSelection(temporaryDirectory.resolve("servers.json"), "main"));
    assertTrue(preferences.serverSelection().isEmpty());
  }

  private static final String SNAPSHOT = "1".repeat(64);
  private static final String REGISTRY = "2".repeat(64);

  @Test
  void aSiteIsUnaskedUntilTheUserAnswersAndTheAnswerSurvivesARestart() throws IOException {
    var site = temporaryDirectory.resolve("site");
    var preferences = new StudioPreferences(preferencesFile());
    assertEquals(StudioPreferences.SiteTrust.UNASKED, preferences.siteTrust(site));

    preferences.setSiteTrust(site.resolve("child").resolve(".."), true);

    assertEquals(StudioPreferences.SiteTrust.TRUSTED, preferences.siteTrust(site));
    var reloaded = new StudioPreferences(preferencesFile());
    assertEquals(StudioPreferences.SiteTrust.TRUSTED, reloaded.siteTrust(site));
    assertEquals(
        StudioPreferences.SiteTrust.UNASKED,
        reloaded.siteTrust(temporaryDirectory.resolve("other")));
  }

  @Test
  void aDeclinedSiteIsRememberedAndForgettingTrustAsksAgain() throws IOException {
    var site = temporaryDirectory.resolve("site");
    var preferences = new StudioPreferences(preferencesFile());

    preferences.setSiteTrust(site, false);
    assertEquals(
        StudioPreferences.SiteTrust.DECLINED,
        new StudioPreferences(preferencesFile()).siteTrust(site));

    preferences.setSiteTrust(site, true);
    preferences.forgetSiteTrust(site);
    assertEquals(StudioPreferences.SiteTrust.UNASKED, preferences.siteTrust(site));
    assertEquals(
        StudioPreferences.SiteTrust.UNASKED,
        new StudioPreferences(preferencesFile()).siteTrust(site));
  }

  @Test
  void forgettingTrustKeepsTheRememberedStoredFiles() throws IOException {
    var site = temporaryDirectory.resolve("site");
    var preferences = new StudioPreferences(preferencesFile());
    preferences.setSiteTrust(site, true);
    preferences.setSiteContext(site, SNAPSHOT, REGISTRY);

    preferences.forgetSiteTrust(site);

    var reloaded = new StudioPreferences(preferencesFile());
    assertEquals(
        new StudioPreferences.SiteContext(SNAPSHOT, REGISTRY),
        reloaded.siteContext(site).orElseThrow());
  }

  @Test
  void theChosenStoredFilesAreRememberedPerSiteAndOneInputCanBeForgotten() throws IOException {
    var first = temporaryDirectory.resolve("first");
    var second = temporaryDirectory.resolve("second");
    var preferences = new StudioPreferences(preferencesFile());
    assertTrue(preferences.siteContext(first).isEmpty());

    preferences.setSiteContext(first, SNAPSHOT, REGISTRY);
    preferences.setSiteContext(second, null, REGISTRY);
    preferences.setSiteContext(first, SNAPSHOT, null);

    var reloaded = new StudioPreferences(preferencesFile());
    assertEquals(
        new StudioPreferences.SiteContext(SNAPSHOT, null),
        reloaded.siteContext(first).orElseThrow());
    assertEquals(
        new StudioPreferences.SiteContext(null, REGISTRY),
        reloaded.siteContext(second).orElseThrow());
    reloaded.setSiteContext(second, null, null);
    assertTrue(new StudioPreferences(preferencesFile()).siteContext(second).isEmpty());
  }

  @Test
  void aStoredFileIsNamedByItsFullDigest() {
    var preferences = new StudioPreferences(preferencesFile());

    assertThrows(
        IllegalArgumentException.class,
        () -> preferences.setSiteContext(temporaryDirectory, "abcdef", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> preferences.setSiteContext(temporaryDirectory, null, "../" + REGISTRY));
  }

  @Test
  void theChosenEngineIsRememberedAndRuntimesLiveBesideThePreferences() throws IOException {
    var preferences = new StudioPreferences(preferencesFile());
    assertTrue(preferences.enginePath().isEmpty());
    assertEquals(temporaryDirectory.resolve("runtimes"), preferences.runtimesDirectory());
    assertEquals(temporaryDirectory.resolve("checkpoints"), preferences.checkpointsDirectory());

    var engine = temporaryDirectory.resolve("somewhere").resolve("ae");
    preferences.setEnginePath(engine.resolve("child").resolve(".."));

    assertEquals(engine, new StudioPreferences(preferencesFile()).enginePath().orElseThrow());
    var properties = new Properties();
    try (var input = Files.newInputStream(preferencesFile())) {
      properties.load(input);
    }
    assertEquals(engine.toString(), properties.getProperty("engine.path"));
    assertFalse(properties.containsKey("runtime.last"));

    preferences.setEnginePath(null);
    assertTrue(new StudioPreferences(preferencesFile()).enginePath().isEmpty());
  }

  @Test
  void anOlderRuntimePreferenceIsUsedOnlyWhenTheEnginePathIsAbsent() throws IOException {
    var legacy = temporaryDirectory.resolve("old-runtime");
    writeEnginePreferences(null, legacy);

    var preferences = new StudioPreferences(preferencesFile());
    assertEquals(legacy, preferences.enginePath().orElseThrow());
    preferences.setSelectedTheme("dark");

    var properties = new Properties();
    try (var input = Files.newInputStream(preferencesFile())) {
      properties.load(input);
    }
    assertEquals(legacy.toString(), properties.getProperty("engine.path"));
    assertFalse(properties.containsKey("runtime.last"));
    assertEquals(legacy, new StudioPreferences(preferencesFile()).enginePath().orElseThrow());

    preferences.setEnginePath(null);
    assertTrue(new StudioPreferences(preferencesFile()).enginePath().isEmpty());
  }

  @Test
  void theEnginePathTakesPrecedenceOverTheOlderRuntimePreference() throws IOException {
    var engine = temporaryDirectory.resolve("chosen-engine").resolve("ae");
    writeEnginePreferences(
        engine.resolve("child").resolve("..").toString(),
        temporaryDirectory.resolve("old-runtime"));

    assertEquals(engine, new StudioPreferences(preferencesFile()).enginePath().orElseThrow());
  }

  @Test
  void anInvalidPresentEnginePathDoesNotRestoreTheOlderRuntimePreference() throws IOException {
    for (var invalid : List.of("", " ", "relative/ae", "\u0000")) {
      writeEnginePreferences(invalid, temporaryDirectory.resolve("old-runtime"));

      assertTrue(new StudioPreferences(preferencesFile()).enginePath().isEmpty(), invalid);
      assertEquals("dark", new StudioPreferences(preferencesFile()).selectedTheme().orElseThrow());
    }
  }

  @Test
  void aMalformedSiteEntryIsLeftOutAndTheRestSurvives() throws IOException {
    var site = temporaryDirectory.resolve("site");
    var preferences = new StudioPreferences(preferencesFile());
    preferences.recordSuccessfulOpen(site);
    preferences.setSiteTrust(site, true);
    var properties = new Properties();
    try (var input = Files.newInputStream(preferencesFile())) {
      properties.load(input);
    }
    properties.setProperty("site.count", "3");
    properties.setProperty("site.1.path", "relative/path");
    properties.setProperty("site.1.trust", "trusted");
    properties.setProperty("site.2.path", temporaryDirectory.resolve("other").toString());
    properties.setProperty("site.2.snapshot", "not a digest");
    try (OutputStream output = Files.newOutputStream(preferencesFile())) {
      properties.store(output, "edited");
    }

    var reloaded = new StudioPreferences(preferencesFile());

    assertEquals(StudioPreferences.SiteTrust.TRUSTED, reloaded.siteTrust(site));
    assertTrue(reloaded.siteContext(temporaryDirectory.resolve("other")).isEmpty());
    assertEquals(List.of(site), recentPaths(reloaded));
  }

  @Test
  void siteMemoryDoesNotDisturbThePreferencesAroundIt() throws IOException {
    var file = preferencesFile();
    writePreferences(
        file,
        List.of(temporaryDirectory.resolve("recent")),
        "light",
        temporaryDirectory.resolve("servers.json"),
        "main");
    var preferences = new StudioPreferences(file);

    preferences.setSiteTrust(temporaryDirectory.resolve("site"), true);
    preferences.setEnginePath(temporaryDirectory.resolve("engine").resolve("ae"));
    preferences.recordSuccessfulOpen(temporaryDirectory.resolve("later"));

    var reloaded = new StudioPreferences(file);
    assertEquals(
        List.of(temporaryDirectory.resolve("later"), temporaryDirectory.resolve("recent")),
        recentPaths(reloaded));
    assertEquals("light", reloaded.selectedTheme().orElseThrow());
    assertEquals("main", reloaded.serverSelection().orElseThrow().serverName());
    assertEquals(
        StudioPreferences.SiteTrust.TRUSTED,
        reloaded.siteTrust(temporaryDirectory.resolve("site")));
    assertEquals(
        temporaryDirectory.resolve("engine").resolve("ae"), reloaded.enginePath().orElseThrow());
  }

  private static List<Path> recentPaths(StudioPreferences preferences) {
    return preferences.recentSites().stream().map(RecentSite::path).toList();
  }

  private void writeEnginePreferences(String engine, Path legacyRuntime) throws IOException {
    var properties = new Properties();
    properties.setProperty("version", "1");
    properties.setProperty("recent.count", "0");
    properties.setProperty("theme", "dark");
    if (engine != null) properties.setProperty("engine.path", engine);
    properties.setProperty("runtime.last", legacyRuntime.toString());
    try (OutputStream output = Files.newOutputStream(preferencesFile())) {
      properties.store(output, "test preferences");
    }
  }

  private Path preferencesFile() {
    return temporaryDirectory.resolve("preferences.properties");
  }

  private List<Path> sitesAtLimit() {
    return java.util.stream.IntStream.range(0, 1000)
        .mapToObj(index -> temporaryDirectory.resolve("site-" + index))
        .toList();
  }

  private static void writePreferences(
      Path file, List<Path> sites, String theme, Path configuration, String serverName)
      throws IOException {
    var properties = new Properties();
    properties.setProperty("version", "1");
    properties.setProperty("recent.count", Integer.toString(sites.size()));
    for (int index = 0; index < sites.size(); index++) {
      properties.setProperty("recent." + index, sites.get(index).toString());
    }
    if (theme != null) {
      properties.setProperty("theme", theme);
    }
    if (configuration != null && serverName != null) {
      properties.setProperty("server.configuration", configuration.toString());
      properties.setProperty("server.name", serverName);
    }
    try (OutputStream output = Files.newOutputStream(file)) {
      properties.store(output, "test preferences");
    }
  }
}
