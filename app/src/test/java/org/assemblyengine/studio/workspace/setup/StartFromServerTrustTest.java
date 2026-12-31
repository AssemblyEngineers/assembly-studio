package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A site New world from a server made opens without the trust question; any other site, including
/// one the wizard put in a folder it did not make or that holds something it did not write, is
/// asked about as before.
class StartFromServerTrustTest {
  @TempDir Path temp;

  /// How many times a workspace window opening `site` asks about trust, with preferences read again
  /// from disk, as after Studio restarts.
  private int questionsWhenOpened(StartHarness h, Path site) throws Exception {
    h.preferences.flushWrites().get(20, TimeUnit.SECONDS);
    var preferences = new StudioPreferences(h.config.resolve("preferences.properties"));
    var asked = new AtomicInteger();
    var foreground = Executors.newSingleThreadExecutor();
    var session = new LanguageServerSession();
    // The window looks the site up by its real path, as DemoSite.openLocal gives it.
    var startup =
        EngineTestHooks.startup(
            site.toRealPath(),
            session,
            preferences,
            WorkspaceEngine.none(),
            (path, answer) -> asked.incrementAndGet(),
            Runnable::run,
            foreground,
            ignored -> {});
    try {
      foreground.submit(startup::begin).get(20, TimeUnit.SECONDS);
      return asked.get();
    } finally {
      foreground.submit(startup::close).get(20, TimeUnit.SECONDS);
      session.close();
      foreground.shutdown();
    }
  }

  private static void fetch(StartHarness h) throws Exception {
    h.goTo(5);
    h.click("startNext");
    h.await("the fetch", () -> h.journey.registry != null && !h.journey.running());
    assertEquals("Open the world", h.wizardNextLabel());
  }

  /// Runs the fetch and says whether the site ends up trusted.
  private static boolean fetchedAndTrusted(StartHarness h) throws Exception {
    h.click("startNext");
    h.await("the fetch", () -> h.journey.registry != null && !h.journey.running());
    return h.preferences.siteTrust(h.site()) == StudioPreferences.SiteTrust.TRUSTED;
  }

  @Test
  void aSiteTheWizardMadeOpensWithoutTheTrustQuestion() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    assertEquals(
        StudioPreferences.SiteTrust.UNASKED,
        h.preferences.siteTrust(h.site()),
        "a site that is not finished is not trusted");
    assertTrue(fetchedAndTrusted(h));
    for (var store : List.of("snapshots", "registry", "manifests", "fetches"))
      Files.createDirectories(h.site().resolve(".ae-world").resolve(store));
    assertTrue(StartHarness.onEdt(h.journey::trustMadeSite));

    var result = h.text("startFetchResult");
    assertTrue(
        result.startsWith("Fetched the region into\n" + h.site() + "\nOpen the world"), result);
    assertFalse(result.contains("Studio asks"), result);

    h.click("startNext");
    assertEquals(List.of(h.site()), h.opened);
    assertEquals(0, questionsWhenOpened(h, h.opened.getFirst()));
  }

  @Test
  void aWizardRunTrustsOnlyTheFolderItMade() throws Exception {
    var h = new StartHarness(temp, true);
    var existing = Files.createDirectories(h.sites.resolve("existing"));
    Files.writeString(existing.resolve(SiteFile.NAME), SiteFile.starter("existing"));
    fetch(h);
    assertEquals(StudioPreferences.SiteTrust.TRUSTED, h.preferences.siteTrust(h.site()));

    // Not the folder the person chose to put the site in, nor a site beside it.
    assertEquals(
        StudioPreferences.SiteTrust.UNASKED, h.preferences.siteTrust(h.sites.toRealPath()));
    assertEquals(1, questionsWhenOpened(h, existing));
  }

  @Test
  void aFolderThatWasAlreadyThereIsAskedAboutEvenWhenEmpty() throws Exception {
    var h = new StartHarness(temp, true);
    Files.createDirectories(h.sites.resolve("harbor"));
    h.goTo(3);
    h.set("startRegionCountX", "1");
    h.set("startRegionCountZ", "1");
    fetch(h);

    assertTrue(
        Files.readString(h.site().resolve("main/assembly.ae")).contains("max = [15, 319, 15]"));
    assertEquals(StudioPreferences.SiteTrust.UNASKED, h.preferences.siteTrust(h.site()));
    assertTrue(h.text("startFetchResult").contains("Studio asks whether to run the engine first."));
    h.click("startNext");
    assertEquals(List.of(h.site()), h.opened);
    assertEquals(1, questionsWhenOpened(h, h.opened.getFirst()));
  }

  @Test
  void aFolderThatAppearsJustBeforeTheSiteIsMadeIsNotTrusted() throws Exception {
    var h = new StartHarness(temp, true);
    // Another user makes the folder after the name was checked and before Studio makes it.
    var site = h.site();
    h.journey.beforeSiteFolder =
        () -> {
          try {
            Files.createDirectory(site);
          } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
          }
        };
    h.goTo(5);
    assertTrue(h.journey.siteCreated, "an empty folder is still used for the site");
    assertFalse(h.journey.siteFolderMade);

    assertFalse(fetchedAndTrusted(h));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  @Test
  void aFolderSomeoneElseOwnsIsNotTrusted() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    h.journey.currentUser = () -> "someone-else";

    assertFalse(fetchedAndTrusted(h));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  @Test
  void aFolderThatFillsAfterItsNameIsCheckedIsNotUsed() throws Exception {
    var h = new StartHarness(temp, true);
    h.click("startNext");
    h.set("startSiteParent", h.sites.toString());
    h.set("startSiteName", "harbor");
    // The folder fills between the check of the name and the confirmation.
    Files.createDirectories(h.site());
    Files.writeString(h.site().resolve("ae.lock"), "{}");
    h.click("startNext");

    assertEquals(1, h.step(), "the site was not made");
    assertFalse(h.journey.siteCreated);
    assertFalse(Files.exists(h.site().resolve(SiteFile.NAME)));
    assertEquals(StudioPreferences.SiteTrust.UNASKED, h.preferences.siteTrust(h.site()));
  }

  @Test
  void somethingAddedToTheFolderDuringTheWizardLeavesTheSiteToBeAsked() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    assertTrue(fetchedAndTrusted(h));
    h.preferences.forgetSiteTrust(h.site());
    Files.writeString(h.site().resolve("ae.lock"), "{}");
    assertFalse(StartHarness.onEdt(h.journey::trustMadeSite));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  @Test
  void componentsInTheSitesAeFolderLeaveTheSiteToBeAsked() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    assertTrue(fetchedAndTrusted(h));
    h.preferences.forgetSiteTrust(h.site());
    Files.createDirectories(h.site().resolve(".ae-world/snapshots"));
    Files.createDirectories(h.site().resolve(".ae-world/components"));
    assertFalse(StartHarness.onEdt(h.journey::trustMadeSite));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  @Test
  void aSiteFileThatIsNotStudiosIsNotTrusted() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    assertTrue(fetchedAndTrusted(h));
    h.preferences.forgetSiteTrust(h.site());
    var file = h.site().resolve("main/assembly.ae");
    var written = Files.readString(file);
    // Asked directly, since the fetch step already leaves a changed site.ae alone untrusted.
    Files.writeString(file, "site harbor { language = 1 }\n");
    assertFalse(StartHarness.onEdt(h.journey::trustMadeSite));
    assertEquals(StudioPreferences.SiteTrust.UNASKED, h.preferences.siteTrust(h.site()));

    Files.writeString(file, written);
    assertTrue(StartHarness.onEdt(h.journey::trustMadeSite), "the file Studio wrote is trusted");
  }

  @Test
  void aSiteFileChangedDuringTheWizardIsLeftAndTheSiteAsked() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    Files.writeString(h.site().resolve(SiteFile.NAME), "site harbor { language = 1 }\n");

    h.click("startNext");
    h.await("the refused creation", () -> !h.journey.running());
    assertTrue(h.text("startFetchProblem").contains("couldn’t prepare"));
    assertEquals(
        "site harbor { language = 1 }\n", Files.readString(h.site().resolve(SiteFile.NAME)));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  @Test
  void aFetchThatFailsRecordsNoTrust() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    h.ae.refuse("registry", "fetch registry", "AE6017", "unfinished", "The stream did not finish.");
    h.click("startNext");
    h.await("the answer", () -> !h.shown("startFetchProblem").isEmpty() && !h.journey.running());
    StartHarness.onEdt(h.wizard::close);

    assertEquals(StudioPreferences.SiteTrust.UNASKED, h.preferences.siteTrust(h.site()));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  private static void chmod(String mode, Path folder) throws Exception {
    var chmod = new ProcessBuilder("/bin/chmod", mode, folder.toString()).inheritIO().start();
    assertEquals(0, chmod.waitFor(), "chmod " + mode);
  }

  private static int mode(Path folder) throws Exception {
    return (Integer)
        Files.getAttribute(folder, "unix:mode", java.nio.file.LinkOption.NOFOLLOW_LINKS);
  }

  @Test
  void aSiteUnderAFolderOthersCanWriteToIsAsked() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    // Anyone could rename the site away and put a folder of their own at its path.
    Files.setPosixFilePermissions(h.sites, PosixFilePermissions.fromString("rwxrwxrwx"));
    assertEquals(0, mode(h.sites) & 01000, "not sticky");

    assertFalse(fetchedAndTrusted(h));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  @Test
  void aSiteUnderAStickyFolderOthersCanWriteToIsTrusted() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    // As /tmp or /Users/Shared: others can add folders but not rename or remove yours.
    chmod("1777", h.sites);
    assertEquals(01000, mode(h.sites) & 01000, "sticky");

    assertTrue(fetchedAndTrusted(h));
  }

  @Test
  void aSiteFolderOthersCanWriteToIsAsked() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(5);
    // Sticky or not, others could add an ae.lock to it.
    chmod("1777", h.site());

    assertFalse(fetchedAndTrusted(h));
    assertEquals(1, questionsWhenOpened(h, h.site()));
  }

  @Test
  void aFolderOnTheWayUpOwnedBySomeoneElseIsNotSafe() throws Exception {
    var h = new StartHarness(temp, true);
    h.goTo(2);
    var user = System.getProperty("user.name");
    assertTrue(Journey.safelyHeld(h.site(), user));
    // The folders Studio's temporary folder is in are the user's, so for another user they are not.
    assertFalse(Journey.safelyHeld(h.site(), "someone-else"));
  }

  @Test
  void theSiteFolderIsMadeForItsOwnerToWriteAndKnownFromTheStart() throws Exception {
    var made = SiteFile.make(temp.resolve("made"), SiteFile.starter("made"), () -> {});
    assertTrue(made.made());
    assertEquals(
        PosixFilePermissions.fromString("rwxr-xr-x"),
        Files.getPosixFilePermissions(temp.resolve("made")));
    assertEquals(SiteFile.FolderIdentity.of(temp.resolve("made")), made.identity());
    assertTrue(made.identity() != null);

    var there = Files.createDirectory(temp.resolve("there"));
    var reused = SiteFile.make(there, SiteFile.starter("there"), () -> {});
    assertFalse(reused.made());
    assertNotNull(reused.identity());
    assertEquals(SiteFile.FolderIdentity.of(there), reused.identity());
  }
}
